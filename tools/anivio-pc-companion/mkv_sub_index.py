"""Fast Matroska (MKV/WebM) embedded subtitle timeline indexer via HTTP Range requests.

Mirrors Anivio mobile's EmbeddedSubtitleTimelineLoader.kt:
Reads only EBML header, SeekHead, Info, Tracks, and Cues (typically 100 KB - 1 MB total,
<1s over HTTP) so even image-based S_HDMV/PGS subtitles provide exact timestamps for the
entire episode WITHOUT streaming/decoding video or audio through FFmpeg!
"""

from __future__ import annotations

import collections
import threading
import time
import urllib.error
import urllib.request
from typing import Any, Optional

# Matroska/EBML element IDs (with marker bit intact)
ID_EBML = 0x1A45DFA3
ID_SEGMENT = 0x18538067
ID_SEEK_HEAD = 0x114D9B74
ID_INFO = 0x1549A966
ID_TRACKS = 0x1654AE6B
ID_CUES = 0x1C53BB6B
ID_CLUSTER = 0x1F43B675

# SeekHead
ID_SEEK = 0x4DBB
ID_SEEK_ID = 0x53AB
ID_SEEK_POSITION = 0x53AC

# Info
ID_TIMESTAMP_SCALE = 0x2AD7B1

# Tracks
ID_TRACK_ENTRY = 0xAE
ID_TRACK_NUMBER = 0xD7
ID_TRACK_TYPE = 0x83
ID_FLAG_DEFAULT = 0x88
ID_FLAG_FORCED = 0x55AA
ID_FLAG_HI = 0x55AB
ID_NAME = 0x536E
ID_LANGUAGE = 0x22B59C
ID_LANGUAGE_IETF = 0x22B59D
ID_CODEC_ID = 0x86
TRACK_TYPE_SUBTITLE = 17

# Cues
ID_CUE_POINT = 0xBB
ID_CUE_TIME = 0xB3
ID_CUE_TRACK_POSITIONS = 0xB7
ID_CUE_TRACK = 0xF7
ID_CUE_DURATION = 0xB2

DEFAULT_TIMESTAMP_SCALE_NS = 1_000_000
INITIAL_PROBE_BYTES = 512 * 1024
TAIL_PROBE_BYTES = 4 * 1024 * 1024
MAX_SECTION_BYTES = 8 * 1024 * 1024
MAX_CACHE_ENTRIES = 8
NEGATIVE_TTL_SEC = 120.0

_cache_lock = threading.Lock()
_cache: "collections.OrderedDict[str, tuple[float, Optional[dict[str, Any]]]]" = collections.OrderedDict()


def _read_vint_id(buf: bytes, pos: int, end: int) -> tuple[Optional[int], int]:
    if pos >= end:
        return None, pos
    b0 = buf[pos]
    if b0 == 0:
        return None, pos
    length = 1
    mask = 0x80
    while length <= 4 and (b0 & mask) == 0:
        mask >>= 1
        length += 1
    if length > 4 or pos + length > end:
        return None, pos
    val = 0
    for i in range(length):
        val = (val << 8) | buf[pos + i]
    return val, pos + length


def _read_vint_size(buf: bytes, pos: int, end: int) -> tuple[Optional[int], int]:
    if pos >= end:
        return None, pos
    b0 = buf[pos]
    if b0 == 0:
        return None, pos
    length = 1
    mask = 0x80
    while length <= 8 and (b0 & mask) == 0:
        mask >>= 1
        length += 1
    if length > 8 or pos + length > end:
        return None, pos
    val = b0 & (mask - 1)
    all_ones = (1 << (7 * length)) - 1
    for i in range(1, length):
        val = (val << 8) | buf[pos + i]
    if val == all_ones:
        return -1, pos + length  # unknown size
    return val, pos + length


def _read_uint(buf: bytes, pos: int, end: int) -> int:
    val = 0
    for i in range(pos, end):
        val = (val << 8) | buf[i]
    return val


def _read_str(buf: bytes, pos: int, end: int) -> str:
    return buf[pos:end].rstrip(b"\x00").decode("utf-8", errors="replace").strip()


def _http_range_get(
    url: str,
    start: int,
    length: int,
    headers: Optional[dict[str, str]] = None,
    timeout: float = 8.0,
) -> tuple[bytes, Optional[int]]:
    """Fetch [start, start+length-1] via HTTP Range. Returns (data, total_file_size)."""
    req_hdrs = {
        "User-Agent": "Anivio-PC/1.0 (+https://github.com/Lui35/Anivio)",
        "Range": f"bytes={start}-{start + max(1, length) - 1}",
    }
    if headers:
        for k, v in headers.items():
            if k and v and k.lower() != "range":
                req_hdrs[k] = v
    req = urllib.request.Request(url, headers=req_hdrs, method="GET")
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        code = int(resp.status)
        if code not in (200, 206):
            raise IOError(f"Unexpected HTTP {code}")
        total: Optional[int] = None
        cr = resp.headers.get("Content-Range") or ""
        if "/" in cr:
            tail = cr.rsplit("/", 1)[1].strip()
            if tail.isdigit():
                total = int(tail)
        elif code == 200:
            cl = resp.headers.get("Content-Length") or ""
            if cl.isdigit():
                total = int(cl)
        # If server ignored Range (200), read only up to requested length
        data = resp.read(length if code == 200 else length + 64)
        return data, total


def _iter_children(buf: bytes, start: int, end: int):
    pos = start
    while pos < end:
        eid, p1 = _read_vint_id(buf, pos, end)
        if eid is None:
            break
        sz, p2 = _read_vint_size(buf, p1, end)
        if sz is None:
            break
        elem_end = end if sz < 0 else min(end, p2 + sz)
        yield eid, p2, elem_end
        if sz < 0:
            break
        pos = elem_end


def _parse_seek_head(buf: bytes, start: int, end: int) -> dict[int, int]:
    """Return map of Matroska element ID -> Segment-relative byte offset."""
    out: dict[int, int] = {}
    for eid, s, e in _iter_children(buf, start, end):
        if eid != ID_SEEK:
            continue
        seek_id: Optional[int] = None
        seek_pos: Optional[int] = None
        for ceid, cs, ce in _iter_children(buf, s, e):
            if ceid == ID_SEEK_ID:
                seek_id = _read_uint(buf, cs, ce)
            elif ceid == ID_SEEK_POSITION:
                seek_pos = _read_uint(buf, cs, ce)
        if seek_id is not None and seek_pos is not None and seek_id not in out:
            out[seek_id] = seek_pos
    return out


def _parse_info(buf: bytes, start: int, end: int) -> int:
    ts_scale = DEFAULT_TIMESTAMP_SCALE_NS
    for eid, s, e in _iter_children(buf, start, end):
        if eid == ID_TIMESTAMP_SCALE:
            v = _read_uint(buf, s, e)
            if v > 0:
                ts_scale = v
    return ts_scale


def _parse_tracks(buf: bytes, start: int, end: int) -> list[dict[str, Any]]:
    tracks: list[dict[str, Any]] = []
    for eid, s, e in _iter_children(buf, start, end):
        if eid != ID_TRACK_ENTRY:
            continue
        t_num: Optional[int] = None
        t_type: Optional[int] = None
        codec = ""
        lang = ""
        lang_ietf = ""
        name = ""
        default_flag = False
        forced_flag = False
        hi_flag = False
        for ceid, cs, ce in _iter_children(buf, s, e):
            if ceid == ID_TRACK_NUMBER:
                t_num = _read_uint(buf, cs, ce)
            elif ceid == ID_TRACK_TYPE:
                t_type = _read_uint(buf, cs, ce)
            elif ceid == ID_CODEC_ID:
                codec = _read_str(buf, cs, ce)
            elif ceid == ID_LANGUAGE:
                lang = _read_str(buf, cs, ce)
            elif ceid == ID_LANGUAGE_IETF:
                lang_ietf = _read_str(buf, cs, ce)
            elif ceid == ID_NAME:
                name = _read_str(buf, cs, ce)
            elif ceid == ID_FLAG_DEFAULT:
                default_flag = _read_uint(buf, cs, ce) != 0
            elif ceid == ID_FLAG_FORCED:
                forced_flag = _read_uint(buf, cs, ce) != 0
            elif ceid == ID_FLAG_HI:
                hi_flag = _read_uint(buf, cs, ce) != 0
        if t_type == TRACK_TYPE_SUBTITLE and t_num is not None:
            tracks.append({
                "trackNumber": t_num,
                "codecId": codec,
                "language": (lang_ietf or lang or "und").lower(),
                "name": name,
                "default": default_flag,
                "forced": forced_flag,
                "hearingImpaired": hi_flag,
                "cues": [],
            })
    return tracks


def _parse_cues(
    buf: bytes,
    start: int,
    end: int,
    ts_scale_ns: int,
    sub_tracks_by_num: dict[int, dict[str, Any]],
) -> int:
    """Parse CuePoints directly into sub_tracks_by_num[tn]['cues'] (list of start seconds)."""
    count = 0
    for eid, s, e in _iter_children(buf, start, end):
        if eid != ID_CUE_POINT:
            continue
        cue_time: Optional[int] = None
        track_hits: list[tuple[int, Optional[int]]] = []
        for ceid, cs, ce in _iter_children(buf, s, e):
            if ceid == ID_CUE_TIME:
                cue_time = _read_uint(buf, cs, ce)
            elif ceid == ID_CUE_TRACK_POSITIONS:
                tn: Optional[int] = None
                cd: Optional[int] = None
                for peid, ps, pe in _iter_children(buf, cs, ce):
                    if peid == ID_CUE_TRACK:
                        tn = _read_uint(buf, ps, pe)
                    elif peid == ID_CUE_DURATION:
                        cd = _read_uint(buf, ps, pe)
                if tn is not None and tn in sub_tracks_by_num:
                    track_hits.append((tn, cd))
        if cue_time is not None and track_hits:
            t_sec = (cue_time * ts_scale_ns) / 1_000_000_000.0
            for tn, cd in track_hits:
                d_sec = (cd * ts_scale_ns) / 1_000_000_000.0 if cd and cd > 0 else None
                sub_tracks_by_num[tn]["cues"].append((t_sec, d_sec))
                count += 1
    return count


def _fetch_element_at(
    url: str,
    abs_offset: int,
    headers: Optional[dict[str, str]],
    max_bytes: int = MAX_SECTION_BYTES,
) -> Optional[tuple[int, bytes, int, int]]:
    """Fetch a Matroska element at abs_offset, returning (eid, buf, data_start, data_end)."""
    head, _ = _http_range_get(url, abs_offset, 32 * 1024, headers)
    eid, p1 = _read_vint_id(head, 0, len(head))
    if eid is None:
        return None
    sz, p2 = _read_vint_size(head, p1, len(head))
    if sz is None:
        return None
    if sz < 0:
        return eid, head, p2, len(head)
    if sz > max_bytes:
        return None
    total_need = p2 + sz
    if len(head) >= total_need:
        return eid, head, p2, total_need
    rest, _ = _http_range_get(url, abs_offset + len(head), total_need - len(head), headers)
    full = head + rest
    return eid, full, p2, min(len(full), total_need)


def _score_track(track: dict[str, Any]) -> int:
    name_low = (track.get("name") or "").lower()
    lang_low = (track.get("language") or "").lower()
    codec = (track.get("codecId") or "").upper()
    cue_count = int(track.get("cueCount") if "cueCount" in track else len(track.get("cues") or []))
    s = 0
    if cue_count >= 60:
        s += 80
    elif cue_count >= 20:
        s += 40
    elif cue_count < 8:
        return -1000
    if any(k in name_low for k in ("dialogue", "full", "english", "main", "complete")):
        s += 60
    if any(k in name_low for k in ("sign", "song", "forced", "commentary", "op/ed")):
        s -= 80
    if track.get("forced"):
        s -= 70
    if lang_low.startswith(("en", "eng")):
        s += 35
    elif lang_low.startswith(("ar", "ara")):
        s += 25
    elif lang_low in ("und", ""):
        s += 10
    if "S_TEXT/" in codec:
        s += 20
    if track.get("default") and not any(k in name_low for k in ("sign", "song")):
        s += 10
    return s


def _dedupe_starts(cues: list[tuple[float, Optional[float]]]) -> list[float]:
    """Extract sorted cue start times in seconds, collapsing near-duplicate PGS packets (<120ms)."""
    raw = sorted(t for t, _ in cues if t >= 0)
    out: list[float] = []
    for t in raw:
        if not out or (t - out[-1]) >= 0.12:
            out.append(t)
    return out


def _find_cues_in_tail(tail: bytes) -> Optional[int]:
    """Scan tail buffer for the Matroska Cues element ID (0x1C53BB6B)."""
    sig = b"\x1c\x53\xbb\x6b"
    pos = tail.find(sig)
    while pos >= 0:
        sz, p2 = _read_vint_size(tail, pos + 4, len(tail))
        if sz is not None and sz > 100 and (p2 + sz <= len(tail) + 64):
            # Verify first child looks like a CuePoint (0xBB)
            ceid, _ = _read_vint_id(tail, p2, len(tail))
            if ceid == ID_CUE_POINT:
                return pos
        pos = tail.find(sig, pos + 1)
    return None


def load_mkv_subtitle_index(
    url: str,
    headers: Optional[dict[str, str]] = None,
    use_cache: bool = True,
) -> Optional[dict[str, Any]]:
    """Load all embedded subtitle cue timelines from an HTTP MKV via Range requests."""
    if not url or not url.lower().startswith(("http://", "https://")):
        return None

    t0 = time.monotonic()
    if use_cache:
        with _cache_lock:
            hit = _cache.get(url)
            if hit is not None:
                ts, val = hit
                if val is not None or (time.monotonic() - ts) < NEGATIVE_TTL_SEC:
                    _cache.move_to_end(url)
                    return val
                del _cache[url]

    try:
        head, total_size = _http_range_get(url, 0, INITIAL_PROBE_BYTES, headers)
        if len(head) < 32 or head[:4] != b"\x1a\x45\xdf\xa3":
            _store_cache(url, None)
            return None

        # Skip EBML header to find Segment
        ebml_id, p1 = _read_vint_id(head, 0, len(head))
        if ebml_id != ID_EBML:
            _store_cache(url, None)
            return None
        ebml_sz, p2 = _read_vint_size(head, p1, len(head))
        if ebml_sz is None or ebml_sz < 0:
            _store_cache(url, None)
            return None
        seg_pos = p2 + ebml_sz
        seg_id, sp1 = _read_vint_id(head, seg_pos, len(head))
        if seg_id != ID_SEGMENT:
            _store_cache(url, None)
            return None
        seg_sz, seg_data_start = _read_vint_size(head, sp1, len(head))
        if seg_sz is None:
            _store_cache(url, None)
            return None

        seek_map: dict[int, int] = {}
        ts_scale_ns = DEFAULT_TIMESTAMP_SCALE_NS
        tracks: list[dict[str, Any]] = []
        cues_inline: Optional[tuple[bytes, int, int]] = None
        requests_used = 1

        # Scan top-level elements present in initial 512 KB probe (stop at first Cluster)
        for eid, s, e in _iter_children(head, seg_data_start, len(head)):
            if eid == ID_CLUSTER:
                break
            if eid == ID_SEEK_HEAD:
                seek_map.update(_parse_seek_head(head, s, e))
            elif eid == ID_INFO:
                ts_scale_ns = _parse_info(head, s, e)
            elif eid == ID_TRACKS:
                tracks = _parse_tracks(head, s, e)
            elif eid == ID_CUES and e < len(head):
                cues_inline = (head, s, e)

        # Follow SeekHead for Info / Tracks if not already parsed
        if not tracks and ID_TRACKS in seek_map:
            el = _fetch_element_at(url, seg_data_start + seek_map[ID_TRACKS], headers)
            requests_used += 1
            if el and el[0] == ID_TRACKS:
                tracks = _parse_tracks(el[1], el[2], el[3])

        if ts_scale_ns == DEFAULT_TIMESTAMP_SCALE_NS and ID_INFO in seek_map:
            el = _fetch_element_at(url, seg_data_start + seek_map[ID_INFO], headers)
            requests_used += 1
            if el and el[0] == ID_INFO:
                ts_scale_ns = _parse_info(el[1], el[2], el[3])

        if not tracks:
            _store_cache(url, None)
            return None

        by_num = {t["trackNumber"]: t for t in tracks}
        total_cues = 0

        if cues_inline is not None:
            total_cues = _parse_cues(cues_inline[0], cues_inline[1], cues_inline[2], ts_scale_ns, by_num)
        elif ID_CUES in seek_map:
            el = _fetch_element_at(url, seg_data_start + seek_map[ID_CUES], headers)
            requests_used += 1
            if el and el[0] == ID_CUES:
                total_cues = _parse_cues(el[1], el[2], el[3], ts_scale_ns, by_num)

        # Fallback: scan tail 4 MB for Cues when SeekHead omits it
        if total_cues == 0 and total_size and total_size > INITIAL_PROBE_BYTES:
            tail_len = min(TAIL_PROBE_BYTES, total_size - INITIAL_PROBE_BYTES)
            tail, _ = _http_range_get(url, total_size - tail_len, tail_len, headers)
            requests_used += 1
            rel = _find_cues_in_tail(tail)
            if rel is not None:
                _, p1 = _read_vint_id(tail, rel, len(tail))
                sz, p2 = _read_vint_size(tail, p1, len(tail))
                if sz is not None:
                    cues_end = len(tail) if sz < 0 else min(len(tail), p2 + sz)
                    total_cues = _parse_cues(tail, p2, cues_end, ts_scale_ns, by_num)

        for t in tracks:
            t["starts"] = _dedupe_starts(t["cues"])
            t["cueCount"] = len(t["starts"])
            del t["cues"]

        usable = [t for t in tracks if t["cueCount"] >= 8]
        if not usable:
            _store_cache(url, None)
            return None

        usable.sort(key=_score_track, reverse=True)
        elapsed_ms = int((time.monotonic() - t0) * 1000)
        result = {
            "tracks": usable,
            "requests": requests_used,
            "elapsedMs": elapsed_ms,
        }
        _store_cache(url, result)
        return result
    except Exception:
        _store_cache(url, None)
        return None


def _store_cache(url: str, value: Optional[dict[str, Any]]) -> None:
    with _cache_lock:
        _cache[url] = (time.monotonic(), value)
        _cache.move_to_end(url)
        while len(_cache) > MAX_CACHE_ENTRIES:
            _cache.popitem(last=False)


def match_starts_to_index(
    index: dict[str, Any],
    target_starts: list[float],
    max_shift: float = 45.0,
) -> dict[str, Any]:
    """Find best constant delay aligning target_starts onto the best MKV Cues track."""
    if len(target_starts) < 8:
        return {"ok": False, "error": "Selected subtitle has too few dialogue lines."}

    best_result: Optional[dict[str, Any]] = None
    for track in index.get("tracks") or []:
        ref = track.get("starts") or []
        if len(ref) < 8:
            continue
        # Use up to full episode span (first 360 cues from each, 0-1800s)
        ref_s = [t for t in ref if t <= 1800.0][:360]
        tgt_s = [t for t in target_starts if t <= 1800.0][:360]
        if len(ref_s) < 8 or len(tgt_s) < 8:
            continue

        # Coarse search at 0.25s with ±0.35s bin tolerance
        bins = int(max_shift / 0.25)
        ref_coarse = {int(round(t / 0.5)) for t in ref_s}
        scores: list[int] = []
        best_c_shift = 0.0
        best_c_hits = -1
        for k in range(-bins, bins + 1):
            sh = k * 0.25
            hits = 0
            for t in tgt_s:
                idx = int(round((t + sh) / 0.5))
                if idx in ref_coarse or (idx - 1) in ref_coarse or (idx + 1) in ref_coarse:
                    hits += 1
            scores.append(hits)
            if hits > best_c_hits:
                best_c_hits = hits
                best_c_shift = sh

        # Fine search at 0.05s around coarse peak (prefer exact 100ms bin match)
        ref_fine = {int(round(t / 0.1)) for t in ref_s}
        best_f_shift = best_c_shift
        best_f_score = -1
        for k in range(-10, 11):
            sh = best_c_shift + k * 0.05
            sc = 0
            for t in tgt_s:
                idx = int(round((t + sh) / 0.1))
                if idx in ref_fine:
                    sc += 2
                elif (idx - 1) in ref_fine or (idx + 1) in ref_fine:
                    sc += 1
            if sc > best_f_score:
                best_f_score = sc
                best_f_shift = sh

        # Exact match coverage within ±0.5s
        ref_sorted = ref_s
        import bisect

        matched = 0
        for t in tgt_s:
            pos = bisect.bisect_left(ref_sorted, t + best_f_shift)
            if (pos < len(ref_sorted) and abs(ref_sorted[pos] - (t + best_f_shift)) <= 0.5) or (
                pos > 0 and abs(ref_sorted[pos - 1] - (t + best_f_shift)) <= 0.5
            ):
                matched += 1
        coverage = matched / max(1, len(tgt_s))
        sorted_scores = sorted(scores)
        median = sorted_scores[len(sorted_scores) // 2] if sorted_scores else 1
        ratio = best_c_hits / max(1.0, float(median))
        conf = min(1.0, max(0.0, (ratio - 1.2) / 2.2)) if coverage >= 0.22 else 0.0

        label = track.get("name") or track.get("language", "").upper() or f"Track {track.get('trackNumber')}"
        codec = track.get("codecId") or ""
        cand = {
            "ok": conf >= 0.25,
            "offsetSec": round(best_f_shift, 2),
            "confidence": round(conf, 3),
            "coverage": round(coverage, 3),
            "method": "mkv-cues",
            "refCues": track.get("cueCount", len(ref)),
            "targetCues": len(target_starts),
            "trackLabel": f"{label} ({'PGS' if 'PGS' in codec.upper() else 'MKV'})",
            "elapsedMs": index.get("elapsedMs", 0),
        }
        if best_result is None or (cand["ok"] and not best_result["ok"]) or (
            cand["ok"] == best_result["ok"] and cand["confidence"] > best_result["confidence"]
        ):
            best_result = cand

    return best_result or {"ok": False, "error": "Could not match subtitle timing against MKV Cues."}
