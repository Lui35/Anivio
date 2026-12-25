(() => {
  const $ = (s) => document.querySelector(s);
  const hud = $("#hud");
  const cmd = (c, a) => window.anivioHud.command(c, a);

  const A4K_MODES = ["OFF", "FAST", "BALANCED", "HIGH", "ULTRA"];
  const SPEEDS = [0.75, 1, 1.25, 1.5, 2];
  const ASPECTS = ["fit", "zoom", "stretch"];

  let initCfg = {
    skipIntervals: [],
    externalSubs: [],
    autoSyncSubs: false,
    autoSkipIntro: false,
    autoSkipOutro: false,
    autoSkipRecap: false,
    showNextAtOutro: true,
    hasNext: false,
    anime4kEnabled: true,
    anime4kPreset: "BALANCED",
    playbackSpeed: 1,
    subScale: 1.0,
  };
  let lastState = { position: 0, duration: 0, paused: false, muted: false, volume: 100, subDelay: 0, tracks: [], sid: null, aid: null };
  let hideTimer = null;
  let dragging = false;
  let selectedExternalUrl = null;
  let syncedUrl = null;
  let currentSubDelay = 0;
  let activeModal = null; // "subs" | "audio" | null
  let activeLangFilter = "ALL";
  let showRemaining = false;
  let aspectIdx = 0;
  let a4kMode = "BALANCED";
  let speedIdx = 1;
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
    if (!lastState.paused && !activeModal) {
      hideTimer = setTimeout(() => {
        if (!lastState.paused && !activeModal) hud.classList.add("idle");
      }, 2600);
    }
  }

  function setSyncMsg(msg, isErr = false) {
    for (const id of ["#syncStatusTxt", "#syncStatusStyle"]) {
      const el = $(id);
      if (el) { el.textContent = msg || ""; el.classList.toggle("err", Boolean(isErr)); }
    }
  }

  function updateA4kButton() {
    const btn = $("#a4kCycleBtn");
    $("#a4kLbl").textContent = a4kMode === "OFF" ? "Anime4K Off" : a4kMode;
    btn.classList.toggle("off", a4kMode === "OFF");
  }

  function renderSkipMarkers(dur) {
    if (!dur) return;
    $("#skipLayer").innerHTML = (initCfg.skipIntervals || []).map((iv) => {
      const left = Math.max(0, (iv.start / dur) * 100);
      const width = Math.max(0.4, ((iv.end - iv.start) / dur) * 100);
      return `<span class="skip-mark ${iv.type === "outro" ? "outro" : ""}" style="left:${left}%;width:${width}%"></span>`;
    }).join("");
  }

  function openModal(which) {
    activeModal = which;
    $("#subsBackdrop").classList.toggle("hidden", which !== "subs");
    $("#audioBackdrop").classList.toggle("hidden", which !== "audio");
    if (which === "subs") renderSubsModal();
    if (which === "audio") renderAudioModal();
    wake();
  }

  function renderSubsModal() {
    const embedded = (lastState.tracks || []).filter((t) => t.type === "sub");
    const ext = initCfg.externalSubs || [];
    const curSid = lastState.sid;

    // Collect language filter chips like mobile SubtitleModal.kt
    const langs = [...new Set([
      ...embedded.map((t) => (t.lang || "und").toLowerCase()),
      ...ext.map((s) => (s.lang || "und").toLowerCase()),
    ])].filter(Boolean);
    $("#subLangChips").innerHTML = [`<button class="chip-btn ${activeLangFilter === "ALL" ? "active" : ""}" data-lang="ALL">All</button>`]
      .concat(langs.map((l) => `<button class="chip-btn ${activeLangFilter === l ? "active" : ""}" data-lang="${esc(l)}">${esc(l.toUpperCase())}</button>`))
      .join("");
    $("#subLangChips").querySelectorAll("[data-lang]").forEach((b) => {
      b.onclick = () => { activeLangFilter = b.dataset.lang; renderSubsModal(); };
    });

    const matchLang = (l) => activeLangFilter === "ALL" || String(l || "und").toLowerCase() === activeLangFilter;
    const fEmb = embedded.filter((t) => matchLang(t.lang));
    const fExt = ext.filter((s) => matchLang(s.lang));

    let html = `<button class="sub-opt ${!curSid || curSid === false ? "active" : ""}" data-emb-sub="no"><span>None</span><span class="sub-badges"><span class="sub-tag">Off</span></span></button>`;

    if (fEmb.length) {
      html += `<div class="subs-group-lbl">Built-in</div>`;
      html += fEmb.map((t) => `
        <button class="sub-opt ${t.id === curSid && !selectedExternalUrl ? "active" : ""}" data-emb-sub="${t.id}">
          <span>${esc(t.title)}</span>
          <span class="sub-badges"><span class="sub-tag">${esc(t.lang || "EMB")}</span>${t.id === curSid && !selectedExternalUrl ? "✓" : ""}</span>
        </button>
      `).join("");
    }

    if (fExt.length) {
      html += `<div class="subs-group-lbl">Add-ons</div>`;
      html += fExt.map((s) => {
        const idx = ext.indexOf(s);
        const sel = selectedExternalUrl === s.url;
        return `
          <button class="sub-opt ${sel ? "active" : ""}" data-ext-sub="${idx}">
            <span>${esc(s.label)}</span>
            <span class="sub-badges">
              ${sel && syncedUrl === s.url ? `<span class="synced-chip">Auto synced</span>` : ""}
              <span class="sub-tag">${esc(s.lang || "ADDON")}</span>
              ${sel ? "✓" : ""}
            </span>
          </button>
        `;
      }).join("");
    }

    const host = $("#subsList");
    host.innerHTML = html;

    host.querySelectorAll("[data-emb-sub]").forEach((btn) => {
      btn.onclick = () => {
        selectedExternalUrl = null;
        syncedUrl = null;
        setSyncMsg("");
        cmd("setSubTrack", { id: btn.dataset.embSub === "no" ? null : Number(btn.dataset.embSub) });
        renderSubsModal();
      };
    });

    host.querySelectorAll("[data-ext-sub]").forEach((btn) => {
      btn.onclick = async () => {
        const sub = ext[Number(btn.dataset.extSub)];
        if (!sub) return;
        selectedExternalUrl = sub.url;
        syncedUrl = null;
        setSyncMsg(initCfg.autoSyncSubs ? "Loading & auto-syncing…" : "Loading subtitle…");
        renderSubsModal();
        const res = await cmd("addExternalSub", {
          url: sub.url,
          title: sub.label,
          lang: sub.lang || "eng",
          autoSync: Boolean(initCfg.autoSyncSubs),
        });
        if (!res?.ok) {
          setSyncMsg(res?.error || "Failed to load subtitle.", true);
        } else if (res.synced) {
          syncedUrl = sub.url;
          currentSubDelay = res.offsetSec;
          $("#subDelayVal").textContent = `${currentSubDelay >= 0 ? "+" : ""}${currentSubDelay.toFixed(1)}s`;
          setSyncMsg(`✓ Auto synced (${currentSubDelay >= 0 ? "+" : ""}${currentSubDelay.toFixed(2)}s)`);
        } else if (initCfg.autoSyncSubs && res.error) {
          setSyncMsg(`Loaded · ${res.error}`, true);
        } else {
          setSyncMsg("");
        }
        renderSubsModal();
      };
    });

    $("#autoSyncBtn").disabled = !selectedExternalUrl;
  }

  function renderAudioModal() {
    const aud = (lastState.tracks || []).filter((t) => t.type === "audio");
    const host = $("#audioList");
    host.innerHTML = aud.length
      ? aud.map((t) => `
          <button class="sub-opt ${t.id === lastState.aid ? "active" : ""}" data-aud="${t.id}">
            <span>${esc(t.title)}</span>
            <span class="sub-badges"><span class="sub-tag">${esc(t.lang || "AUD")}</span>${t.id === lastState.aid ? "✓" : ""}</span>
          </button>
        `).join("")
      : `<div style="padding:14px;color:#969ca3;font-size:13px">Loading audio tracks…</div>`;
    host.querySelectorAll("[data-aud]").forEach((btn) => {
      btn.onclick = () => { cmd("setAudioTrack", { id: Number(btn.dataset.aud) }); openModal(null); };
    });
  }

  window.anivioHud.onInit((cfg) => {
    initCfg = { ...initCfg, ...cfg };
    autoSkipped.clear();
    selectedExternalUrl = null;
    syncedUrl = null;
    currentSubDelay = 0;
    activeLangFilter = "ALL";
    openModal(null);
    setSyncMsg("");
    $("#hudTitle").textContent = cfg.title || "Anivio";
    $("#hudSub").textContent = cfg.subtitle || "";
    a4kMode = cfg.anime4kEnabled ? (cfg.anime4kPreset || "BALANCED") : "OFF";
    updateA4kButton();
    const sp = Number(cfg.playbackSpeed || 1);
    speedIdx = Math.max(0, SPEEDS.indexOf(sp));
    $("#speedBtn").textContent = `${sp}×`;
    if (typeof cfg.volume === "number") $("#volRange").value = String(cfg.volume);
    if (typeof cfg.subScale === "number") {
      $("#subScaleRange").value = String(cfg.subScale);
      $("#subScaleVal").textContent = `${cfg.subScale.toFixed(1)}×`;
    }
    $("#subDelayVal").textContent = "0.0s";
    $("#nextBtn").classList.toggle("hidden", !cfg.hasNext);
    wake();
  });

  window.anivioHud.onState((st) => {
    lastState = st;
    $("#bufferWrap").classList.toggle("hidden", !st.buffering);
    $("#playPauseIcon").src = st.paused ? "icons/ic_player_play.svg" : "icons/ic_player_pause.svg";
    if (typeof st.volume === "number" && document.activeElement !== $("#volRange")) {
      $("#volRange").value = String(st.volume);
    }
    if (typeof st.subDelay === "number") {
      currentSubDelay = st.subDelay;
      $("#subDelayVal").textContent = `${currentSubDelay >= 0 ? "+" : ""}${currentSubDelay.toFixed(1)}s`;
    }
    if (!dragging && st.duration > 0) {
      const pct = Math.min(100, (st.position / st.duration) * 100);
      $("#playedBar").style.width = `${pct}%`;
      $("#scrubThumb").style.left = `${pct}%`;
      $("#scrubber").value = Math.round((st.position / st.duration) * 1000);
      $("#timeTxt").textContent = showRemaining
        ? `-${fmt(st.duration - st.position)}`
        : `${fmt(st.position)} / ${fmt(st.duration)}`;
      renderSkipMarkers(st.duration);
    }
    if (activeModal === "subs") renderSubsModal();
    if (activeModal === "audio") renderAudioModal();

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

  // Listeners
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
  $("#volRange").oninput = (e) => cmd("setVolume", { volume: Number(e.target.value) });
  $("#fsBtn").onclick = () => cmd("toggleFullscreen");
  $("#timeTxt").onclick = () => { showRemaining = !showRemaining; };
  $("#watchedBtn").onclick = () => cmd("markWatched");
  $("#nextBtn").onclick = () => cmd("nextEpisode");
  $("#nextFloatBtn").onclick = () => cmd("nextEpisode");
  $("#aspectBtn").onclick = () => {
    aspectIdx = (aspectIdx + 1) % ASPECTS.length;
    cmd("setAspect", { mode: ASPECTS[aspectIdx] });
  };
  $("#a4kCycleBtn").onclick = () => {
    const idx = (A4K_MODES.indexOf(a4kMode) + 1) % A4K_MODES.length;
    a4kMode = A4K_MODES[idx];
    updateA4kButton();
    cmd("setAnime4k", { enabled: a4kMode !== "OFF", preset: a4kMode === "OFF" ? "BALANCED" : a4kMode });
  };
  $("#speedBtn").onclick = () => {
    speedIdx = (speedIdx + 1) % SPEEDS.length;
    const sp = SPEEDS[speedIdx];
    $("#speedBtn").textContent = `${sp}×`;
    cmd("setSpeed", { speed: sp });
  };

  $("#subsToggleBtn").onclick = () => openModal(activeModal === "subs" ? null : "subs");
  $("#audioToggleBtn").onclick = () => openModal(activeModal === "audio" ? null : "audio");
  $("#subsCloseBtn").onclick = () => openModal(null);
  $("#audioCloseBtn").onclick = () => openModal(null);
  $("#subsBackdrop").onclick = (e) => { if (e.target === $("#subsBackdrop")) openModal(null); };
  $("#audioBackdrop").onclick = (e) => { if (e.target === $("#audioBackdrop")) openModal(null); };

  document.querySelectorAll("[data-sub-tab]").forEach((t) => {
    t.onclick = () => {
      document.querySelectorAll("[data-sub-tab]").forEach((x) => x.classList.toggle("active", x === t));
      $("#subTabTracks").classList.toggle("hidden", t.dataset.subTab !== "tracks");
      $("#subTabStyle").classList.toggle("hidden", t.dataset.subTab !== "style");
    };
  });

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
    if (!selectedExternalUrl) return setSyncMsg("Pick an add-on subtitle first.", true);
    $("#autoSyncBtn").disabled = true;
    setSyncMsg("Analyzing embedded track with FFmpeg…");
    const res = await cmd("autoSyncSub", { url: selectedExternalUrl });
    $("#autoSyncBtn").disabled = false;
    if (res?.ok) {
      syncedUrl = selectedExternalUrl;
      currentSubDelay = res.offsetSec;
      $("#subDelayVal").textContent = `${currentSubDelay >= 0 ? "+" : ""}${currentSubDelay.toFixed(1)}s`;
      setSyncMsg(`✓ Auto synced (${currentSubDelay >= 0 ? "+" : ""}${currentSubDelay.toFixed(2)}s · ${Math.round((res.confidence || 0) * 100)}%)`);
      renderSubsModal();
    } else {
      setSyncMsg(res?.error || "Could not find a confident match.", true);
    }
  };

  const sc = $("#scrubber");
  sc.addEventListener("pointerdown", () => { dragging = true; });
  sc.addEventListener("pointerup", () => {
    dragging = false;
    if (lastState.duration > 0) cmd("seek", { seconds: (Number(sc.value) / 1000) * lastState.duration });
  });
  sc.addEventListener("input", () => {
    if (lastState.duration > 0) {
      const pct = Number(sc.value) / 10;
      const sec = (Number(sc.value) / 1000) * lastState.duration;
      $("#playedBar").style.width = `${pct}%`;
      $("#scrubThumb").style.left = `${pct}%`;
      $("#timeTxt").textContent = showRemaining ? `-${fmt(lastState.duration - sec)}` : `${fmt(sec)} / ${fmt(lastState.duration)}`;
    }
  });

  document.addEventListener("keydown", (e) => {
    wake();
    if (e.key === "Escape") {
      if (activeModal) openModal(null);
      else cmd("close");
    } else if (e.key === "F11") { e.preventDefault(); cmd("toggleFullscreen"); }
    else if (e.key === " ") { e.preventDefault(); cmd("togglePause"); }
    else if (e.key === "ArrowRight") cmd("seekBy", { seconds: 10 });
    else if (e.key === "ArrowLeft") cmd("seekBy", { seconds: -10 });
    else if (e.key.toLowerCase() === "f") cmd("toggleFullscreen");
    else if (e.key.toLowerCase() === "m") cmd("toggleMute");
    else if (e.key.toLowerCase() === "c") openModal(activeModal === "subs" ? null : "subs");
    else if (e.key.toLowerCase() === "n" && initCfg.hasNext) cmd("nextEpisode");
  });
})();
