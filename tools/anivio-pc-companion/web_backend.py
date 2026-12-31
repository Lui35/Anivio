"""Local PC Web App backend: shared add-on bundles, watch progress sync, SSE handoff, proxy, and MPV Anime4K launcher."""

from __future__ import annotations

import base64
import ipaddress
import json
import os
import queue
import re
import secrets
import shutil
import socket
import subprocess
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path
from typing import Any, Callable, Optional

ADDON_BUNDLE_PREFIX = "anivio-addons://v1:"
BACKUP_BUNDLE_PREFIX = "anivio-backup://v1:"
WEB_DIR = Path(__file__).resolve().parent / "web"
MAX_PROXY_BYTES = 8 * 1024 * 1024


def now_ms() -> int:
    return int(time.time() * 1000)


def normalize_manifest_url(raw_url: str) -> Optional[str]:
    trimmed = (raw_url or "").strip()
    if not trimmed or any(ch.isspace() for ch in trimmed):
        return None
    low = trimmed.lower()
    if low.startswith("http://") or low.startswith("https://"):
        with_scheme = trimmed
    elif low.startswith("stremio://"):
        with_scheme = "https://" + trimmed[10:]
    else:
        host_part = trimmed.split("/", 1)[0].split("?", 1)[0].split(":", 1)[0]
        if "." not in host_part and host_part.lower() != "localhost":
            return None
        with_scheme = "https://" + trimmed

    without_frag = with_scheme.split("#", 1)[0]
    parsed = urllib.parse.urlsplit(without_frag)
    if parsed.scheme not in ("http", "https") or not parsed.netloc or "@" in parsed.netloc:
        return None
    path = parsed.path.rstrip("/")
    if not path.lower().endswith("/manifest.json"):
        path = f"{path}/manifest.json"
    return urllib.parse.urlunsplit((parsed.scheme, parsed.netloc, path, parsed.query, ""))


def encode_addon_bundle(addons: list[dict[str, Any]]) -> str:
    normalized: list[dict[str, Any]] = []
    seen: set[str] = set()
    for idx, entry in enumerate(addons):
        url = normalize_manifest_url(str(entry.get("url") or ""))
        if not url or url in seen:
            continue
        seen.add(url)
        item: dict[str, Any] = {
            "url": url,
            "name": (entry.get("name") or None),
            "enabled": bool(entry.get("enabled", True)),
            "order": idx,
        }
        normalized.append(item)
    payload = json.dumps({"version": 1, "addons": normalized}, separators=(",", ":")).encode("utf-8")
    encoded = base64.urlsafe_b64encode(payload).decode("ascii").rstrip("=")
    return ADDON_BUNDLE_PREFIX + encoded


def parse_addon_bundle_input(raw: str) -> dict[str, Any]:
    trimmed = (raw or "").strip()
    if not trimmed:
        return {"addons": [], "skipped": 0, "error": "Paste an add-on bundle or manifest URLs first."}

    if trimmed.lower().startswith(ADDON_BUNDLE_PREFIX.lower()):
        b64 = re.sub(r"\s+", "", trimmed[len(ADDON_BUNDLE_PREFIX):])
        if not b64:
            return {"addons": [], "skipped": 0, "error": "Add-on bundle string is empty."}
        pad = "=" * ((4 - len(b64) % 4) % 4)
        try:
            decoded = base64.urlsafe_b64decode(b64 + pad).decode("utf-8")
        except Exception:
            return {"addons": [], "skipped": 0, "error": "Could not decode add-on bundle."}
        return _parse_json_bundle(decoded)

    if trimmed.startswith("{") or trimmed.startswith("["):
        return _parse_json_bundle(trimmed)

    return _parse_url_list(trimmed)


def _parse_json_bundle(text: str) -> dict[str, Any]:
    try:
        data = json.loads(text)
    except Exception:
        return {"addons": [], "skipped": 0, "error": "Invalid JSON add-on bundle."}

    if isinstance(data, dict):
        items = data.get("addons")
        if not isinstance(items, list):
            return {"addons": [], "skipped": 0, "error": "Bundle JSON is missing an 'addons' list."}
    elif isinstance(data, list):
        items = data
    else:
        return {"addons": [], "skipped": 0, "error": "Unsupported bundle format."}

    seen: dict[str, dict[str, Any]] = {}
    skipped = 0
    for idx, item in enumerate(items):
        entry = None
        if isinstance(item, str):
            url = normalize_manifest_url(item)
            if url:
                entry = {"url": url, "name": None, "enabled": True, "order": idx}
        elif isinstance(item, dict):
            raw_url = item.get("url") or item.get("manifestUrl") or item.get("transportUrl")
            url = normalize_manifest_url(str(raw_url or ""))
            if url:
                raw_name = item.get("name")
                name = str(raw_name).strip() if raw_name and str(raw_name).strip() else None
                order_val = item.get("order")
                order = int(order_val) if isinstance(order_val, (int, float)) else idx
                entry = {
                    "url": url,
                    "name": name,
                    "enabled": bool(item.get("enabled", True)),
                    "order": order,
                }
        if not entry:
            skipped += 1
        elif entry["url"] not in seen:
            seen[entry["url"]] = entry

    addons = sorted(seen.values(), key=lambda x: x["order"])
    for idx, item in enumerate(addons):
        item["order"] = idx
    if not addons:
        return {"addons": [], "skipped": skipped, "error": "No valid add-on URLs were found."}
    return {"addons": addons, "skipped": skipped, "error": None}


def _parse_url_list(text: str) -> dict[str, Any]:
    tokens = []
    for line in text.splitlines():
        for part in line.split(","):
            tok = part.strip()
            if tok and not tok.startswith("#"):
                tokens.append(tok)
    seen: dict[str, dict[str, Any]] = {}
    skipped = 0
    for idx, tok in enumerate(tokens):
        url = normalize_manifest_url(tok)
        if not url:
            skipped += 1
        elif url not in seen:
            seen[url] = {"url": url, "name": None, "enabled": True, "order": idx}
    addons = list(seen.values())
    for idx, item in enumerate(addons):
        item["order"] = idx
    if not addons:
        return {"addons": [], "skipped": skipped, "error": "No valid add-on URLs were found."}
    return {"addons": addons, "skipped": skipped, "error": None}


class EventBus:
    """In-memory pub/sub for Server-Sent Events (/api/events)."""

    def __init__(self) -> None:
        self._lock = threading.Lock()
        self._subs: list[queue.Queue[str]] = []

    def subscribe(self) -> queue.Queue[str]:
        q: queue.Queue[str] = queue.Queue(maxsize=64)
        with self._lock:
            self._subs.append(q)
        return q

    def unsubscribe(self, q: queue.Queue[str]) -> None:
        with self._lock:
            if q in self._subs:
                self._subs.remove(q)

    def has_subscribers(self) -> bool:
        with self._lock:
            return len(self._subs) > 0

    def publish(self, event_type: str, payload: dict[str, Any]) -> None:
        msg = f"event: {event_type}\ndata: {json.dumps(payload)}\n\n"
        with self._lock:
            dead: list[queue.Queue[str]] = []
            for q in self._subs:
                try:
                    q.put_nowait(msg)
                except queue.Full:
                    dead.append(q)
            for q in dead:
                self._subs.remove(q)


class SharedStateStore:
    """Stores add-ons, resume-time watch progress, PC web settings, and handoff state."""

    def __init__(self, data_dir: Path, bus: EventBus) -> None:
        self.data_dir = data_dir
        self.bus = bus
        self.lock = threading.Lock()
        self.addons_path = data_dir / "addons.json"
        self.progress_path = data_dir / "progress.json"
        self.settings_path = data_dir / "web_settings.json"
        self.addons: list[dict[str, Any]] = []
        self.addons_updated_at: int = 0
        self.progress: dict[str, dict[str, Any]] = {}
        self.settings: dict[str, Any] = {
            "anilistClientId": "",
            "anilistToken": "",
            "anilistUser": None,
            "defaultPlayer": "web",
            "handoffTarget": "web",
            "anime4kPreset": "ULTRA",
            "anime4kResolution": "P2160",
            "anime4kEnabled": True,
            "preferredAudio": ["jpn", "ja", "eng"],
            "autoSkipOpEd": False,
            "autoSkipIntro": False,
            "autoSkipOutro": False,
            "autoSkipRecap": False,
            "autoSkipTypes": [],
            "skipShortcut": "off",
            "showTimelineSegments": True,
            "showNextAtOutro": True,
            "skipIntroEnabled": True,
            "animeSkipEnabled": False,
            "animeSkipClientId": "",
            "introDbApiKey": "",
            "autoSyncSubs": True,
            "preferredSubLang": "eng",
            "subScale": 1.0,
            "subStyle": {
                "font": "Inter",
                "fontSize": 52,
                "bold": False,
                "italic": False,
                "letterSpacing": 0,
                "lineHeight": 1.35,
                "alignX": "center",
                "alignY": "bottom",
                "color": "#FFFFFF",
                "textOpacity": 1.0,
                "outlineEnabled": True,
                "outlineColor": "#000000",
                "outlineOpacity": 1.0,
                "outlineWidth": 2.5,
                "shadowEnabled": True,
                "shadowColor": "#000000",
                "shadowOpacity": 0.75,
                "shadowOffset": 1.5,
                "shadowBlur": 0.0,
                "bgEnabled": False,
                "bgStyle": "background-box",
                "bgColor": "#000000",
                "bgOpacity": 0.65,
                "boxPadding": 8,
                "boxRadius": 6,
                "marginY": 42,
                "marginX": 22,
            },
            "playbackSpeed": 1.0,
            "heroEnabled": True,
            "posterStyle": "portrait",
            "posterRadius": "rounded",
            "posterWidth": 168,
            "cardDepthEnabled": True,
            "cwStyle": "wide",
            "showCatalogType": False,
            "hideLabels": False,
            "episodeCardStyle": "horizontal",
            "episodeOrder": "asc",
            "fillerVisibility": "filler_only",
            "fillerBadgeStyle": "amber_pill",
            "includeRecapAsFiller": True,
            "blurUnwatched": False,
            "theme": "white",
            "amoled": False,
        }
        self.last_handoff: Optional[dict[str, Any]] = None
        self.load()

    DEFAULT_STARTER_ADDONS = [
        {
            "url": "https://anime-kitsu.strem.fun/manifest.json",
            "name": "Anime Kitsu",
            "enabled": True,
            "order": 0,
        }
    ]

    def _read_json(self, path: Path) -> Any:
        if not path.exists():
            return None
        try:
            return json.loads(path.read_text(encoding="utf-8"))
        except Exception:
            return None

    def _write_json(self, path: Path, payload: Any) -> None:
        self.data_dir.mkdir(parents=True, exist_ok=True)
        tmp = path.with_suffix(path.suffix + ".tmp")
        tmp.write_text(json.dumps(payload, indent=2), encoding="utf-8")
        tmp.replace(path)

    def load(self) -> None:
        addons_data = self._read_json(self.addons_path)
        if isinstance(addons_data, dict):
            raw = addons_data.get("addons")
            if isinstance(raw, list):
                self.addons = raw
            self.addons_updated_at = int(addons_data.get("updatedAtMs") or 0)
        else:
            # Seed Anime Kitsu so PC starts with the same anime catalog add-on as Anivio mobile
            self.addons = [dict(a) for a in self.DEFAULT_STARTER_ADDONS]
            self.addons_updated_at = now_ms()
            self._write_json(self.addons_path, {"addons": self.addons, "updatedAtMs": self.addons_updated_at})

        progress_data = self._read_json(self.progress_path)
        if isinstance(progress_data, dict):
            self.progress = {str(k): v for k, v in progress_data.items() if isinstance(v, dict)}

        settings_data = self._read_json(self.settings_path)
        if isinstance(settings_data, dict):
            self.settings.update(settings_data)

    # --- Add-ons ---
    def get_addons_payload(self) -> dict[str, Any]:
        with self.lock:
            return {
                "version": 1,
                "addons": list(self.addons),
                "bundle": encode_addon_bundle(self.addons),
                "updatedAtMs": self.addons_updated_at,
            }

    def set_addons(self, incoming: list[dict[str, Any]], mode: str = "replace") -> dict[str, Any]:
        with self.lock:
            clean: list[dict[str, Any]] = []
            seen: set[str] = set()
            for idx, item in enumerate(incoming):
                url = normalize_manifest_url(str(item.get("url") or ""))
                if not url or url in seen:
                    continue
                seen.add(url)
                name = str(item.get("name") or "").strip() or None
                clean.append({
                    "url": url,
                    "name": name,
                    "enabled": bool(item.get("enabled", True)),
                    "order": idx,
                })

            if mode == "merge":
                existing_urls = {a["url"] for a in self.addons}
                merged = list(self.addons)
                added = 0
                for item in clean:
                    if item["url"] not in existing_urls:
                        item["order"] = len(merged)
                        merged.append(item)
                        existing_urls.add(item["url"])
                        added += 1
                self.addons = merged
                skipped = len(clean) - added
            else:
                added = len(clean)
                skipped = 0
                self.addons = clean

            self.addons_updated_at = now_ms()
            self._write_json(self.addons_path, {"addons": self.addons, "updatedAtMs": self.addons_updated_at})
            result = {
                "version": 1,
                "addons": list(self.addons),
                "bundle": encode_addon_bundle(self.addons),
                "added": added,
                "skipped": skipped,
                "updatedAtMs": self.addons_updated_at,
            }
        self.bus.publish("addons", {"updatedAtMs": result["updatedAtMs"], "count": len(result["addons"])})
        return result

    # --- Watch progress ---
    def get_progress_list(self, limit: Optional[int] = 80) -> list[dict[str, Any]]:
        with self.lock:
            items = sorted(
                self.progress.values(),
                key=lambda x: int(x.get("updatedAtMs") or 0),
                reverse=True,
            )
            return items[:limit]

    def get_progress_entry(self, media_key: str) -> Optional[dict[str, Any]]:
        with self.lock:
            return dict(self.progress[media_key]) if media_key in self.progress else None

    @staticmethod
    def _merge_progress(progress: dict[str, dict[str, Any]], entry: dict[str, Any]) -> tuple[dict[str, Any], bool]:
        media_key = str(entry.get("mediaKey") or "").strip()
        if not media_key:
            parent_id = str(entry.get("parentMetaId") or entry.get("anilistId") or "").strip()
            season = entry.get("season")
            episode = entry.get("episode")
            media_key = f"{parent_id}|s{season or 0}|e{episode or 0}" if parent_id else ""
        if not media_key:
            raise ValueError("mediaKey or parentMetaId is required")

        incoming_ts = int(entry.get("updatedAtMs") or now_ms())
        position_ms = max(0, int(entry.get("positionMs") or 0))
        duration_ms = max(0, int(entry.get("durationMs") or 0))
        completed = bool(entry.get("completed")) or (duration_ms > 0 and position_ms / duration_ms >= 0.85)

        existing = progress.get(media_key)
        if existing and int(existing.get("updatedAtMs") or 0) > incoming_ts:
            return dict(existing), False

        # Replaying an episode preserves its watched flag until explicitly cleared.
        if existing and existing.get("completed") and entry.get("source") != "pc-manual":
            completed = True

        merged = dict(existing or {})
        for key in (
            "parentMetaId", "parentMetaType", "videoId", "anilistId", "title",
            "poster", "background", "episodeTitle", "season", "episode", "totalEpisodes",
            "streamUrl", "streamSource", "headers", "source",
        ):
            val = entry.get(key)
            if val is not None and val != "":
                merged[key] = val

        merged.update({
            "mediaKey": media_key,
            "positionMs": position_ms,
            "durationMs": duration_ms,
            "completed": completed,
            "updatedAtMs": incoming_ts,
        })
        progress[media_key] = merged
        return dict(merged), True

    def _save_progress(self, progress: dict[str, dict[str, Any]]) -> None:
        # A long series of manual marks must not displace unrelated resume points.
        automatic = [(key, item) for key, item in progress.items() if item.get("source") != "pc-manual"]
        if len(automatic) > 300:
            automatic.sort(key=lambda kv: int(kv[1].get("updatedAtMs") or 0), reverse=True)
            for key, _ in automatic[300:]:
                del progress[key]
        self._write_json(self.progress_path, progress)
        self.progress = progress

    def upsert_progress(self, entry: dict[str, Any]) -> tuple[dict[str, Any], bool]:
        with self.lock:
            progress = self.progress.copy()
            saved, updated = self._merge_progress(progress, entry)
            if not updated:
                return saved, False
            self._save_progress(progress)
        self.bus.publish("progress", saved)
        return saved, True

    def mark_watched(self, entries: list[dict[str, Any]]) -> list[dict[str, Any]]:
        if not isinstance(entries, list) or not entries:
            raise ValueError("Expected a nonempty episode list")
        with self.lock:
            progress = self.progress.copy()
            saved = []
            for entry in entries:
                if not isinstance(entry, dict) or not entry.get("mediaKey") or not entry.get("parentMetaId"):
                    raise ValueError("Missing episode identity")
                item, updated = self._merge_progress(progress, {**entry, "source": "pc-manual", "completed": True})
                if updated:
                    saved.append(item)
            if saved:
                self._save_progress(progress)
        if saved:
            self.bus.publish("progress_batch", {"items": saved})
        return saved

    def delete_progress(self, media_key: str) -> bool:
        with self.lock:
            existed = media_key in self.progress
            if existed:
                del self.progress[media_key]
                self._write_json(self.progress_path, self.progress)
        if existed:
            self.bus.publish("progress_deleted", {"mediaKey": media_key})
        return existed

    # --- Settings ---
    def get_settings(self, include_secrets: bool = True) -> dict[str, Any]:
        with self.lock:
            data = dict(self.settings)
        if not include_secrets:
            data["anilistToken"] = ""
            data["introDbApiKey"] = ""
            data["animeSkipClientId"] = ""
            data["anilistConnected"] = bool(self.settings.get("anilistToken"))
        else:
            data["anilistConnected"] = bool(self.settings.get("anilistToken"))
        return data

    def update_settings(self, patch: dict[str, Any]) -> dict[str, Any]:
        allowed = {
            "anilistClientId",
            "anilistToken",
            "anilistUser",
            "defaultPlayer",
            "handoffTarget",
            "anime4kPreset",
            "anime4kResolution",
            "anime4kEnabled",
            "preferredAudio",
            "autoSkipOpEd",
            "autoSkipIntro",
            "autoSkipOutro",
            "autoSkipRecap",
            "autoSkipTypes",
            "skipShortcut",
            "playerShortcuts",
            "showTimelineSegments",
            "showNextAtOutro",
            "skipIntroEnabled",
            "animeSkipEnabled",
            "animeSkipClientId",
            "introDbApiKey",
            "autoSyncSubs",
            "preferredSubLang",
            "subScale",
            "subStyle",
            "playbackSpeed",
            "heroEnabled",
            "posterStyle",
            "posterRadius",
            "posterWidth",
            "cardDepthEnabled",
            "cwStyle",
            "showCatalogType",
            "hideLabels",
            "episodeCardStyle",
            "episodeOrder",
            "fillerVisibility",
            "fillerBadgeStyle",
            "includeRecapAsFiller",
            "blurUnwatched",
            "theme",
            "amoled",
        }
        with self.lock:
            for k, v in patch.items():
                if k == "episodeOrder" and v not in ("asc", "desc"):
                    continue
                if k in allowed:
                    self.settings[k] = v
            self._write_json(self.settings_path, self.settings)
            return dict(self.settings)

    # --- Handoff ---
    def record_handoff(self, payload: dict[str, Any]) -> dict[str, Any]:
        handoff = dict(payload)
        handoff["handoffId"] = secrets.token_hex(6)
        handoff["createdAtMs"] = now_ms()
        with self.lock:
            self.last_handoff = handoff
        self.bus.publish("handoff", handoff)
        return handoff


class MpvLauncher:
    """Launches native MPV with Anime4K shaders and reports playback progress back via IPC."""

    def __init__(self, shaders: Any, store: SharedStateStore) -> None:
        self.shaders = shaders
        self.store = store
        self.lock = threading.Lock()
        self.active_proc: Optional[subprocess.Popen] = None
        self.active_title: str = ""
        self.active_media_key: str = ""

    def find_mpv(self) -> Optional[str]:
        for name in ("mpv", "mpv.exe", "mpv.com"):
            found = shutil.which(name)
            if found:
                return found
        candidates = [
            Path(os.environ.get("LOCALAPPDATA") or "") / "Programs" / "mpv" / "mpv.exe",
            Path(os.environ.get("LOCALAPPDATA") or "") / "Programs" / "mpv" / "mpv.com",
            Path("C:/Program Files/mpv/mpv.exe"),
            Path("C:/mpv/mpv.exe"),
        ]
        for path in candidates:
            if path.is_file():
                return str(path)
        return None

    def status(self) -> dict[str, Any]:
        with self.lock:
            running = self.active_proc is not None and self.active_proc.poll() is None
            return {
                "installed": self.find_mpv() is not None,
                "path": self.find_mpv() or "",
                "running": running,
                "title": self.active_title if running else "",
                "mediaKey": self.active_media_key if running else "",
            }

    def launch(
        self,
        stream_url: str,
        title: str = "Anivio",
        start_seconds: float = 0.0,
        headers: Optional[dict[str, str]] = None,
        preset: str = "BALANCED",
        anime4k_enabled: bool = True,
        preferred_audio: Optional[list[str]] = None,
        meta: Optional[dict[str, Any]] = None,
    ) -> dict[str, Any]:
        mpv_bin = self.find_mpv()
        if not mpv_bin:
            raise FileNotFoundError("MPV player was not found on this PC. Install MPV or use the built-in web player.")

        pipe_name = f"\\\\.\\pipe\\anivio-mpv-{secrets.token_hex(4)}" if os.name == "nt" else f"/tmp/anivio-mpv-{secrets.token_hex(4)}.sock"

        cmd = [
            mpv_bin,
            "--hwdec=auto-safe",
            "--profile=high-quality",
            f"--force-media-title={title}",
            f"--input-ipc-server={pipe_name}",
            "--slang=eng,en,ara,ar",
            "--sub-auto=fuzzy",
        ]
        if start_seconds > 1.0:
            cmd.append(f"--start={start_seconds:.1f}")
        langs = [x.strip() for x in (preferred_audio or ["jpn", "ja", "eng"]) if x.strip()]
        if langs:
            cmd.append(f"--alang={','.join(langs)}")

        if headers:
            header_parts = [f"{k}: {v}" for k, v in headers.items() if k and v]
            if header_parts:
                cmd.append("--http-header-fields=" + ",".join(header_parts))

        if anime4k_enabled:
            self.shaders.ensure_shaders()
            shader_files = self.shaders.shader_files_for_preset(preset)
            if shader_files:
                sep = ";" if os.name == "nt" else ":"
                cmd.append("--glsl-shaders=" + sep.join(str(p) for p in shader_files))

        cmd.append(stream_url)

        with self.lock:
            if self.active_proc and self.active_proc.poll() is None:
                try:
                    self.active_proc.terminate()
                except Exception:
                    pass
            kwargs: dict[str, Any] = {
                "stdout": subprocess.DEVNULL,
                "stderr": subprocess.DEVNULL,
            }
            if os.name == "nt":
                kwargs["creationflags"] = getattr(subprocess, "CREATE_NO_WINDOW", 0)
            proc = subprocess.Popen(cmd, **kwargs)
            self.active_proc = proc
            self.active_title = title
            self.active_media_key = str((meta or {}).get("mediaKey") or "")

        if meta:
            t = threading.Thread(
                target=self._monitor_ipc,
                args=(proc, pipe_name, dict(meta), stream_url, headers or {}),
                daemon=True,
            )
            t.start()

        return {"launched": True, "pid": proc.pid, "title": title, "anime4k": anime4k_enabled, "preset": preset}

    def _query_mpv_prop(self, pipe_name: str, prop: str) -> Any:
        req = json.dumps({"command": ["get_property", prop]}).encode("utf-8") + b"\n"
        if os.name == "nt":
            try:
                with open(pipe_name, "r+b", buffering=0) as f:
                    f.write(req)
                    raw = f.readline()
                    if raw:
                        data = json.loads(raw.decode("utf-8", errors="ignore"))
                        if data.get("error") == "success":
                            return data.get("data")
            except Exception:
                return None
        else:
            try:
                with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as s:
                    s.settimeout(1.0)
                    s.connect(pipe_name)
                    s.sendall(req)
                    raw = s.recv(4096)
                    if raw:
                        data = json.loads(raw.decode("utf-8", errors="ignore").splitlines()[0])
                        if data.get("error") == "success":
                            return data.get("data")
            except Exception:
                return None
        return None

    def _monitor_ipc(
        self,
        proc: subprocess.Popen,
        pipe_name: str,
        meta: dict[str, Any],
        stream_url: str,
        headers: dict[str, str],
    ) -> None:
        time.sleep(2.5)
        last_pos = -1.0
        last_dur = 0.0
        while proc.poll() is None:
            pos = self._query_mpv_prop(pipe_name, "time-pos")
            dur = self._query_mpv_prop(pipe_name, "duration")
            if isinstance(dur, (int, float)) and dur > 0:
                last_dur = float(dur)
            if isinstance(pos, (int, float)) and pos >= 0:
                if abs(float(pos) - last_pos) >= 2.0:
                    last_pos = float(pos)
                    try:
                        payload = dict(meta)
                        payload.update({
                            "positionMs": int(last_pos * 1000),
                            "durationMs": int(last_dur * 1000),
                            "updatedAtMs": now_ms(),
                            "source": "pc-mpv",
                            "streamUrl": stream_url,
                            "headers": headers,
                        })
                        self.store.upsert_progress(payload)
                    except Exception:
                        pass
            time.sleep(3.0)


def _is_public_url(url: str) -> tuple[bool, str]:
    try:
        parsed = urllib.parse.urlsplit(url)
    except Exception:
        return False, "Invalid URL"
    if parsed.scheme not in ("http", "https"):
        return False, "Only http/https URLs are allowed"
    host = parsed.hostname
    if not host:
        return False, "Missing hostname"
    if host.lower() in ("localhost", "127.0.0.1", "::1"):
        return False, "Localhost targets are blocked"
    try:
        infos = socket.getaddrinfo(host, parsed.port or (443 if parsed.scheme == "https" else 80), type=socket.SOCK_STREAM)
    except Exception as exc:
        return False, f"DNS resolution failed: {exc}"
    for info in infos:
        ip_str = info[4][0]
        try:
            ip_obj = ipaddress.ip_address(ip_str)
            if ip_obj.is_private or ip_obj.is_loopback or ip_obj.is_link_local or ip_obj.is_reserved:
                return False, "Private network targets are blocked"
        except Exception:
            pass
    return True, ""


def proxy_fetch(url: str, accept: str = "application/json", timeout: float = 15.0) -> tuple[int, str, bytes]:
    ok, err = _is_public_url(url)
    if not ok:
        raise PermissionError(err)

    req = urllib.request.Request(
        url,
        headers={
            "User-Agent": "Anivio-PC/1.0 (+https://github.com/Lui35/Anivio)",
            "Accept": accept,
        },
        method="GET",
    )
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            status = int(resp.status)
            ctype = resp.headers.get("Content-Type") or "application/octet-stream"
            data = resp.read(MAX_PROXY_BYTES + 1)
            if len(data) > MAX_PROXY_BYTES:
                raise ValueError("Response too large")
            return status, ctype, data
    except urllib.error.HTTPError as exc:
        body = exc.read(MAX_PROXY_BYTES) if hasattr(exc, "read") else b""
        ctype = exc.headers.get("Content-Type") if exc.headers else "application/json"
        return int(exc.code), ctype or "text/plain", body


def encode_backup_bundle(addons: list[dict[str, Any]], settings: dict[str, Any]) -> str:
    payload_obj = {
        "version": 1,
        "addons": addons,
        "appearance": {
            "theme": settings.get("theme") or "white",
            "amoled": bool(settings.get("amoled", False)),
            "animeMode": True,
        },
        "anilist": {
            "clientId": settings.get("anilistClientId") or "",
            "token": settings.get("anilistToken") or "",
            "username": (settings.get("anilistUser") or {}).get("name", "") if isinstance(settings.get("anilistUser"), dict) else "",
        },
        "pcCompanion": {
            "preset": settings.get("anime4kPreset") or "BALANCED",
            "resolution": settings.get("anime4kResolution") or "P2160",
            "autoEnhanceAnime": bool(settings.get("anime4kEnabled", True)),
        },
        "skip": {
            "skipIntroEnabled": bool(settings.get("skipIntroEnabled", True)),
            "autoSkipTypes": [
                t for t, k in [
                    ("intro", "autoSkipIntro"),
                    ("outro", "autoSkipOutro"),
                    ("recap", "autoSkipRecap"),
                ] if settings.get(k)
            ],
            "animeSkipEnabled": bool(settings.get("animeSkipEnabled", False)),
            "animeSkipClientId": settings.get("animeSkipClientId") or "",
            "introDbApiKey": settings.get("introDbApiKey") or "",
        },
    }
    raw = json.dumps(payload_obj, separators=(",", ":")).encode("utf-8")
    return BACKUP_BUNDLE_PREFIX + base64.urlsafe_b64encode(raw).decode("ascii").rstrip("=")


def parse_backup_bundle(raw: str) -> dict[str, Any]:
    trimmed = (raw or "").strip()
    if not trimmed:
        return {"error": "Paste a backup or add-on bundle first."}
    if trimmed.lower().startswith(BACKUP_BUNDLE_PREFIX.lower()):
        b64 = re.sub(r"\s+", "", trimmed[len(BACKUP_BUNDLE_PREFIX):])
        pad = "=" * ((4 - len(b64) % 4) % 4)
        try:
            data = json.loads(base64.urlsafe_b64decode(b64 + pad).decode("utf-8"))
        except Exception:
            return {"error": "Could not decode Anivio backup string."}
        if not isinstance(data, dict):
            return {"error": "Invalid backup JSON."}
        return {"error": None, "type": "backup", "data": data}
    if trimmed.startswith("{") and '"appearance"' in trimmed:
        try:
            data = json.loads(trimmed)
            if isinstance(data, dict):
                return {"error": None, "type": "backup", "data": data}
        except Exception:
            return {"error": "Invalid backup JSON."}
    addons_res = parse_addon_bundle_input(trimmed)
    if addons_res["error"]:
        return {"error": addons_res["error"]}
    return {"error": None, "type": "addons", "data": {"addons": addons_res["addons"]}}


def _parse_srt_starts(text: str) -> list[float]:
    """Parse cue start timestamps in seconds from SRT/VTT/ASS text."""
    starts: list[float] = []
    # SRT / VTT: 00:01:23,456 --> or 00:01:23.456 -->
    for m in re.finditer(r"(?m)^\s*(?:\d+:)?(\d{1,2}):(\d{2})[,.](\d{2,3})\s*-->", text):
        full = m.group(0)
        hms = re.match(r"\s*(\d{1,2}):(\d{2}):(\d{2})[,.](\d{2,3})", full)
        if hms:
            h, mn, s, ms = int(hms.group(1)), int(hms.group(2)), int(hms.group(3)), hms.group(4)
            starts.append(h * 3600 + mn * 60 + s + int(ms.ljust(3, "0")) / 1000.0)
        else:
            mn, s, ms = int(m.group(1)), int(m.group(2)), m.group(3)
            starts.append(mn * 60 + s + int(ms.ljust(3, "0")) / 1000.0)
    if starts:
        return sorted(starts)
    # ASS / SSA: Dialogue: 0,0:01:23.45,...
    for m in re.finditer(r"(?m)^Dialogue:\s*\d+,(\d+):(\d{2}):(\d{2})\.(\d{2}),", text):
        h, mn, s, cs = int(m.group(1)), int(m.group(2)), int(m.group(3)), int(m.group(4))
        starts.append(h * 3600 + mn * 60 + s + cs / 100.0)
    return sorted(starts)


def _compute_best_offset_sec(ref_starts: list[float], target_starts: list[float], max_shift: float = 30.0) -> tuple[float, float]:
    """Find constant delay shift (seconds) aligning target_starts onto ref_starts via 100ms binned correlation."""
    if len(ref_starts) < 8 or len(target_starts) < 8:
        return 0.0, 0.0
    ref = [t for t in ref_starts if t <= 1800.0][:300]
    tgt = [t for t in target_starts if t <= 1800.0][:300]
    if len(ref) < 8 or len(tgt) < 8:
        return 0.0, 0.0

    step = 0.1
    # Coarse search at 0.25s across [-max_shift, +max_shift]
    best_coarse = 0.0
    best_score = -1.0
    ref_set_coarse = {int(round(t / 0.5)) for t in ref}
    bins = int(max_shift / 0.25)
    scores: list[float] = []
    for k in range(-bins, bins + 1):
        shift = k * 0.25
        hits = 0
        for t in tgt:
            idx = int(round((t + shift) / 0.5))
            if idx in ref_set_coarse or (idx - 1) in ref_set_coarse or (idx + 1) in ref_set_coarse:
                hits += 1
        scores.append(float(hits))
        if hits > best_score:
            best_score = float(hits)
            best_coarse = shift

    # Fine search at 0.05s around best coarse offset (prefer exact 100ms bin match)
    ref_set_fine = {int(round(t / 0.1)) for t in ref}
    best_fine = best_coarse
    best_fine_score = -1
    for k in range(-10, 11):
        shift = best_coarse + k * 0.05
        score = 0
        for t in tgt:
            idx = int(round((t + shift) / 0.1))
            if idx in ref_set_fine:
                score += 2
            elif (idx - 1) in ref_set_fine or (idx + 1) in ref_set_fine:
                score += 1
        if score > best_fine_score:
            best_fine_score = score
            best_fine = shift

    # Confidence: compare peak against median baseline
    sorted_scores = sorted(scores)
    median = sorted_scores[len(sorted_scores) // 2] if sorted_scores else 1.0
    ratio = best_score / max(1.0, median)
    coverage = best_score / max(1.0, len(tgt))
    confidence = min(1.0, max(0.0, (ratio - 1.2) / 2.5)) if coverage >= 0.25 else 0.0
    return round(best_fine, 3), round(confidence, 3)


def _pick_reference_sub_stream(
    stream_url: str,
    headers: Optional[dict[str, str]] = None,
    preferred_index: int = -1,
) -> tuple[Optional[int], str, Optional[str]]:
    """Probe subtitle streams and select the best text-based dialogue track for auto-sync."""
    ffprobe_bin = shutil.which("ffprobe")
    if not ffprobe_bin:
        return (preferred_index if preferred_index >= 0 else 0), "", None

    cmd = [
        ffprobe_bin, "-v", "error",
        "-analyzeduration", "1500000", "-probesize", "2000000",
        "-select_streams", "s",
        "-show_entries", "stream=codec_name:stream_tags=language,title:stream_disposition=default,forced",
        "-of", "json",
    ]
    if headers:
        hdr = "".join(f"{k}: {v}\r\n" for k, v in headers.items() if k and v)
        if hdr:
            cmd.extend(["-headers", hdr])
    cmd.append(stream_url)

    kwargs: dict[str, Any] = {"stdout": subprocess.PIPE, "stderr": subprocess.PIPE}
    if os.name == "nt":
        kwargs["creationflags"] = getattr(subprocess, "CREATE_NO_WINDOW", 0)
    try:
        proc = subprocess.run(cmd, timeout=8.0, **kwargs)
        data = json.loads(proc.stdout.decode("utf-8", errors="replace") or "{}")
    except Exception:
        return (preferred_index if preferred_index >= 0 else 0), "", None

    streams = data.get("streams") or []
    if not streams:
        return None, "", "Video has no embedded subtitle tracks to sync against."

    image_codecs = ("hdmv_pgs_subtitle", "dvd_subtitle", "dvb_subtitle", "pgssub", "xsub")
    text_candidates: list[tuple[int, int, str]] = []
    for idx, st in enumerate(streams):
        codec = str(st.get("codec_name") or "").lower()
        if any(ic in codec for ic in image_codecs):
            continue
        tags = st.get("tags") or {}
        disp = st.get("disposition") or {}
        lang = str(tags.get("language") or "").lower()
        title = str(tags.get("title") or "")
        tlow = title.lower()
        score = 0
        if preferred_index >= 0 and idx == preferred_index:
            score += 40
        if lang.startswith(("en", "eng")):
            score += 50
        elif lang.startswith(("ar", "ara")):
            score += 30
        elif not lang or lang == "und":
            score += 10
        if disp.get("default"):
            score += 15
        if disp.get("forced") or any(w in tlow for w in ("forced", "sign", "song")):
            score -= 40
        if any(w in tlow for w in ("dialogue", "full", "normal")):
            score += 20
        label = title or (lang.upper() if lang else f"Track {idx + 1}")
        text_candidates.append((score, idx, label))

    if not text_candidates:
        return None, "", "Video only has image-based (PGS/VobSub) subtitles — cannot auto-sync text timing."

    text_candidates.sort(key=lambda x: (-x[0], x[1]))
    _, best_idx, best_label = text_candidates[0]
    return best_idx, best_label, None


def _parse_sub_intervals(text: str) -> list[tuple[float, float]]:
    """Parse (start, end) dialogue cue intervals in seconds from SRT/VTT/ASS text."""
    out: list[tuple[float, float]] = []

    def _to_sec_hms(h: str, m: str, s: str, frac: str) -> float:
        return int(h) * 3600 + int(m) * 60 + int(s) + int(frac.ljust(3, "0")[:3]) / 1000.0

    # SRT / VTT: HH:MM:SS,mmm --> HH:MM:SS,mmm (or MM:SS.mmm --> MM:SS.mmm)
    for m in re.finditer(
        r"(?m)^\s*(?:(\d{1,2}):)?(\d{1,2}):(\d{2})[,.](\d{2,3})\s*-->\s*(?:(\d{1,2}):)?(\d{1,2}):(\d{2})[,.](\d{2,3})",
        text,
    ):
        st = _to_sec_hms(m.group(1) or "0", m.group(2), m.group(3), m.group(4))
        en = _to_sec_hms(m.group(5) or "0", m.group(6), m.group(7), m.group(8))
        if en > st and st < 36000:
            out.append((st, min(en, st + 15.0)))
    if out:
        out.sort()
        return out

    # ASS / SSA: Dialogue: 0,0:01:23.45,0:01:26.78,...
    for m in re.finditer(
        r"(?m)^Dialogue:\s*\d+,(\d+):(\d{2}):(\d{2})\.(\d{2}),(\d+):(\d{2}):(\d{2})\.(\d{2}),",
        text,
    ):
        st = int(m.group(1)) * 3600 + int(m.group(2)) * 60 + int(m.group(3)) + int(m.group(4)) / 100.0
        en = int(m.group(5)) * 3600 + int(m.group(6)) * 60 + int(m.group(7)) + int(m.group(8)) / 100.0
        if en > st and st < 36000:
            out.append((st, min(en, st + 15.0)))
    out.sort()
    return out


def _audio_vad_sync_subtitle(
    ffmpeg_bin: str,
    stream_url: str,
    headers: Optional[dict[str, str]],
    target_intervals: list[tuple[float, float]],
    max_shift: float = 45.0,
    sample_seconds: int = 420,
    timeout: float = 35.0,
) -> dict[str, Any]:
    """Fallback sync using band-passed speech-band audio energy cross-correlation (works with PGS/VobSub videos!)."""
    if len(target_intervals) < 8:
        return {"ok": False, "error": "Selected subtitle has too few dialogue intervals."}

    cmd = [ffmpeg_bin, "-hide_banner", "-loglevel", "error"]
    if headers:
        hdr = "".join(f"{k}: {v}\r\n" for k, v in headers.items() if k and v)
        if hdr:
            cmd.extend(["-headers", hdr])
    cmd.extend([
        "-t", str(sample_seconds),
        "-i", stream_url,
        "-vn", "-sn",
        "-ac", "1",
        "-ar", "8000",
        "-af", "highpass=f=250,lowpass=f=3400",
        "-f", "s16le",
        "-",
    ])
    kwargs: dict[str, Any] = {"stdout": subprocess.PIPE, "stderr": subprocess.PIPE}
    if os.name == "nt":
        kwargs["creationflags"] = getattr(subprocess, "CREATE_NO_WINDOW", 0)
    try:
        proc = subprocess.run(cmd, timeout=timeout, **kwargs)
    except subprocess.TimeoutExpired:
        return {"ok": False, "error": "Timed out reading audio track for sync."}
    except Exception as exc:
        return {"ok": False, "error": f"Audio extraction error: {exc}"}

    raw_pcm = proc.stdout or b""
    frame_samples = 800  # 100 ms @ 8 kHz
    frame_bytes = frame_samples * 2
    n_frames = len(raw_pcm) // frame_bytes
    if n_frames < 300:
        return {"ok": False, "error": "Audio track too short for speech sync."}

    try:
        import numpy as np  # type: ignore

        pcm = np.frombuffer(raw_pcm[: n_frames * frame_bytes], dtype=np.int16).astype(np.float32)
        rms = np.sqrt(np.mean(pcm.reshape(n_frames, frame_samples) ** 2, axis=1) + 1e-6)
        log_e = np.log1p(rms / 50.0)
        floor = float(np.percentile(log_e, 38))
        ceil = float(np.percentile(log_e, 95))
        vad = np.clip((log_e - floor) / max(0.1, ceil - floor), 0.0, 1.0)
        vad = vad - float(np.mean(vad))
        vad_std = float(np.std(vad))
        if vad_std < 1e-4:
            return {"ok": False, "error": "Audio energy too flat to detect speech."}
        vad = vad / vad_std

        sub_vec = np.zeros(n_frames, dtype=np.float32)
        for st, en in target_intervals:
            i0 = max(0, int(round(st / 0.1)))
            i1 = min(n_frames, int(round(en / 0.1)))
            if i1 > i0:
                sub_vec[i0:i1] = 1.0
        if float(np.sum(sub_vec)) < 15.0:
            return {"ok": False, "error": "Selected subtitle has too little dialogue in the first 7 minutes."}
        sub_vec = sub_vec - float(np.mean(sub_vec))
        sub_std = float(np.std(sub_vec))
        if sub_std < 1e-4:
            return {"ok": False, "error": "Subtitle cue distribution too flat to sync."}
        sub_vec = sub_vec / sub_std

        # Linear cross-correlation via FFT: corr[k] = sum_i vad[i] * sub[i - k]
        # Positive lag k means subtitle starts too early -> delay = +k * 0.1s
        n_fft = 1 << int(math.ceil(math.log2(2 * n_frames)))
        corr_full = np.fft.irfft(np.fft.rfft(vad, n_fft) * np.conj(np.fft.rfft(sub_vec, n_fft)), n_fft)
        max_lag = min(int(round(max_shift / 0.1)), n_frames // 3)
        lags = np.arange(-max_lag, max_lag + 1)
        idx = (lags + n_fft) % n_fft
        overlaps = (n_frames - np.abs(lags)).astype(np.float32)
        scores = corr_full[idx] / np.maximum(1.0, overlaps)

        best_pos = int(np.argmax(scores))
        best_lag = int(lags[best_pos])
        best_r = float(scores[best_pos])
        med = float(np.median(scores))
        std_s = float(np.std(scores))
        z_score = (best_r - med) / max(1e-6, std_s)

        if best_r < 0.06 or z_score < 2.8:
            return {
                "ok": False,
                "offsetSec": 0.0,
                "confidence": round(max(0.0, min(1.0, z_score / 8.0)), 3),
                "method": "audio",
                "error": f"Audio speech match was too weak (r={best_r:.2f}, z={z_score:.1f}).",
            }

        conf = round(max(0.25, min(1.0, (z_score - 2.0) / 5.5)), 3)
        return {
            "ok": True,
            "offsetSec": round(best_lag * 0.1, 2),
            "confidence": conf,
            "method": "audio",
            "refCues": n_frames,
            "targetCues": len(target_intervals),
            "trackLabel": "Audio speech match",
        }
    except Exception as exc:
        return {"ok": False, "error": f"Audio sync failed: {exc}"}


def auto_sync_subtitle_to_stream(
    stream_url: str,
    subtitle_url: str,
    headers: Optional[dict[str, str]] = None,
    sub_stream_index: int = -1,
    timeout: float = 28.0,
) -> dict[str, Any]:
    """3-tier AutoSync matching Anivio mobile:
    1) Fast MKV EBML Cues HTTP-Range index (works on PGS/VobSub/ASS/SRT in <0.4s cached, ~2s cold!)
    2) FFmpeg embedded text subtitle extraction (for MP4/AVI or non-range streams)
    3) FFmpeg + NumPy Audio Speech-Activity (VAD) FFT cross-correlation fallback
    """
    # 1. Download target add-on subtitle
    try:
        code, _, raw_sub = proxy_fetch(subtitle_url, accept="*/*", timeout=15.0)
        if code not in range(200, 300):
            return {"ok": False, "error": f"Failed to download subtitle (HTTP {code})"}
        try:
            sub_text = raw_sub.decode("utf-8-sig")
        except UnicodeDecodeError:
            sub_text = raw_sub.decode("cp1256", errors="replace")
    except Exception as exc:
        return {"ok": False, "error": f"Subtitle download failed: {exc}"}

    target_starts = _parse_srt_starts(sub_text)
    target_intervals = _parse_sub_intervals(sub_text)
    if len(target_starts) < 8:
        return {"ok": False, "error": "Selected subtitle has too few dialogue lines."}

    # Tier 1: Fast Matroska (MKV) EBML Cues HTTP Range index (mirrors mobile EmbeddedSubtitleTimelineLoader.kt)
    try:
        import mkv_sub_index

        mkv_idx = mkv_sub_index.load_mkv_subtitle_index(stream_url, headers)
        if mkv_idx:
            mkv_res = mkv_sub_index.match_starts_to_index(mkv_idx, target_starts)
            if mkv_res.get("ok"):
                return mkv_res
    except Exception:
        pass

    ffmpeg_bin = shutil.which("ffmpeg")
    if not ffmpeg_bin:
        return {"ok": False, "error": "Could not match MKV Cues and FFmpeg is not installed."}

    # Tier 2: Embedded text-based subtitle track via FFmpeg (MP4 / non-MKV / missing Cues)
    picked_idx, track_label, _pick_err = _pick_reference_sub_stream(stream_url, headers, sub_stream_index)
    if picked_idx is not None:
        cmd = [ffmpeg_bin, "-hide_banner", "-loglevel", "error"]
        if headers:
            hdr = "".join(f"{k}: {v}\r\n" for k, v in headers.items() if k and v)
            if hdr:
                cmd.extend(["-headers", hdr])
        cmd.extend([
            "-t", "420",
            "-i", stream_url,
            "-map", f"0:s:{picked_idx}",
            "-f", "srt",
            "-",
        ])
        kwargs: dict[str, Any] = {"stdout": subprocess.PIPE, "stderr": subprocess.PIPE}
        if os.name == "nt":
            kwargs["creationflags"] = getattr(subprocess, "CREATE_NO_WINDOW", 0)
        try:
            proc = subprocess.run(cmd, timeout=timeout, **kwargs)
            if proc.returncode == 0 and proc.stdout:
                ref_text = proc.stdout.decode("utf-8-sig", errors="replace")
                ref_starts = _parse_srt_starts(ref_text)
                if len(ref_starts) >= 8:
                    offset_sec, confidence = _compute_best_offset_sec(ref_starts, target_starts)
                    if confidence >= 0.25:
                        return {
                            "ok": True,
                            "offsetSec": offset_sec,
                            "confidence": confidence,
                            "method": "subtitle",
                            "refCues": len(ref_starts),
                            "targetCues": len(target_starts),
                            "trackLabel": track_label,
                        }
        except Exception:
            pass

    # Tier 3: Audio Speech-Activity (VAD) cross-correlation fallback
    return _audio_vad_sync_subtitle(
        ffmpeg_bin=ffmpeg_bin,
        stream_url=stream_url,
        headers=headers,
        target_intervals=target_intervals,
    )


def guess_static_content_type(path: Path) -> str:
    ext = path.suffix.lower()
    return {
        ".html": "text/html; charset=utf-8",
        ".css": "text/css; charset=utf-8",
        ".js": "application/javascript; charset=utf-8",
        ".mjs": "application/javascript; charset=utf-8",
        ".json": "application/json; charset=utf-8",
        ".svg": "image/svg+xml",
        ".png": "image/png",
        ".webp": "image/webp",
        ".ico": "image/x-icon",
    }.get(ext, "application/octet-stream")
