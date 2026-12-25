(() => {
  const $ = (s) => document.querySelector(s);
  const hud = $("#hud");
  const cmd = (c, a) => window.anivioHud.command(c, a);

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
    playbackSpeed: 1,
    subStyle: {
      font: "Inter", fontSize: 52, bold: false, color: "#FFFFFF",
      bgEnabled: false, bgColor: "#000000", bgOpacity: 0.65,
      outlineColor: "#000000", outlineWidth: 2.5, shadowOffset: 1.5, marginY: 42,
    },
  };
  let lastState = { position: 0, duration: 0, paused: false, muted: false, volume: 100, subDelay: 0, tracks: [], sid: null, aid: null };
  let hideTimer = null;
  let dragging = false;
  let selectedExternalUrl = null;
  let syncedUrl = null;
  let currentSubDelay = 0;
  let subsOpen = false;
  let audioOpen = false;
  let selectedLang = null;
  let showRemaining = false;
  let aspectIdx = 0;
  let speedIdx = 1;
  const autoSkipped = new Set();

  function esc(s) {
    return String(s ?? "").replace(/[&<>"']/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" }[c]));
  }

  function langName(raw) {
    const s = String(raw || "").trim();
    const m = {
      en: "English", eng: "English", english: "English",
      ar: "Arabic", ara: "Arabic", arabic: "Arabic",
      ja: "Japanese", jpn: "Japanese", japanese: "Japanese",
      es: "Spanish", spa: "Spanish",
      fr: "French", fre: "French", fra: "French",
      de: "German", ger: "German", deu: "German",
      pt: "Portuguese", por: "Portuguese", pob: "Portuguese (BR)",
      it: "Italian", ita: "Italian", ru: "Russian", rus: "Russian",
      ko: "Korean", kor: "Korean", tr: "Turkish", tur: "Turkish",
    };
    return m[s.toLowerCase()] || (s || "Other");
  }

  function fmt(sec) {
    const s = Math.max(0, Math.floor(sec || 0));
    const h = Math.floor(s / 3600), m = Math.floor((s % 3600) / 60), r = s % 60;
    return h > 0 ? `${h}:${String(m).padStart(2, "0")}:${String(r).padStart(2, "0")}` : `${m}:${String(r).padStart(2, "0")}`;
  }

  function wake() {
    hud.classList.remove("idle");
    clearTimeout(hideTimer);
    if (!lastState.paused && !subsOpen && !audioOpen) {
      hideTimer = setTimeout(() => {
        if (!lastState.paused && !subsOpen && !audioOpen) hud.classList.add("idle");
      }, 2600);
    }
  }

  function setSyncMsg(msg, isErr = false) {
    for (const id of ["#syncStatusTxt", "#syncStatusStyle"]) {
      const el = $(id);
      if (el) { el.textContent = msg || ""; el.classList.toggle("err", Boolean(isErr)); }
    }
  }

  function syncStyleControls(st) {
    if (!st) return;
    $("#stFont").value = st.font || "Inter";
    $("#stColor").value = st.color || "#ffffff";
    $("#stFontSize").value = String(st.fontSize || 52);
    $("#stFontSizeVal").textContent = String(st.fontSize || 52);
    $("#stBold").checked = Boolean(st.bold);
    $("#stBgEnabled").checked = Boolean(st.bgEnabled);
    $("#stBgColor").value = st.bgColor || "#000000";
    $("#stBgOpacity").value = String(st.bgOpacity ?? 0.65);
    $("#stBgOpacityVal").textContent = `${Math.round((st.bgOpacity ?? 0.65) * 100)}%`;
    $("#stOutlineColor").value = st.outlineColor || "#000000";
    $("#stOutlineWidth").value = String(st.outlineWidth ?? 2.5);
    $("#stOutlineWidthVal").textContent = String(st.outlineWidth ?? 2.5);
    $("#stShadow").value = String(st.shadowOffset ?? 1.5);
    $("#stShadowVal").textContent = String(st.shadowOffset ?? 1.5);
    $("#stMarginY").value = String(st.marginY ?? 42);
    $("#stMarginYVal").textContent = String(st.marginY ?? 42);
  }

  function pushStylePatch(patch) {
    initCfg.subStyle = { ...initCfg.subStyle, ...patch };
    syncStyleControls(initCfg.subStyle);
    cmd("setSubStyle", { style: patch });
  }

  function renderSkipMarkers(dur) {
    if (!dur) return;
    $("#skipLayer").innerHTML = (initCfg.skipIntervals || []).map((iv) => {
      const left = Math.max(0, (iv.start / dur) * 100);
      const width = Math.max(0.4, ((iv.end - iv.start) / dur) * 100);
      return `<span class="skip-mark ${iv.type === "outro" ? "outro" : ""}" style="left:${left}%;width:${width}%"></span>`;
    }).join("");
  }

  function setAudioOpen(open) {
    audioOpen = open;
    $("#audioDropdown").classList.toggle("hidden", !audioOpen);
    if (audioOpen) renderAudioDropdown();
    wake();
  }

  function renderAudioDropdown() {
    const aud = (lastState.tracks || []).filter((t) => t.type === "audio");
    const box = $("#audioDropdown");
    box.innerHTML = aud.length
      ? aud.map((t) => `
          <button class="sub-opt ${t.id === lastState.aid ? "active" : ""}" data-aud="${t.id}">
            <span>${esc(t.title)}</span>
            <span class="sub-badges"><span class="sub-tag">${esc(t.lang || "AUD")}</span>${t.id === lastState.aid ? "✓" : ""}</span>
          </button>
        `).join("")
      : `<div style="padding:10px;color:#969ca3;font-size:12px">No audio tracks</div>`;
    box.querySelectorAll("[data-aud]").forEach((btn) => {
      btn.onclick = () => { cmd("setAudioTrack", { id: Number(btn.dataset.aud) }); setAudioOpen(false); };
    });
  }

  function setSubsOpen(open) {
    subsOpen = open;
    $("#subsBackdrop").classList.toggle("hidden", !subsOpen);
    if (subsOpen) {
      setAudioOpen(false);
      renderSubsModal();
    }
    wake();
  }

  function renderSubsModal() {
    const embedded = (lastState.tracks || []).filter((t) => t.type === "sub");
    const ext = initCfg.externalSubs || [];
    const curSid = lastState.sid;

    // Group by friendly Language name first (exact mobile SubtitleModal.kt pattern!)
    const langCounts = new Map();
    for (const t of embedded) {
      const l = langName(t.lang);
      langCounts.set(l, (langCounts.get(l) || 0) + 1);
    }
    for (const s of ext) {
      const l = s.langLabel || langName(s.lang);
      langCounts.set(l, (langCounts.get(l) || 0) + 1);
    }
    const langs = [...langCounts.keys()].sort((a, b) => {
      if (a === "English") return -1;
      if (b === "English") return 1;
      return a.localeCompare(b);
    });
    if (!selectedLang || !langCounts.has(selectedLang)) {
      selectedLang = langs[0] || "English";
    }

    $("#subLangPane").innerHTML =
      `<button class="lang-item ${!curSid || curSid === false ? "active" : ""}" data-sub-off="1"><span>Off</span><span class="lang-cnt">–</span></button>` +
      langs.map((l) => `
        <button class="lang-item ${selectedLang === l ? "active" : ""}" data-pick-lang="${esc(l)}">
          <span>${esc(l)}</span>
          <span class="lang-cnt">${langCounts.get(l)}</span>
        </button>
      `).join("");

    $("#subLangPane").querySelectorAll("[data-sub-off]").forEach((b) => {
      b.onclick = () => {
        selectedExternalUrl = null;
        syncedUrl = null;
        setSyncMsg("");
        cmd("setSubTrack", { id: null });
        renderSubsModal();
      };
    });
    $("#subLangPane").querySelectorAll("[data-pick-lang]").forEach((b) => {
      b.onclick = () => { selectedLang = b.dataset.pickLang; renderSubsModal(); };
    });

    const fEmb = embedded.filter((t) => langName(t.lang) === selectedLang);
    const fExt = ext.filter((s) => (s.langLabel || langName(s.lang)) === selectedLang);

    let html = "";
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
              <span class="sub-tag">${esc(s.addonName || "ADDON")}</span>
              ${sel ? "✓" : ""}
            </span>
          </button>
        `;
      }).join("");
    }
    if (!fEmb.length && !fExt.length) {
      html = `<div style="padding:18px;color:#969ca3;font-size:13px">No subtitles found for ${esc(selectedLang)}.</div>`;
    }

    const host = $("#subsList");
    host.innerHTML = html;

    host.querySelectorAll("[data-emb-sub]").forEach((btn) => {
      btn.onclick = () => {
        selectedExternalUrl = null;
        syncedUrl = null;
        setSyncMsg("");
        cmd("setSubTrack", { id: Number(btn.dataset.embSub) });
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
          url: sub.url, title: sub.label, lang: sub.lang || "eng",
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

  window.anivioHud.onInit((cfg) => {
    initCfg = { ...initCfg, ...cfg };
    autoSkipped.clear();
    selectedExternalUrl = null;
    syncedUrl = null;
    selectedLang = null;
    currentSubDelay = 0;
    setSubsOpen(false);
    setAudioOpen(false);
    setSyncMsg("");
    $("#hudTitle").textContent = cfg.title || "Anivio";
    $("#hudSub").textContent = cfg.subtitle || "";
    const sp = Number(cfg.playbackSpeed || 1);
    speedIdx = Math.max(0, SPEEDS.indexOf(sp));
    $("#speedBtn").textContent = `${sp}×`;
    if (typeof cfg.volume === "number") $("#volRange").value = String(cfg.volume);
    if (cfg.subStyle) syncStyleControls(cfg.subStyle);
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
    if (subsOpen) renderSubsModal();
    if (audioOpen) renderAudioDropdown();

    const cur = st.position || 0, dur = st.duration || 0;
    const active = (initCfg.skipIntervals || []).find((iv) => cur >= iv.start && cur < iv.end - 1);
    const skipBtn = $("#skipBtn"), nextFloat = $("#nextFloatBtn");
    if (active) {
      const k = `${active.type}:${Math.round(active.start)}`;
      const auto =
        (active.type === "intro" && initCfg.autoSkipIntro) ||
        (active.type === "outro" && initCfg.autoSkipOutro) ||
        (active.type === "recap" && initCfg.autoSkipRecap);
      if (auto && !autoSkipped.has(k)) { autoSkipped.add(k); cmd("seek", { seconds: active.end }); return; }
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
    if (e.target === hud) {
      if (audioOpen) setAudioOpen(false);
      else cmd("togglePause");
    }
  });
  hud.addEventListener("dblclick", (e) => { if (e.target === hud) cmd("toggleFullscreen"); });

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
  $("#aspectBtn").onclick = () => { aspectIdx = (aspectIdx + 1) % ASPECTS.length; cmd("setAspect", { mode: ASPECTS[aspectIdx] }); };
  $("#speedBtn").onclick = () => {
    speedIdx = (speedIdx + 1) % SPEEDS.length;
    const sp = SPEEDS[speedIdx];
    $("#speedBtn").textContent = `${sp}×`;
    cmd("setSpeed", { speed: sp });
  };

  $("#subsToggleBtn").onclick = () => setSubsOpen(!subsOpen);
  $("#audioToggleBtn").onclick = (e) => { e.stopPropagation(); setAudioOpen(!audioOpen); };
  $("#subsCloseBtn").onclick = () => setSubsOpen(false);
  $("#subsBackdrop").onclick = (e) => { if (e.target === $("#subsBackdrop")) setSubsOpen(false); };

  document.querySelectorAll("[data-sub-tab]").forEach((t) => {
    t.onclick = () => {
      document.querySelectorAll("[data-sub-tab]").forEach((x) => x.classList.toggle("active", x === t));
      $("#subTabTracks").classList.toggle("hidden", t.dataset.subTab !== "tracks");
      $("#subTabStyle").classList.toggle("hidden", t.dataset.subTab !== "style");
    };
  });

  // Delay & Auto Sync
  document.querySelectorAll("[data-delay]").forEach((btn) => {
    btn.onclick = () => {
      currentSubDelay = Math.round((currentSubDelay + Number(btn.dataset.delay)) * 100) / 100;
      $("#subDelayVal").textContent = `${currentSubDelay >= 0 ? "+" : ""}${currentSubDelay.toFixed(1)}s`;
      cmd("setSubDelay", { seconds: currentSubDelay });
    };
  });
  $("#subDelayReset").onclick = () => { currentSubDelay = 0; $("#subDelayVal").textContent = "0.0s"; cmd("setSubDelay", { seconds: 0 }); };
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

  // Full Subtitle Styling Listeners
  $("#stFont").onchange = (e) => pushStylePatch({ font: e.target.value });
  $("#stColor").oninput = (e) => pushStylePatch({ color: e.target.value });
  $("#stFontSize").oninput = (e) => pushStylePatch({ fontSize: Number(e.target.value) });
  $("#stBold").onchange = (e) => pushStylePatch({ bold: e.target.checked });
  $("#stBgEnabled").onchange = (e) => pushStylePatch({ bgEnabled: e.target.checked });
  $("#stBgColor").oninput = (e) => pushStylePatch({ bgColor: e.target.value });
  $("#stBgOpacity").oninput = (e) => pushStylePatch({ bgOpacity: Number(e.target.value) });
  $("#stOutlineColor").oninput = (e) => pushStylePatch({ outlineColor: e.target.value });
  $("#stOutlineWidth").oninput = (e) => pushStylePatch({ outlineWidth: Number(e.target.value) });
  $("#stShadow").oninput = (e) => pushStylePatch({ shadowOffset: Number(e.target.value) });
  $("#stMarginY").oninput = (e) => pushStylePatch({ marginY: Number(e.target.value) });
  $("#subStyleResetBtn").onclick = async () => {
    const res = await cmd("resetSubStyle");
    if (res?.style) {
      initCfg.subStyle = res.style;
      syncStyleControls(res.style);
    }
  };

  const sc = $("#scrubber");
  sc.addEventListener("pointerdown", () => { dragging = true; });
  sc.addEventListener("pointerup", () => { dragging = false; if (lastState.duration > 0) cmd("seek", { seconds: (Number(sc.value) / 1000) * lastState.duration }); });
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
    if (["SELECT", "INPUT"].includes(e.target.tagName)) return;
    wake();
    if (e.key === "Escape") {
      if (subsOpen) setSubsOpen(false);
      else if (audioOpen) setAudioOpen(false);
      else cmd("close");
    } else if (e.key === "F11") { e.preventDefault(); cmd("toggleFullscreen"); }
    else if (e.key === " ") { e.preventDefault(); cmd("togglePause"); }
    else if (e.key === "ArrowRight") cmd("seekBy", { seconds: 10 });
    else if (e.key === "ArrowLeft") cmd("seekBy", { seconds: -10 });
    else if (e.key.toLowerCase() === "f") cmd("toggleFullscreen");
    else if (e.key.toLowerCase() === "m") cmd("toggleMute");
    else if (e.key.toLowerCase() === "c") setSubsOpen(!subsOpen);
    else if (e.key.toLowerCase() === "n" && initCfg.hasNext) cmd("nextEpisode");
  });
})();
