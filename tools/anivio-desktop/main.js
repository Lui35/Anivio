const { app, BrowserWindow, ipcMain } = require("electron");
const { spawn } = require("child_process");
const path = require("path");
const fs = require("fs");
const net = require("net");
const http = require("http");
const crypto = require("crypto");

const COMPANION_PORT = 8765;
const COMPANION_URL = `http://127.0.0.1:${COMPANION_PORT}`;
const COMPANION_DIR = path.resolve(__dirname, "..", "anivio-pc-companion");
const ICON_PATH = path.join(COMPANION_DIR, "web", "assets", "icon.png");
const SHADERS_DIR = path.join(
  process.env.LOCALAPPDATA || path.join(require("os").homedir(), ".anivio-companion"),
  "AnivioCompanion",
  "shaders"
);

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

let mainWin = null;
let videoWin = null;
let hudWin = null;
let companionProc = null;

// Active embedded MPV session state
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
  state: {
    position: 0,
    duration: 0,
    paused: false,
    volume: 100,
    muted: false,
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
    const req = http.get(`${COMPANION_URL}/api/status`, { timeout: 1200 }, (res) => {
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
  if (!fs.existsSync(serverScript)) return;
  companionProc = spawn("python", [serverScript, "--port", String(COMPANION_PORT), "--no-browser"], {
    cwd: COMPANION_DIR,
    windowsHide: true,
    stdio: "ignore",
  });
  for (let i = 0; i < 40; i++) {
    await new Promise((r) => setTimeout(r, 250));
    if (await checkCompanionUp()) break;
  }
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

function getHwndString(win) {
  const buf = win.getNativeWindowHandle();
  if (buf.length >= 8) return buf.readBigUInt64LE(0).toString();
  return buf.readUInt32LE(0).toString();
}

function syncOverlayBounds() {
  if (!mainWin || mainWin.isDestroyed()) return;
  const bounds = mainWin.getContentBounds();
  if (videoWin && !videoWin.isDestroyed()) videoWin.setBounds(bounds);
  if (hudWin && !hudWin.isDestroyed()) hudWin.setBounds(bounds);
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

function connectMpvIpc(pipeName) {
  let attempts = 0;
  const tryConnect = () => {
    if (!mpv.proc || mpv.proc.exitCode !== null) return;
    const sock = net.createConnection(pipeName);
    sock.once("connect", () => {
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
      startMpvPolling();
    });
    sock.on("error", () => {
      sock.destroy();
      if (attempts++ < 40) setTimeout(tryConnect, 150);
    });
  };
  tryConnect();
}

function startMpvPolling() {
  clearInterval(mpv.pollTimer);
  mpv.pollTimer = setInterval(async () => {
    if (!mpv.socket || mpv.socket.destroyed) return;
    const [pos, dur, paused, vol, muted, speed, idle, aid, sid, tracks] = await Promise.all([
      mpvGetProp("time-pos"),
      mpvGetProp("duration"),
      mpvGetProp("pause"),
      mpvGetProp("volume"),
      mpvGetProp("mute"),
      mpvGetProp("speed"),
      mpvGetProp("core-idle"),
      mpvGetProp("aid"),
      mpvGetProp("sid"),
      mpvGetProp("track-list"),
    ]);

    if (typeof pos === "number") mpv.state.position = pos;
    if (typeof dur === "number") mpv.state.duration = dur;
    if (typeof paused === "boolean") mpv.state.paused = paused;
    if (typeof vol === "number") mpv.state.volume = vol;
    if (typeof muted === "boolean") mpv.state.muted = muted;
    if (typeof speed === "number") mpv.state.speed = speed;
    mpv.state.buffering = Boolean(idle && !paused && (!dur || pos < 0.2));
    if (aid !== undefined) mpv.state.aid = aid;
    if (sid !== undefined) mpv.state.sid = sid;
    if (Array.isArray(tracks)) {
      mpv.state.tracks = tracks
        .filter((t) => t.type === "audio" || t.type === "sub")
        .map((t) => ({
          id: t.id,
          type: t.type,
          lang: t.lang || "",
          title: t.title || t.lang || `${t.type.toUpperCase()} #${t.id}`,
          selected: Boolean(t.selected),
        }));
    }

    if (hudWin && !hudWin.isDestroyed()) {
      hudWin.webContents.send("hud:state", mpv.state);
    }

    // Sync watch progress every ~5s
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
  if (videoWin && !videoWin.isDestroyed()) { videoWin.close(); videoWin = null; }
  const lastMeta = mpv.meta;
  mpv.meta = null;
  mpv.lastSyncedPos = -1;
  mpv.watchedReported = false;
  if (notifyMain && mainWin && !mainWin.isDestroyed()) {
    mainWin.webContents.send("anivio:player-event", { type: "closed", meta: lastMeta });
    mainWin.focus();
  }
}

async function openEmbeddedPlayer(payload) {
  await closeEmbeddedPlayer(false);
  if (!mainWin || mainWin.isDestroyed()) return { ok: false, error: "No window" };

  const bounds = mainWin.getContentBounds();
  videoWin = new BrowserWindow({
    x: bounds.x,
    y: bounds.y,
    width: bounds.width,
    height: bounds.height,
    frame: false,
    parent: mainWin,
    backgroundColor: "#000000",
    show: true,
    skipTaskbar: true,
    resizable: false,
    movable: false,
    hasShadow: false,
  });

  hudWin = new BrowserWindow({
    x: bounds.x,
    y: bounds.y,
    width: bounds.width,
    height: bounds.height,
    frame: false,
    transparent: true,
    parent: videoWin,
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

  await hudWin.loadFile(path.join(__dirname, "hud.html"));

  const wid = getHwndString(videoWin);
  const pipeName = `\\\\.\\pipe\\anivio-desktop-mpv-${crypto.randomBytes(4).toString("hex")}`;
  const mpvBin = findMpvBinary();
  const preset = String(payload.preset || "BALANCED").toUpperCase();
  const a4kOn = Boolean(payload.anime4kEnabled);

  const args = [
    `--wid=${wid}`,
    "--hwdec=auto-safe",
    "--profile=high-quality",
    "--keep-open=yes",
    "--osc=no",
    "--osd-level=0",
    "--force-window=yes",
    "--no-border",
    `--input-ipc-server=${pipeName}`,
    "--sub-auto=fuzzy",
    "--slang=eng,en,ara,ar",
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
  args.push(payload.streamUrl);

  mpv.meta = payload;
  mpv.pipe = pipeName;
  mpv.lastSyncedPos = -1;
  mpv.watchedReported = false;
  mpv.state = {
    position: Number(payload.startSeconds || 0),
    duration: 0,
    paused: false,
    volume: 100,
    muted: false,
    speed: Number(payload.playbackSpeed || 1),
    buffering: true,
    aid: null,
    sid: null,
    tracks: [],
    anime4kEnabled: a4kOn,
    anime4kPreset: preset,
  };

  mpv.proc = spawn(mpvBin, args, { windowsHide: false, stdio: "ignore" });
  mpv.proc.on("exit", () => {
    if (mpv.proc) closeEmbeddedPlayer(true);
  });

  hudWin.webContents.send("hud:init", {
    title: payload.title || "Anivio",
    subtitle: payload.subtitle || "",
    anime4kEnabled: a4kOn,
    anime4kPreset: preset,
    playbackSpeed: Number(payload.playbackSpeed || 1),
    skipIntervals: payload.skipIntervals || [],
    autoSkipIntro: Boolean(payload.autoSkipIntro),
    autoSkipOutro: Boolean(payload.autoSkipOutro),
    autoSkipRecap: Boolean(payload.autoSkipRecap),
    showNextAtOutro: payload.showNextAtOutro !== false,
    hasNext: Boolean(payload.hasNext),
  });
  hudWin.show();
  hudWin.focus();
  connectMpvIpc(pipeName);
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
    webPreferences: {
      preload: path.join(__dirname, "preload.js"),
      contextIsolation: true,
      nodeIntegration: false,
    },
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
ipcMain.handle("anivio:toggle-fullscreen", () => {
  if (!mainWin) return false;
  const next = !mainWin.isFullScreen();
  mainWin.setFullScreen(next);
  setTimeout(syncOverlayBounds, 80);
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
    case "setVolume":
      await mpvSend(["set_property", "volume", Math.max(0, Math.min(130, Number(args.volume || 100)))]);
      break;
    case "toggleMute":
      await mpvSend(["cycle", "mute"]);
      break;
    case "setSpeed":
      await mpvSend(["set_property", "speed", Number(args.speed || 1)]);
      break;
    case "setAudioTrack":
      await mpvSend(["set_property", "aid", args.id]);
      break;
    case "setSubTrack":
      await mpvSend(["set_property", "sid", args.id === null ? "no" : args.id]);
      break;
    case "setAnime4k": {
      const enabled = Boolean(args.enabled);
      const preset = String(args.preset || mpv.state.anime4kPreset || "BALANCED").toUpperCase();
      mpv.state.anime4kEnabled = enabled;
      mpv.state.anime4kPreset = preset;
      const shaderArg = enabled ? resolveShaderPaths(preset).join(";") : "";
      await mpvSend(["set_property", "glsl-shaders", shaderArg]);
      postJson("/api/settings", { anime4kEnabled: enabled, anime4kPreset: preset });
      break;
    }
    case "toggleFullscreen":
      if (mainWin) {
        mainWin.setFullScreen(!mainWin.isFullScreen());
        setTimeout(syncOverlayBounds, 80);
      }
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
