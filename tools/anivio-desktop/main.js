const { app, BrowserWindow, ipcMain, screen } = require("electron");
const { spawn } = require("child_process");
const path = require("path");
const fs = require("fs");
const net = require("net");
const http = require("http");
const os = require("os");
const crypto = require("crypto");

const COMPANION_PORT = 8765;
const COMPANION_URL = `http://127.0.0.1:${COMPANION_PORT}`;
const COMPANION_DIR = path.resolve(__dirname, "..", "anivio-pc-companion");
const ICON_PATH = path.join(COMPANION_DIR, "web", "assets", "icon.png");
const DATA_DIR = path.join(
  process.env.LOCALAPPDATA || path.join(os.homedir(), ".anivio-companion"),
  "AnivioCompanion"
);
const SHADERS_DIR = path.join(DATA_DIR, "shaders");
const DESKTOP_PREFS_PATH = path.join(DATA_DIR, "desktop_prefs.json");
const MPV_LOG_PATH = path.join(os.tmpdir(), "anivio-desktop-mpv.log");
const APP_LOG_PATH = path.join(os.tmpdir(), "anivio-desktop.log");

const PRESET_SHADERS = {
  FAST: ["Anime4K_Clamp_Highlights.glsl", "Anime4K_Restore_CNN_M.glsl", "Anime4K_Upscale_CNN_x2_M.glsl"],
  BALANCED: [
    "Anime4K_Clamp_Highlights.glsl",
    "Anime4K_Restore_CNN_M.glsl",
    "Anime4K_Upscale_CNN_x2_M.glsl",
    "Anime4K_AutoDownscalePre_x2.glsl",
    "Anime4K_Upscale_CNN_x2_S.glsl",
  ],
  HIGH: [
    "Anime4K_Clamp_Highlights.glsl",
    "Anime4K_Restore_CNN_Soft_M.glsl",
    "Anime4K_Upscale_CNN_x2_L.glsl",
    "Anime4K_AutoDownscalePre_x2.glsl",
    "Anime4K_Upscale_CNN_x2_M.glsl",
  ],
  ULTRA: [
    "Anime4K_Clamp_Highlights.glsl",
    "Anime4K_Restore_CNN_VL.glsl",
    "Anime4K_Upscale_CNN_x2_VL.glsl",
    "Anime4K_AutoDownscalePre_x2.glsl",
    "Anime4K_Upscale_CNN_x2_M.glsl",
    "Anime4K_Thin_HQ.glsl",
  ],
};

function logLine(msg) {
  try {
    fs.appendFileSync(APP_LOG_PATH, `[${new Date().toISOString()}] ${msg}\n`);
  } catch {}
}

const DEFAULT_SUB_STYLE = {
  font: "Inter",
  fontSize: 52,
  bold: false,
  italic: false,
  letterSpacing: 0,
  alignY: "bottom", // bottom | center | top
  color: "#FFFFFF",
  bgEnabled: false,
  bgColor: "#000000",
  bgOpacity: 0.65,
  boxPadding: 8,
  borderStyle: "outline-and-shadow",
  outlineColor: "#000000",
  outlineWidth: 2.5,
  shadowOffset: 1.5,
  marginY: 42,
};

function hexToMpvColor(hex, alpha = 1.0) {
  const clean = String(hex || "#FFFFFF").replace("#", "").padEnd(6, "F").slice(0, 6).toUpperCase();
  const a = Math.max(0, Math.min(255, Math.round((1 - alpha) * 255))).toString(16).padStart(2, "0").toUpperCase();
  // MPV uses #RRGGBB or #AARRGGBB (Wait: MPV sub-color uses #AARRGGBB where FF = opaque!)
  const aOp = Math.max(0, Math.min(255, Math.round(alpha * 255))).toString(16).padStart(2, "0").toUpperCase();
  return alpha >= 0.999 ? `#${clean}` : `#${aOp}${clean}`;
}

function loadDesktopPrefs() {
  try {
    if (fs.existsSync(DESKTOP_PREFS_PATH)) {
      const p = JSON.parse(fs.readFileSync(DESKTOP_PREFS_PATH, "utf8"));
      return {
        volume: typeof p.volume === "number" ? Math.max(0, Math.min(130, p.volume)) : 100,
        muted: Boolean(p.muted),
        subScale: typeof p.subScale === "number" ? Math.max(0.5, Math.min(2.0, p.subScale)) : 1.0,
        subStyle: { ...DEFAULT_SUB_STYLE, ...(p.subStyle || {}) },
      };
    }
  } catch {}
  return { volume: 100, muted: false, subScale: 1.0, subStyle: { ...DEFAULT_SUB_STYLE } };
}

function saveDesktopPrefs(patch) {
  try {
    fs.mkdirSync(DATA_DIR, { recursive: true });
    const next = { ...loadDesktopPrefs(), ...patch };
    fs.writeFileSync(DESKTOP_PREFS_PATH, JSON.stringify(next, null, 2));
    return next;
  } catch {
    return loadDesktopPrefs();
  }
}

let desktopPrefs = loadDesktopPrefs();
let mainWin = null;
let hudWin = null;
let companionProc = null;
let isPlayerFullscreen = false;

// Active native MPV session state
let mpv = {
  proc: null,
  pipe: null,
  socket: null,
  pollTimer: null,
  pending: new Map(),
  reqId: 1,
  buf: "",
  meta: null,
  lastSyncedPos: -1,
  watchedReported: false,
  addedExtTrackByUrl: new Map(),
  trackPollTick: 0,
  lastAid: undefined,
  lastSid: undefined,
  state: {
    position: 0,
    duration: 0,
    paused: false,
    volume: desktopPrefs.volume,
    muted: desktopPrefs.muted,
    speed: 1,
    buffering: true,
    aid: null,
    sid: null,
    tracks: [],
    anime4kEnabled: true,
    anime4kPreset: "BALANCED",
  },
};

function findMpvBinary() {
  const candidates = [
    path.join(process.env.LOCALAPPDATA || "", "Programs", "mpv", "mpv.exe"),
    path.join(process.env.LOCALAPPDATA || "", "Programs", "mpv", "mpv.com"),
    "C:\\Program Files\\mpv\\mpv.exe",
    "C:\\mpv\\mpv.exe",
    "mpv",
  ];
  for (const c of candidates) {
    if (c === "mpv" || fs.existsSync(c)) return c;
  }
  return "mpv";
}

function resolveShaderPaths(preset) {
  const names = PRESET_SHADERS[String(preset || "BALANCED").toUpperCase()] || PRESET_SHADERS.BALANCED;
  return names.map((n) => path.join(SHADERS_DIR, n)).filter((p) => fs.existsSync(p));
}

function checkCompanionUp() {
  return new Promise((resolve) => {
    const req = http.get(`${COMPANION_URL}/api/status`, { timeout: 1500 }, (res) => {
      res.resume();
      resolve(res.statusCode >= 200 && res.statusCode < 500);
    });
    req.on("error", () => resolve(false));
    req.on("timeout", () => { req.destroy(); resolve(false); });
  });
}

async function ensureCompanionRunning() {
  if (await checkCompanionUp()) return;
  const serverScript = path.join(COMPANION_DIR, "server.py");
  if (!fs.existsSync(serverScript)) {
    logLine(`server.py not found at ${serverScript}`);
    return;
  }
  logLine("Starting local Companion server.py...");
  companionProc = spawn("python", [serverScript, "--port", String(COMPANION_PORT), "--no-browser"], {
    cwd: COMPANION_DIR,
    windowsHide: true,
    stdio: "ignore",
  });
  for (let i = 0; i < 40; i++) {
    await new Promise((r) => setTimeout(r, 250));
    if (await checkCompanionUp()) {
      logLine("Companion server is UP.");
      return;
    }
  }
  logLine("Timed out waiting for Companion server.");
}

function postJsonResult(urlPath, body) {
  return new Promise((resolve) => {
    const raw = JSON.stringify(body);
    const req = http.request(
      `${COMPANION_URL}${urlPath}`,
      {
        method: "POST",
        headers: { "Content-Type": "application/json", "Content-Length": Buffer.byteLength(raw) },
      },
      (res) => {
        const chunks = [];
        res.on("data", (c) => chunks.push(c));
        res.on("end", () => {
          try {
            resolve(JSON.parse(Buffer.concat(chunks).toString("utf8")));
          } catch {
            resolve({ ok: false, error: `HTTP ${res.statusCode}` });
          }
        });
      }
    );
    req.on("error", (err) => resolve({ ok: false, error: err.message }));
    req.write(raw);
    req.end();
  });
}

function downloadExternalSub(subUrl) {
  return new Promise((resolve, reject) => {
    const proxyUrl = `${COMPANION_URL}/api/proxy?url=${encodeURIComponent(subUrl)}`;
    http.get(proxyUrl, { timeout: 15000 }, (res) => {
      if (res.statusCode < 200 || res.statusCode >= 300) {
        res.resume();
        return reject(new Error(`Subtitle HTTP ${res.statusCode}`));
      }
      const chunks = [];
      res.on("data", (c) => chunks.push(c));
      res.on("end", () => {
        const buf = Buffer.concat(chunks);
        const ext = /\.ass(\?|$)/i.test(subUrl) ? ".ass" : (/\.vtt(\?|$)/i.test(subUrl) ? ".vtt" : ".srt");
        const hash = crypto.createHash("md5").update(subUrl).digest("hex").slice(0, 12);
        const outPath = path.join(os.tmpdir(), `anivio-sub-${hash}${ext}`);
        fs.writeFileSync(outPath, buf);
        resolve(outPath);
      });
    }).on("error", reject);
  });
}

function postJson(urlPath, body) {
  return new Promise((resolve) => {
    const raw = JSON.stringify(body);
    const req = http.request(
      `${COMPANION_URL}${urlPath}`,
      {
        method: "POST",
        headers: { "Content-Type": "application/json", "Content-Length": Buffer.byteLength(raw) },
      },
      (res) => { res.resume(); resolve(res.statusCode >= 200 && res.statusCode < 300); }
    );
    req.on("error", () => resolve(false));
    req.write(raw);
    req.end();
  });
}

function getTargetBounds() {
  if (!mainWin || mainWin.isDestroyed()) return { x: 0, y: 0, width: 1280, height: 720 };
  if (isPlayerFullscreen || mainWin.isFullScreen()) {
    return screen.getDisplayMatching(mainWin.getBounds()).bounds;
  }
  return mainWin.getContentBounds();
}

let syncTimer = null;
let mpvGeomTimer = null;

function syncOverlayBounds() {
  if (!mainWin || mainWin.isDestroyed()) return;
  clearTimeout(syncTimer);
  syncTimer = setTimeout(() => {
    if (!mainWin || mainWin.isDestroyed()) return;
    const bounds = getTargetBounds();
    if (hudWin && !hudWin.isDestroyed()) {
      hudWin.setBounds(bounds);
    }
  }, 16);

  clearTimeout(mpvGeomTimer);
  mpvGeomTimer = setTimeout(() => {
    if (!mainWin || mainWin.isDestroyed()) return;
    if (mpv.socket && !mpv.socket.destroyed && !isPlayerFullscreen) {
      const b = getTargetBounds();
      mpvSend(["set_property", "geometry", `${b.width}x${b.height}+${b.x}+${b.y}`]);
    }
  }, 60);
}

async function setPlayerFullscreen(next) {
  isPlayerFullscreen = Boolean(next);
  if (mainWin && !mainWin.isDestroyed()) {
    mainWin.setFullScreen(isPlayerFullscreen);
  }
  if (mpv.socket && !mpv.socket.destroyed) {
    await mpvSend(["set_property", "fullscreen", isPlayerFullscreen ? "yes" : "no"]);
  }
  const applyHudBounds = () => {
    if (hudWin && !hudWin.isDestroyed()) {
      hudWin.setBounds(getTargetBounds());
      hudWin.setAlwaysOnTop(true, "screen-saver");
      hudWin.moveTop();
      hudWin.focus();
    }
  };
  applyHudBounds();
  setTimeout(applyHudBounds, 100);
  setTimeout(applyHudBounds, 280);
  return isPlayerFullscreen;
}

function mpvSend(command) {
  return new Promise((resolve) => {
    if (!mpv.socket || mpv.socket.destroyed) return resolve(null);
    const id = mpv.reqId++;
    const timer = setTimeout(() => {
      mpv.pending.delete(id);
      resolve(null);
    }, 1500);
    mpv.pending.set(id, (res) => {
      clearTimeout(timer);
      resolve(res);
    });
    try {
      mpv.socket.write(JSON.stringify({ command, request_id: id }) + "\n");
    } catch {
      mpv.pending.delete(id);
      clearTimeout(timer);
      resolve(null);
    }
  });
}

async function mpvGetProp(name) {
  const resp = await mpvSend(["get_property", name]);
  return resp && resp.error === "success" ? resp.data : undefined;
}

async function applySubStyleToMpv(style) {
  const s = { ...DEFAULT_SUB_STYLE, ...(style || {}) };
  const borderSize = s.bgEnabled ? Number(s.boxPadding ?? 8) : Number(s.outlineWidth ?? 2.5);
  const alignY = ["top", "center", "bottom"].includes(s.alignY) ? s.alignY : "bottom";
  await Promise.all([
    mpvSend(["set_property", "sub-font", s.font || "sans-serif"]),
    mpvSend(["set_property", "sub-font-size", Number(s.fontSize || 52)]),
    mpvSend(["set_property", "sub-bold", s.bold ? "yes" : "no"]),
    mpvSend(["set_property", "sub-italic", s.italic ? "yes" : "no"]),
    mpvSend(["set_property", "sub-spacing", Number(s.letterSpacing ?? 0)]),
    mpvSend(["set_property", "sub-align-y", alignY]),
    mpvSend(["set_property", "sub-color", hexToMpvColor(s.color, 1.0)]),
    mpvSend(["set_property", "sub-back-color", s.bgEnabled ? hexToMpvColor(s.bgColor, Number(s.bgOpacity ?? 0.65)) : "#00000000"]),
    mpvSend(["set_property", "sub-border-style", s.bgEnabled ? "opaque-box" : "outline-and-shadow"]),
    mpvSend(["set_property", "sub-border-color", hexToMpvColor(s.bgEnabled ? s.bgColor : s.outlineColor, s.bgEnabled ? Number(s.bgOpacity ?? 0.65) : 1.0)]),
    mpvSend(["set_property", "sub-border-size", borderSize]),
    mpvSend(["set_property", "sub-shadow-offset", Number(s.shadowOffset ?? 1.5)]),
    mpvSend(["set_property", "sub-margin-y", Number(s.marginY ?? 42)]),
  ]);
}

function normSubLangCode(raw) {
  const s = String(raw || "").trim().toLowerCase().replace(/_/g, "-").split("-")[0];
  const m = {
    en: "eng", eng: "eng", english: "eng",
    ar: "ara", ara: "ara", arb: "ara", arabic: "ara", "عربي": "ara", "العربية": "ara",
    ja: "jpn", jpn: "jpn", japanese: "jpn",
    es: "spa", spa: "spa", spanish: "spa",
    fr: "fre", fre: "fre", fra: "fre", french: "fre",
    de: "ger", ger: "ger", deu: "ger", german: "ger",
    pt: "por", por: "por", pob: "por", portuguese: "por",
    it: "ita", ita: "ita", italian: "ita",
    ru: "rus", rus: "rus", russian: "rus",
    ko: "kor", kor: "kor", korean: "kor",
    tr: "tur", tur: "tur", turkish: "tur",
    zh: "zho", zho: "zho", chi: "zho", chinese: "zho",
    off: "off", none: "off",
  };
  return m[s] || s;
}

function expandSlangList(pref) {
  const c = normSubLangCode(pref);
  const map = {
    ara: "ara,ar,arb,arabic",
    eng: "eng,en,english",
    jpn: "jpn,ja,japanese",
    spa: "spa,es,spanish",
    fre: "fre,fra,fr,french",
    ger: "ger,deu,de,german",
    por: "por,pob,pt,portuguese",
    ita: "ita,it,italian",
    rus: "rus,ru,russian",
    kor: "kor,ko,korean",
    tur: "tur,tr,turkish",
    zho: "zho,chi,zh,chinese",
  };
  return map[c] || c || "eng,en";
}

async function autoLoadPreferredSubtitle(payload) {
  const prefCode = normSubLangCode(payload?.preferredSubLang || "eng");
  if (!prefCode || prefCode === "off") return;

  // Wait briefly for MPV to populate embedded track-list
  let tracks = [];
  for (let i = 0; i < 8; i++) {
    if (!mpv.socket || mpv.socket.destroyed || mpv.meta !== payload) return;
    tracks = await refreshMpvTracks();
    if (tracks.some((t) => t.type === "sub")) break;
    await new Promise((r) => setTimeout(r, 250));
  }
  if (!mpv.socket || mpv.socket.destroyed || mpv.meta !== payload) return;

  const embSubs = tracks.filter((t) => t.type === "sub" && !t.external);
  const matchingEmb = embSubs
    .filter((t) => normSubLangCode(t.lang) === prefCode)
    .sort((a, b) => {
      const aSign = /forced|sign|song/i.test(a.title || "") ? 1 : 0;
      const bSign = /forced|sign|song/i.test(b.title || "") ? 1 : 0;
      return aSign - bSign;
    });

  if (matchingEmb.length > 0) {
    await mpvSend(["set_property", "sid", matchingEmb[0].id]);
    mpv.state.sid = matchingEmb[0].id;
    mpv.lastSid = matchingEmb[0].id;
    return;
  }

  // No embedded subtitle matches preferredSubLang -> automatically load & auto-sync best matching add-on sub!
  const extSubs = Array.isArray(payload.externalSubs) ? payload.externalSubs : [];
  const match = extSubs.find(
    (s) => normSubLangCode(s.lang) === prefCode || normSubLangCode(s.langLabel) === prefCode
  );
  if (!match) return;

  logLine(`Auto-loading default add-on subtitle (${prefCode}): ${match.label}`);
  if (hudWin && !hudWin.isDestroyed()) {
    hudWin.webContents.send("hud:auto-sub", {
      url: match.url,
      lang: match.langLabel || match.lang || prefCode,
      phase: payload.autoSyncSubs !== false ? "syncing" : "loading",
    });
  }

  try {
    const localPath = await downloadExternalSub(match.url);
    if (!mpv.socket || mpv.socket.destroyed || mpv.meta !== payload) return;
    const addRes = await mpvSend(["sub-add", localPath, "select", String(match.label || "Addon Sub"), String(match.lang || prefCode)]);
    if (!addRes || addRes.error !== "success") return;
    await refreshMpvTracks();
    const newSid = await mpvGetProp("sid");
    if (newSid !== undefined && newSid !== false) {
      mpv.state.sid = newSid;
      mpv.lastSid = newSid;
      mpv.addedExtTrackByUrl.set(match.url, newSid);
    }

    if (payload.autoSyncSubs === false) {
      if (hudWin && !hudWin.isDestroyed()) {
        hudWin.webContents.send("hud:auto-sub", {
          url: match.url,
          lang: match.langLabel || match.lang || prefCode,
          phase: "off",
        });
      }
      return;
    }

    const refIdx = findBestRefSubStreamIndex(mpv.state.tracks);
    const res = await postJsonResult("/api/subs/autosync", {
      streamUrl: payload.streamUrl,
      subtitleUrl: match.url,
      headers: payload.headers || {},
      subStreamIndex: refIdx >= 0 ? refIdx : -1,
    });
    if (!mpv.socket || mpv.socket.destroyed || mpv.meta !== payload) return;
    if (res.ok && typeof res.offsetSec === "number") {
      await mpvSend(["set_property", "sub-delay", res.offsetSec]);
      mpv.state.subDelay = Math.round(res.offsetSec * 100) / 100;
      if (hudWin && !hudWin.isDestroyed()) {
        hudWin.webContents.send("hud:auto-sub", {
          url: match.url,
          lang: match.langLabel || match.lang || prefCode,
          phase: "synced",
          res,
        });
      }
    } else if (hudWin && !hudWin.isDestroyed()) {
      hudWin.webContents.send("hud:auto-sub", {
        url: match.url,
        lang: match.langLabel || match.lang || prefCode,
        phase: "failed",
        error: res.error || "No confident timing match found.",
      });
    }
  } catch (err) {
    logLine(`Auto-load add-on subtitle failed: ${err.message}`);
  }
}

function connectMpvIpc(pipeName) {
  let attempts = 0;
  const tryConnect = () => {
    if (!mpv.proc || mpv.proc.exitCode !== null) return;
    const sock = net.createConnection(pipeName);
    sock.once("connect", () => {
      logLine("MPV IPC connected.");
      mpv.socket = sock;
      mpv.buf = "";
      sock.on("data", (chunk) => {
        mpv.buf += chunk.toString("utf8");
        const lines = mpv.buf.split("\n");
        mpv.buf = lines.pop() || "";
        for (const line of lines) {
          if (!line.trim()) continue;
          try {
            const msg = JSON.parse(line);
            if (msg.request_id && mpv.pending.has(msg.request_id)) {
              const fn = mpv.pending.get(msg.request_id);
              mpv.pending.delete(msg.request_id);
              fn(msg);
            }
          } catch {}
        }
      });
      const b = getTargetBounds();
      mpvSend(["set_property", "geometry", `${b.width}x${b.height}+${b.x}+${b.y}`]);
      if (isPlayerFullscreen) mpvSend(["set_property", "fullscreen", "yes"]);
      applySubStyleToMpv(desktopPrefs.subStyle);
      syncOverlayBounds();
      if (hudWin && !hudWin.isDestroyed()) {
        hudWin.setAlwaysOnTop(true, "screen-saver");
        hudWin.moveTop();
        hudWin.show();
        hudWin.focus();
      }
      startMpvPolling();
      if (mpv.meta) {
        autoLoadPreferredSubtitle(mpv.meta);
      }
    });
    sock.on("error", () => {
      sock.destroy();
      if (attempts++ < 60) setTimeout(tryConnect, 150);
    });
  };
  tryConnect();
}

function findBestRefSubStreamIndex(tracks) {
  const subs = (tracks || []).filter((t) => t.type === "sub" && !t.external);
  if (!subs.length) return -1;
  const imgCodecs = /pgs|dvd|vob|dvb|bitmap/i;
  const textSubs = subs.filter((t) => !imgCodecs.test(t.codec || ""));
  if (!textSubs.length) return -1;
  const score = (t) => {
    const title = String(t.title || "").toLowerCase();
    const lang = String(t.lang || "").toLowerCase();
    let s = 0;
    if (/^(en|eng|english)/.test(lang)) s += 50;
    else if (/^(ar|ara|arabic)/.test(lang)) s += 30;
    else if (!lang || lang === "und") s += 10;
    if (t.default) s += 15;
    if (t.forced || /forced|sign|song/.test(title)) s -= 40;
    if (/dialogue|full|normal/.test(title)) s += 20;
    return s;
  };
  const ranked = [...textSubs].sort((a, b) => score(b) - score(a));
  return subs.indexOf(ranked[0]);
}

function mapMpvTracks(tracks) {
  return (tracks || [])
    .filter((t) => t.type === "audio" || t.type === "sub")
    .map((t) => ({
      id: t.id,
      type: t.type,
      lang: t.lang || "",
      title: t.title || t.lang || `${t.type.toUpperCase()} #${t.id}`,
      selected: Boolean(t.selected),
      external: Boolean(t.external),
      codec: t.codec || "",
      default: Boolean(t.default),
      forced: Boolean(t.forced),
    }));
}

async function refreshMpvTracks() {
  const tracks = await mpvGetProp("track-list");
  if (Array.isArray(tracks)) {
    mpv.state.tracks = mapMpvTracks(tracks);
  }
  return mpv.state.tracks;
}

function startMpvPolling() {
  clearInterval(mpv.pollTimer);
  mpv.trackPollTick = 0;
  mpv.lastAid = undefined;
  mpv.lastSid = undefined;
  mpv.pollTimer = setInterval(async () => {
    if (!mpv.socket || mpv.socket.destroyed) return;
    const [pos, dur, paused, vol, muted, speed, idle, aid, sid, subDelay, subScale] = await Promise.all([
      mpvGetProp("time-pos"),
      mpvGetProp("duration"),
      mpvGetProp("pause"),
      mpvGetProp("volume"),
      mpvGetProp("mute"),
      mpvGetProp("speed"),
      mpvGetProp("core-idle"),
      mpvGetProp("aid"),
      mpvGetProp("sid"),
      mpvGetProp("sub-delay"),
      mpvGetProp("sub-scale"),
    ]);

    const needTracks =
      mpv.trackPollTick === 0 ||
      mpv.trackPollTick % 6 === 0 ||
      aid !== mpv.lastAid ||
      sid !== mpv.lastSid ||
      !mpv.state.tracks.length;
    mpv.trackPollTick++;
    mpv.lastAid = aid;
    mpv.lastSid = sid;

    if (needTracks) {
      await refreshMpvTracks();
    }

    if (typeof pos === "number") mpv.state.position = pos;
    if (typeof dur === "number") mpv.state.duration = dur;
    if (typeof paused === "boolean") mpv.state.paused = paused;
    if (typeof vol === "number") mpv.state.volume = Math.round(vol);
    if (typeof muted === "boolean") mpv.state.muted = muted;
    if (typeof speed === "number") mpv.state.speed = speed;
    mpv.state.buffering = Boolean(idle && !paused && (!dur || pos < 0.2));
    if (aid !== undefined) mpv.state.aid = aid;
    if (sid !== undefined) mpv.state.sid = sid;
    if (typeof subDelay === "number") mpv.state.subDelay = Math.round(subDelay * 100) / 100;
    if (typeof subScale === "number") mpv.state.subScale = Math.round(subScale * 100) / 100;

    if (hudWin && !hudWin.isDestroyed()) {
      hudWin.webContents.send("hud:state", mpv.state);
    }

    if (mpv.meta && mpv.state.position > 0 && Math.abs(mpv.state.position - mpv.lastSyncedPos) >= 5) {
      pushProgress(false);
    }
  }, 280);
}

function pushProgress(force = false) {
  if (!mpv.meta) return;
  const posMs = Math.max(0, Math.floor((mpv.state.position || 0) * 1000));
  const durMs = Math.max(0, Math.floor((mpv.state.duration || 0) * 1000));
  if (!force && Math.abs(mpv.state.position - mpv.lastSyncedPos) < 4) return;
  mpv.lastSyncedPos = mpv.state.position;

  postJson("/api/progress", {
    mediaKey: mpv.meta.mediaKey,
    parentMetaId: mpv.meta.parentMetaId || "",
    anilistId: mpv.meta.anilistId || null,
    title: mpv.meta.title || "",
    poster: mpv.meta.poster || "",
    episode: mpv.meta.episode || 1,
    episodeTitle: mpv.meta.episodeTitle || "",
    positionMs: posMs,
    durationMs: durMs,
    streamUrl: mpv.meta.streamUrl || "",
    headers: mpv.meta.headers || {},
    source: "pc-desktop",
    updatedAtMs: Date.now(),
  });

  if (!mpv.watchedReported && durMs > 30000 && posMs / durMs >= 0.85) {
    mpv.watchedReported = true;
    if (mainWin && !mainWin.isDestroyed()) {
      mainWin.webContents.send("anivio:player-event", {
        type: "watched",
        anilistId: mpv.meta.anilistId,
        episode: mpv.meta.episode,
        totalEpisodes: mpv.meta.totalEpisodes || 0,
      });
    }
  }
}

async function closeEmbeddedPlayer(notifyMain = true) {
  clearInterval(mpv.pollTimer);
  mpv.pollTimer = null;
  if (mpv.meta) pushProgress(true);
  if (mpv.socket) { try { mpv.socket.destroy(); } catch {} mpv.socket = null; }
  mpv.pending.clear();
  if (mpv.proc) {
    try { mpv.proc.kill(); } catch {}
    mpv.proc = null;
  }
  if (hudWin && !hudWin.isDestroyed()) { hudWin.close(); hudWin = null; }
  const wasFs = isPlayerFullscreen || (mainWin && !mainWin.isDestroyed() && mainWin.isFullScreen());
  isPlayerFullscreen = false;
  if (notifyMain && wasFs && mainWin && !mainWin.isDestroyed()) {
    // Always exit fullscreen cleanly when leaving an episode so the user is never stuck!
    mainWin.setFullScreen(false);
  }
  const lastMeta = mpv.meta;
  mpv.meta = null;
  mpv.lastSyncedPos = -1;
  mpv.watchedReported = false;
  mpv.addedExtTrackByUrl.clear();
  if (notifyMain && mainWin && !mainWin.isDestroyed()) {
    mainWin.webContents.send("anivio:player-event", { type: "closed", meta: lastMeta });
    mainWin.focus();
  }
}

async function openEmbeddedPlayer(payload) {
  await closeEmbeddedPlayer(false);
  if (!mainWin || mainWin.isDestroyed()) return { ok: false, error: "No window" };

  desktopPrefs = loadDesktopPrefs();
  if (payload.subStyle && typeof payload.subStyle === "object") {
    const mergedStyle = { ...DEFAULT_SUB_STYLE, ...payload.subStyle };
    desktopPrefs = saveDesktopPrefs({ subStyle: mergedStyle });
  }
  const startFs = mainWin.isFullScreen();
  isPlayerFullscreen = startFs;
  const bounds = getTargetBounds();
  const pipeName = `\\\\.\\pipe\\anivio-desktop-mpv-${crypto.randomBytes(4).toString("hex")}`;
  const mpvBin = findMpvBinary();
  const preset = String(payload.preset || "ULTRA").toUpperCase();
  const a4kOn = Boolean(payload.anime4kEnabled);
  const st = desktopPrefs.subStyle || DEFAULT_SUB_STYLE;

  // Native borderless MPV window WITHOUT --ontop so transparent screen-saver HUD stays strictly above it!
  const args = [
    "--no-border",
    "--force-window=immediate",
    `--geometry=${bounds.width}x${bounds.height}+${bounds.x}+${bounds.y}`,
    "--hwdec=auto-safe",
    "--profile=high-quality",
    "--keep-open=yes",
    "--osc=no",
    "--osd-level=0",
    "--autofit-larger=100%x100%",
    `--volume=${desktopPrefs.volume}`,
    `--mute=${desktopPrefs.muted ? "yes" : "no"}`,
    `--sub-font=${st.font || "sans-serif"}`,
    `--sub-font-size=${Number(st.fontSize || 52)}`,
    `--sub-bold=${st.bold ? "yes" : "no"}`,
    `--sub-italic=${st.italic ? "yes" : "no"}`,
    `--sub-spacing=${Number(st.letterSpacing ?? 0)}`,
    `--sub-align-y=${["top", "center", "bottom"].includes(st.alignY) ? st.alignY : "bottom"}`,
    `--sub-color=${hexToMpvColor(st.color, 1.0)}`,
    `--sub-back-color=${st.bgEnabled ? hexToMpvColor(st.bgColor, Number(st.bgOpacity ?? 0.65)) : "#00000000"}`,
    `--sub-border-style=${st.bgEnabled ? "opaque-box" : "outline-and-shadow"}`,
    `--sub-border-color=${hexToMpvColor(st.bgEnabled ? st.bgColor : st.outlineColor, st.bgEnabled ? Number(st.bgOpacity ?? 0.65) : 1.0)}`,
    `--sub-border-size=${st.bgEnabled ? Number(st.boxPadding ?? 8) : Number(st.outlineWidth ?? 2.5)}`,
    `--sub-shadow-offset=${Number(st.shadowOffset ?? 1.5)}`,
    `--sub-margin-y=${Number(st.marginY ?? 42)}`,
    `--input-ipc-server=${pipeName}`,
    `--log-file=${MPV_LOG_PATH}`,
    "--sub-auto=fuzzy",
    "--sub-codepage=auto",
    ...(normSubLangCode(payload.preferredSubLang || "eng") === "off"
      ? ["--sid=no"]
      : [`--slang=${expandSlangList(payload.preferredSubLang || "eng")}`]),
    `--alang=${(payload.preferredAudio || ["jpn", "ja", "eng"]).join(",")}`,
    `--speed=${Number(payload.playbackSpeed || 1)}`,
  ];

  if (Number(payload.startSeconds) > 1) {
    args.push(`--start=${Number(payload.startSeconds).toFixed(1)}`);
  }
  if (payload.headers && Object.keys(payload.headers).length > 0) {
    const hdrs = Object.entries(payload.headers)
      .filter(([k, v]) => k && v)
      .map(([k, v]) => `${k}: ${v}`)
      .join(",");
    if (hdrs) args.push(`--http-header-fields=${hdrs}`);
  }
  if (a4kOn) {
    const shaders = resolveShaderPaths(preset);
    if (shaders.length) args.push(`--glsl-shaders=${shaders.join(";")}`);
  }
  if (startFs) {
    args.push("--fullscreen");
  }
  args.push(payload.streamUrl);

  logLine(`Launching MPV: ${mpvBin} (${preset}, a4k=${a4kOn}, vol=${desktopPrefs.volume}, mute=${desktopPrefs.muted})`);

  mpv.meta = payload;
  mpv.pipe = pipeName;
  mpv.lastSyncedPos = -1;
  mpv.watchedReported = false;
  mpv.state = {
    position: Number(payload.startSeconds || 0),
    duration: 0,
    paused: false,
    preferredAudio: payload.preferredAudio || ["jpn", "ja", "eng"],
    preferredSubLang: payload.preferredSubLang || "eng",
    volume: desktopPrefs.volume,
    muted: desktopPrefs.muted,
    speed: Number(payload.playbackSpeed || 1),
    buffering: true,
    aid: null,
    sid: null,
    tracks: [],
    anime4kEnabled: a4kOn,
    anime4kPreset: preset,
  };

  mpv.proc = spawn(mpvBin, args, { windowsHide: false, stdio: "ignore" });
  mpv.proc.on("exit", (code) => {
    logLine(`MPV exited with code ${code}`);
    if (mpv.proc) closeEmbeddedPlayer(true);
  });

  // Pure frameless transparent HUD overlay (NO titleBarStyle so zero "Anivio Player HUD" bar on Windows!)
  hudWin = new BrowserWindow({
    x: bounds.x,
    y: bounds.y,
    width: bounds.width,
    height: bounds.height,
    frame: false,
    fullscreenable: false,
    transparent: true,
    alwaysOnTop: true,
    backgroundColor: "#00000000",
    show: false,
    skipTaskbar: true,
    resizable: false,
    movable: false,
    hasShadow: false,
    webPreferences: {
      preload: path.join(__dirname, "hud-preload.js"),
      contextIsolation: true,
      nodeIntegration: false,
    },
  });
  hudWin.webContents.on("before-input-event", (event, input) => {
    if (input.type === "keyDown" && input.key === "F11") {
      event.preventDefault();
      setPlayerFullscreen(!isPlayerFullscreen);
    }
  });
  hudWin.setAlwaysOnTop(true, "screen-saver");
  hudWin.moveTop();
  await hudWin.loadFile(path.join(__dirname, "hud.html"));

  hudWin.webContents.send("hud:init", {
    title: payload.title || "Anivio",
    subtitle: payload.subtitle || "",
    anime4kEnabled: a4kOn,
    anime4kPreset: preset,
    playbackSpeed: Number(payload.playbackSpeed || 1),
    preferredAudio: payload.preferredAudio || ["jpn", "ja", "eng"],
    preferredSubLang: payload.preferredSubLang || "eng",
    volume: desktopPrefs.volume,
    muted: desktopPrefs.muted,
    subStyle: desktopPrefs.subStyle || DEFAULT_SUB_STYLE,
    externalSubs: payload.externalSubs || [],
    autoSyncSubs: Boolean(payload.autoSyncSubs),
    skipIntervals: payload.skipIntervals || [],
    autoSkipIntro: Boolean(payload.autoSkipIntro),
    autoSkipOutro: Boolean(payload.autoSkipOutro),
    autoSkipRecap: Boolean(payload.autoSkipRecap),
    autoSkipTypes: payload.autoSkipTypes || [],
    skipShortcut: payload.skipShortcut || "off",
    showTimelineSegments: payload.showTimelineSegments !== false,
    showNextAtOutro: payload.showNextAtOutro !== false,
    nextEpisodeInfo: payload.nextEpisodeInfo || null,
    hasNext: Boolean(payload.hasNext),
  });
  hudWin.show();
  hudWin.moveTop();
  hudWin.focus();
  connectMpvIpc(pipeName);
  // Prefetch MKV EBML Cues subtitle index in background so Auto Sync finishes in ~0.2s when clicked!
  if (payload.streamUrl) {
    postJson("/api/subs/prefetch", { streamUrl: payload.streamUrl, headers: payload.headers || {} });
  }
  // Re-assert HUD above MPV once MPV finishes mapping its native window
  setTimeout(() => {
    if (hudWin && !hudWin.isDestroyed()) {
      hudWin.setAlwaysOnTop(true, "screen-saver");
      hudWin.moveTop();
      hudWin.focus();
    }
  }, 600);
  return { ok: true };
}

function createMainWindow() {
  mainWin = new BrowserWindow({
    width: 1380,
    height: 860,
    minWidth: 960,
    minHeight: 620,
    backgroundColor: "#0d0d0d",
    title: "Anivio",
    icon: fs.existsSync(ICON_PATH) ? ICON_PATH : undefined,
    autoHideMenuBar: true,
    show: false,
    webPreferences: {
      preload: path.join(__dirname, "preload.js"),
      contextIsolation: true,
      nodeIntegration: false,
    },
  });

  mainWin.once("ready-to-show", () => {
    mainWin.show();
    mainWin.focus();
  });

  mainWin.webContents.on("did-fail-load", (_, code, desc, url) => {
    logLine(`did-fail-load: ${code} ${desc} (${url})`);
    setTimeout(() => {
      if (mainWin && !mainWin.isDestroyed()) mainWin.loadURL(`${COMPANION_URL}/app`);
    }, 1000);
  });

  mainWin.webContents.on("console-message", (_, level, msg) => {
    if (level >= 2) logLine(`console[${level}]: ${msg}`);
  });

  mainWin.webContents.on("before-input-event", (event, input) => {
    if (input.type === "keyDown" && input.key === "F11") {
      event.preventDefault();
      if (hudWin && !hudWin.isDestroyed()) {
        setPlayerFullscreen(!isPlayerFullscreen);
      } else {
        mainWin.setFullScreen(!mainWin.isFullScreen());
      }
    } else if (input.type === "keyDown" && input.key === "Escape" && (!hudWin || hudWin.isDestroyed()) && mainWin.isFullScreen()) {
      event.preventDefault();
      mainWin.setFullScreen(false);
    }
  });

  mainWin.loadURL(`${COMPANION_URL}/app`);

  mainWin.on("move", syncOverlayBounds);
  mainWin.on("resize", syncOverlayBounds);
  mainWin.on("enter-full-screen", () => setTimeout(syncOverlayBounds, 60));
  mainWin.on("leave-full-screen", () => setTimeout(syncOverlayBounds, 60));
  mainWin.on("maximize", () => setTimeout(syncOverlayBounds, 60));
  mainWin.on("unmaximize", () => setTimeout(syncOverlayBounds, 60));
  mainWin.on("closed", () => {
    closeEmbeddedPlayer(false);
    mainWin = null;
  });
}

// IPC Handlers
ipcMain.handle("anivio:play", async (_, payload) => openEmbeddedPlayer(payload));
ipcMain.handle("anivio:close-player", async () => { await closeEmbeddedPlayer(true); return { ok: true }; });
ipcMain.handle("anivio:bring-to-front", () => {
  if (!mainWin || mainWin.isDestroyed()) return false;
  if (mainWin.isMinimized()) mainWin.restore();
  mainWin.show();
  mainWin.focus();
  return true;
});
ipcMain.handle("anivio:toggle-fullscreen", async () => {
  if (!mainWin) return false;
  if (hudWin && !hudWin.isDestroyed()) return setPlayerFullscreen(!isPlayerFullscreen);
  const next = !mainWin.isFullScreen();
  mainWin.setFullScreen(next);
  return next;
});

ipcMain.handle("hud:command", async (_, cmd, args = {}) => {
  switch (cmd) {
    case "togglePause":
      await mpvSend(["cycle", "pause"]);
      break;
    case "seek":
      await mpvSend(["seek", Number(args.seconds || 0), "absolute"]);
      break;
    case "seekBy":
      await mpvSend(["seek", Number(args.seconds || 0), "relative"]);
      break;
    case "setVolume": {
      const vol = Math.max(0, Math.min(130, Math.round(Number(args.volume || 100))));
      desktopPrefs = saveDesktopPrefs({ volume: vol, muted: vol === 0 ? true : false });
      mpv.state.volume = vol;
      mpv.state.muted = desktopPrefs.muted;
      await mpvSend(["set_property", "volume", vol]);
      await mpvSend(["set_property", "mute", desktopPrefs.muted ? "yes" : "no"]);
      break;
    }
    case "toggleMute": {
      const nextMuted = !mpv.state.muted;
      desktopPrefs = saveDesktopPrefs({ muted: nextMuted });
      mpv.state.muted = nextMuted;
      await mpvSend(["set_property", "mute", nextMuted ? "yes" : "no"]);
      break;
    }
    case "setSpeed":
      await mpvSend(["set_property", "speed", Number(args.speed || 1)]);
      break;
    case "setAudioTrack":
      await mpvSend(["set_property", "aid", args.id]);
      break;
    case "setSubTrack":
      await mpvSend(["set_property", "sid", args.id === null ? "no" : args.id]);
      break;
    case "setAspect": {
      const m = args.mode || "fit";
      if (m === "zoom") {
        await mpvSend(["set_property", "keepaspect", "yes"]);
        await mpvSend(["set_property", "panscan", 1.0]);
      } else if (m === "stretch") {
        await mpvSend(["set_property", "keepaspect", "no"]);
        await mpvSend(["set_property", "panscan", 0.0]);
      } else {
        await mpvSend(["set_property", "keepaspect", "yes"]);
        await mpvSend(["set_property", "panscan", 0.0]);
      }
      break;
    }
    case "addExternalSub": {
      try {
        const subUrl = String(args.url || "");
        const localPath = await downloadExternalSub(subUrl);
        await refreshMpvTracks();
        const existingId = mpv.addedExtTrackByUrl.get(subUrl);
        const stillExists = existingId && mpv.state.tracks.some((t) => t.type === "sub" && t.external && t.id === existingId);

        if (stillExists) {
          await mpvSend(["set_property", "sid", existingId]);
        } else {
          // Remove previously added external addon tracks so MPV's track list never accumulates duplicates
          for (const t of mpv.state.tracks) {
            if (t.type === "sub" && t.external) {
              await mpvSend(["sub-remove", t.id]);
            }
          }
          mpv.addedExtTrackByUrl.clear();
          const addRes = await mpvSend(["sub-add", localPath, "select", String(args.title || "Addon Sub"), String(args.lang || "eng")]);
          if (!addRes || addRes.error !== "success") {
            return { ok: false, error: `MPV failed to load subtitle (${addRes?.error || "no response"})` };
          }
          await refreshMpvTracks();
          const newSid = await mpvGetProp("sid");
          if (newSid !== undefined && newSid !== false) {
            mpv.state.sid = newSid;
            mpv.lastSid = newSid;
            mpv.addedExtTrackByUrl.set(subUrl, newSid);
          }
        }

        await mpvSend(["set_property", "sub-delay", 0]);
        mpv.state.subDelay = 0;

        if (!args.autoSync) {
          return { ok: true, synced: false, skippedAutoSync: true };
        }
        if (!mpv.meta?.streamUrl) {
          return { ok: true, synced: false, error: "No active stream URL for auto-sync." };
        }

        const refIdx = findBestRefSubStreamIndex(mpv.state.tracks);
        const res = await postJsonResult("/api/subs/autosync", {
          streamUrl: mpv.meta.streamUrl,
          subtitleUrl: subUrl,
          headers: mpv.meta.headers || {},
          subStreamIndex: refIdx >= 0 ? refIdx : -1,
        });
        if (res.ok && typeof res.offsetSec === "number") {
          await mpvSend(["set_property", "sub-delay", res.offsetSec]);
          mpv.state.subDelay = Math.round(res.offsetSec * 100) / 100;
          return {
            ok: true,
            synced: true,
            offsetSec: res.offsetSec,
            confidence: res.confidence,
            method: res.method || "subtitle",
            refCues: res.refCues,
            targetCues: res.targetCues,
            trackLabel: res.trackLabel || "",
          };
        }
        return { ok: true, synced: false, error: res.error || "No confident timing match found." };
      } catch (err) {
        return { ok: false, error: err.message };
      }
    }
    case "autoSyncSub": {
      if (!mpv.meta?.streamUrl || !args.url) {
        return { ok: false, error: "Select an add-on subtitle first." };
      }
      const refIdx = typeof args.subStreamIndex === "number"
        ? args.subStreamIndex
        : findBestRefSubStreamIndex(mpv.state.tracks);
      const res = await postJsonResult("/api/subs/autosync", {
        streamUrl: mpv.meta.streamUrl,
        subtitleUrl: args.url,
        headers: mpv.meta.headers || {},
        subStreamIndex: refIdx >= 0 ? refIdx : -1,
      });
      if (res.ok && typeof res.offsetSec === "number") {
        await mpvSend(["set_property", "sub-delay", res.offsetSec]);
        mpv.state.subDelay = Math.round(res.offsetSec * 100) / 100;
      }
      return res;
    }
    case "setSubDelay": {
      const val = Math.round(Number(args.seconds || 0) * 100) / 100;
      mpv.state.subDelay = val;
      await mpvSend(["set_property", "sub-delay", val]);
      break;
    }
    case "setSubStyle": {
      const next = { ...DEFAULT_SUB_STYLE, ...(desktopPrefs.subStyle || {}), ...(args.style || {}) };
      desktopPrefs = saveDesktopPrefs({ subStyle: next });
      await applySubStyleToMpv(next);
      postJson("/api/settings", { subStyle: next });
      return { ok: true, style: next };
    }
    case "resetSubStyle": {
      const next = { ...DEFAULT_SUB_STYLE };
      desktopPrefs = saveDesktopPrefs({ subStyle: next });
      await applySubStyleToMpv(next);
      postJson("/api/settings", { subStyle: next });
      return { ok: true, style: next };
    }
    case "setSubScale": {
      const sc = Math.max(0.5, Math.min(2.0, Number(args.scale || 1)));
      desktopPrefs = saveDesktopPrefs({ subScale: sc });
      mpv.state.subScale = sc;
      await mpvSend(["set_property", "sub-scale", sc]);
      postJson("/api/settings", { subScale: sc });
      break;
    }
    case "setAnime4k": {
      const enabled = Boolean(args.enabled);
      const preset = String(args.preset || mpv.state.anime4kPreset || "ULTRA").toUpperCase();
      mpv.state.anime4kEnabled = enabled;
      mpv.state.anime4kPreset = preset;
      const shaderArg = enabled ? resolveShaderPaths(preset).join(";") : "";
      await mpvSend(["set_property", "glsl-shaders", shaderArg]);
      postJson("/api/settings", { anime4kEnabled: enabled, anime4kPreset: preset });
      break;
    }
    case "toggleFullscreen":
      await setPlayerFullscreen(!isPlayerFullscreen);
      break;
    case "markWatched":
      if (mpv.meta && mainWin && !mainWin.isDestroyed()) {
        mainWin.webContents.send("anivio:player-event", {
          type: "watched",
          anilistId: mpv.meta.anilistId,
          episode: mpv.meta.episode,
          totalEpisodes: mpv.meta.totalEpisodes || 0,
        });
      }
      break;
    case "nextEpisode": {
      const lastMeta = mpv.meta;
      await closeEmbeddedPlayer(false);
      if (mainWin && !mainWin.isDestroyed()) {
        mainWin.webContents.send("anivio:player-event", { type: "next", meta: lastMeta });
        mainWin.focus();
      }
      break;
    }
    case "close":
      await closeEmbeddedPlayer(true);
      break;
  }
  return { ok: true };
});

app.whenReady().then(async () => {
  await ensureCompanionRunning();
  createMainWindow();
});

app.on("before-quit", () => {
  closeEmbeddedPlayer(false);
  if (companionProc) {
    try { companionProc.kill(); } catch {}
    companionProc = null;
  }
});

app.on("window-all-closed", () => {
  app.quit();
});
