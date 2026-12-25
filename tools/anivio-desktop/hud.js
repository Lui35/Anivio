(() => {
  const $ = (s) => document.querySelector(s);
  const hud = $("#hud");
  const cmd = (c, a) => window.anivioHud.command(c, a);

  let initCfg = { skipIntervals: [], autoSkipIntro: false, autoSkipOutro: false, autoSkipRecap: false, showNextAtOutro: true, hasNext: false };
  let lastState = { position: 0, duration: 0, paused: false, muted: false, volume: 100 };
  let hideTimer = null;
  let dragging = false;
  let tracksKey = "";
  const autoSkipped = new Set();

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
    if (!lastState.paused) {
      hideTimer = setTimeout(() => {
        if (!lastState.paused) hud.classList.add("idle");
      }, 2600);
    }
  }

  function renderSkipMarkers(dur) {
    if (!dur) return;
    $("#skipLayer").innerHTML = (initCfg.skipIntervals || []).map((iv) => {
      const left = Math.max(0, (iv.start / dur) * 100);
      const width = Math.max(0.4, ((iv.end - iv.start) / dur) * 100);
      return `<span class="skip-mark ${iv.type === "outro" ? "outro" : ""}" style="left:${left}%;width:${width}%"></span>`;
    }).join("");
  }

  function updateTracks(tracks, aid, sid) {
    const key = JSON.stringify(tracks.map((t) => [t.type, t.id, t.title])) + `|${aid}|${sid}`;
    if (key === tracksKey) return;
    tracksKey = key;

    const aud = tracks.filter((t) => t.type === "audio");
    const sub = tracks.filter((t) => t.type === "sub");
    $("#audioSelect").innerHTML = aud.length
      ? aud.map((t) => `<option value="${t.id}" ${t.id === aid ? "selected" : ""}>Audio: ${t.title}</option>`).join("")
      : `<option>Audio: Auto</option>`;
    $("#subSelect").innerHTML =
      `<option value="no" ${!sid || sid === false ? "selected" : ""}>Subs: Off</option>` +
      sub.map((t) => `<option value="${t.id}" ${t.id === sid ? "selected" : ""}>Sub: ${t.title}</option>`).join("");
  }

  window.anivioHud.onInit((cfg) => {
    initCfg = { ...initCfg, ...cfg };
    autoSkipped.clear();
    $("#hudTitle").textContent = cfg.title || "Anivio";
    $("#hudSub").textContent = cfg.subtitle || "";
    $("#a4kSelect").value = cfg.anime4kEnabled ? (cfg.anime4kPreset || "BALANCED") : "OFF";
    $("#speedSelect").value = String(cfg.playbackSpeed || 1);
    if (typeof cfg.volume === "number") $("#volRange").value = String(cfg.volume);
    $("#muteBtn").textContent = cfg.muted ? "🔇" : "🔊";
    $("#nextBtn").classList.toggle("hidden", !cfg.hasNext);
    wake();
  });

  window.anivioHud.onState((st) => {
    lastState = st;
    $("#bufferWrap").classList.toggle("hidden", !st.buffering);
    $("#playBtn").textContent = st.paused ? "▶" : "❚❚";
    $("#muteBtn").textContent = st.muted ? "🔇" : "🔊";
    if (typeof st.volume === "number" && document.activeElement !== $("#volRange")) {
      $("#volRange").value = String(st.volume);
    }
    if (!dragging && st.duration > 0) {
      $("#timeTxt").textContent = `${fmt(st.position)} / ${fmt(st.duration)}`;
      $("#playedBar").style.width = `${Math.min(100, (st.position / st.duration) * 100)}%`;
      $("#scrubber").value = Math.round((st.position / st.duration) * 1000);
      renderSkipMarkers(st.duration);
    }
    updateTracks(st.tracks || [], st.aid, st.sid);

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
    if (e.target === hud) cmd("togglePause");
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
  $("#subSelect").onchange = (e) => cmd("setSubTrack", { id: e.target.value === "no" ? null : Number(e.target.value) });
  $("#a4kSelect").onchange = (e) => {
    const val = e.target.value;
    cmd("setAnime4k", { enabled: val !== "OFF", preset: val === "OFF" ? "BALANCED" : val });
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
    if (e.key === "Escape") cmd("close");
    else if (e.key === "F11") { e.preventDefault(); cmd("toggleFullscreen"); }
    else if (e.key === " ") { e.preventDefault(); cmd("togglePause"); }
    else if (e.key === "ArrowRight") cmd("seekBy", { seconds: 10 });
    else if (e.key === "ArrowLeft") cmd("seekBy", { seconds: -10 });
    else if (e.key.toLowerCase() === "f") cmd("toggleFullscreen");
    else if (e.key.toLowerCase() === "m") cmd("toggleMute");
    else if (e.key.toLowerCase() === "n" && initCfg.hasNext) cmd("nextEpisode");
  });
})();
