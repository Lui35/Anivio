(() => {
  const $ = (s) => document.querySelector(s);
  const hud = $("#hud");
  const cmd = (c, a) => window.anivioHud.command(c, a);

  const SPEEDS = [0.75, 1, 1.25, 1.5, 2];
  const ASPECTS = ["fit", "zoom", "stretch"];

  let initCfg = {
    skipIntervals: [],
    externalSubs: [],
    autoSyncSubs: true,
    autoSkipIntro: false,
    autoSkipOutro: false,
    autoSkipRecap: false,
    autoSkipTypes: [],
    playerShortcuts: window.playerShortcuts.bindings({}),
    showTimelineSegments: true,
    showNextAtOutro: true,
    nextEpisodeInfo: null,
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
  let syncState = "idle"; // idle | loading | syncing | synced | failed | off
  let syncOffsetSec = 0;
  let syncErrorMsg = "";
  let currentSubDelay = 0;
  let subsOpen = false;
  let audioOpen = false;
  let selectedLang = null;
  let showRemaining = false;
  let aspectIdx = 0;
  let speedIdx = 1;
  let nextCardDismissed = false;
  let lastSubModalSig = "";
  let lastAudioSig = "";
  let subBusy = false;
  const autoSkipped = new Set();

  function esc(s) {
    return String(s ?? "").replace(/[&<>"']/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" }[c]));
  }

  function langName(raw) {
    const s = String(raw || "").trim();
    const low = s.toLowerCase().replace(/_/g, "-");
    const base = low.split("-")[0];
    const m = {
      en: "English", eng: "English", english: "English",
      ar: "Arabic", ara: "Arabic", arb: "Arabic", arabic: "Arabic", "عربي": "Arabic", "العربية": "Arabic",
      ja: "Japanese", jpn: "Japanese", japanese: "Japanese",
      es: "Spanish", spa: "Spanish", spanish: "Spanish",
      fr: "French", fre: "French", fra: "French", french: "French",
      de: "German", ger: "German", deu: "German", german: "German",
      pt: "Portuguese", por: "Portuguese", pob: "Portuguese (BR)", "pt-br": "Portuguese (BR)", portuguese: "Portuguese",
      it: "Italian", ita: "Italian", italian: "Italian",
      ru: "Russian", rus: "Russian", russian: "Russian",
      ko: "Korean", kor: "Korean", korean: "Korean",
      zh: "Chinese", zho: "Chinese", chi: "Chinese", chinese: "Chinese",
      tr: "Turkish", tur: "Turkish", turkish: "Turkish",
      id: "Indonesian", ind: "Indonesian", indonesian: "Indonesian",
    };
    return m[low] || m[base] || (s || "Other");
  }

  function fmt(sec) {
    const s = Math.max(0, Math.floor(sec || 0));
    const h = Math.floor(s / 3600), m = Math.floor((s % 3600) / 60), r = s % 60;
    return h > 0 ? `${h}:${String(m).padStart(2, "0")}:${String(r).padStart(2, "0")}` : `${m}:${String(r).padStart(2, "0")}`;
  }

  function hideControls() {
    clearTimeout(hideTimer);
    hud.classList.add("idle");
  }

  function wake() {
    hud.classList.remove("idle");
    clearTimeout(hideTimer);
    if (!subsOpen && !audioOpen) hideTimer = setTimeout(hideControls, 2600);
  }

  function setSyncMsg(msg, tone = "") {
    for (const id of ["#syncStatusTxt", "#syncStatusStyle"]) {
      const el = $(id);
      if (el) {
        el.textContent = msg || "";
        el.classList.remove("err", "warn", "busy", "muted");
        if (tone === true) el.classList.add("err");
        else if (tone) el.classList.add(tone);
      }
    }
  }

  function audioSig() {
    const aud = (lastState.tracks || []).filter((t) => t.type === "audio");
    return `${lastState.aid}|${aud.map((t) => `${t.id}:${t.lang}:${t.title}`).join(",")}`;
  }

  function subModalSig() {
    const emb = (lastState.tracks || []).filter((t) => t.type === "sub" && !t.external);
    const extLen = (initCfg.externalSubs || []).length;
    return [
      lastState.sid,
      selectedLang,
      selectedExternalUrl || "",
      syncedUrl || "",
      syncState,
      syncOffsetSec,
      syncErrorMsg,
      subBusy ? 1 : 0,
      extLen,
      emb.map((t) => `${t.id}:${t.lang}:${t.title}`).join(","),
    ].join("|");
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

  function renderA4kPill() {
    const btn = $("#a4kToggleBtn");
    if (!btn) return;
    const on = Boolean(initCfg.anime4kEnabled);
    btn.classList.toggle("active", on);
    btn.classList.toggle("off", !on);
    btn.textContent = on ? "✦ Anime4K" : "Anime4K: Off";
  }

  function renderSkipMarkers(dur) {
    if (!dur) return;
    if (initCfg.showTimelineSegments === false) {
      $("#skipLayer").innerHTML = "";
      return;
    }
    $("#skipLayer").innerHTML = (initCfg.skipIntervals || []).map((iv) => {
      const left = Math.max(0, (iv.start / dur) * 100);
      const width = Math.max(0.4, ((iv.end - iv.start) / dur) * 100);
      const cls = String(iv.type || "intro").toLowerCase();
      return `<span class="skip-mark ${esc(cls)}" style="left:${left}%;width:${width}%"></span>`;
    }).join("");
  }

  function skipLabelFor(type) {
    const t = String(type || "").toLowerCase();
    if (t === "recap") return "Skip Recap";
    if (t === "outro" || t === "mixed-ed") return "Skip Outro";
    if (t === "movie-credits") return "Skip Credits";
    if (t === "preview") return "Skip Preview";
    if (t === "post-credits") return "Skip Post-Credits";
    return "Skip Intro";
  }

  function shouldAutoSkipType(type) {
    const t = String(type || "").toLowerCase();
    const list = Array.isArray(initCfg.autoSkipTypes) ? initCfg.autoSkipTypes : [];
    if (list.includes(t)) return true;
    if ((t === "intro" || t === "mixed-op") && initCfg.autoSkipIntro) return true;
    if ((t === "outro" || t === "mixed-ed" || t === "movie-credits") && initCfg.autoSkipOutro) return true;
    if (t === "recap" && initCfg.autoSkipRecap) return true;
    return false;
  }

  function setAudioOpen(open) {
    audioOpen = open;
    $("#audioDropdown").classList.toggle("hidden", !audioOpen);
    if (audioOpen) { lastAudioSig = ""; renderAudioDropdown(); }
    wake();
  }

  function renderAudioDropdown() {
    const sig = audioSig();
    if (sig === lastAudioSig) return;
    lastAudioSig = sig;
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
      lastSubModalSig = "";
      renderSubsModal();
    }
    wake();
  }

  function formatSyncSuccess(res) {
    const off = `${res.offsetSec >= 0 ? "+" : ""}${res.offsetSec.toFixed(2)}s`;
    const pct = Math.round((res.confidence || 0) * 100);
    if (res.method === "mkv-cues") {
      const lbl = res.trackLabel || "MKV Cues";
      return `✓ Auto synced (${off} · ${lbl} · ${pct}% match)`;
    }
    if (res.method === "audio") {
      return `✓ Auto synced via audio (${off} · ${pct}% match)`;
    }
    const trackNote = res.trackLabel ? ` · ${res.trackLabel}` : "";
    return `✓ Auto synced (${off} · ${pct}% match${trackNote})`;
  }

  async function runAutoSync() {
    if (!selectedExternalUrl || subBusy) {
      if (!selectedExternalUrl) setSyncMsg("Pick an add-on subtitle first.", "warn");
      return;
    }
    subBusy = true;
    syncState = "syncing";
    syncErrorMsg = "";
    setSyncMsg("⟳ Auto-syncing (MKV Cues / Audio)…", "busy");
    $("#autoSyncBtn").disabled = true;
    $("#tracksAutoSyncBtn").disabled = true;
    renderSubsModal();
    const res = await cmd("autoSyncSub", { url: selectedExternalUrl });
    subBusy = false;
    $("#autoSyncBtn").disabled = false;
    $("#tracksAutoSyncBtn").disabled = false;
    if (res?.ok) {
      syncedUrl = selectedExternalUrl;
      syncState = "synced";
      syncOffsetSec = res.offsetSec;
      currentSubDelay = res.offsetSec;
      $("#subDelayVal").textContent = `${currentSubDelay >= 0 ? "+" : ""}${currentSubDelay.toFixed(1)}s`;
      setSyncMsg(formatSyncSuccess(res));
    } else {
      syncState = "failed";
      syncErrorMsg = res?.error || "Could not find a confident match.";
      setSyncMsg(`⚠ Auto-sync failed: ${syncErrorMsg}`, "warn");
    }
    renderSubsModal();
  }

  function renderSubsModal() {
    const sig = subModalSig();
    if (sig === lastSubModalSig) return;
    lastSubModalSig = sig;

    const langPane = $("#subLangPane");
    const tracksScroll = $("#subsList");
    const prevLangScroll = langPane.scrollTop;
    const prevTrackScroll = tracksScroll.scrollTop;

    // IMPORTANT: filter out external tracks so loaded add-on subtitles NEVER appear under Built-in!
    const embedded = (lastState.tracks || []).filter((t) => t.type === "sub" && !t.external);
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

    langPane.innerHTML =
      `<button class="lang-item ${(!curSid || curSid === false) && !selectedExternalUrl ? "active" : ""}" data-sub-off="1"><span>Off</span><span class="lang-cnt">–</span></button>` +
      langs.map((l) => `
        <button class="lang-item ${selectedLang === l ? "active" : ""}" data-pick-lang="${esc(l)}">
          <span>${esc(l)}</span>
          <span class="lang-cnt">${langCounts.get(l)}</span>
        </button>
      `).join("");

    langPane.querySelectorAll("[data-sub-off]").forEach((b) => {
      b.onclick = () => {
        selectedExternalUrl = null;
        syncedUrl = null;
        syncState = "idle";
        syncErrorMsg = "";
        setSyncMsg("");
        cmd("setSubTrack", { id: null });
        renderSubsModal();
      };
    });
    langPane.querySelectorAll("[data-pick-lang]").forEach((b) => {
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
        let statusChip = "";
        if (sel) {
          if (syncState === "loading") statusChip = `<span class="synced-chip busy">Loading…</span>`;
          else if (syncState === "syncing") statusChip = `<span class="synced-chip busy">Syncing…</span>`;
          else if (syncState === "synced" && syncedUrl === s.url) statusChip = `<span class="synced-chip">✓ ${syncOffsetSec >= 0 ? "+" : ""}${syncOffsetSec.toFixed(1)}s</span>`;
          else if (syncState === "failed") statusChip = `<span class="synced-chip warn">Not synced</span>`;
        }
        return `
          <button class="sub-opt ${sel ? "active" : ""}" data-ext-sub="${idx}" ${subBusy ? "disabled" : ""}>
            <span>${esc(s.label)}</span>
            <span class="sub-badges">
              ${statusChip}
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

    tracksScroll.innerHTML = html;
    langPane.scrollTop = prevLangScroll;
    tracksScroll.scrollTop = prevTrackScroll;

    tracksScroll.querySelectorAll("[data-emb-sub]").forEach((btn) => {
      btn.onclick = () => {
        if (subBusy) return;
        selectedExternalUrl = null;
        syncedUrl = null;
        syncState = "idle";
        syncErrorMsg = "";
        setSyncMsg("");
        cmd("setSubTrack", { id: Number(btn.dataset.embSub) });
        renderSubsModal();
      };
    });

    tracksScroll.querySelectorAll("[data-ext-sub]").forEach((btn) => {
      btn.onclick = async () => {
        if (subBusy) return;
        const sub = ext[Number(btn.dataset.extSub)];
        if (!sub) return;
        subBusy = true;
        selectedExternalUrl = sub.url;
        syncedUrl = null;
        syncErrorMsg = "";
        syncState = initCfg.autoSyncSubs !== false ? "syncing" : "loading";
        setSyncMsg(initCfg.autoSyncSubs !== false ? "⟳ Loading & auto-syncing (MKV Cues / Audio)…" : "Loading subtitle…", "busy");
        renderSubsModal();

        const res = await cmd("addExternalSub", {
          url: sub.url, title: sub.label, lang: sub.lang || "eng",
          autoSync: initCfg.autoSyncSubs !== false,
        });
        subBusy = false;

        if (!res?.ok) {
          syncState = "failed";
          syncErrorMsg = res?.error || "Failed to load subtitle.";
          setSyncMsg(`✕ ${syncErrorMsg}`, "err");
        } else if (res.synced) {
          syncedUrl = sub.url;
          syncState = "synced";
          syncOffsetSec = res.offsetSec;
          currentSubDelay = res.offsetSec;
          $("#subDelayVal").textContent = `${currentSubDelay >= 0 ? "+" : ""}${currentSubDelay.toFixed(1)}s`;
          setSyncMsg(formatSyncSuccess(res));
        } else if (res.skippedAutoSync) {
          syncState = "off";
          setSyncMsg("Loaded · Auto-sync is off — click Auto Sync or enable in Settings", "muted");
        } else {
          syncState = "failed";
          syncErrorMsg = res.error || "Could not find a confident timing match.";
          setSyncMsg(`⚠ Loaded · Auto-sync failed: ${syncErrorMsg}`, "warn");
        }
        renderSubsModal();
      };
    });

    $("#autoSyncBtn").disabled = !selectedExternalUrl || subBusy;
    const trkBtn = $("#tracksAutoSyncBtn");
    trkBtn.classList.toggle("hidden", !selectedExternalUrl);
    trkBtn.disabled = subBusy;
  }

  function updateNextEpisode(ne) {
    initCfg.hasNext = Boolean(ne);
    $("#nextBtn").classList.toggle("hidden", !ne);
    if (!ne) {
      $("#nextEpCard").classList.add("hidden");
      return;
    }
    $("#necThumb").src = ne.thumbnail || "";
    $("#necEpBadge").textContent = `EP ${ne.episode || ""}`;
    $("#necTitle").textContent = ne.title || `Episode ${ne.episode || ""}`;
    const fTag = $("#necFillerTag");
    fTag.textContent = ne.isRecap && !ne.isFiller ? "Recap" : "Filler";
    fTag.classList.toggle("hidden", !ne.isFiller && !ne.isRecap);
  }

  window.anivioHud.onEpisodeData(data => {
    Object.assign(initCfg, data);
    if ("nextEpisodeInfo" in data) updateNextEpisode(data.nextEpisodeInfo);
    if (data.externalSubs) {
      lastSubModalSig = "";
      if (subsOpen) renderSubsModal();
    }
  });

  window.anivioHud.onInit((cfg) => {
    window.playerShortcuts.hideIndicator();
    initCfg = { ...initCfg, ...cfg };
    initCfg.playerShortcuts = window.playerShortcuts.bindings(cfg);
    window.playerShortcuts.applyHints(initCfg.playerShortcuts, "hud");
    autoSkipped.clear();
    nextCardDismissed = false;
    selectedExternalUrl = null;
    syncedUrl = null;
    syncState = "idle";
    syncErrorMsg = "";
    subBusy = false;
    selectedLang = cfg.preferredSubLang && cfg.preferredSubLang !== "off" ? langName(cfg.preferredSubLang) : null;
    currentSubDelay = 0;
    lastSubModalSig = "";
    lastAudioSig = "";
    setSubsOpen(false);
    setAudioOpen(false);
    setSyncMsg("");
    $("#hudTitle").textContent = cfg.title || "Anivio";
    $("#hudSub").textContent = cfg.subtitle || "";
    updateNextEpisode(cfg.nextEpisodeInfo);
    $("#necPlayBtn").disabled = false;
    $("#necPlayBtn").textContent = "▶ Play Next";
    $("#nextBtn").disabled = false;
    $("#skipBtn").classList.add("hidden");
    $("#skipLayer").replaceChildren();
    $("#playedBar").style.width = "0%";
    $("#scrubber").value = 0;
    dragging = false;
    $("#nextEpCard").classList.add("hidden");
    const sp = Number(cfg.playbackSpeed || 1);
    speedIdx = Math.max(0, SPEEDS.indexOf(sp));
    $("#speedBtn").textContent = `${sp}×`;
    if (typeof cfg.volume === "number") $("#volRange").value = String(cfg.volume);
    if (cfg.subStyle) syncStyleControls(cfg.subStyle);
    $("#subDelayVal").textContent = "0.0s";
    renderA4kPill();
    wake();
  });

  window.anivioHud.onAutoSub?.((info) => {
    if (!info?.url) return;
    selectedExternalUrl = info.url;
    if (info.lang) selectedLang = langName(info.lang);
    if (info.phase === "syncing" || info.phase === "loading") {
      syncState = info.phase;
      setSyncMsg(info.phase === "syncing" ? "⟳ Auto-loading & syncing default subtitle…" : "Loading default subtitle…", "busy");
    } else if (info.phase === "synced" && info.res) {
      syncedUrl = info.url;
      syncState = "synced";
      syncOffsetSec = info.res.offsetSec;
      currentSubDelay = info.res.offsetSec;
      $("#subDelayVal").textContent = `${currentSubDelay >= 0 ? "+" : ""}${currentSubDelay.toFixed(1)}s`;
      setSyncMsg(formatSyncSuccess(info.res));
    } else if (info.phase === "off") {
      syncState = "off";
      setSyncMsg("Loaded default subtitle · Auto-sync is off", "muted");
    } else if (info.phase === "failed") {
      syncState = "failed";
      syncErrorMsg = info.error || "Could not find a confident timing match.";
      setSyncMsg(`⚠ Loaded default subtitle · Auto-sync failed: ${syncErrorMsg}`, "warn");
    }
    lastSubModalSig = "";
    if (subsOpen) renderSubsModal();
  });

  window.anivioHud.onState((st) => {
    const playbackChanged = st.paused !== lastState.paused;
    lastState = st;
    if (playbackChanged && document.hasFocus()) wake();
    $("#bufferWrap").classList.toggle("hidden", !st.buffering);
    $("#playPauseIcon").src = st.paused ? "icons/ic_player_play.svg" : "icons/ic_player_pause.svg";
    if (typeof st.volume === "number" && !$("#volRange").matches(":active")) {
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
    const skipBtn = $("#skipBtn");
    const nextCard = $("#nextEpCard");
    const isOutroActive = active && ["outro", "mixed-ed", "movie-credits"].includes(String(active.type).toLowerCase());
    if (active) {
      const k = `${active.type}:${Math.round(active.start)}`;
      if (shouldAutoSkipType(active.type) && !autoSkipped.has(k)) {
        autoSkipped.add(k);
        cmd("seek", { seconds: active.end });
        return;
      }
      $("#skipLbl").textContent = skipLabelFor(active.type);
      $("#skipDot").className = `skip-dot ${String(active.type || "intro").toLowerCase()}`;
      $("#skipProv").textContent = active.provider || "";
      skipBtn.onclick = () => cmd("seek", { seconds: active.end });
      skipBtn.classList.remove("hidden");
    } else {
      skipBtn.classList.add("hidden");
    }
    const shouldShowNextCard = Boolean(
      initCfg.hasNext &&
      initCfg.showNextAtOutro !== false &&
      !nextCardDismissed &&
      (isOutroActive || (dur > 60 && cur >= dur - 25))
    );
    nextCard.classList.toggle("hidden", !shouldShowNextCard);
  });

  // Listeners
  window.addEventListener("blur", () => {
    window.playerShortcuts.hideIndicator();
    dragging = false;
    if (audioOpen) setAudioOpen(false);
    if (subsOpen) setSubsOpen(false);
    hideControls();
    hud.classList.add("inactive");
  });
  window.addEventListener("focus", () => hud.classList.remove("inactive"));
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
  function requestNextEpisode() {
    if (!initCfg.hasNext || $("#necPlayBtn").disabled) return;
    $("#necPlayBtn").disabled = true;
    $("#nextBtn").disabled = true;
    $("#necPlayBtn").textContent = "Finding source…";
    cmd("nextEpisode");
  }
  $("#nextBtn").onclick = requestNextEpisode;
  $("#necPlayBtn").onclick = requestNextEpisode;
  $("#necCloseBtn").onclick = () => { nextCardDismissed = true; $("#nextEpCard").classList.add("hidden"); };
  $("#a4kToggleBtn").onclick = () => {
    const next = !Boolean(initCfg.anime4kEnabled);
    initCfg.anime4kEnabled = next;
    renderA4kPill();
    cmd("setAnime4k", { enabled: next, preset: initCfg.anime4kPreset || "ULTRA" });
  };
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
  $("#autoSyncBtn").onclick = runAutoSync;
  $("#tracksAutoSyncBtn").onclick = runAutoSync;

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
    if (e.key === "Escape") {
      if (subsOpen) setSubsOpen(false);
      else if (audioOpen) setAudioOpen(false);
      else cmd("close");
      return;
    }
    if (subsOpen || audioOpen) return;
    const compact = window.playerShortcuts.handle(
      e, initCfg.playerShortcuts, "hud", delta => cmd("setVolume", { delta }).then(result => result.volume),
      !lastState.paused
    );
    if (compact) hideControls();
    else if (e.defaultPrevented) wake();
  });
})();
