// The desktop HUD and browser player share the same bindings and key names.
window.playerShortcuts = (() => {
  const actions = [
    { id: "fullscreen", label: "Fullscreen", keys: ["Space", "F", "F11"], hud: "fsBtn", web: "pFullscreenBtn" },
    { id: "pause", label: "Play / Pause", keys: ["K", "P"], hud: "playBtn", web: "pPlayPauseBtn" },
    { id: "back", label: "Back 10 seconds", keys: ["ArrowLeft"], hud: "back10", web: "pBack10Btn", repeat: true },
    { id: "forward", label: "Forward 10 seconds", keys: ["ArrowRight"], hud: "fwd10", web: "pFwd10Btn", repeat: true },
    { id: "volumeUp", label: "Volume up", keys: ["ArrowUp"], repeat: true },
    { id: "volumeDown", label: "Volume down", keys: ["ArrowDown"], repeat: true },
    { id: "mute", label: "Mute / Unmute", keys: ["M"], hud: "muteBtn", web: "pMuteBtn" },
    { id: "skip", label: "Skip current segment", keys: ["Enter"], hud: "skipBtn", web: "skipSegmentBtn" },
    { id: "next", label: "Next episode", keys: ["N"], hud: "nextBtn", web: "playerNextBtn" },
    { id: "subtitles", label: "Subtitles", keys: ["C"], hud: "subsToggleBtn" },
    { id: "audio", label: "Audio tracks", keys: ["A"], hud: "audioToggleBtn" },
    { id: "speed", label: "Cycle playback speed", keys: ["S"], hud: "speedBtn" },
    { id: "aspect", label: "Aspect ratio", keys: ["R"], hud: "aspectBtn" },
    { id: "anime4k", label: "Anime4K", keys: [], hud: "a4kToggleBtn", web: "playerA4kToggle" },
    { id: "close", label: "Close player", keys: [], hud: "closeBtn", web: "playerBackBtn" },
  ];

  function bindings(settings) {
    const saved = settings.playerShortcuts;
    const result = {};
    for (const { id, keys } of actions) {
      result[id] = Array.isArray(saved?.[id]) ? [...saved[id]] : [...keys];
    }
    // Preserve an older F-to-skip preference without taking Space away from fullscreen.
    if (!saved && ["f", "both"].includes(settings.skipShortcut)) {
      result.fullscreen = result.fullscreen.filter(key => key !== "F");
      result.skip.push("F");
    }
    return result;
  }

  function keyFor(event) {
    const key = event.key;
    if (!key || ["Control", "Alt", "Shift", "Meta", "Escape", "Tab", "Unidentified", "Dead", "Process"].includes(key)) return "";
    const parts = [];
    if (event.ctrlKey) parts.push("Ctrl");
    if (event.altKey) parts.push("Alt");
    if (event.shiftKey) parts.push("Shift");
    if (event.metaKey) parts.push("Meta");
    parts.push(key === " " ? "Space" : key.length === 1 ? key.toUpperCase() : key);
    return parts.join("+");
  }

  function label(key) {
    return key.replace(/Arrow(Up|Down|Left|Right)/g, "$1");
  }

  function describe(keys) {
    return keys.map(label).join(" / ");
  }

  function applyHints(keys, player) {
    for (const action of actions) {
      const button = document.getElementById(action[player]);
      if (!button) continue;
      const hint = describe(keys[action.id]);
      button.title = action.label + (hint ? ` (${hint})` : "");
    }
    const skipHint = document.getElementById(player === "hud" ? "skipKeyHint" : "skipSegmentKey");
    skipHint.textContent = describe(keys.skip);
    skipHint.classList.toggle("hidden", !keys.skip.length);
  }

  let indicatorTimer;
  let seekSeconds = 0;
  let indicatorId = 0;

  function hideIndicator() {
    clearTimeout(indicatorTimer);
    indicatorId++;
    seekSeconds = 0;
    document.getElementById("shortcutIndicator").classList.add("hidden");
  }

  function showIndicator(text, volume) {
    const indicator = document.getElementById("shortcutIndicator");
    indicator.textContent = text;
    indicator.classList.toggle("volume-indicator", volume != null);
    if (volume != null) indicator.style.setProperty("--level", `${Math.min(100, volume)}%`);
    indicator.classList.remove("hidden");
    clearTimeout(indicatorTimer);
    indicatorTimer = setTimeout(hideIndicator, 950);
  }

  function handle(event, keys, player, changeVolume, playing) {
    if (event.defaultPrevented || event.isComposing || event.target.closest("input, textarea, select, [contenteditable]")) return;
    const key = keyFor(event);
    const action = actions.find(item => keys[item.id].includes(key));
    if (!action || (key === "Enter" && event.target.closest("button"))) return;
    const button = document.getElementById(action[player]);
    if (action.id === "skip" && button?.classList.contains("hidden")) return;
    if (action.id === "next" && button?.classList.contains("hidden")) return;
    event.preventDefault();
    if (event.repeat && !action.repeat) return;
    const request = ++indicatorId;
    if (action.id === "volumeUp" || action.id === "volumeDown") {
      seekSeconds = 0;
      const volume = changeVolume(action.id === "volumeUp" ? 5 : -5);
      if (!playing) return;
      Promise.resolve(volume).then(value => {
        if (request === indicatorId && Number.isFinite(value)) showIndicator(`Volume ${value}%`, value);
      });
      return true;
    }
    button?.click();
    if (playing && (action.id === "back" || action.id === "forward")) {
      const delta = action.id === "back" ? -10 : 10;
      seekSeconds = Math.sign(seekSeconds) === Math.sign(delta) ? seekSeconds + delta : delta;
      showIndicator(`${seekSeconds < 0 ? "−" : "+"}${Math.abs(seekSeconds)}s`);
      return true;
    }
    hideIndicator();
  }

  return { actions, bindings, keyFor, label, describe, applyHints, handle, hideIndicator };
})();
