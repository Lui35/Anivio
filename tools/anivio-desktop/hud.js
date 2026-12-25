(() => {
  const $ = (s) => document.querySelector(s);
  const hud = $("#hud");
  const cmd = (c, a) => window.anivioHud.command(c, a);

  let initCfg = {
    skipIntervals: [],
    externalSubs: [],
    autoSyncSubs: false,
    autoSkipIntro: false,
    autoSkipOutro: false,
    autoSkipRecap: false,
    showNextAtOutro: true,
    hasNext: false,
    subScale: 1.0,
  };
  let lastState = { position: 0, duration: 0, paused: false, muted: false, volume: 100, subDelay: 0, subScale: 1.0, tracks: [], sid: null };
  let hideTimer = null;
  let dragging = false;
  let audioKey = "";
  let selectedExternalUrl = null;
  let currentSubDelay = 0;
  let subsOpen = false;
  const autoSkipped = new Set();

  function esc(s) {
    return String(s ?? "").replace(/[&<>"']/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" }[c]));
  }

  function fmt(sec) {
    const s = Math.max(0, Math.floor(sec || 0));
    const h = Math.floor(s / 3600);
    const m = Math.floor((s % 3600) / 60);
    const r = s % 60;
    return h > 0 ? `${h}:${String(m).padStart(2, "0")}:${String(r).padStart(2, "0")}` : `${m}:${String(r).padStart(2, "0")}`;
  }

  function wake() {
    hud.classList.remove("idle");
    clearTimeout(hideTimer);
    if (!lastState.paused && !subsOpen) {
      hideTimer = setTimeout(() => {
        if (!lastState.paused && !subsOpen) hud.classList.add("idle");
      }, 2600);
    }
  }

  function setSyncStatus(msg, isErr = false) {
    const el = $("#syncStatusTxt");
    if (!el) return;
    el.textContent = msg || "";
    el.classList.toggle("err", Boolean(isErr));
  }

  function renderSkipMarkers(dur) {
    if (!dur) return;
    $("#skipLayer").innerHTML = (initCfg.skipIntervals || []).map((iv) => {
      const left = Math.max(0, (iv.start / dur) * 100);
      const width = Math.max(0.4, ((iv.end - iv.start) / dur) * 100);
      return `<span class="skip-mark ${iv.type === "outro" ? "outro" : ""}" style="left:${left}%;width:${width}%"></span>`;
    }).join("");
  }

  function updateAudioTracks(tracks, aid) {
    const aud = tracks.filter((t) => t.type === "audio");
    const key = JSON.stringify(aud.map((t) => [t.id, t.title])) + `|${aid}`;
    if (key === audioKey) return;
    audioKey = key;
    $("#audioSelect").innerHTML = aud.length
      ? aud.map((t) => `<option value="${t.id}" ${t.id === aid ? "selected" : ""}>Audio: ${esc(t.title)}</option>`).join("")
      : `<option>Audio: Auto</option>`;
  }

  function renderSubsList() {
    const embedded = (lastState.tracks || []).filter((t) => t.type === "sub");
    const ext = initCfg.externalSubs || [];
    const curSid = lastState.sid;

    let html = `<button class="sub-opt ${!curSid || curSid === false ? "active" : ""}" data-emb-sub="no"><span>Off</span><span class="sub-tag">None</span></button>`;

    if (embedded.length) {
      html += `<div class="subs-group-lbl">Embedded Tracks (${embedded.length})</div>`;
      html += embedded.map((t) => `
        <button class="sub-opt ${t.id === curSid ? "active" : ""}" data-emb-sub="${t.id}">
          <span>${esc(t.title)}</span>
          <span class="sub-tag">${esc(t.lang || "EMB")}</span>
        </button>
      `).join("");
    }

    if (ext.length) {
      html += `<div class="subs-group-lbl">Add-on Subtitles (${ext.length})</div>`;
      html += ext.map((s, idx) => `
        <button class="sub-opt ${selectedExternalUrl === s.url ? "active" : ""}" data-ext-sub="${idx}">
          <span>${esc(s.label)}</span>
          <span class="sub-tag">${esc(s.lang || s.addonName || "ADDON")}</span>
        </button>
      `).join("");
    } else {
      html += `<div class="subs-group-lbl">Add-on Subtitles</div><div style="padding:8px 10px;font-size:12px;color:#969ca3">No external subtitles returned for this episode.</div>`;
    }

    const host = $("#subsList");
    host.innerHTML = html;

    host.querySelectorAll("[data-emb-sub]").forEach((btn) => {
      btn.onclick = () => {
        selectedExternalUrl = null;
        setSyncStatus("");
        const v = btn.dataset.embSub;
        cmd("setSubTrack", { id: v === "no" ? null : Number(v) });
        renderSubsList();
      };
    });

    host.querySelectorAll("[data-ext-sub]").forEach((btn) => {
      btn.onclick = async () => {
        const sub = ext[Number(btn.dataset.extSub)];
        if (!sub) return;
        selectedExternalUrl = sub.url;
        setSyncStatus(initCfg.autoSyncSubs ? "Loading & auto-syncing…" : "Loading subtitle…");
        renderSubsList();
        const res = await cmd("addExternalSub", {
          url: sub.url,
          title: sub.label,
          lang: sub.lang || "eng",
          autoSync: Boolean(initCfg.autoSyncSubs),
        });
        if (!res?.ok) {
          setSyncStatus(res?.error || "Failed to load subtitle.", true);
        } else if (res.synced) {
          currentSubDelay = res.offsetSec;
          $("#subDelayVal").textContent = `${currentSubDelay >= 0 ? "+" : ""}${currentSubDelay.toFixed(1)}s`;
          setSyncStatus(`✓ Auto synced (${currentSubDelay >= 0 ? "+" : ""}${currentSubDelay.toFixed(2)}s)`);
        } else if (initCfg.autoSyncSubs && res.error) {
          setSyncStatus(`Loaded · ${res.error}`, true);
        } else {
          setSyncStatus("Loaded subtitle.");
        }
      };
    });

    $("#autoSyncBtn").disabled = !selectedExternalUrl;
  }

  function toggleSubsPanel(force) {
    subsOpen = typeof force === "boolean" ? force : !subsOpen;
    $("#subsPanel").classList.toggle("hidden", !subsOpen);
    if (subsOpen) {
      renderSubsList();
      wake();
    } else {
      wake();
    }
  }

  window.anivioHud.onInit((cfg) => {
    initCfg = { ...initCfg, ...cfg };
    autoSkipped.clear();
    selectedExternalUrl = null;
    currentSubDelay = 0;
    subsOpen = false;
    $("#subsPanel").classList.add("hidden");
    setSyncStatus("");
    $("#hudTitle").textContent = cfg.title || "Anivio";
    $("#hudSub").textContent = cfg.subtitle || "";
    $("#a4kSelect").value = cfg.anime4kEnabled ? (cfg.anime4kPreset || "BALANCED") : "OFF";
    $("#speedSelect").value = String(cfg.playbackSpeed || 1);
    if (typeof cfg.volume === "number") $("#volRange").value = String(cfg.volume);
    if (typeof cfg.subScale === "number") {
      $("#subScaleRange").value = String(cfg.subScale);
      $("#subScaleVal").textContent = `${cfg.subScale.toFixed(1)}×`;
    }
    $("#subDelayVal").textContent = "0.0s";
    $("#muteBtn").textContent = cfg.muted ? "🔇" : "🔊";
    $("#nextBtn").classList.toggle("hidden", !cfg.hasNext);
    wake();
  });

  window.anivioHud.onState((st) => {
    lastState = st;
    if (st.syncStatus) setSyncStatus(st.syncStatus);
    $("#bufferWrap").classList.toggle("hidden", !st.buffering);
    $("#playBtn").textContent = st.paused ? "▶" : "❚❚";
    $("#muteBtn").textContent = st.muted ? "🔇" : "🔊";
    if (typeof st.volume === "number" && document.activeElement !== $("#volRange")) {
      $("#volRange").value = String(st.volume);
    }
    if (typeof st.subDelay === "number") {
      currentSubDelay = st.subDelay;
      $("#subDelayVal").textContent = `${currentSubDelay >= 0 ? "+" : ""}${currentSubDelay.toFixed(1)}s`;
    }
    if (!dragging && st.duration > 0) {
      $("#timeTxt").textContent = `${fmt(st.position)} / ${fmt(st.duration)}`;
      $("#playedBar").style.width = `${Math.min(100, (st.position / st.duration) * 100)}%`;
      $("#scrubber").value = Math.round((st.position / st.duration) * 1000);
      renderSkipMarkers(st.duration);
    }
    updateAudioTracks(st.tracks || [], st.aid);
    if (subsOpen) renderSubsList();

    const cur = st.position || 0;
    const dur = st.duration || 0;
    const active = (initCfg.skipIntervals || []).find((iv) => cur >= iv.start && cur < iv.end - 1);
    const skipBtn = $("#skipBtn");
    const nextFloat = $("#nextFloatBtn");
    if (active) {
      const k = `${active.type}:${Math.round(active.start)}`;
      const auto =
        (active.type === "intro" && initCfg.autoSkipIntro) ||
        (active.type === "outro" && initCfg.autoSkipOutro) ||
        (active.type === "recap" && initCfg.autoSkipRecap);
      if (auto && !autoSkipped.has(k)) {
        autoSkipped.add(k);
        cmd("seek", { seconds: active.end });
        return;
      }
      $("#skipLbl").textContent = active.type === "intro" ? "Skip Intro" : (active.type === "outro" ? "Skip Outro" : "Skip Recap");
      $("#skipProv").textContent = active.provider || "";
      skipBtn.onclick = () => cmd("seek", { seconds: active.end });
      skipBtn.classList.remove("hidden");
      nextFloat.classList.toggle("hidden", !(initCfg.hasNext && initCfg.showNextAtOutro && active.type === "outro"));
    } else {
      skipBtn.classList.add("hidden");
      nextFloat.classList.toggle("hidden", !(initCfg.hasNext && initCfg.showNextAtOutro && dur > 60 && cur >= dur - 25));
    }
  });

  // UI listeners
  hud.addEventListener("mousemove", wake);
  hud.addEventListener("mousedown", (e) => {
    wake();
    if (e.target === hud) {
      if (subsOpen) toggleSubsPanel(false);
      else cmd("togglePause");
    }
  });
  hud.addEventListener("dblclick", (e) => {
    if (e.target === hud) cmd("toggleFullscreen");
  });

  $("#closeBtn").onclick = () => cmd("close");
  $("#playBtn").onclick = () => cmd("togglePause");
  $("#back10").onclick = () => cmd("seekBy", { seconds: -10 });
  $("#fwd10").onclick = () => cmd("seekBy", { seconds: 10 });
  $("#muteBtn").onclick = () => cmd("toggleMute");
  $("#volRange").oninput = (e) => {
    const vol = Number(e.target.value);
    $("#muteBtn").textContent = vol === 0 ? "🔇" : "🔊";
    cmd("setVolume", { volume: vol });
  };
  $("#fsBtn").onclick = () => cmd("toggleFullscreen");
  $("#watchedBtn").onclick = () => cmd("markWatched");
  $("#nextBtn").onclick = () => cmd("nextEpisode");
  $("#nextFloatBtn").onclick = () => cmd("nextEpisode");
  $("#speedSelect").onchange = (e) => cmd("setSpeed", { speed: Number(e.target.value) });
  $("#audioSelect").onchange = (e) => cmd("setAudioTrack", { id: Number(e.target.value) });
  $("#a4kSelect").onchange = (e) => {
    const val = e.target.value;
    cmd("setAnime4k", { enabled: val !== "OFF", preset: val === "OFF" ? "BALANCED" : val });
  };

  // Subtitles & Auto-Sync listeners
  $("#subsToggleBtn").onclick = () => toggleSubsPanel();
  $("#subsCloseBtn").onclick = () => toggleSubsPanel(false);
  document.querySelectorAll("[data-delay]").forEach((btn) => {
    btn.onclick = () => {
      currentSubDelay = Math.round((currentSubDelay + Number(btn.dataset.delay)) * 100) / 100;
      $("#subDelayVal").textContent = `${currentSubDelay >= 0 ? "+" : ""}${currentSubDelay.toFixed(1)}s`;
      cmd("setSubDelay", { seconds: currentSubDelay });
    };
  });
  $("#subDelayReset").onclick = () => {
    currentSubDelay = 0;
    $("#subDelayVal").textContent = "0.0s";
    cmd("setSubDelay", { seconds: 0 });
  };
  $("#subScaleRange").oninput = (e) => {
    const sc = Number(e.target.value);
    $("#subScaleVal").textContent = `${sc.toFixed(1)}×`;
    cmd("setSubScale", { scale: sc });
  };
  $("#autoSyncBtn").onclick = async () => {
    if (!selectedExternalUrl) return setSyncStatus("Pick an add-on subtitle first.", true);
    $("#autoSyncBtn").disabled = true;
    setSyncStatus("Analyzing embedded track with FFmpeg…");
    const res = await cmd("autoSyncSub", { url: selectedExternalUrl });
    $("#autoSyncBtn").disabled = false;
    if (res?.ok) {
      currentSubDelay = res.offsetSec;
      $("#subDelayVal").textContent = `${currentSubDelay >= 0 ? "+" : ""}${currentSubDelay.toFixed(1)}s`;
      setSyncStatus(`✓ Auto synced (${currentSubDelay >= 0 ? "+" : ""}${currentSubDelay.toFixed(2)}s · ${Math.round((res.confidence || 0) * 100)}%)`);
    } else {
      setSyncStatus(res?.error || "Auto sync could not find a confident match.", true);
    }
  };

  const sc = $("#scrubber");
  sc.addEventListener("pointerdown", () => { dragging = true; });
  sc.addEventListener("pointerup", () => {
    dragging = false;
    if (lastState.duration > 0) {
      cmd("seek", { seconds: (Number(sc.value) / 1000) * lastState.duration });
    }
  });
  sc.addEventListener("input", () => {
    if (lastState.duration > 0) {
      const sec = (Number(sc.value) / 1000) * lastState.duration;
      $("#playedBar").style.width = `${(Number(sc.value) / 1000) * 100}%`;
      $("#timeTxt").textContent = `${fmt(sec)} / ${fmt(lastState.duration)}`;
    }
  });

  document.addEventListener("keydown", (e) => {
    if (e.target.tagName === "SELECT") return;
    wake();
    if (e.key === "Escape") {
      if (subsOpen) toggleSubsPanel(false);
      else cmd("close");
    } else if (e.key === "F11") { e.preventDefault(); cmd("toggleFullscreen"); }
    else if (e.key === " ") { e.preventDefault(); cmd("togglePause"); }
    else if (e.key === "ArrowRight") cmd("seekBy", { seconds: 10 });
    else if (e.key === "ArrowLeft") cmd("seekBy", { seconds: -10 });
    else if (e.key.toLowerCase() === "f") cmd("toggleFullscreen");
    else if (e.key.toLowerCase() === "m") cmd("toggleMute");
    else if (e.key.toLowerCase() === "c") toggleSubsPanel();
    else if (e.key.toLowerCase() === "n" && initCfg.hasNext) cmd("nextEpisode");
  });
})();
