"""Anivio PC Companion: local QR-paired Anime4K Vulkan/NVENC virtual VOD HLS server."""

from __future__ import annotations

import argparse
import dataclasses
import hashlib
import html
import http.server
import json
import math
import os
import re
import secrets
import shutil
import socket
import socketserver
import subprocess
import sys
import tempfile
import threading
import time
import urllib.parse
import urllib.request
import webbrowser
from pathlib import Path
from typing import Optional

from qr_svg import render_qr_ascii, render_qr_svg
from web_backend import (
    WEB_DIR,
    EventBus,
    MpvLauncher,
    SharedStateStore,
    auto_sync_subtitle_to_stream,
    encode_backup_bundle,
    guess_static_content_type,
    parse_addon_bundle_input,
    parse_backup_bundle,
    proxy_fetch,
)

DEFAULT_PORT = 8765
SEGMENT_SECONDS = 2
IDLE_REAP_SECONDS = 600
GPU_IDLE_STOP_SECONDS = 120
MAX_CACHED_SESSIONS = 4
SPEEDTEST_BYTES = 4 * 1024 * 1024

APP_DATA_DIR = Path(os.environ.get("LOCALAPPDATA") or Path.home() / ".anivio-companion") / "AnivioCompanion"
STATE_PATH = APP_DATA_DIR / "state.json"
SHADERS_DIR = APP_DATA_DIR / "shaders"
BUNDLES_DIR = APP_DATA_DIR / "bundles"

ANIME4K_BASE_URL = "https://raw.githubusercontent.com/bloc97/Anime4K/v4.0.1/glsl"
REQUIRED_SHADERS = {
    "Anime4K_Clamp_Highlights.glsl": f"{ANIME4K_BASE_URL}/Restore/Anime4K_Clamp_Highlights.glsl",
    "Anime4K_Restore_CNN_M.glsl": f"{ANIME4K_BASE_URL}/Restore/Anime4K_Restore_CNN_M.glsl",
    "Anime4K_Restore_CNN_VL.glsl": f"{ANIME4K_BASE_URL}/Restore/Anime4K_Restore_CNN_VL.glsl",
    "Anime4K_Restore_CNN_Soft_M.glsl": f"{ANIME4K_BASE_URL}/Restore/Anime4K_Restore_CNN_Soft_M.glsl",
    "Anime4K_Upscale_CNN_x2_S.glsl": f"{ANIME4K_BASE_URL}/Upscale/Anime4K_Upscale_CNN_x2_S.glsl",
    "Anime4K_Upscale_CNN_x2_M.glsl": f"{ANIME4K_BASE_URL}/Upscale/Anime4K_Upscale_CNN_x2_M.glsl",
    "Anime4K_Upscale_CNN_x2_L.glsl": f"{ANIME4K_BASE_URL}/Upscale/Anime4K_Upscale_CNN_x2_L.glsl",
    "Anime4K_Upscale_CNN_x2_VL.glsl": f"{ANIME4K_BASE_URL}/Upscale/Anime4K_Upscale_CNN_x2_VL.glsl",
    "Anime4K_AutoDownscalePre_x2.glsl": f"{ANIME4K_BASE_URL}/Upscale/Anime4K_AutoDownscalePre_x2.glsl",
    "Anime4K_Thin_HQ.glsl": f"{ANIME4K_BASE_URL}/Experimental-Effects/Anime4K_Thin_HQ.glsl",
}

PRESET_SHADERS = {
    "FAST": [
        "Anime4K_Clamp_Highlights.glsl",
        "Anime4K_Restore_CNN_M.glsl",
        "Anime4K_Upscale_CNN_x2_M.glsl",
    ],
    "BALANCED": [
        "Anime4K_Clamp_Highlights.glsl",
        "Anime4K_Restore_CNN_M.glsl",
        "Anime4K_Upscale_CNN_x2_M.glsl",
        "Anime4K_AutoDownscalePre_x2.glsl",
        "Anime4K_Upscale_CNN_x2_S.glsl",
    ],
    "HIGH": [
        "Anime4K_Clamp_Highlights.glsl",
        "Anime4K_Restore_CNN_Soft_M.glsl",
        "Anime4K_Upscale_CNN_x2_L.glsl",
        "Anime4K_AutoDownscalePre_x2.glsl",
        "Anime4K_Upscale_CNN_x2_M.glsl",
    ],
    "ULTRA": [
        "Anime4K_Clamp_Highlights.glsl",
        "Anime4K_Restore_CNN_VL.glsl",
        "Anime4K_Upscale_CNN_x2_VL.glsl",
        "Anime4K_AutoDownscalePre_x2.glsl",
        "Anime4K_Upscale_CNN_x2_M.glsl",
        "Anime4K_Thin_HQ.glsl",
    ],
}

RESOLUTION_DIMS = {
    "ORIGINAL": None,
    "P1440": (2560, 1440),
    "P2160": (3840, 2160),
}


def detect_active_ipv4s() -> list[dict[str, str]]:
    """Detect active non-virtual Windows LAN & hotspot IPv4 addresses."""
    results: list[dict[str, str]] = []
    seen: set[str] = set()
    if os.name == "nt":
        ps_cmd = (
            "Get-NetIPAddress -AddressFamily IPv4 | "
            "Where-Object { $_.IPAddress -notlike '127.*' -and $_.IPAddress -notlike '169.254.*' } | "
            "Select-Object InterfaceAlias, IPAddress | ConvertTo-Json -Compress"
        )
        try:
            raw = subprocess.check_output(
                ["powershell", "-NoProfile", "-Command", ps_cmd],
                stderr=subprocess.DEVNULL,
                text=True,
                timeout=4,
            ).strip()
            if raw:
                parsed = json.loads(raw)
                items = parsed if isinstance(parsed, list) else [parsed]
                # Order Ethernet / Wi-Fi / Hotspot first and skip Hyper-V / WSL virtual switches
                for entry in items:
                    alias = str(entry.get("InterfaceAlias") or "")
                    ip = str(entry.get("IPAddress") or "").strip()
                    lower_alias = alias.lower()
                    if not ip or ip in seen:
                        continue
                    if "vethernet" in lower_alias or "wsl" in lower_alias or "hyper-v" in lower_alias:
                        continue
                    seen.add(ip)
                    kind = "hotspot" if ip.startswith("192.168.137.") or ip.startswith("172.20.10.") else "lan"
                    results.append({"alias": alias, "ip": ip, "kind": kind})
        except Exception:
            pass

    if not results:
        try:
            host = socket.gethostname()
            for info in socket.getaddrinfo(host, None, socket.AF_INET):
                ip = info[4][0]
                if ip.startswith("127.") or ip.startswith("169.254.") or ip in seen:
                    continue
                seen.add(ip)
                results.append({"alias": "Network", "ip": ip, "kind": "lan"})
        except Exception:
            pass

    results.sort(key=lambda item: (0 if item["kind"] == "lan" else 1, item["ip"]))
    return results


def detect_gpu_name() -> str:
    try:
        smi = subprocess.check_output(
            ["nvidia-smi", "--query-gpu=name", "--format=csv,noheader"],
            stderr=subprocess.DEVNULL,
            text=True,
            timeout=3,
        ).strip().splitlines()
        if smi and smi[0].strip():
            return smi[0].strip()
    except Exception:
        pass
    if os.name == "nt":
        try:
            out = subprocess.check_output(
                [
                    "powershell",
                    "-NoProfile",
                    "-Command",
                    "(Get-CimInstance Win32_VideoController | Where-Object { $_.Name -like '*NVIDIA*' -or $_.Name -like '*RTX*' -or $_.Name -like '*Radeon RX*' -or $_.Name -like '*Arc*' -or $_.Name -like '*AMD*' } | Sort-Object @{Expression={if($_.Name -like '*NVIDIA*' -or $_.Name -like '*RTX*'){0}elseif($_.Name -like '*Radeon RX*' -or $_.Name -like '*Arc*'){1}else{2}}} | Select-Object -First 1 -ExpandProperty Name)",
                ],
                stderr=subprocess.DEVNULL,
                text=True,
                timeout=4,
            ).strip()
            if out:
                return out
        except Exception:
            pass
    return "Hardware GPU"


def resolve_ffmpeg_binaries() -> tuple[str, str]:
    ffmpeg_bin = shutil.which("ffmpeg") or "ffmpeg"
    ffprobe_bin = shutil.which("ffprobe") or "ffprobe"
    return ffmpeg_bin, ffprobe_bin


def check_hotspot_firewall_open(port: int) -> bool:
    if os.name != "nt":
        return True
    try:
        ps_cmd = (
            f"$open = $false; "
            f"Get-NetFirewallPortFilter -Protocol TCP -ErrorAction SilentlyContinue | "
            f"Where-Object {{ $_.LocalPort -eq '{port}' }} | ForEach-Object {{ "
            f"$r = Get-NetFirewallRule -AssociatedNetFirewallPortFilter $_ -ErrorAction SilentlyContinue; "
            f"if ($r -and $r.Enabled -eq 'True' -and $r.Direction -eq 'Inbound' -and $r.Action -eq 'Allow' -and ($r.Profile.ToString() -match 'Any|Public')) {{ $open = $true }} "
            f"}}; "
            f"if ($open) {{ 'OPEN' }} else {{ 'BLOCKED' }}"
        )
        out = subprocess.check_output(
            ["powershell", "-NoProfile", "-Command", ps_cmd],
            stderr=subprocess.DEVNULL,
            text=True,
            timeout=5,
        ).strip()
        return out == "OPEN"
    except Exception:
        return True


class CompanionStateStore:
    def __init__(self, path: Path):
        self.path = path
        self.lock = threading.Lock()
        self.server_id = ""
        self.pairing_secret = ""
        self.paired_devices: dict[str, dict] = {}
        self.load()

    def load(self) -> None:
        APP_DATA_DIR.mkdir(parents=True, exist_ok=True)
        if self.path.exists():
            try:
                data = json.loads(self.path.read_text(encoding="utf-8"))
                self.server_id = data.get("serverId") or secrets.token_hex(8)
                self.pairing_secret = data.get("pairingSecret") or secrets.token_urlsafe(18)
                self.paired_devices = data.get("pairedDevices") or {}
                return
            except Exception:
                pass
        self.server_id = secrets.token_hex(8)
        self.pairing_secret = secrets.token_urlsafe(18)
        self.paired_devices = {}
        self.save()

    def save(self) -> None:
        APP_DATA_DIR.mkdir(parents=True, exist_ok=True)
        payload = {
            "serverId": self.server_id,
            "pairingSecret": self.pairing_secret,
            "pairedDevices": self.paired_devices,
        }
        tmp = self.path.with_suffix(".tmp")
        tmp.write_text(json.dumps(payload, indent=2), encoding="utf-8")
        tmp.replace(self.path)

    def authorize_token(self, token: str) -> bool:
        if not token:
            return False
        with self.lock:
            if secrets.compare_digest(token, self.pairing_secret):
                return True
            for device in self.paired_devices.values():
                if secrets.compare_digest(token, str(device.get("token") or "")):
                    device["lastSeenAt"] = int(time.time())
                    return True
            return False

    def pairing_pin(self) -> str:
        digest = hashlib.sha256(self.pairing_secret.encode("utf-8")).digest()
        return f"{int.from_bytes(digest[:4], 'big') % 1000000:06d}"

    def pair_device(self, device_id: str, device_name: str, presented_secret: str) -> Optional[dict]:
        with self.lock:
            valid = secrets.compare_digest(presented_secret, self.pairing_secret) or secrets.compare_digest(
                presented_secret, self.pairing_pin()
            )
            if not valid:
                existing = self.paired_devices.get(device_id)
                valid = bool(existing and secrets.compare_digest(presented_secret, str(existing.get("token") or "")))
            if not valid:
                return None

            existing = self.paired_devices.get(device_id)
            device_token = (existing or {}).get("token") or secrets.token_urlsafe(24)
            entry = {
                "deviceId": device_id,
                "name": device_name or "iPhone",
                "token": device_token,
                "pairedAt": (existing or {}).get("pairedAt") or int(time.time()),
                "lastSeenAt": int(time.time()),
            }
            self.paired_devices[device_id] = entry
            self.save()
            return entry

    def revoke_device(self, device_id: str) -> None:
        with self.lock:
            if device_id in self.paired_devices:
                del self.paired_devices[device_id]
                self.save()

    def rotate_pairing_secret(self) -> None:
        with self.lock:
            self.pairing_secret = secrets.token_urlsafe(18)
            self.save()

    def build_pairing_uri(self, port: int) -> str:
        ips = ",".join(item["ip"] for item in detect_active_ipv4s())
        params = urllib.parse.urlencode(
            {
                "id": self.server_id,
                "name": socket.gethostname(),
                "port": str(port),
                "token": self.pairing_secret,
                "ips": ips,
            }
        )
        return f"anivio-pc://pair?{params}"


class ShaderManager:
    def __init__(self) -> None:
        self.lock = threading.Lock()
        self.ready = False
        self.error: Optional[str] = None

    def ensure_shaders(self) -> tuple[bool, Optional[str]]:
        with self.lock:
            SHADERS_DIR.mkdir(parents=True, exist_ok=True)
            BUNDLES_DIR.mkdir(parents=True, exist_ok=True)
            try:
                for name, url in REQUIRED_SHADERS.items():
                    dst = SHADERS_DIR / name
                    if not dst.exists() or dst.stat().st_size < 100:
                        req = urllib.request.Request(url, headers={"User-Agent": "AnivioCompanion/1.0"})
                        with urllib.request.urlopen(req, timeout=20) as resp:
                            content = resp.read()
                        if len(content) < 100:
                            raise RuntimeError(f"Downloaded shader {name} was unexpectedly empty")
                        dst.write_bytes(content)

                for preset, files in PRESET_SHADERS.items():
                    combined_parts = []
                    for fname in files:
                        combined_parts.append(f"// --- {fname} ---\n" + (SHADERS_DIR / fname).read_text(encoding="utf-8"))
                    (BUNDLES_DIR / f"anime4k_{preset.lower()}.glsl").write_text(
                        "\n\n".join(combined_parts),
                        encoding="utf-8",
                    )
                self.ready = True
                self.error = None
                return True, None
            except Exception as exc:
                self.ready = False
                self.error = str(exc)
                return False, self.error

    def shader_files_for_preset(self, preset: str) -> list[Path]:
        key = preset.upper() if preset.upper() in PRESET_SHADERS else "BALANCED"
        return [SHADERS_DIR / name for name in PRESET_SHADERS[key] if (SHADERS_DIR / name).is_file()]

    def bundle_path(self, preset: str) -> Optional[Path]:
        key = preset.upper() if preset.upper() in PRESET_SHADERS else "BALANCED"
        candidate = BUNDLES_DIR / f"anime4k_{key.lower()}.glsl"
        if candidate.exists():
            return candidate
        ok, _ = self.ensure_shaders()
        return candidate if ok and candidate.exists() else None


@dataclasses.dataclass
class TranscodeSession:
    session_id: str
    url: str
    headers: dict[str, str]
    title: str
    duration_seconds: float
    preset: str
    resolution: str
    bitrate_kbps: int
    work_dir: Path
    codec: str = "hevc"
    enhance: bool = True
    cache_key: str = ""
    audio_map: list[tuple[int, str]] = dataclasses.field(default_factory=list)
    lock: threading.Lock = dataclasses.field(default_factory=threading.Lock)
    process: Optional[subprocess.Popen] = None
    anchor_segment: int = 0
    last_access: float = dataclasses.field(default_factory=time.time)
    last_error: Optional[str] = None

    @property
    def segment_count(self) -> int:
        return max(1, int(math.ceil(self.duration_seconds / SEGMENT_SECONDS)))

    def playlist_text(self, token: str = "") -> str:
        lines = [
            "#EXTM3U",
            "#EXT-X-VERSION:3",
            "#EXT-X-PLAYLIST-TYPE:VOD",
            f"#EXT-X-TARGETDURATION:{SEGMENT_SECONDS}",
            "#EXT-X-MEDIA-SEQUENCE:0",
        ]
        suffix = f"?token={urllib.parse.quote(token, safe='')}" if token else ""
        total = self.segment_count
        remaining = self.duration_seconds
        for idx in range(total):
            dur = min(float(SEGMENT_SECONDS), max(0.5, remaining))
            remaining -= dur
            lines.append(f"#EXTINF:{dur:.3f},")
            lines.append(f"seg_{idx:05d}.ts{suffix}")
        lines.append("#EXT-X-ENDLIST")
        return "\n".join(lines) + "\n"


class TranscodeManager:
    def __init__(self, ffmpeg_bin: str, ffprobe_bin: str, shader_mgr: ShaderManager) -> None:
        self.ffmpeg_bin = ffmpeg_bin
        self.ffprobe_bin = ffprobe_bin
        self.shader_mgr = shader_mgr
        self.lock = threading.Lock()
        self.sessions: dict[str, TranscodeSession] = {}
        self._reaper = threading.Thread(target=self._reap_loop, daemon=True)
        self._reaper.start()

    def _reap_loop(self) -> None:
        while True:
            time.sleep(20)
            now = time.time()
            stale_ids: list[str] = []
            idle_gpu_ids: list[str] = []
            with self.lock:
                for sid, sess in self.sessions.items():
                    age = now - sess.last_access
                    if age > IDLE_REAP_SECONDS:
                        stale_ids.append(sid)
                    elif sess.process is not None and age > GPU_IDLE_STOP_SECONDS:
                        idle_gpu_ids.append(sid)
            for sid in idle_gpu_ids:
                self.suspend_session(sid)
            for sid in stale_ids:
                self.close_session(sid)

    @staticmethod
    def _normalize_audio_lang(raw_lang: str, raw_title: str) -> str:
        lang = (raw_lang or "").strip().lower()
        title = (raw_title or "").strip().lower()
        aliases = {
            "ja": "jpn",
            "jp": "jpn",
            "jpn": "jpn",
            "japanese": "jpn",
            "en": "eng",
            "eng": "eng",
            "english": "eng",
            "ar": "ara",
            "ara": "ara",
            "arabic": "ara",
            "es": "spa",
            "spa": "spa",
            "spanish": "spa",
            "fr": "fra",
            "fre": "fra",
            "fra": "fra",
            "french": "fra",
            "de": "deu",
            "ger": "deu",
            "deu": "deu",
            "german": "deu",
            "pt": "por",
            "por": "por",
            "it": "ita",
            "ita": "ita",
            "ko": "kor",
            "kor": "kor",
            "zh": "zho",
            "chi": "zho",
            "zho": "zho",
        }
        if lang in aliases:
            return aliases[lang]
        if lang and lang not in ("und", "unk", "unknown"):
            return lang[:3]
        if any(k in title for k in ("japan", "jpn", "nippon", "日本語")):
            return "jpn"
        if any(k in title for k in ("english", "eng", "dub")):
            return "eng"
        if any(k in title for k in ("arabic", "عربي")):
            return "ara"
        return "und"

    def probe_stream_info(
        self,
        url: str,
        headers: dict[str, str],
        preferred_audio: Optional[list[str]] = None,
    ) -> tuple[float, list[tuple[int, str]]]:
        cmd = [
            self.ffprobe_bin,
            "-v",
            "error",
            "-analyzeduration",
            "1500000",
            "-probesize",
            "2000000",
            "-show_entries",
            "format=duration:stream=index,codec_type:stream_tags=language,title",
            "-of",
            "json",
        ]
        header_arg = self._format_http_headers(headers)
        if header_arg:
            cmd.extend(["-headers", header_arg])
        cmd.append(url)
        dur = 1440.0
        audio_tracks: list[tuple[int, str]] = []
        try:
            raw = subprocess.check_output(cmd, stderr=subprocess.STDOUT, text=True, timeout=8)
            data = json.loads(raw)
            fmt_dur = float((data.get("format") or {}).get("duration") or 0.0)
            if math.isfinite(fmt_dur) and fmt_dur > 1.0:
                dur = fmt_dur
            ordinal = 0
            for st in data.get("streams") or []:
                if st.get("codec_type") == "audio":
                    tags = st.get("tags") or {}
                    norm = self._normalize_audio_lang(tags.get("language") or "", tags.get("title") or "")
                    audio_tracks.append((ordinal, norm))
                    ordinal += 1
        except Exception:
            pass

        if len(audio_tracks) > 1:
            norm_prefs = [self._normalize_audio_lang(p, "") for p in (preferred_audio or []) if p]
            norm_prefs = [p for p in norm_prefs if p and p != "und"]
            if not norm_prefs:
                norm_prefs = ["jpn"]

            def _pref_rank(item: tuple[int, str]) -> tuple[int, int]:
                lang = item[1]
                for rank, pref in enumerate(norm_prefs):
                    if lang == pref:
                        return (rank, item[0])
                if lang == "jpn":
                    return (len(norm_prefs), item[0])
                return (len(norm_prefs) + 1, item[0])

            audio_tracks.sort(key=_pref_rank)
        return dur, audio_tracks[:6]

    def _compute_cache_key(self, media_key: str, preset: str, resolution: str, bitrate_kbps: int) -> str:
        raw = f"{media_key}|{preset.upper()}|{resolution.upper()}|{int(bitrate_kbps)}"
        return hashlib.sha1(raw.encode("utf-8")).hexdigest()[:16]

    def create_session(
        self,
        url: str,
        headers: dict[str, str],
        title: str,
        start_seconds: float,
        preset: str,
        resolution: str,
        bitrate_kbps: int,
        known_duration_seconds: Optional[float],
        media_key: str = "",
        preferred_audio: Optional[list[str]] = None,
        codec: str = "hevc",
        enhance: bool = True,
    ) -> tuple[TranscodeSession, bool]:
        clamped_bitrate = max(2000, min(50000, int(bitrate_kbps)))
        norm_codec = "h264" if str(codec).lower() in ("h264", "avc", "x264") else "hevc"
        norm_enhance = bool(enhance)
        cache_key = self._compute_cache_key(
            f"{media_key.strip() or url}|{norm_codec}|{'a4k' if norm_enhance else 'raw'}",
            preset,
            resolution,
            clamped_bitrate,
        )
        start_idx = max(0, int(start_seconds // SEGMENT_SECONDS))

        cached: Optional[TranscodeSession] = None
        other_active: list[TranscodeSession] = []
        oldest_evict_id: Optional[str] = None
        with self.lock:
            for s in self.sessions.values():
                if s.cache_key == cache_key:
                    cached = s
                else:
                    other_active.append(s)
            if cached is None and len(self.sessions) >= MAX_CACHED_SESSIONS and other_active:
                other_active.sort(key=lambda item: item.last_access)
                oldest_evict_id = other_active[0].session_id

        # Free GPU from unrelated sessions while preserving their 10-minute segment caches
        for other in other_active:
            if other.session_id == oldest_evict_id:
                self.close_session(other.session_id)
            else:
                self.suspend_session(other.session_id)

        if cached is not None:
            with cached.lock:
                cached.url = url
                cached.headers = headers
                cached.title = title or cached.title
                cached.last_access = time.time()
                cached.last_error = None
                seg_start = cached.work_dir / f"seg_{start_idx:05d}.ts"
                if seg_start.exists() and seg_start.stat().st_size > 0:
                    next_missing = None
                    for probe_idx in range(start_idx + 1, min(cached.segment_count, start_idx + 12)):
                        cand = cached.work_dir / f"seg_{probe_idx:05d}.ts"
                        if not cand.exists() or cand.stat().st_size == 0:
                            next_missing = probe_idx
                            break
                    if next_missing is not None:
                        self._start_ffmpeg_at(cached, next_missing)
                else:
                    self._start_ffmpeg_at(cached, start_idx)
            return cached, True

        probed_dur, audio_map = self.probe_stream_info(url, headers, preferred_audio)
        duration = known_duration_seconds if (known_duration_seconds and known_duration_seconds > 10.0) else probed_dur
        sid = secrets.token_hex(8)
        work_dir = Path(tempfile.mkdtemp(prefix=f"anivio_{sid}_"))
        sess = TranscodeSession(
            session_id=sid,
            url=url,
            headers=headers,
            title=title,
            duration_seconds=duration,
            preset=preset.upper(),
            resolution=resolution.upper(),
            bitrate_kbps=clamped_bitrate,
            work_dir=work_dir,
            codec=norm_codec,
            enhance=norm_enhance,
            cache_key=cache_key,
            audio_map=audio_map,
            anchor_segment=start_idx,
        )
        with self.lock:
            self.sessions[sid] = sess
        with sess.lock:
            self._start_ffmpeg_at(sess, start_idx)
        return sess, False

    def get_session(self, sid: str) -> Optional[TranscodeSession]:
        with self.lock:
            sess = self.sessions.get(sid)
            if sess:
                sess.last_access = time.time()
            return sess

    def suspend_session(self, sid: str) -> None:
        with self.lock:
            sess = self.sessions.get(sid)
        if not sess:
            return
        with sess.lock:
            self._stop_process(sess)

    def close_session(self, sid: str) -> None:
        with self.lock:
            sess = self.sessions.pop(sid, None)
        if not sess:
            return
        with sess.lock:
            self._stop_process(sess)
            shutil.rmtree(sess.work_dir, ignore_errors=True)

    def fetch_segment(self, sid: str, idx: int) -> Optional[Path]:
        sess = self.get_session(sid)
        if not sess:
            return None
        if idx < 0 or idx >= sess.segment_count:
            return None

        seg_path = sess.work_dir / f"seg_{idx:05d}.ts"

        with sess.lock:
            if seg_path.exists() and seg_path.stat().st_size > 0:
                if sess.process is None or sess.process.poll() is not None:
                    for probe_idx in range(idx + 1, min(sess.segment_count, idx + 8)):
                        cand = sess.work_dir / f"seg_{probe_idx:05d}.ts"
                        if not cand.exists() or cand.stat().st_size == 0:
                            self._start_ffmpeg_at(sess, probe_idx)
                            break
                return seg_path

            ready_indices = []
            for p in sess.work_dir.glob("seg_*.ts"):
                try:
                    ready_indices.append(int(p.stem.split("_")[1]))
                except Exception:
                    pass
            ahead_ready = [i for i in ready_indices if i >= sess.anchor_segment]
            head_idx = max(ahead_ready) if ahead_ready else sess.anchor_segment
            need_seek = (
                sess.process is None
                or sess.process.poll() is not None
                or idx < sess.anchor_segment
                or idx > max(sess.anchor_segment, head_idx) + 6
            )
            if need_seek:
                self._start_ffmpeg_at(sess, idx)

        deadline = time.time() + 18.0
        while time.time() < deadline:
            sess.last_access = time.time()
            # `-hls_flags temp_file` writes `.tmp` and renames atomically once complete
            if seg_path.exists() and seg_path.stat().st_size > 0:
                return seg_path
            if sess.process and sess.process.poll() is not None and not seg_path.exists():
                break
            time.sleep(0.06)
        return seg_path if seg_path.exists() and seg_path.stat().st_size > 0 else None

    def _stop_process(self, sess: TranscodeSession) -> None:
        proc = sess.process
        sess.process = None
        if not proc:
            return
        try:
            if proc.poll() is None:
                proc.terminate()
                proc.wait(timeout=3)
        except Exception:
            try:
                proc.kill()
            except Exception:
                pass

    def _format_http_headers(self, headers: dict[str, str]) -> str:
        clean = []
        for k, v in headers.items():
            if not k or not v:
                continue
            key = k.replace("\r", "").replace("\n", "").strip()
            val = v.replace("\r", "").replace("\n", "").strip()
            if key:
                clean.append(f"{key}: {val}\r\n")
        return "".join(clean)

    def _escape_filter_path(self, p: Path) -> str:
        # Windows drive colon and backslashes must be escaped cleanly for FFmpeg filter options
        s = p.resolve().as_posix()
        return s.replace(":", "\\:")

    def _start_ffmpeg_at(self, sess: TranscodeSession, start_idx: int) -> None:
        self._stop_process(sess)
        # Keep cached `seg_*.ts` segments across re-entries; only remove incomplete `.tmp` files.
        for tmp_ts in sess.work_dir.glob("*.tmp"):
            try:
                tmp_ts.unlink()
            except Exception:
                pass
        sess.anchor_segment = start_idx
        seek_sec = float(start_idx * SEGMENT_SECONDS)

        shader_bundle = self.shader_mgr.bundle_path(sess.preset) if sess.enhance else None
        dims = RESOLUTION_DIMS.get(sess.resolution) if sess.enhance else None

        use_vulkan = bool(sess.enhance)
        cmd = [
            self.ffmpeg_bin,
            "-y",
            "-hide_banner",
            "-loglevel",
            "warning",
        ]
        if use_vulkan:
            cmd.extend(["-init_hw_device", "vulkan=vk:0", "-filter_hw_device", "vk"])
            vf_parts = ["format=yuv420p", "hwupload"]
            if shader_bundle:
                escaped_shader = self._escape_filter_path(shader_bundle)
                if dims:
                    w, h = dims
                    vf_parts.append(
                        f"libplacebo=w={w}:h={h}:format=nv12:force_original_aspect_ratio=decrease:force_divisible_by=2:custom_shader_path='{escaped_shader}'"
                    )
                else:
                    vf_parts.append(f"libplacebo=format=nv12:custom_shader_path='{escaped_shader}'")
            elif dims:
                w, h = dims
                vf_parts.append(f"libplacebo=w={w}:h={h}:format=nv12:force_original_aspect_ratio=decrease:force_divisible_by=2")
            else:
                vf_parts.append("libplacebo=format=nv12")
            vf_parts.extend(["hwdownload", "format=nv12"])
            vf_graph = ",".join(vf_parts)
        else:
            vf_graph = "format=yuv420p"
        header_arg = self._format_http_headers(sess.headers)
        if header_arg:
            cmd.extend(["-headers", header_arg])
        if sess.url.lower().startswith(("http://", "https://")):
            cmd.extend(["-reconnect", "1", "-reconnect_streamed", "1", "-reconnect_delay_max", "5"])
        if seek_sec > 0:
            cmd.extend(["-ss", f"{seek_sec:.3f}"])
        map_args = ["-i", sess.url, "-map", "0:v:0"]
        meta_args: list[str] = []
        if sess.audio_map:
            for out_idx, (src_ord, lang) in enumerate(sess.audio_map):
                map_args.extend(["-map", f"0:a:{src_ord}"])
                if lang:
                    meta_args.extend([f"-metadata:s:a:{out_idx}", f"language={lang}"])
        else:
            map_args.extend(["-map", "0:a?"])

        seg_pattern = str(sess.work_dir / "seg_%05d.ts")
        playlist_tmp = str(sess.work_dir / "ffmpeg_internal.m3u8")

        encoder_args = (
            ["-c:v", "h264_nvenc", "-preset", "p2", "-tune", "ll", "-rc", "vbr", "-cq", "20"]
            if sess.codec == "h264"
            else ["-c:v", "hevc_nvenc", "-preset", "p2", "-tune", "ll", "-rc", "vbr", "-cq", "20", "-tag:v", "hvc1"]
        )

        cmd.extend(
            map_args
            + [
                "-sn",
                "-vf",
                vf_graph,
            ]
            + encoder_args
            + [
                "-b:v",
                f"{sess.bitrate_kbps}k",
                "-maxrate",
                f"{int(sess.bitrate_kbps * 1.35)}k",
                "-bufsize",
                f"{int(sess.bitrate_kbps * 2)}k",
                "-g",
                "48",
                "-pix_fmt",
                "yuv420p",
                "-force_key_frames",
                f"expr:gte(t,n_forced*{SEGMENT_SECONDS})",
                "-c:a",
                "aac",
                "-ac",
                "2",
                "-b:a",
                "192k",
            ]
            + meta_args
            + [
                "-output_ts_offset",
                f"{seek_sec:.3f}",
                "-f",
                "hls",
                "-hls_time",
                str(SEGMENT_SECONDS),
                "-hls_list_size",
                "0",
                "-hls_flags",
                "temp_file",
                "-start_number",
                str(start_idx),
                "-hls_segment_filename",
                seg_pattern,
                playlist_tmp,
            ]
        )

        creation_flags = getattr(subprocess, "CREATE_NO_WINDOW", 0)
        sess.process = subprocess.Popen(
            cmd,
            stdout=subprocess.DEVNULL,
            stderr=subprocess.PIPE,
            creationflags=creation_flags,
        )

        def _capture_err(proc: subprocess.Popen, target: TranscodeSession) -> None:
            if not proc.stderr:
                return
            err = proc.stderr.read().decode("utf-8", errors="replace").strip()
            if err:
                target.last_error = err[-500:]
                print(f"[Anivio Companion] ffmpeg ({target.session_id}): {target.last_error}")

        threading.Thread(target=_capture_err, args=(sess.process, sess), daemon=True).start()


def make_handler(
    state: CompanionStateStore,
    shaders: ShaderManager,
    transcoder: TranscodeManager,
    gpu_name: str,
    port: int,
    shared: SharedStateStore,
    bus: EventBus,
    mpv_launcher: MpvLauncher,
):
    class CompanionHandler(http.server.BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"

        def log_message(self, format: str, *args) -> None:
            return

        def _send_json(self, code: int, payload: dict) -> None:
            body = json.dumps(payload).encode("utf-8")
            self.send_response(code)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(body)))
            self.send_header("Cache-Control", "no-store")
            self.end_headers()
            self.wfile.write(body)

        def _send_html(self, code: int, content: str) -> None:
            body = content.encode("utf-8")
            self.send_response(code)
            self.send_header("Content-Type", "text/html; charset=utf-8")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)

        def _bearer_token(self) -> str:
            auth = self.headers.get("Authorization") or ""
            if auth.lower().startswith("bearer "):
                return auth[7:].strip()
            parsed = urllib.parse.urlparse(self.path)
            qs = urllib.parse.parse_qs(parsed.query)
            return (qs.get("token") or [""])[0].strip()

        def _is_loopback(self) -> bool:
            return self.client_address[0] in ("127.0.0.1", "::1")

        def _require_auth_or_local(self) -> bool:
            if self._is_loopback() or state.authorize_token(self._bearer_token()):
                return True
            self._send_json(401, {"error": "Unauthorized PC companion token"})
            return False

        def _require_auth(self) -> bool:
            if state.authorize_token(self._bearer_token()):
                return True
            self._send_json(401, {"error": "Unauthorized PC companion token"})
            return False

        def _send_bytes(self, code: int, content_type: str, data: bytes, cache_control: str = "no-store") -> None:
            self.send_response(code)
            self.send_header("Content-Type", content_type)
            self.send_header("Content-Length", str(len(data)))
            self.send_header("Cache-Control", cache_control)
            self.end_headers()
            self.wfile.write(data)

        def do_OPTIONS(self) -> None:
            self.send_response(204)
            self.send_header("Access-Control-Allow-Origin", "*")
            self.send_header("Access-Control-Allow-Methods", "GET, POST, DELETE, OPTIONS")
            self.send_header("Access-Control-Allow-Headers", "Authorization, Content-Type")
            self.end_headers()

        def do_GET(self) -> None:
            parsed = urllib.parse.urlparse(self.path)
            path = parsed.path

            # PC Web App static files
            if path == "/app" or path.startswith("/app/"):
                rel = path[4:].lstrip("/")
                if not rel or "." not in rel.split("/")[-1]:
                    target = WEB_DIR / "index.html"
                else:
                    target = (WEB_DIR / rel).resolve()
                    if WEB_DIR.resolve() not in target.parents and target != WEB_DIR.resolve():
                        self._send_json(403, {"error": "Forbidden"})
                        return
                if not target.is_file():
                    self._send_json(404, {"error": "Web app asset not found"})
                    return
                self._send_bytes(200, guess_static_content_type(target), target.read_bytes(), cache_control="no-cache")
                return

            if path == "/" or path == "/pair":
                uri = state.build_pairing_uri(port)
                pin = state.pairing_pin()
                svg = render_qr_svg(uri, module_px=6, border=4)
                ips = detect_active_ipv4s()
                fw_open = check_hotspot_firewall_open(port)
                fw_banner = "" if fw_open else (
                    '<div class="alert">'
                    '<strong>Hotspot Firewall Warning:</strong> Windows Firewall is blocking incoming connections on '
                    f'Public/Hotspot adapters for TCP port {port}. Close and re-run '
                    '<code>Start-Anivio-PC-Companion.bat</code> (accept the Administrator prompt) so your iPhone can reach '
                    '<code>192.168.137.1</code>.'
                    '</div>'
                )
                ip_rows = "".join(
                    f"<li><strong>{html.escape(i['alias'])}</strong> ({html.escape(i['kind'].upper())}): "
                    f"<code>{html.escape(i['ip'])}:{port}</code></li>"
                    for i in ips
                ) or "<li>No active LAN/Hotspot IPv4 detected</li>"
                dev_rows = "".join(
                    f"<li>{html.escape(d.get('name', 'iPhone'))} "
                    f"(<code>{html.escape(did[:10])}</code>) "
                    f"<button onclick=\"revoke('{html.escape(did)}')\">Remove</button></li>"
                    for did, d in state.paired_devices.items()
                ) or "<li>No phones paired yet</li>"
                shader_status = "Ready" if shaders.ready else f"Error: {shaders.error or 'Pending'}"
                page = f"""<!doctype html>
<html>
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>Anivio PC Companion</title>
<style>
  * {{ box-sizing: border-box; }}
  body {{ font-family: -apple-system, Segoe UI, sans-serif; background:#0e1015; color:#eef1f6; margin:0; padding:28px; }}
  .alert {{ max-width:960px; margin:0 auto 20px; background:#3b161b; border:1px solid #ef4444; color:#fecaca; padding:14px 18px; border-radius:12px; line-height:1.5; }}
  .wrap {{ max-width:960px; margin:0 auto; display:grid; grid-template-columns:minmax(320px, 380px) minmax(300px, 1fr); gap:24px; align-items:start; }}
  @media (max-width: 780px) {{ .wrap {{ grid-template-columns: 1fr; }} }}
  .card {{ background:#171b24; border:1px solid #282f3f; border-radius:16px; padding:22px; min-width:0; }}
  .qr {{ background:#fff; padding:16px; border-radius:14px; display:inline-block; max-width:100%; overflow:hidden; }}
  .qr svg {{ display:block; width:100%; max-width:296px; height:auto; }}
  .pin-box {{ margin-top:14px; padding:10px 14px; background:#10141d; border:1px solid #2a3347; border-radius:10px; font-size:15px; }}
  .pin-val {{ font-size:20px; font-weight:700; letter-spacing:4px; color:#60a5fa; }}
  .copy-row {{ display:flex; gap:8px; margin-top:12px; }}
  .copy-row input {{ flex:1; min-width:0; background:#10141d; color:#cbd5e1; border:1px solid #2a3347; border-radius:8px; padding:8px 10px; font-size:12px; }}
  code {{ background:#222836; padding:3px 7px; border-radius:6px; font-size:13px; }}
  button {{ background:#3b82f6; color:#fff; border:0; border-radius:8px; padding:8px 14px; font-weight:600; cursor:pointer; white-space:nowrap; }}
  button.sec {{ background:#283142; }}
  ul {{ padding-left:18px; line-height:1.8; }}
  h1 {{ margin-top:0; font-size:22px; }}
</style>
</head>
<body>
{fw_banner}
<div class="wrap">
  <div class="card" style="text-align:center">
    <div class="qr">{svg}</div>
    <p style="font-size:13px; color:#9aa4b8; margin:14px 0 6px;">Scan inside <strong>Anivio &rarr; Settings &rarr; PC Anime4K Upscaling</strong></p>
    <div class="pin-box">Manual Pairing PIN: <span class="pin-val">{html.escape(pin)}</span></div>
    <div class="copy-row">
      <input id="uri" type="text" readonly value="{html.escape(uri)}" onclick="this.select()">
      <button id="copyBtn" onclick="copyLink()">Copy Link</button>
    </div>
  </div>
  <div class="card">
    <h1>Anivio PC Anime4K Companion</h1>
    <p><strong>GPU:</strong> {html.escape(gpu_name)} &nbsp;|&nbsp; <strong>Anime4K Shaders:</strong> {html.escape(shader_status)}</p>
    <p><strong>Hotspot / LAN Firewall (TCP {port}):</strong> {'Open (LAN &amp; Hotspot)' if fw_open else 'Blocked on Public/Hotspot'}</p>
    <h3>Active Endpoints (Auto-Tried by Phone)</h3>
    <ul>{ip_rows}</ul>
    <h3>Paired Phones (Remembered Across Restarts)</h3>
    <ul>{dev_rows}</ul>
    <p><a href="/app" style="display:inline-block;background:#3185f5;color:#fff;text-decoration:none;padding:10px 18px;border-radius:10px;font-weight:700;margin-right:8px;">Open Anivio PC Web App &rarr;</a><button class="sec" onclick="location.reload()">Refresh IPs</button></p>
  </div>
</div>
<script>
function copyLink() {{
  var el = document.getElementById('uri');
  var btn = document.getElementById('copyBtn');
  var val = el.value;
  function done() {{ btn.textContent = 'Copied!'; setTimeout(function() {{ btn.textContent = 'Copy Link'; }}, 1800); }}
  if (navigator.clipboard && navigator.clipboard.writeText) {{
    navigator.clipboard.writeText(val).then(done).catch(function() {{
      el.select(); document.execCommand('copy'); done();
    }});
  }} else {{
    el.select(); document.execCommand('copy'); done();
  }}
}}
function revoke(id) {{
  fetch('/api/paired/' + encodeURIComponent(id), {{ method: 'DELETE' }}).then(() => location.reload());
}}
</script>
</body>
</html>"""
                self._send_html(200, page)
                return

            if path == "/api/status":
                if not self._require_auth_or_local():
                    return
                self._send_json(
                    200,
                    {
                        "ok": True,
                        "pcOnline": True,
                        "serverId": state.server_id,
                        "hostname": socket.gethostname(),
                        "gpu": gpu_name,
                        "shadersReady": shaders.ready,
                        "mpv": mpv_launcher.status(),
                        "webAppUrl": f"http://127.0.0.1:{port}/app",
                        "port": port,
                        "addonsCount": len(shared.addons),
                        "lastHandoff": shared.last_handoff,
                    },
                )
                return

            if path == "/api/backup/export":
                if not self._is_loopback():
                    self._send_json(403, {"error": "Backup export is only available on the PC"})
                    return
                addons_payload = shared.get_addons_payload()
                settings_payload = shared.get_settings(include_secrets=True)
                self._send_json(200, {"backup": encode_backup_bundle(addons_payload["addons"], settings_payload)})
                return

            if path == "/api/addons":
                if not self._require_auth_or_local():
                    return
                self._send_json(200, shared.get_addons_payload())
                return

            if path == "/api/progress":
                if not self._require_auth_or_local():
                    return
                qs = urllib.parse.parse_qs(parsed.query)
                media_key = (qs.get("mediaKey") or [""])[0].strip()
                if media_key:
                    item = shared.get_progress_entry(media_key)
                    self._send_json(200, {"entry": item})
                else:
                    limit = None if qs.get("history") == ["1"] else 80
                    self._send_json(200, {"items": shared.get_progress_list(limit)})
                return

            if path == "/api/settings":
                if not self._require_auth_or_local():
                    return
                self._send_json(200, shared.get_settings(include_secrets=self._is_loopback()))
                return

            if path == "/api/mpv/status":
                if not self._require_auth_or_local():
                    return
                self._send_json(200, mpv_launcher.status())
                return

            if path == "/api/events":
                if not self._require_auth_or_local():
                    return
                self.send_response(200)
                self.send_header("Content-Type", "text/event-stream; charset=utf-8")
                self.send_header("Cache-Control", "no-cache")
                self.send_header("Connection", "keep-alive")
                self.end_headers()
                q = bus.subscribe()
                try:
                    self.wfile.write(b": connected\n\n")
                    self.wfile.flush()
                    while True:
                        try:
                            msg = q.get(timeout=15.0)
                            self.wfile.write(msg.encode("utf-8"))
                            self.wfile.flush()
                        except Exception:
                            self.wfile.write(b": ping\n\n")
                            self.wfile.flush()
                except (BrokenPipeError, ConnectionResetError, ConnectionAbortedError, OSError):
                    pass
                finally:
                    bus.unsubscribe(q)
                return

            if path == "/api/proxy":
                if not self._require_auth_or_local():
                    return
                qs = urllib.parse.parse_qs(parsed.query)
                target_url = (qs.get("url") or [""])[0].strip()
                if not target_url:
                    self._send_json(400, {"error": "url query parameter is required"})
                    return
                try:
                    code, ctype, data = proxy_fetch(target_url)
                    self._send_bytes(code, ctype, data, cache_control="max-age=60")
                except PermissionError as exc:
                    self._send_json(403, {"error": str(exc)})
                except Exception as exc:
                    self._send_json(502, {"error": f"Proxy fetch failed: {exc}"})
                return

            if path == "/api/health":
                if not self._require_auth():
                    return
                ok, shader_err = (True, None) if shaders.ready else shaders.ensure_shaders()
                self._send_json(
                    200,
                    {
                        "ok": True,
                        "serverId": state.server_id,
                        "hostname": socket.gethostname(),
                        "gpu": gpu_name,
                        "encoders": ["hevc_nvenc"],
                        "shadersReady": ok,
                        "shaderError": shader_err,
                        "ips": detect_active_ipv4s(),
                        "port": port,
                    },
                )
                return

            if path == "/api/speedtest":
                if not self._require_auth():
                    return
                self.send_response(200)
                self.send_header("Content-Type", "application/octet-stream")
                self.send_header("Content-Length", str(SPEEDTEST_BYTES))
                self.send_header("Cache-Control", "no-store")
                self.end_headers()
                chunk = b"A" * 65536
                remaining = SPEEDTEST_BYTES
                try:
                    while remaining > 0:
                        part = chunk if remaining >= len(chunk) else chunk[:remaining]
                        self.wfile.write(part)
                        remaining -= len(part)
                except BrokenPipeError:
                    pass
                return

            m_pl = re.fullmatch(r"/api/sessions/([a-f0-9]+)/playlist\.m3u8", path)
            if m_pl:
                if not self._require_auth_or_local():
                    return
                sess = transcoder.get_session(m_pl.group(1))
                if not sess:
                    self._send_json(404, {"error": "Session not found"})
                    return
                token_qs = self._bearer_token()
                body = sess.playlist_text(token_qs).encode("utf-8")
                self.send_response(200)
                self.send_header("Content-Type", "application/vnd.apple.mpegurl")
                self.send_header("Content-Length", str(len(body)))
                self.send_header("Cache-Control", "no-store")
                self.end_headers()
                self.wfile.write(body)
                return

            m_seg = re.fullmatch(r"/api/sessions/([a-f0-9]+)/seg_(\d+)\.ts", path)
            if m_seg:
                if not self._require_auth_or_local():
                    return
                sid = m_seg.group(1)
                idx = int(m_seg.group(2))
                seg_path = transcoder.fetch_segment(sid, idx)
                if not seg_path or not seg_path.exists():
                    sess = transcoder.get_session(sid)
                    err = sess.last_error if sess else "Segment unavailable"
                    self._send_json(503, {"error": err or "Segment unavailable"})
                    return
                data = seg_path.read_bytes()
                self.send_response(200)
                self.send_header("Content-Type", "video/mp2t")
                self.send_header("Content-Length", str(len(data)))
                self.send_header("Cache-Control", "no-store")
                self.end_headers()
                try:
                    self.wfile.write(data)
                except BrokenPipeError:
                    pass
                return

            self._send_json(404, {"error": "Not found"})

        def do_POST(self) -> None:
            parsed = urllib.parse.urlparse(self.path)
            path = parsed.path
            length = int(self.headers.get("Content-Length") or "0")
            raw = self.rfile.read(length) if length > 0 else b"{}"
            try:
                payload = json.loads(raw.decode("utf-8"))
            except Exception:
                self._send_json(400, {"error": "Invalid JSON body"})
                return

            if path == "/api/pair":
                presented = str(payload.get("token") or self._bearer_token()).strip()
                device_id = str(payload.get("deviceId") or secrets.token_hex(6)).strip()
                device_name = str(payload.get("deviceName") or "iPhone").strip()
                entry = state.pair_device(device_id, device_name, presented)
                if not entry:
                    self._send_json(401, {"error": "Invalid pairing code"})
                    return
                self._send_json(
                    200,
                    {
                        "serverId": state.server_id,
                        "hostname": socket.gethostname(),
                        "deviceToken": entry["token"],
                        "ips": detect_active_ipv4s(),
                        "port": port,
                    },
                )
                return

            if path == "/api/subs/prefetch":
                if not self._require_auth_or_local():
                    return
                stream_url = str(payload.get("streamUrl") or "").strip()
                headers = {str(k): str(v) for k, v in (payload.get("headers") or {}).items()}
                if stream_url:
                    def _warm():
                        try:
                            import mkv_sub_index
                            mkv_sub_index.load_mkv_subtitle_index(stream_url, headers)
                        except Exception:
                            pass
                    threading.Thread(target=_warm, daemon=True).start()
                self._send_json(200, {"ok": True, "warming": bool(stream_url)})
                return

            if path == "/api/subs/autosync":
                if not self._require_auth_or_local():
                    return
                stream_url = str(payload.get("streamUrl") or "").strip()
                sub_url = str(payload.get("subtitleUrl") or "").strip()
                headers = {str(k): str(v) for k, v in (payload.get("headers") or {}).items()}
                sub_idx = int(payload.get("subStreamIndex") or 0)
                if not stream_url or not sub_url:
                    self._send_json(400, {"error": "streamUrl and subtitleUrl are required"})
                    return
                result = auto_sync_subtitle_to_stream(
                    stream_url=stream_url,
                    subtitle_url=sub_url,
                    headers=headers,
                    sub_stream_index=sub_idx,
                )
                self._send_json(200 if result.get("ok") else 422, result)
                return

            if path == "/api/backup/import":
                if not self._require_auth_or_local():
                    return
                raw_bundle = str(payload.get("backup") or payload.get("bundle") or "").strip()
                mode = str(payload.get("mode") or "replace").lower()
                if mode not in ("merge", "replace"):
                    mode = "replace"
                parsed_bk = parse_backup_bundle(raw_bundle)
                if parsed_bk["error"]:
                    self._send_json(400, {"error": parsed_bk["error"]})
                    return
                data = parsed_bk["data"]
                addons_res = None
                if isinstance(data.get("addons"), list) and data["addons"]:
                    addons_res = shared.set_addons(data["addons"], mode=mode)
                patch: dict = {}
                appearance = data.get("appearance")
                if isinstance(appearance, dict):
                    if appearance.get("theme"):
                        patch["theme"] = str(appearance["theme"]).lower()
                    if "amoled" in appearance:
                        patch["amoled"] = bool(appearance["amoled"])
                al = data.get("anilist")
                if isinstance(al, dict):
                    if al.get("clientId"):
                        patch["anilistClientId"] = str(al["clientId"])
                    if al.get("token"):
                        patch["anilistToken"] = str(al["token"])
                pc = data.get("pcCompanion")
                if isinstance(pc, dict):
                    if pc.get("preset"):
                        patch["anime4kPreset"] = str(pc["preset"]).upper()
                    if pc.get("resolution"):
                        patch["anime4kResolution"] = str(pc["resolution"]).upper()
                    if "autoEnhanceAnime" in pc:
                        patch["anime4kEnabled"] = bool(pc["autoEnhanceAnime"])
                sk = data.get("skip")
                if isinstance(sk, dict):
                    if "skipIntroEnabled" in sk:
                        patch["skipIntroEnabled"] = bool(sk["skipIntroEnabled"])
                    if "animeSkipEnabled" in sk:
                        patch["animeSkipEnabled"] = bool(sk["animeSkipEnabled"])
                    if sk.get("animeSkipClientId"):
                        patch["animeSkipClientId"] = str(sk["animeSkipClientId"])
                    if sk.get("introDbApiKey"):
                        patch["introDbApiKey"] = str(sk["introDbApiKey"])
                    if isinstance(sk.get("autoSkipTypes"), list):
                        types = {str(t).lower() for t in sk["autoSkipTypes"]}
                        patch["autoSkipIntro"] = "intro" in types or "mixed-op" in types
                        patch["autoSkipOutro"] = "outro" in types or "mixed-ed" in types
                        patch["autoSkipRecap"] = "recap" in types
                if patch:
                    shared.update_settings(patch)
                self._send_json(
                    200,
                    {
                        "ok": True,
                        "type": parsed_bk["type"],
                        "addonsAdded": addons_res["added"] if addons_res else 0,
                        "addonsSkipped": addons_res["skipped"] if addons_res else 0,
                        "settings": shared.get_settings(include_secrets=self._is_loopback()),
                    },
                )
                return

            if path == "/api/addons":
                if not self._require_auth_or_local():
                    return
                mode = str(payload.get("mode") or "merge").lower()
                if mode not in ("merge", "replace"):
                    mode = "merge"
                if isinstance(payload.get("bundle"), str):
                    parsed_bundle = parse_addon_bundle_input(payload["bundle"])
                    if parsed_bundle["error"]:
                        self._send_json(400, {"error": parsed_bundle["error"]})
                        return
                    incoming = parsed_bundle["addons"]
                elif isinstance(payload.get("addons"), list):
                    incoming = payload["addons"]
                else:
                    self._send_json(400, {"error": "Provide 'bundle' string or 'addons' list"})
                    return
                res = shared.set_addons(incoming, mode=mode)
                self._send_json(200, res)
                return

            if path == "/api/progress/watched":
                if not self._require_auth_or_local():
                    return
                try:
                    items = shared.mark_watched(payload.get("items") if isinstance(payload, dict) else None)
                    self._send_json(200, {"items": items})
                except (ValueError, TypeError) as exc:
                    self._send_json(400, {"error": str(exc)})
                return

            if path == "/api/progress":
                if not self._require_auth_or_local():
                    return
                try:
                    saved, updated = shared.upsert_progress(payload)
                    self._send_json(200, {"entry": saved, "updated": updated})
                except ValueError as exc:
                    self._send_json(400, {"error": str(exc)})
                return

            if path == "/api/settings":
                if not self._is_loopback():
                    self._send_json(403, {"error": "Settings can only be changed on the PC"})
                    return
                saved = shared.update_settings(payload)
                self._send_json(200, saved)
                return

            if path == "/api/mpv/launch":
                if not self._require_auth_or_local():
                    return
                stream_url = str(payload.get("url") or "").strip()
                if not stream_url:
                    self._send_json(400, {"error": "Stream url is required"})
                    return
                settings = shared.get_settings(include_secrets=False)
                preset = str(payload.get("preset") or settings.get("anime4kPreset") or "BALANCED")
                anime4k = bool(payload.get("anime4kEnabled", settings.get("anime4kEnabled", True)))
                start_sec = float(payload.get("startSeconds") or 0.0)
                headers = {str(k): str(v) for k, v in (payload.get("headers") or {}).items()}
                pref_audio = [str(x) for x in (payload.get("preferredAudio") or settings.get("preferredAudio") or [])]
                meta = payload.get("meta") if isinstance(payload.get("meta"), dict) else None
                try:
                    res = mpv_launcher.launch(
                        stream_url=stream_url,
                        title=str(payload.get("title") or "Anivio"),
                        start_seconds=start_sec,
                        headers=headers,
                        preset=preset,
                        anime4k_enabled=anime4k,
                        preferred_audio=pref_audio,
                        meta=meta,
                    )
                    self._send_json(200, res)
                except FileNotFoundError as exc:
                    self._send_json(404, {"error": str(exc)})
                except Exception as exc:
                    self._send_json(500, {"error": f"Failed to launch MPV: {exc}"})
                return

            if path == "/api/handoff":
                if not self._require_auth_or_local():
                    return
                stream_url = str(payload.get("streamUrl") or payload.get("url") or "").strip()
                position_ms = max(0, int(payload.get("positionMs") or 0))
                duration_ms = max(0, int(payload.get("durationMs") or 0))
                settings = shared.get_settings(include_secrets=False)
                target = str(payload.get("target") or settings.get("handoffTarget") or "web").lower()
                if stream_url:
                    try:
                        shared.upsert_progress({
                            "mediaKey": payload.get("mediaKey"),
                            "parentMetaId": payload.get("parentMetaId"),
                            "parentMetaType": payload.get("parentMetaType"),
                            "videoId": payload.get("videoId"),
                            "anilistId": payload.get("anilistId"),
                            "title": payload.get("title"),
                            "poster": payload.get("poster"),
                            "episodeTitle": payload.get("episodeTitle"),
                            "season": payload.get("season"),
                            "episode": payload.get("episode"),
                            "positionMs": position_ms,
                            "durationMs": duration_ms,
                            "streamUrl": stream_url,
                            "headers": payload.get("headers") or {},
                            "source": "mobile-handoff",
                            "updatedAtMs": int(payload.get("updatedAtMs") or time.time() * 1000),
                        })
                    except Exception:
                        pass
                handoff = shared.record_handoff(payload)
                launched_mpv = False
                if target == "mpv" and stream_url:
                    try:
                        mpv_launcher.launch(
                            stream_url=stream_url,
                            title=str(payload.get("title") or "Anivio"),
                            start_seconds=position_ms / 1000.0,
                            headers={str(k): str(v) for k, v in (payload.get("headers") or {}).items()},
                            preset=str(payload.get("preset") or settings.get("anime4kPreset") or "BALANCED"),
                            anime4k_enabled=bool(settings.get("anime4kEnabled", True)),
                            preferred_audio=list(settings.get("preferredAudio") or []),
                            meta=handoff,
                        )
                        launched_mpv = True
                    except Exception as exc:
                        handoff["mpvError"] = str(exc)
                else:
                    # Only launch a new browser tab if no Anivio Desktop/web client is already connected over SSE!
                    if not bus.has_subscribers():
                        try:
                            webbrowser.open(f"http://127.0.0.1:{port}/app?handoff={handoff['handoffId']}")
                        except Exception:
                            pass
                self._send_json(200, {"ok": True, "handoff": handoff, "target": target, "launchedMpv": launched_mpv})
                return

            if path == "/api/sessions":
                if not self._require_auth_or_local():
                    return
                url = str(payload.get("url") or "").strip()
                if not url:
                    self._send_json(400, {"error": "Stream url is required"})
                    return
                shaders.ensure_shaders()
                headers = {str(k): str(v) for k, v in (payload.get("headers") or {}).items()}
                title = str(payload.get("title") or "Episode").strip()
                start_sec = float(payload.get("startSeconds") or 0.0)
                known_dur = payload.get("durationSeconds")
                preset = str(payload.get("preset") or "BALANCED")
                resolution = str(payload.get("resolution") or "P1440")
                bitrate_kbps = int(payload.get("bitrateKbps") or 14000)
                media_key = str(payload.get("mediaKey") or "")
                pref_audio = [str(x) for x in (payload.get("preferredAudio") or []) if str(x).strip()]
                codec = str(payload.get("codec") or "hevc")
                enhance = bool(payload.get("enhance", True))
                if enhance:
                    shaders.ensure_shaders()

                sess, cache_hit = transcoder.create_session(
                    url=url,
                    headers=headers,
                    title=title,
                    start_seconds=start_sec,
                    preset=preset,
                    resolution=resolution,
                    bitrate_kbps=bitrate_kbps,
                    known_duration_seconds=float(known_dur) if known_dur else None,
                    media_key=media_key,
                    preferred_audio=pref_audio,
                    codec=codec,
                    enhance=enhance,
                )
                hit_tag = " [CACHE HIT]" if cache_hit else ""
                print(
                    f"[Anivio Companion] Session {sess.session_id} started{hit_tag}: {title} "
                    f"[{preset.upper()} / {resolution.upper()} @ {bitrate_kbps}kbps, start={start_sec:.1f}s]"
                )
                token = self._bearer_token()
                qs = urllib.parse.urlencode({"token": token})
                self._send_json(
                    200,
                    {
                        "sessionId": sess.session_id,
                        "playlistPath": f"/api/sessions/{sess.session_id}/playlist.m3u8?{qs}",
                        "durationSeconds": sess.duration_seconds,
                        "cacheHit": cache_hit,
                    },
                )
                return

            self._send_json(404, {"error": "Not found"})

        def do_DELETE(self) -> None:
            parsed = urllib.parse.urlparse(self.path)
            path = parsed.path
            qs = urllib.parse.parse_qs(parsed.query)
            m_sess = re.fullmatch(r"/api/sessions/([a-f0-9]+)", path)
            if m_sess:
                if not self._require_auth_or_local():
                    return
                keep_cache = (qs.get("keepCache") or ["0"])[0] in ("1", "true", "True")
                if keep_cache:
                    transcoder.suspend_session(m_sess.group(1))
                else:
                    transcoder.close_session(m_sess.group(1))
                self._send_json(200, {"closed": not keep_cache, "cached": keep_cache})
                return

            if path == "/api/progress":
                if not self._require_auth_or_local():
                    return
                media_key = (qs.get("mediaKey") or [""])[0].strip()
                if not media_key:
                    self._send_json(400, {"error": "mediaKey is required"})
                    return
                self._send_json(200, {"deleted": shared.delete_progress(media_key)})
                return

            m_dev = re.fullmatch(r"/api/paired/([^/]+)", path)
            if m_dev:
                # Only allow loopback web UI or authorized token to revoke paired devices
                if self.client_address[0] not in ("127.0.0.1", "::1") and not state.authorize_token(self._bearer_token()):
                    self._send_json(401, {"error": "Unauthorized"})
                    return
                state.revoke_device(urllib.parse.unquote(m_dev.group(1)))
                self._send_json(200, {"removed": True})
                return

            self._send_json(404, {"error": "Not found"})

    return CompanionHandler


class ThreadingServer(socketserver.ThreadingMixIn, http.server.HTTPServer):
    daemon_threads = True
    allow_reuse_address = True

    def handle_error(self, request, client_address) -> None:
        exc = sys.exc_info()[1]
        if isinstance(exc, (ConnectionResetError, ConnectionAbortedError, BrokenPipeError, TimeoutError)):
            return
        super().handle_error(request, client_address)


def main() -> None:
    parser = argparse.ArgumentParser(description="Anivio PC Anime4K Companion Server")
    parser.add_argument("--port", type=int, default=DEFAULT_PORT)
    parser.add_argument("--no-browser", action="store_true")
    args = parser.parse_args()

    state = CompanionStateStore(STATE_PATH)
    shaders = ShaderManager()
    print("[Anivio Companion] Preparing Anime4K shaders...")
    ok, err = shaders.ensure_shaders()
    print(f"[Anivio Companion] Shaders: {'Ready' if ok else f'Warning: {err}'}")

    bus = EventBus()
    shared = SharedStateStore(APP_DATA_DIR, bus)
    ffmpeg_bin, ffprobe_bin = resolve_ffmpeg_binaries()
    gpu_name = detect_gpu_name()
    transcoder = TranscodeManager(ffmpeg_bin, ffprobe_bin, shaders)
    mpv_launcher = MpvLauncher(shaders, shared)
    handler = make_handler(state, shaders, transcoder, gpu_name, args.port, shared, bus, mpv_launcher)
    srv = ThreadingServer(("0.0.0.0", args.port), handler)

    uri = state.build_pairing_uri(args.port)
    print(f"\n=== Anivio PC Anime4K Companion ({gpu_name}) ===")
    print(f"Anivio PC Web App: http://127.0.0.1:{args.port}/app")
    print(f"Pairing Dashboard: http://127.0.0.1:{args.port}/")
    print(f"Manual Pairing PIN: {state.pairing_pin()}")
    if not check_hotspot_firewall_open(args.port):
        print(f"[WARNING] Windows Firewall does NOT allow TCP {args.port} on Public/Hotspot!")
        print("          Re-run Start-Anivio-PC-Companion.bat and click Yes on the Admin prompt.")
    for info in detect_active_ipv4s():
        print(f"  - {info['alias']} ({info['kind']}): http://{info['ip']}:{args.port}")
    print(f"Remembered paired devices: {len(state.paired_devices)}")
    print("\nScan QR in Anivio -> Settings -> PC Anime4K Upscaling:\n")
    try:
        print(render_qr_ascii(uri))
    except Exception:
        print(f"Pairing link: {uri}")
    print("\nKeep this window open while watching. Close anytime; pairing stays saved.\n")

    if not args.no_browser:
        threading.Timer(0.6, lambda: webbrowser.open(f"http://127.0.0.1:{args.port}/")).start()

    try:
        srv.serve_forever()
    except KeyboardInterrupt:
        print("\nShutting down Anivio PC Companion...")
    finally:
        for sid in list(transcoder.sessions.keys()):
            transcoder.close_session(sid)
        srv.server_close()


if __name__ == "__main__":
    main()
