(() => {
  "use strict";

  const ANILIST_GQL = "https://graphql.anilist.co";
  const BUNDLE_PREFIX = "anivio-addons://v1:";
  const BACKUP_PREFIX = "anivio-backup://v1:";
  const KITSU_MANIFEST = "https://anime-kitsu.strem.fun/manifest.json";

  const THEMES = [
    { id: "white", label: "White", color: "#f5f5f5" },
    { id: "arctic_blue", label: "Arctic Blue", color: "#3185f5" },
    { id: "gold", label: "Gold", color: "#e8a91c" },
    { id: "jade", label: "Jade", color: "#22d37c" },
    { id: "rose_gold", label: "Rose Gold", color: "#ec70a9" },
    { id: "graphite", label: "Graphite", color: "#aab2be" },
    { id: "crimson", label: "Crimson", color: "#e53935" },
    { id: "violet", label: "Violet", color: "#8e24aa" },
    { id: "emerald", label: "Emerald", color: "#43a047" },
    { id: "amber", label: "Amber", color: "#fb8c00" },
    { id: "rose", label: "Rose", color: "#d81b60" },
  ];

  const LIB_TABS = [
    { key: "CURRENT", label: "Watching" },
    { key: "PLANNING", label: "Planning" },
    { key: "COMPLETED", label: "Completed" },
    { key: "PAUSED", label: "Paused" },
    { key: "DROPPED", label: "Dropped" },
  ];

  const state = {
    view: "home",
    settingsSubPage: "root", // root | addons | anilist | pc | appearance
    status: null,
    settings: {
      anilistClientId: "",
      anilistToken: "",
      anilistUser: null,
      handoffTarget: "web",
      anime4kPreset: "ULTRA",
      anime4kResolution: "P2160",
      anime4kEnabled: true,
      preferredAudio: ["jpn", "ja", "eng"],
      preferredSubLang: "eng",
      autoSyncSubs: true,
      subStyle: {
        font: "Inter",
        fontSize: 52,
        bold: false,
        color: "#FFFFFF",
        bgEnabled: false,
        bgColor: "#000000",
        bgOpacity: 0.65,
        outlineColor: "#000000",
        outlineWidth: 2.5,
        shadowOffset: 1.5,
        marginY: 42,
      },
      autoSkipIntro: false,
      autoSkipOutro: false,
      autoSkipRecap: false,
      autoSkipTypes: [],
      skipShortcut: "off",
      showTimelineSegments: true,
      showNextAtOutro: true,
      playbackSpeed: 1,
      heroEnabled: true,
      posterStyle: "portrait",
      posterRadius: "rounded",
      posterWidth: 168,
      cardDepthEnabled: true,
      cwStyle: "wide",
      showCatalogType: false,
      hideLabels: false,
      episodeCardStyle: "horizontal",
      episodeOrder: "asc",
      fillerVisibility: "filler_only",
      fillerBadgeStyle: "amber_pill",
      includeRecapAsFiller: true,
      blurUnwatched: false,
      theme: "white",
      amoled: false,
    },
    addons: [],
    addonBundle: "",
    manifests: new Map(),
    manifestsReady: null,
    catalogSections: [], // { key, title, addonName, manifestUrl, type, catalogId, items }
    catalogsLoading: false,
    heroItems: [],
    heroIndex: 0,
    heroTimer: null,
    progressItems: [],
    libraryEntries: [],
    libraryTab: "CURRENT",
    searchQuery: "",
    searchResults: [],
    searching: false,
    activeMeta: null,
    activeSeason: 1,
    streamsContext: null, // { meta, video, epNumber }
    player: {
      sessionId: null,
      hls: null,
      meta: null,
      video: null,
      epNumber: 1,
      originalUrl: "",
      originalHeaders: {},
      anime4kActive: false,
      lastSyncedPos: -1,
      watchedReported: false,
      skipIntervals: [],
      autoSkippedKeys: new Set(),
      hideControlsTimer: null,
    },
  };

  const $ = (s) => document.querySelector(s);
  const viewport = $("#viewport");

  function esc(str) {
    return String(str ?? "").replace(/[&<>"']/g, (c) => ({
      "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;",
    }[c]));
  }

  function toast(msg, ms = 3000) {
    const el = document.createElement("div");
    el.className = "toast";
    el.textContent = msg;
    $("#toastHost").appendChild(el);
    setTimeout(() => el.remove(), ms);
  }

  function fmtTime(ms) {
    const s = Math.max(0, Math.floor((ms || 0) / 1000));
    const h = Math.floor(s / 3600);
    const m = Math.floor((s % 3600) / 60);
    const sec = s % 60;
    return h > 0 ? `${h}:${String(m).padStart(2, "0")}:${String(sec).padStart(2, "0")}` : `${m}:${String(sec).padStart(2, "0")}`;
  }

  function stripHtml(t) {
    return String(t || "").replace(/<[^>]+>/g, " ").replace(/\s+/g, " ").trim();
  }

  async function api(path, opts = {}) {
    const res = await fetch(path, {
      ...opts,
      headers: { "Content-Type": "application/json", ...(opts.headers || {}) },
    });
    const data = await res.json().catch(() => ({}));
    if (!res.ok) throw new Error(data.error || `Request failed (${res.status})`);
    return data;
  }

  async function proxyJson(url, signal) {
    const res = await fetch(`/api/proxy?url=${encodeURIComponent(url)}`, { signal });
    if (!res.ok) throw new Error(`HTTP ${res.status}`);
    return res.json();
  }

  function addonBase(manifestUrl) {
    return String(manifestUrl || "").split("?")[0].replace(/\/manifest\.json$/i, "");
  }

  function addonQuery(manifestUrl) {
    const i = String(manifestUrl || "").indexOf("?");
    return i >= 0 ? manifestUrl.slice(i) : "";
  }

  function parseResources(manifest) {
    return (manifest?.resources || []).map((r) =>
      typeof r === "string"
        ? { name: r, types: manifest.types || [], idPrefixes: manifest.idPrefixes || [] }
        : { name: r.name, types: r.types || manifest.types || [], idPrefixes: r.idPrefixes || manifest.idPrefixes || [] }
    );
  }

  function applyTheme() {
    document.body.setAttribute("data-theme", state.settings.theme || "white");
    document.body.setAttribute("data-amoled", state.settings.amoled ? "true" : "false");
    document.body.setAttribute("data-card-depth", state.settings.cardDepthEnabled !== false ? "true" : "false");
    const r = state.settings.posterRadius === "classic" ? "6px" : (state.settings.posterRadius === "pill" ? "20px" : "12px");
    document.documentElement.style.setProperty("--poster-radius", r);
    const w = Math.max(136, Math.min(220, Number(state.settings.posterWidth || 168)));
    document.documentElement.style.setProperty("--poster-w", `${w}px`);
  }

  function updateHeader() {
    const a4k = $("#anime4kPill");
    const a4kTxt = $("#anime4kPillText");
    if (state.settings.anime4kEnabled) {
      a4kTxt.textContent = `Anime4K · ${state.settings.anime4kPreset}`;
      a4k.classList.remove("off");
    } else {
      a4kTxt.textContent = "Anime4K Off";
      a4k.classList.add("off");
    }
    $("#addonsPillCount").textContent = state.addons.length ? `Add-ons (${state.addons.length})` : "Add-ons";
    document.querySelectorAll(".fnav-item").forEach((b) => {
      b.classList.toggle("active", b.dataset.view === state.view);
    });
  }

  // --- Add-ons & REAL Stremio Catalogs (mirrors Anivio mobile HomeRepository) ---
  async function loadAddonManifests() {
    const data = await api("/api/addons");
    state.addons = data.addons || [];
    state.addonBundle = data.bundle || "";
    updateHeader();

    // Load manifests in parallel
    await Promise.all(
      state.addons.map(async (addon) => {
        if (!addon.enabled) return;
        try {
          const manifest = await proxyJson(addon.url, AbortSignal.timeout(10000));
          state.manifests.set(addon.url, manifest);
        } catch {
          state.manifests.set(addon.url, { _error: true, name: addon.name || addon.url });
        }
      })
    );
  }

  async function loadAddonsAndCatalogs() {
    state.catalogsLoading = true;
    state.manifestsReady = loadAddonManifests();
    await state.manifestsReady;

    // Build catalog definitions from enabled add-ons (exact match to HomeCatalogDefinitions.kt)
    const defs = [];
    const seenKeys = new Set();
    for (const addon of state.addons) {
      if (!addon.enabled) continue;
      const manifest = state.manifests.get(addon.url);
      if (!manifest || manifest._error || !Array.isArray(manifest.catalogs)) continue;
      for (const cat of manifest.catalogs) {
        const hasRequiredExtra = (cat.extra || []).some((e) => e.isRequired);
        if (hasRequiredExtra) continue;
        const key = `${manifest.id}:${cat.type}:${cat.id}`;
        if (seenKeys.has(key)) continue;
        seenKeys.add(key);
        defs.push({
          key,
          title: cat.name || cat.id,
          addonName: addon.name || manifest.name || "",
          manifestUrl: addon.url,
          type: cat.type,
          catalogId: cat.id,
          items: [],
        });
      }
    }

    // Fetch first 10 catalogs in parallel (fast & matches mobile order)
    const targets = defs.slice(0, 10);
    await Promise.all(
      targets.map(async (def) => {
        const url = `${addonBase(def.manifestUrl)}/catalog/${encodeURIComponent(def.type)}/${encodeURIComponent(def.catalogId)}.json${addonQuery(def.manifestUrl)}`;
        try {
          const json = await proxyJson(url);
          def.items = (json.metas || []).map((m) => normalizePreview(m, def.manifestUrl, def.addonName));
        } catch (err) {
          console.warn("Catalog load failed:", def.title, err);
        }
      })
    );

    state.catalogSections = targets.filter((d) => d.items.length > 0);

    // Pick hero items directly from the first real catalog (just like Anivio mobile!)
    const firstItems = state.catalogSections[0]?.items || [];
    state.heroItems = firstItems.slice(0, 6);
    state.heroIndex = 0;
    state.catalogsLoading = false;

    // Enrich hero items with meta (clearlogos + wide backgrounds) in background
    Promise.all(
      state.heroItems.map(async (item, i) => {
        const full = await fetchMetaDetails(item);
        if (full && state.heroItems[i]?.id === item.id) {
          state.heroItems[i] = { ...item, ...full };
          if (state.view === "home" && state.heroIndex === i) renderHomeHeroOnly();
        }
      })
    );
  }

  function normalizePreview(m, manifestUrl = "", addonName = "") {
    return {
      id: m.id,
      type: m.type || "anime",
      name: m.name || m.title || "Untitled",
      poster: m.poster || "",
      background: m.background || m.banner || "",
      logo: m.logo || "",
      description: stripHtml(m.description || ""),
      releaseInfo: m.releaseInfo || m.year || "",
      imdbRating: m.imdbRating || "",
      genres: m.genres || [],
      manifestUrl,
      addonName,
    };
  }

  async function fetchMetaDetails(preview, signal) {
    const type = preview.type || "anime";
    const id = preview.id;
    if (!id) return null;

    // Prefer the addon that supports `meta` for this type & idPrefix
    const candidates = [];
    if (preview.manifestUrl) {
      const m = state.manifests.get(preview.manifestUrl);
      if (m && !m._error && parseResources(m).some((r) => r.name === "meta")) {
        candidates.push(preview.manifestUrl);
      }
    }
    for (const addon of state.addons) {
      if (!addon.enabled || candidates.includes(addon.url)) continue;
      const manifest = state.manifests.get(addon.url);
      if (!manifest || manifest._error) continue;
      const metaRes = parseResources(manifest).find((r) => r.name === "meta");
      if (!metaRes) continue;
      const typeOk = !metaRes.types.length || metaRes.types.includes(type);
      const prefOk = !metaRes.idPrefixes.length || metaRes.idPrefixes.some((p) => id.startsWith(p));
      if (typeOk && prefOk) candidates.push(addon.url);
    }

    for (const url of candidates) {
      const metaUrl = `${addonBase(url)}/meta/${encodeURIComponent(type)}/${encodeURIComponent(id)}.json${addonQuery(url)}`;
      try {
        const json = await proxyJson(metaUrl, signal);
        if (json?.meta) return json.meta;
      } catch {}
    }
    return null;
  }

  // --- AniList GraphQL (for Library sync & optional enrichment) ---
  async function anilistQuery(query, variables = {}, requireAuth = false) {
    const headers = { "Content-Type": "application/json", Accept: "application/json" };
    if (state.settings.anilistToken) headers.Authorization = `Bearer ${state.settings.anilistToken}`;
    else if (requireAuth) throw new Error("Connect AniList in Profile → AniList first.");
    const res = await fetch(ANILIST_GQL, { method: "POST", headers, body: JSON.stringify({ query, variables }) });
    const json = await res.json();
    if (!res.ok || json.errors) throw new Error(json.errors?.[0]?.message || `AniList error (${res.status})`);
    return json.data;
  }

  async function loadAniListLibrary() {
    if (!state.settings.anilistToken || !state.settings.anilistUser?.id) return;
    try {
      const data = await anilistQuery(
        `query($userId: Int) {
          MediaListCollection(userId: $userId, type: ANIME) {
            lists { entries { id status progress updatedAt media { id idMal episodes format seasonYear genres description title { userPreferred romaji english } coverImage { extraLarge large } bannerImage averageScore } } }
          }
        }`,
        { userId: state.settings.anilistUser.id },
        true
      );
      const flat = [];
      const seen = new Set();
      for (const l of data?.MediaListCollection?.lists || []) {
        for (const e of l.entries || []) {
          if (e.media && !seen.has(e.media.id)) {
            seen.add(e.media.id);
            flat.push(e);
          }
        }
      }
      flat.sort((a, b) => Number(b.updatedAt || 0) - Number(a.updatedAt || 0));
      state.libraryEntries = flat;
    } catch (e) { console.warn("AniList lib failed", e); }
  }

  async function verifyAniListToken(token) {
    const prev = state.settings.anilistToken;
    state.settings.anilistToken = token;
    try {
      const data = await anilistQuery(`query { Viewer { id name } }`, {}, true);
      if (!data?.Viewer) throw new Error("Invalid token");
      await api("/api/settings", { method: "POST", body: JSON.stringify({ anilistToken: token, anilistUser: data.Viewer }) });
      state.settings.anilistUser = data.Viewer;
      await loadAniListLibrary();
      toast(`Connected as ${data.Viewer.name}`);
      render();
    } catch (e) {
      state.settings.anilistToken = prev;
      throw e;
    }
  }

  async function saveAniListProgress(mediaId, progress, status = null) {
    if (!state.settings.anilistToken || !mediaId) return;
    const show = showProgress({ id: `anilist:${mediaId}`, anilistId: mediaId });
    if (show.entry?.status === "COMPLETED" || Number(show.entry?.progress || 0) >= progress || show.completed?.episode > progress) return;
    try {
      const vars = { mediaId: Number(mediaId), progress: Number(progress) };
      if (status) vars.status = status;
      await anilistQuery(`mutation($mediaId: Int, $progress: Int, $status: MediaListStatus) { SaveMediaListEntry(mediaId: $mediaId, progress: $progress, status: $status) { id progress status } }`, vars, true);
      await loadAniListLibrary();
      refreshWatchingViews();
      toast(`Synced to AniList · Ep ${progress}`);
    } catch (e) {
      toast(`AniList sync failed: ${e.message}`);
    }
  }

  // --- Search across ALL enabled Stremio Catalog add-ons ---
  async function performSearch(query) {
    const q = query.trim();
    state.searchQuery = q;
    if (!q) { state.searchResults = []; state.searching = false; render(); return; }
    state.searching = true;
    render();

    const hits = [];
    const seen = new Set();
    const tasks = [];

    for (const addon of state.addons) {
      if (!addon.enabled) continue;
      const manifest = state.manifests.get(addon.url);
      if (!manifest || manifest._error) continue;
      for (const cat of manifest.catalogs || []) {
        const supportsSearch = (cat.extra || []).some((e) => e.name === "search");
        if (!supportsSearch) continue;
        const url = `${addonBase(addon.url)}/catalog/${encodeURIComponent(cat.type)}/${encodeURIComponent(cat.id)}/search=${encodeURIComponent(q)}.json${addonQuery(addon.url)}`;
        tasks.push(
          proxyJson(url).then((json) => {
            for (const m of json.metas || []) {
              const key = `${m.type}:${m.id}`;
              if (!seen.has(key)) {
                seen.add(key);
                hits.push(normalizePreview(m, addon.url, addon.name || manifest.name || ""));
              }
            }
          }).catch(() => {})
        );
      }
    }

    await Promise.all(tasks);
    state.searchResults = hits;
    state.searching = false;
    if (state.view === "search") render();
  }

  // --- Stream Fetching ---
  function searchStreams(meta, video, epNum) {
    const type = meta.type || "anime";
    const idCandidates = [];
    if (video?.id && video.id !== meta.id) idCandidates.push({ type, id: video.id });
    if (meta.id) idCandidates.push({ type, id: meta.type === "movie" ? meta.id : `${meta.id}:${epNum}` });
    if (meta.id?.startsWith("kitsu:") && epNum) {
      idCandidates.push({ type: "series", id: `${meta.id}:${epNum}` });
      idCandidates.push({ type: "anime", id: `${meta.id}:${epNum}` });
    }
    const uniqueCands = idCandidates.filter((c, i, arr) => arr.findIndex((x) => x.type === c.type && x.id === c.id) === i);

    return state.addons.filter((a) => a.enabled).map(async (addon) => {
      const manifest = state.manifests.get(addon.url);
      if (!manifest || manifest._error) return [];
      const streamRes = parseResources(manifest).find((r) => r.name === "stream");
      if (!streamRes) return [];
      const match = uniqueCands.find((c) => {
        const tOk = !streamRes.types.length || streamRes.types.includes(c.type);
        const pOk = !streamRes.idPrefixes.length || streamRes.idPrefixes.some((p) => c.id.startsWith(p));
        return tOk && pOk;
      });
      if (!match) return [];
      const url = `${addonBase(addon.url)}/stream/${encodeURIComponent(match.type)}/${encodeURIComponent(match.id)}.json${addonQuery(addon.url)}`;
      try {
        const json = await proxyJson(url, AbortSignal.timeout(10000));
        return (json.streams || []).filter(s => s.url).map(s => ({
          addonUrl: addon.url,
          addonName: addon.name || manifest.name || "Addon",
          bingeGroup: String(s.behaviorHints?.bingeGroup || "").trim(),
          name: s.name || addon.name || "Stream",
          title: s.title || s.description || s.name || "Stream",
          url: s.url,
          headers: s.behaviorHints?.proxyHeaders?.request || {},
        }));
      } catch { return []; }
    });
  }

  function closeStreams() {
    state.streamsContext = null;
    $("#streamsModal").classList.add("hidden");
  }

  function showStreamSearch(meta, video, epNum) {
    const context = { meta, video, epNumber: epNum };
    state.streamsContext = context;
    $("#streamsTitle").textContent = `${meta.name} · Ep ${epNum}`;
    $("#streamsSubtitle").textContent = video?.title || video?.name || "";
    $("#streamsBody").innerHTML = `<div class="empty-state">Searching your add-ons for streams…</div>`;
    $("#streamsModal").classList.remove("hidden");
    return context;
  }

  async function openStreamsForEpisode(meta, video, epNum, requests = searchStreams(meta, video, epNum)) {
    const context = showStreamSearch(meta, video, epNum);
    const body = $("#streamsBody");
    const results = [];
    await Promise.all(requests.map(async request => {
      const streams = await request;
      if (state.streamsContext !== context || !streams.length) return;
      if (!results.length) body.replaceChildren();
      const offset = results.length;
      results.push(...streams);
      appendStreams(body, results, offset, meta, video, epNum);
    }));
    if (state.streamsContext !== context) return;
    if (!results.length) {
      body.innerHTML = `
        <div class="empty-state">
          <p><strong>No streams found from your installed add-ons.</strong></p>
          <p class="small">Tap <strong>Export All</strong> in Anivio Mobile → Add-ons, then import your bundle in <strong>Profile → Add-ons</strong>.</p>
          <button class="btn-primary btn-sm" id="jumpToAddonsFromStreams">Open Add-ons</button>
        </div>
      `;
      const btn = $("#jumpToAddonsFromStreams");
      if (btn) btn.onclick = () => {
        closeStreams();
        $("#detailsOverlay").classList.add("hidden");
        state.view = "settings";
        state.settingsSubPage = "addons";
        render();
      };
    }
  }

  function appendStreams(body, results, offset, meta, video, epNum) {
    const prog = episodeProgress(showProgress(meta), epNum, video?.season);
    const startSec = prog && !prog.completed ? prog.positionMs / 1000 : 0;

    const batch = document.createElement("div");
    batch.className = "stack";
    batch.innerHTML = results.slice(offset).map((s, i) => `
      <div class="stream-item">
        <div class="badge" style="align-self:flex-start">${esc(s.addonName)}</div>
        <div class="stream-desc">${esc(s.title)}</div>
        <div class="stream-btns">
          <button class="btn-primary btn-sm" data-stream-a4k="${offset + i}">▶ Play (Anime4K)</button>
          <button class="btn-outline btn-sm" data-stream-direct="${offset + i}">Direct Web</button>
          <button class="btn-outline btn-sm" data-stream-mpv="${offset + i}">MPV + Anime4K</button>
        </div>
      </div>
    `).join("");

    batch.querySelectorAll("[data-stream-a4k]").forEach((b) => {
      b.onclick = () => { closeStreams(); startWebPlayer(results[b.dataset.streamA4k], meta, video, epNum, startSec, true); };
    });
    batch.querySelectorAll("[data-stream-direct]").forEach((b) => {
      b.onclick = () => { closeStreams(); startWebPlayer(results[b.dataset.streamDirect], meta, video, epNum, startSec, false); };
    });
    batch.querySelectorAll("[data-stream-mpv]").forEach((b) => {
      b.onclick = () => { closeStreams(); launchMpv(results[b.dataset.streamMpv], meta, video, epNum, startSec); };
    });
    body.append(batch);
  }

  function mediaKeyFor(parentId, ep, season = 1) {
    const seasonKey = Number(season ?? 1) === 1 ? "" : `|s${season}`;
    return `${parentId}${seasonKey}|e${ep || 1}`;
  }

  // --- Anime ID Mapping + Real Filler Classification (mirrors AnimeFillerRepository.kt) ---
  const mappingCache = new Map();
  const fillerCache = new Map();

  async function resolveAnimeMappings(parentId, signal) {
    if (!parentId) return {};
    if (mappingCache.has(parentId)) return mappingCache.get(parentId);
    const provider = String(parentId).split(":")[0].toLowerCase();
    const rawId = String(parentId).split(":")[1];
    if (!["mal", "kitsu", "anilist", "anidb"].includes(provider) || !rawId) return {};
    const out = {};
    if (provider === "mal") out.mal_id = Number(rawId);
    if (provider === "anilist") out.anilist_id = Number(rawId);
    if (provider === "kitsu") out.kitsu_id = Number(rawId);
    try {
      const mapping = await proxyJson(`https://api.ani.zip/mappings?${provider}_id=${encodeURIComponent(rawId)}`, signal);
      Object.assign(out, mapping?.mappings || {});
    } catch { return out; }
    mappingCache.set(parentId, out);
    return out;
  }

  function findAniListEntry(meta) {
    const alId = Number(meta?.anilistId || meta?._mappings?.anilist_id || 0);
    const malId = Number(meta?.malId || meta?._mappings?.mal_id || 0);
    return state.libraryEntries.find((e) => {
      if (alId && Number(e?.media?.id) === alId) return true;
      if (malId && Number(e?.media?.idMal) === malId) return true;
      return false;
    }) || null;
  }

  function progressMeta(p) {
    return {
      id: p.parentMetaId || p.mediaKey?.split("|")[0] || (p.anilistId && `anilist:${p.anilistId}`),
      anilistId: p.anilistId,
      name: p.title,
      type: p.parentMetaType || "anime",
      poster: p.poster,
      background: p.background || p.poster,
      episodes: p.totalEpisodes,
    };
  }

  function episodeProgress(show, ep, season = 1) {
    return show.episodes.get(mediaKeyFor("", ep, season ?? 1));
  }

  function compareEpisodes(a, b) {
    return Number(a.season ?? 1) - Number(b.season ?? 1) || Number(a.episode) - Number(b.episode);
  }

  function showProgress(meta) {
    const maps = meta._mappings || {};
    const ids = new Set([meta.id, maps.kitsu_id && `kitsu:${maps.kitsu_id}`,
      maps.mal_id && `mal:${maps.mal_id}`, maps.anilist_id && `anilist:${maps.anilist_id}`].filter(Boolean));
    const title = meta.name?.trim().toLowerCase();
    const linked = state.progressItems.find(p => ids.has(p.parentMetaId || p.mediaKey?.split("|")[0]) && p.anilistId);
    const entry = findAniListEntry({ ...meta, anilistId: meta.anilistId || maps.anilist_id || linked?.anilistId });
    const anilistId = Number(meta.anilistId || maps.anilist_id || entry?.media?.id || linked?.anilistId || 0);
    if (anilistId) ids.add(`anilist:${anilistId}`);
    const episodes = new Map();
    for (const p of state.progressItems) {
      const parent = p.parentMetaId || p.mediaKey?.split("|")[0];
      if (anilistId && p.anilistId && Number(p.anilistId) !== anilistId) continue;
      const sameTitle = title && p.title?.trim().toLowerCase() === title;
      if (!ids.has(parent) && !(anilistId && Number(p.anilistId) === anilistId) && !sameTitle) continue;
      if (!p.completed && !p.positionMs && p.source !== "pc-manual") continue;
      const key = mediaKeyFor("", p.episode, p.season ?? 1);
      const existing = episodes.get(key);
      if (!existing || existing.updatedAtMs < p.updatedAtMs) episodes.set(key, p);
      const newest = episodes.get(key);
      if (newest.source !== "pc-manual" && (existing?.completed || p.completed)) {
        episodes.set(key, { ...newest, completed: true });
      }
    }

    // A replay of an earlier episode must never lower the furthest watched episode.
    let synced = Number(entry?.progress || 0);
    // A local unwatch can override the last episode in a synced count.
    while (synced > 0) {
      const p = episodes.get(mediaKeyFor("", synced));
      if (p?.source !== "pc-manual" || p.completed) break;
      synced--;
    }
    let completed = synced ? { season: 1, episode: synced, updatedAtMs: Number(entry.updatedAt || 0) * 1000 } : null;
    let resume = null;
    for (const p of episodes.values()) {
      if (p.completed && (!completed || compareEpisodes(p, completed) >= 0)) completed = p;
      if (!p.completed && p.positionMs > 0 && (!resume || p.updatedAtMs > resume.updatedAtMs)) resume = p;
    }
    if (resume && completed && compareEpisodes(resume, completed) <= 0) resume = null;
    const total = Number(entry?.media?.episodes || meta.episodes || meta.videos?.length || 0);
    const finished = (entry?.status === "COMPLETED" && synced === Number(entry.progress)) ||
      (total > 0 && completed?.episode >= total);
    return { episodes, entry, anilistId, synced, completed, resume, total, finished };
  }

  function preferredEpisode(meta, show) {
    if (show.finished) return null;
    if (show.resume) return { ...show.resume, kind: "resume" };
    if (meta.type === "movie") return null;
    if (!show.completed) return show.entry?.status === "CURRENT" ? { kind: "upnext", episode: 1, season: 1 } : null;
    const { episode, season, videoId } = show.completed;
    const next = nextEpisodeFor(meta, { id: videoId, season }, Number(episode));
    return next && { kind: "upnext", episode: next.info.episode, season: next.video.season ?? season ?? 1, video: next.video };
  }

  function isEpisodeWatched(show, ep, season = 1) {
    const local = episodeProgress(show, ep, season);
    if (local?.source === "pc-manual") return local.completed;
    return Boolean(local?.completed || (season === 1 && ep <= show.synced));
  }

  function refreshWatchingViews() {
    if (state.view === "home" || state.view === "library") render();
    if (state.activeMeta && !$("#detailsOverlay").classList.contains("hidden") && !$("#detailPlayBtn")?.disabled) {
      renderDetailsShell(state.activeMeta);
    }
  }

  function storeProgress(entries) {
    const byKey = new Map(state.progressItems.map(p => [p.mediaKey, p]));
    let changed = false;
    for (const entry of entries) {
      const existing = byKey.get(entry.mediaKey);
      if (existing && existing.updatedAtMs >= entry.updatedAtMs) continue;
      byKey.set(entry.mediaKey, entry);
      changed = true;
    }
    if (!changed) return false;
    state.progressItems = [...byKey.values()].sort((a, b) => (b.updatedAtMs || 0) - (a.updatedAtMs || 0));
    return true;
  }

  function episodeMark(meta, show, video, watched, updatedAtMs) {
    const { season, episode } = video;
    const previous = episodeProgress(show, episode, season);
    return {
      mediaKey: previous?.mediaKey || mediaKeyFor(meta.id, episode, season),
      parentMetaId: previous?.parentMetaId || meta.id,
      parentMetaType: meta.type,
      anilistId: show.anilistId || null,
      videoId: video.id, season, episode,
      title: meta.name, episodeTitle: video.title || video.name || "",
      poster: meta.background || meta.poster || "",
      totalEpisodes: show.total,
      source: "pc-manual",
      completed: watched,
      positionMs: watched ? previous?.positionMs || 0 : 0,
      durationMs: previous?.durationMs || 0,
      updatedAtMs,
    };
  }

  async function markEpisodes(meta, videos, watched) {
    const show = showProgress(meta);
    const timestamp = Date.now();
    const items = videos.map(video => episodeMark(meta, show, video, watched, timestamp));
    const bulk = items.length > 1;
    try {
      const response = await api(bulk ? "/api/progress/watched" : "/api/progress", {
        method: "POST", body: JSON.stringify(bulk ? { items } : items[0]),
      });
      const saved = bulk ? response.items : [response.entry];
      if (storeProgress(saved)) refreshWatchingViews();
      const last = videos[videos.length - 1];
      toast(bulk ? `Marked ${saved.length} episodes as watched` : `Episode ${last.episode} marked as ${watched ? "watched" : "unwatched"}`);
      if (watched && last.season === 1 && (bulk || last.episode === show.synced + 1)) {
        await saveAniListProgress(show.anilistId, last.episode, last.episode === show.total ? "COMPLETED" : "CURRENT");
      }
    } catch (err) {
      toast(`Could not save episode status: ${err.message}`);
    }
  }

  function openEpisodeMenu(event, meta, video) {
    event.preventDefault();
    const menu = $("#episodeMenu");
    const action = $("#episodeWatchAction");
    const previousAction = $("#episodePreviousAction");
    const rect = event.currentTarget.getBoundingClientRect();
    const show = showProgress(meta);
    const watched = isEpisodeWatched(show, video.episode, video.season);
    const previous = orderedEpisodes(meta).filter(v =>
      compareEpisodes(v, video) < 0 && v.available !== false &&
      !(v.released && Date.parse(v.released) > Date.now()) &&
      !isEpisodeWatched(show, v.episode, v.season)
    );
    action.textContent = watched ? "Mark as unwatched" : "Mark as watched";
    action.onclick = () => {
      menu.hidePopover();
      markEpisodes(meta, [video], !watched);
    };
    previousAction.hidden = previous.length === 0;
    previousAction.onclick = () => {
      menu.hidePopover();
      markEpisodes(meta, previous, true);
    };
    menu.showPopover();
    const x = event.clientX || rect.left;
    const y = event.clientY || rect.top;
    menu.style.left = `${Math.max(8, Math.min(x, innerWidth - menu.offsetWidth - 8))}px`;
    menu.style.top = `${Math.max(8, Math.min(y, innerHeight - menu.offsetHeight - 8))}px`;
    action.focus({ preventScroll: true });
  }

  async function fetchFillerMap(parentId, preloadedMappings = null) {
    if (!parentId) return {};
    if (fillerCache.has(parentId)) return fillerCache.get(parentId);
    const provider = String(parentId).split(":")[0].toLowerCase();
    const rawId = String(parentId).split(":")[1];
    if (!["mal", "kitsu", "anilist", "anidb"].includes(provider) || !rawId) return {};

    const maps = preloadedMappings || await resolveAnimeMappings(parentId);
    const malId = provider === "mal" ? Number(rawId) : Number(maps?.mal_id || 0);
    if (!malId) return {};

    const result = {};
    try {
      const resp = await proxyJson(`https://jikan.lucashdo.com/v1/anime/${malId}/episodes?page=1`);
      for (const ep of resp?.data || []) {
        const num = Number(ep?.number || ep?.mal_id || 0);
        if (num > 0 && (ep.filler !== undefined || ep.recap !== undefined)) {
          result[num] = { filler: Boolean(ep.filler), recap: Boolean(ep.recap) };
        }
      }
    } catch {}
    fillerCache.set(parentId, result);
    return result;
  }

  function fillerBadgeHtml(classification) {
    const vis = state.settings.fillerVisibility || "filler_only";
    if (vis === "hidden" || !classification) return "";
    const includeRecap = state.settings.includeRecapAsFiller !== false;
    const isFiller = classification.filler === true || (includeRecap && classification.recap === true);
    if (vis === "filler_only" && !isFiller) return "";
    const style = state.settings.fillerBadgeStyle || "amber_pill";
    const label = isFiller ? (classification.recap && !classification.filler ? "Recap" : "Filler") : "Canon";
    return `<span class="filler-badge ${esc(style)} ${isFiller ? "is-filler" : "is-canon"}">${label}</span>`;
  }

  // --- Skip Segment Fetchers: IntroDB + SkipDB + AniSkip ---
  function extractImdbId(meta, video) {
    const candidates = [
      meta?.imdb_id,
      meta?.imdbId,
      meta?._mappings?.imdb_id,
      meta?.id,
      video?.id,
    ];
    for (const c of candidates) {
      const m = String(c || "").match(/(tt\d{5,10})/);
      if (m) return m[1];
    }
    return null;
  }

  function extractMalId(meta) {
    if (meta?.mal_id || meta?.malId || meta?._mappings?.mal_id) {
      return String(meta.mal_id || meta.malId || meta._mappings.mal_id);
    }
    const id = String(meta?.id || "");
    const m = id.match(/^mal:(\d+)/i);
    if (m) return m[1];
    return null;
  }

  async function fetchSkipIntervals(meta, video, epNum, durationSec = 0) {
    const intervals = [];
    const imdbId = extractImdbId(meta, video);
    const malId = extractMalId(meta);
    const season = Number(video?.season ?? 1);
    const ep = Number(epNum || 1);
    const dur = Math.max(0, Math.round(durationSec || 0));

    const tasks = [];

    // 1. IntroDB
    if (imdbId) {
      const isMovie = meta?.type === "movie";
      const introUrl = isMovie
        ? `https://api.introdb.app/segments?imdb_id=${encodeURIComponent(imdbId)}&is_movie=true`
        : `https://api.introdb.app/segments?imdb_id=${encodeURIComponent(imdbId)}&season=${season}&episode=${ep}`;
      tasks.push(
        proxyJson(introUrl).then((data) => {
          for (const key of ["intro", "outro", "recap"]) {
            const seg = data?.[key];
            if (seg && typeof seg.start_sec === "number" && typeof seg.end_sec === "number" && seg.end_sec > seg.start_sec) {
              intervals.push({ start: seg.start_sec, end: seg.end_sec, type: key, provider: "IntroDB" });
            } else if (seg && typeof seg.start_ms === "number" && typeof seg.end_ms === "number" && seg.end_ms > seg.start_ms) {
              intervals.push({ start: seg.start_ms / 1000, end: seg.end_ms / 1000, type: key, provider: "IntroDB" });
            }
          }
        }).catch(() => {})
      );

      // 2. SkipDB
      const skipDbUrl = `https://api.skipdb.tv/api/segments?imdb_id=${encodeURIComponent(imdbId)}&season=${season}&episode=${ep}${dur > 0 ? `&duration=${dur}` : ""}`;
      tasks.push(
        proxyJson(skipDbUrl).then((data) => {
          const segs = data?.segments || {};
          for (const [k, seg] of Object.entries(segs)) {
            if (!seg || seg.match === "out-of-range") continue;
            if (typeof seg.start_ms === "number" && typeof seg.end_ms === "number" && seg.end_ms > seg.start_ms) {
              const type = ["intro", "recap", "outro", "preview"].includes(k) ? k : "intro";
              intervals.push({ start: seg.start_ms / 1000, end: seg.end_ms / 1000, type, provider: "SkipDB" });
            }
          }
        }).catch(() => {})
      );
    }

    // 3. AniSkip (MAL ID) — keep exact segment type (op -> intro, mixed-op, ed -> outro, mixed-ed, recap)
    if (malId) {
      const aniUrl = `https://api.aniskip.com/v2/skip-times/${encodeURIComponent(malId)}/${ep}?types=op&types=ed&types=recap&types=mixed-op&types=mixed-ed&episodeLength=${dur}`;
      tasks.push(
        proxyJson(aniUrl).then((data) => {
          for (const r of data?.results || []) {
            const iv = r?.interval;
            if (!iv || typeof iv.startTime !== "number" || typeof iv.endTime !== "number" || iv.endTime <= iv.startTime) continue;
            const rawType = String(r.skipType || "").toLowerCase();
            const type = rawType === "op" ? "intro"
              : rawType === "ed" ? "outro"
              : rawType;
            intervals.push({ start: iv.startTime, end: iv.endTime, type, provider: "AniSkip" });
          }
        }).catch(() => {})
      );
    }

    await Promise.all(tasks);

    // Dedupe by type keeping highest priority provider (AniSkip / IntroDB / SkipDB)
    const unique = [];
    for (const iv of intervals) {
      if (!unique.some((u) => u.type === iv.type && Math.abs(u.start - iv.start) < 8)) {
        unique.push(iv);
      }
    }
    return unique.sort((a, b) => a.start - b.start);
  }

  function imdbBadgeHtml(rating, extraClass = "") {
    if (!rating) return "";
    return `<span class="imdb-pill ${extraClass}"><img class="imdb-logo" src="/app/assets/imdb.png" alt="IMDb" /><span>${esc(rating)}</span></span>`;
  }

  function renderSkipMarkers() {
    const layer = $("#timelineSkipLayer");
    const v = $("#videoEl");
    if (!layer || !v.duration) return;
    const dur = v.duration;
    layer.innerHTML = state.player.skipIntervals.map((iv) => {
      const left = Math.max(0, (iv.start / dur) * 100);
      const width = Math.max(0.4, ((iv.end - iv.start) / dur) * 100);
      const cls = iv.type === "outro" ? "skip-marker outro" : "skip-marker";
      return `<span class="${cls}" style="left:${left}%;width:${width}%"></span>`;
    }).join("");
    const info = $("#pSkipInfo");
    if (info) {
      if (state.player.skipIntervals.length) {
        const provs = [...new Set(state.player.skipIntervals.map((x) => x.provider))].join(" + ");
        info.textContent = `${provs} ready`;
        info.classList.remove("hidden");
      } else {
        info.classList.add("hidden");
      }
    }
  }

  function revealPlayerControls() {
    const stage = $("#playerStage");
    if (!stage) return;
    stage.classList.remove("controls-hidden");
    clearTimeout(state.player.hideControlsTimer);
    const v = $("#videoEl");
    if (!v.paused) {
      state.player.hideControlsTimer = setTimeout(() => {
        if (!$("#videoEl").paused && !$("#playerOverlay").classList.contains("hidden")) {
          stage.classList.add("controls-hidden");
        }
      }, 2800);
    }
  }

  function updatePlayerTimelineAndSkip() {
    const v = $("#videoEl");
    const cur = v.currentTime || 0;
    const dur = v.duration || 0;
    $("#pTimeText").textContent = `${fmtTime(cur * 1000)} / ${fmtTime(dur * 1000)}`;
    $("#pPlayPauseBtn").textContent = v.paused ? "▶" : "❚❚";
    if (dur > 0) {
      const pct = Math.min(100, (cur / dur) * 100);
      $("#timelinePlayed").style.width = `${pct}%`;
      $("#timelineRange").value = Math.round((cur / dur) * 1000);
      if (v.buffered && v.buffered.length) {
        const bufEnd = v.buffered.end(v.buffered.length - 1);
        $("#timelineBuffered").style.width = `${Math.min(100, (bufEnd / dur) * 100)}%`;
      }
    }

    // Active skip segment check
    const active = state.player.skipIntervals.find((iv) => cur >= iv.start && cur < iv.end - 1);
    const skipBtn = $("#skipSegmentBtn");
    const nextFloat = $("#nextEpFloatBtn");
    if (active) {
      const autoKey = `${active.type}:${Math.round(active.start)}`;
      const shouldAuto =
        (active.type === "intro" && state.settings.autoSkipIntro) ||
        (active.type === "outro" && state.settings.autoSkipOutro) ||
        (active.type === "recap" && state.settings.autoSkipRecap);
      if (shouldAuto && !state.player.autoSkippedKeys.has(autoKey)) {
        state.player.autoSkippedKeys.add(autoKey);
        v.currentTime = active.end;
        toast(`Auto-skipped ${active.type} (${active.provider})`);
        return;
      }
      const lbl = active.type === "intro" ? "Skip Intro" : (active.type === "outro" ? "Skip Outro" : "Skip Recap");
      $("#skipSegmentLabel").textContent = lbl;
      $("#skipProviderTag").textContent = active.provider;
      skipBtn.onclick = () => { v.currentTime = active.end; };
      skipBtn.classList.remove("hidden");

      const showNext = state.settings.showNextAtOutro && active.type === "outro";
      nextFloat.classList.toggle("hidden", !showNext);
    } else {
      skipBtn.classList.add("hidden");
      nextFloat.classList.toggle("hidden", !(state.settings.showNextAtOutro && dur > 60 && cur >= dur - 25));
    }
  }

  // --- Playback ---
  async function launchMpv(stream, meta, video, epNum, startSeconds = 0) {
    try {
      toast("Opening in MPV with Anime4K…");
      await api("/api/mpv/launch", {
        method: "POST",
        body: JSON.stringify({
          url: stream.url,
          title: `${meta.name} · Ep ${epNum}`,
          startSeconds,
          headers: stream.headers || {},
          preset: state.settings.anime4kPreset,
          anime4kEnabled: Boolean(state.settings.anime4kEnabled),
          preferredAudio: state.settings.preferredAudio,
          meta: {
            mediaKey: mediaKeyFor(meta.id, epNum, video?.season),
            parentMetaId: meta.id,
            parentMetaType: meta.type,
            season: video?.season,
            videoId: video?.id,
            totalEpisodes: meta.videos?.length || meta.episodes,
            anilistId: meta.anilistId || null,
            title: meta.name,
            poster: meta.background || meta.poster || "",
            episode: epNum,
            episodeTitle: video?.title || video?.name || "",
          },
        }),
      });
      toast("Playing in MPV!");
    } catch (e) { toast(`MPV error: ${e.message}`); }
  }

  function normalizeSubLangName(raw) {
    const s = String(raw || "").trim();
    const low = s.toLowerCase();
    const map = {
      en: "English", eng: "English", english: "English",
      ar: "Arabic", ara: "Arabic", arabic: "Arabic",
      ja: "Japanese", jpn: "Japanese", japanese: "Japanese",
      es: "Spanish", spa: "Spanish", spanish: "Spanish",
      fr: "French", fre: "French", fra: "French", french: "French",
      de: "German", ger: "German", deu: "German", german: "German",
      pt: "Portuguese", por: "Portuguese", pob: "Portuguese (BR)",
      it: "Italian", ita: "Italian",
      ru: "Russian", rus: "Russian",
      ko: "Korean", kor: "Korean",
      zh: "Chinese", zho: "Chinese", chi: "Chinese",
      tr: "Turkish", tur: "Turkish",
      id: "Indonesian", ind: "Indonesian",
    };
    return map[low] || (s.length ? s : "Other");
  }

  // --- External Add-on Subtitles Fetcher (OpenSubtitles, SubMaker, etc.) ---
  async function fetchAddonSubtitles(meta, video, epNum) {
    const type = meta?.type || "series";
    let imdbId = extractImdbId(meta, video);
    if (!imdbId && meta?.id && !meta._mappings) {
      const maps = await resolveAnimeMappings(meta.id).catch(() => ({}));
      if (maps?.imdb_id) imdbId = maps.imdb_id;
    }
    const season = Number(video?.season ?? 1);
    const ep = Number(epNum || 1);
    const candidates = [];
    if (imdbId) {
      candidates.push({ type: meta?.type === "movie" ? "movie" : "series", id: meta?.type === "movie" ? imdbId : `${imdbId}:${season}:${ep}` });
      if (season !== 1 && meta?.type !== "movie") {
        candidates.push({ type: "series", id: `${imdbId}:1:${ep}` });
      }
    }
    if (video?.id) candidates.push({ type, id: video.id });
    if (meta?.id?.startsWith("kitsu:")) {
      candidates.push({ type: "series", id: `${meta.id}:${ep}` });
      candidates.push({ type: "anime", id: `${meta.id}:${ep}` });
    }
    const uniq = candidates.filter((c, i, arr) => arr.findIndex((x) => x.type === c.type && x.id === c.id) === i);
    const out = [];
    const seenUrls = new Set();

    await Promise.all(
      state.addons.filter((a) => a.enabled).map(async (addon) => {
        const manifest = state.manifests.get(addon.url);
        if (!manifest || manifest._error) return;
        const subRes = parseResources(manifest).find((r) => r.name === "subtitles");
        if (!subRes) return;
        const match = uniq.find((c) => {
          const tOk = !subRes.types.length || subRes.types.includes(c.type);
          const pOk = !subRes.idPrefixes.length || subRes.idPrefixes.some((p) => c.id.startsWith(p));
          return tOk && pOk;
        }) || uniq[0];
        if (!match) return;
        const url = `${addonBase(addon.url)}/subtitles/${encodeURIComponent(match.type)}/${encodeURIComponent(match.id)}.json${addonQuery(addon.url)}`;
        try {
          const data = await proxyJson(url);
          for (const s of data?.subtitles || []) {
            if (!s?.url || seenUrls.has(s.url)) continue;
            // Skip SubMaker's non-subtitle utility link ("Sub Toolbox") so it doesn't show up as a fake language
            const sidLow = String(s.id || "").toLowerCase();
            const langLow = String(s.lang || "").toLowerCase();
            if (sidLow === "sub_toolbox" || langLow === "sub toolbox" || String(s.url).includes("/sub-toolbox/")) continue;
            seenUrls.add(s.url);
            const addonName = addon.name || manifest.name || "Addon";
            const rawLang = s.lang || "und";
            const langLabel = normalizeSubLangName(rawLang);
            out.push({
              url: s.url,
              lang: rawLang,
              langLabel,
              addonName,
              label: s.name || s.title || `${langLabel} · ${addonName}`,
            });
          }
        } catch {}
      })
    );

    const pref = normalizeSubLangName(state.settings.preferredSubLang || "eng").toLowerCase();
    out.sort((a, b) => {
      const aMatch = a.langLabel.toLowerCase() === pref ? 0 : 1;
      const bMatch = b.langLabel.toLowerCase() === pref ? 0 : 1;
      if (aMatch !== bMatch) return aMatch - bMatch;
      return a.langLabel.localeCompare(b.langLabel);
    });
    return out;
  }

  let desktopEpisode = null;
  let desktopSessionId = 0;

  function orderedEpisodes(meta) {
    return (meta.videos || []).map((v, index) => ({
      ...v, season: Number(v.season ?? 1), episode: Number(v.episode ?? v.number ?? index + 1),
    })).sort(compareEpisodes);
  }

  function nextEpisodeFor(meta, video, epNum) {
    if (meta.type === "movie") return null;
    const videos = orderedEpisodes(meta);
    const current = videos.find(v => video?.id && v.id === video.id)
      || { season: Number(video?.season ?? 1), episode: epNum };
    const next = videos.find(v => v.season > 0 && compareEpisodes(v, current) > 0);
    if (!next && (videos.length || (meta.episodes && epNum >= meta.episodes))) return null;
    if (next?.available === false || (next?.released && Date.parse(next.released) > Date.now())) return null;
    const episode = next?.episode ?? epNum + 1;
    const cls = meta._fillerMap?.[episode];
    return {
      video: next || { episode, season: video?.season },
      info: {
        episode,
        title: next?.title || next?.name || `Episode ${episode}`,
        thumbnail: next?.thumbnail || meta.background || meta.poster || "",
        isFiller: Boolean(cls?.filler),
        isRecap: Boolean(cls?.recap),
      },
    };
  }

  function matchingSource(stream, choices) {
    if (stream.bingeGroup) return choices.find(s => s.bingeGroup === stream.bingeGroup);
    const sameAddon = choices.filter(s => stream.addonUrl
      ? s.addonUrl === stream.addonUrl
      : stream.addonName && s.addonName === stream.addonName);
    return sameAddon.find(s => s.name === stream.name) || sameAddon[0];
  }

  async function updateDesktopMetadata(current) {
    const { meta, video, epNum, sessionId } = current;
    const send = data => {
      if (current === desktopEpisode) window.anivioDesktop.updateEpisode(sessionId, data);
    };
    // Resume and phone handoff can arrive without the episode list.
    if (!meta.videos?.length && meta.id && meta.type !== "movie") {
      current.details = fetchMetaDetails(meta).then(details => {
        if (!details?.videos?.length) return;
        Object.assign(meta, { videos: details.videos, type: details.type || meta.type });
        send({ nextEpisodeInfo: nextEpisodeFor(meta, video, epNum)?.info || null, totalEpisodes: meta.videos.length });
      });
    }
    if (!meta._mappings && meta.id) {
      const maps = await resolveAnimeMappings(meta.id).catch(() => ({}));
      meta._mappings = maps;
      meta.anilistId ||= maps?.anilist_id;
      meta.malId ||= maps?.mal_id;
      send({ anilistId: meta.anilistId });
    }
    if (current !== desktopEpisode) return;
    fetchSkipIntervals(meta, video, epNum).then(skipIntervals => send({ skipIntervals })).catch(() => {});
    fetchAddonSubtitles(meta, video, epNum).then(externalSubs => send({ externalSubs })).catch(() => {});
  }

  function firstMatchingStream(requests, source) {
    return Promise.any(requests.map(async request => {
      const choices = await request;
      const selected = source ? matchingSource(source, choices) : choices[0];
      if (!selected) throw new Error("No matching source");
      return selected;
    })).catch(() => null);
  }

  async function prepareNextEpisode(current) {
    const { meta, stream, video, epNum } = current;
    await current.details;
    const next = nextEpisodeFor(meta, video, epNum);
    if (!next || current !== desktopEpisode) return null;
    const requests = searchStreams(meta, next.video, next.info.episode);
    // Start as soon as a compatible provider replies, even if other add-ons are slow.
    const match = await firstMatchingStream(requests, stream);
    return { ...next, requests, match };
  }

  async function playNextDesktopEpisode(current) {
    if (current.switching) return;
    current.switching = true;
    const next = await (current.preload ||= prepareNextEpisode(current));
    if (current !== desktopEpisode) return;
    if (next?.match) {
      const result = await startWebPlayer(next.match, current.meta, next.video, next.info.episode, 0, current.useAnime4k, current)
        .catch(() => null);
      if (result?.ok || desktopEpisode !== current) return;
    }
    // Return to the picker only if the source is missing or MPV could not open it.
    await window.anivioDesktop.closePlayer(current.sessionId);
    if (desktopEpisode && desktopEpisode !== current) return;
    if (next) openStreamsForEpisode(current.meta, next.video, next.info.episode, next.requests);
    else toast("No next episode available.");
  }

  async function startWebPlayer(stream, meta, video, epNum, startSeconds = 0, useAnime4k = state.settings.anime4kEnabled, previous = null) {
    const streamSource = { addonName: stream.addonName, name: stream.name, bingeGroup: stream.bingeGroup };
    // Inside Anivio Desktop, always use embedded lossless MPV with live Anime4K, subs & AutoSync HUD!
    if (window.anivioDesktop?.isDesktop) {
      epNum = Number(epNum);
      const sessionId = ++desktopSessionId;
      const nextEpisodeInfo = nextEpisodeFor(meta, video, epNum)?.info || null;
      const result = await window.anivioDesktop.play({
        sessionId,
        replaceSession: previous?.sessionId,
        streamUrl: stream.url,
        headers: stream.headers || {},
        title: meta.name || "Anivio",
        subtitle: `Episode ${epNum}${video?.title ? " · " + video.title : ""}`,
        mediaKey: mediaKeyFor(meta.id, epNum, video?.season),
        parentMetaId: meta.id,
        parentMetaType: meta.type,
        videoId: video?.id,
        season: video?.season,
        streamSource,
        anilistId: meta.anilistId || null,
        poster: meta.background || meta.poster || "",
        episode: epNum,
        episodeTitle: video?.title || video?.name || "",
        totalEpisodes: meta.videos?.length || meta.episodes || 0,
        startSeconds: Number(startSeconds || 0),
        preset: state.settings.anime4kPreset || "ULTRA",
        anime4kEnabled: Boolean(useAnime4k),
        preferredAudio: state.settings.preferredAudio || ["jpn", "ja", "eng"],
        preferredSubLang: state.settings.preferredSubLang || "eng",
        autoSyncSubs: Boolean(state.settings.autoSyncSubs),
        subScale: Number(state.settings.subScale || 1),
        subStyle: state.settings.subStyle || null,
        playbackSpeed: Number(state.settings.playbackSpeed || 1),
        autoSkipIntro: Boolean(state.settings.autoSkipIntro),
        autoSkipOutro: Boolean(state.settings.autoSkipOutro),
        autoSkipRecap: Boolean(state.settings.autoSkipRecap),
        autoSkipTypes: state.settings.autoSkipTypes || [],
        playerShortcuts: window.playerShortcuts.bindings(state.settings),
        showTimelineSegments: state.settings.showTimelineSegments !== false,
        showNextAtOutro: state.settings.showNextAtOutro !== false,
        nextEpisodeInfo,
        hasNext: Boolean(nextEpisodeInfo),
      });
      if (!result?.ok) return result;
      desktopEpisode = { sessionId, meta, video, epNum, stream, useAnime4k };
      updateDesktopMetadata(desktopEpisode);
      return result;
    }

    closePlayer(false);
    $("#playerOverlay").classList.remove("hidden");
    const keys = window.playerShortcuts.bindings(state.settings);
    window.playerShortcuts.applyHints(keys, "web");
    $("#playerLoading").classList.remove("hidden");
    $("#playerLoadingText").textContent = useAnime4k ? `Starting Anime4K (${state.settings.anime4kPreset})…` : "Loading stream…";
    $("#playerTitle").textContent = meta.name || "Anivio";
    $("#playerSub").textContent = `Episode ${epNum}${video?.title ? " · " + video.title : ""}`;
    $("#playerA4kToggle").textContent = useAnime4k ? `✦ Anime4K: ${state.settings.anime4kPreset}` : "Anime4K: Off";
    $("#playerA4kToggle").classList.toggle("off", !useAnime4k);
    const v = $("#videoEl");

    state.player = {
      keys,
      sessionId: null, hls: null, meta, video, epNumber: epNum,
      originalUrl: stream.url, originalHeaders: stream.headers || {},
      streamSource,
      anime4kActive: useAnime4k, lastSyncedPos: -1, watchedReported: false,
      skipIntervals: [], autoSkippedKeys: new Set(), hideControlsTimer: null,
    };
    v.playbackRate = Number(state.settings.playbackSpeed || 1);
    if ($("#playerSpeedSelect")) $("#playerSpeedSelect").value = String(v.playbackRate);
    $("#playerNextBtn")?.classList.remove("hidden");
    $("#skipSegmentBtn")?.classList.add("hidden");
    $("#nextEpFloatBtn")?.classList.add("hidden");
    $("#pSkipInfo")?.classList.add("hidden");
    revealPlayerControls();

    // Load IntroDB + SkipDB + AniSkip intervals in background
    fetchSkipIntervals(meta, video, epNum, v.duration || 0).then((ivs) => {
      if (state.player.meta?.id === meta.id && state.player.epNumber === epNum) {
        state.player.skipIntervals = ivs;
        renderSkipMarkers();
      }
    });

    try {
      const needsBrowserTranscode = /\.(mkv|avi|wmv|flv)(\?|$)|x265|hevc|truehd|dts|flac|eac3|ac3|10-?bit/i.test(String(stream.url || "") + " " + String(stream.title || ""));
      const shouldTranscode = useAnime4k || needsBrowserTranscode;
      if (shouldTranscode && !useAnime4k) {
        $("#playerLoadingText").textContent = "Converting MKV/HEVC for browser (or click Open in MPV)…";
      }
      let url = stream.url;
      if (shouldTranscode) {
        const sess = await api("/api/sessions", {
          method: "POST",
          body: JSON.stringify({
            url: stream.url, headers: stream.headers || {},
            title: `${meta.name} Ep ${epNum}`, startSeconds,
            preset: state.settings.anime4kPreset, resolution: state.settings.anime4kResolution,
            bitrateKbps: 16000, mediaKey: mediaKeyFor(meta.id, epNum),
            preferredAudio: state.settings.preferredAudio,
            codec: "h264",
            enhance: Boolean(useAnime4k),
          }),
        });
        state.player.sessionId = sess.sessionId;
        url = sess.playlistPath;
      }

      if (url.includes(".m3u8") && window.Hls?.isSupported()) {
        const hls = new window.Hls({ maxBufferLength: 30 });
        state.player.hls = hls;
        hls.loadSource(url);
        hls.attachMedia(v);
        hls.on(window.Hls.Events.MANIFEST_PARSED, () => {
          if (!shouldTranscode && startSeconds > 0) v.currentTime = startSeconds;
          v.play().catch(() => {});
          $("#playerLoading").classList.add("hidden");
        });
        hls.on(window.Hls.Events.ERROR, (_, d) => {
          if (d.fatal) { $("#playerLoading").classList.add("hidden"); toast("Playback error — try Open in MPV"); }
        });
      } else {
        v.src = url;
        v.addEventListener("loadedmetadata", () => {
          if (!shouldTranscode && startSeconds > 0) v.currentTime = startSeconds;
          v.play().catch(() => {});
          $("#playerLoading").classList.add("hidden");
        }, { once: true });
        v.addEventListener("error", () => {
          $("#playerLoading").classList.add("hidden");
          toast("Codec not supported in browser — turn on Anime4K or click Open in MPV");
        }, { once: true });
      }
      return { ok: true };
    } catch (e) {
      $("#playerLoading").classList.add("hidden");
      toast(`Failed: ${e.message}`);
      closePlayer();
      return { ok: false };
    }
  }

  async function syncProgress(force = false) {
    const p = state.player;
    const v = $("#videoEl");
    if (!p.meta) return;
    const pos = Math.floor((v.currentTime || 0) * 1000);
    const dur = Math.floor((v.duration || 0) * 1000);
    if (pos < 1000) return;
    if (!force && Math.abs(pos - p.lastSyncedPos) < 5000) return;
    p.lastSyncedPos = pos;
    try {
      const { entry } = await api("/api/progress", {
        method: "POST",
        body: JSON.stringify({
          mediaKey: mediaKeyFor(p.meta.id, p.epNumber, p.video?.season),
          parentMetaId: p.meta.id,
          parentMetaType: p.meta.type,
          videoId: p.video?.id,
          season: p.video?.season,
          totalEpisodes: p.meta.videos?.length || p.meta.episodes,
          anilistId: p.meta.anilistId || null,
          title: p.meta.name,
          poster: p.meta.background || p.meta.poster || "",
          episode: p.epNumber,
          episodeTitle: p.video?.title || p.video?.name || "",
          positionMs: pos, durationMs: dur,
          streamUrl: p.originalUrl, headers: p.originalHeaders, streamSource: p.streamSource,
          source: "pc-web", updatedAtMs: Date.now(),
        }),
      });
      if (storeProgress([entry]) && !state.player.meta) refreshWatchingViews();
    } catch {}
    if (!p.watchedReported && dur > 30000 && pos / dur >= 0.85 && p.meta.anilistId) {
      p.watchedReported = true;
      saveAniListProgress(p.meta.anilistId, p.epNumber);
    }
  }

  function closePlayer(hide = true) {
    window.playerShortcuts.hideIndicator();
    if (state.player.meta) syncProgress(true);
    if (state.player.hls) { state.player.hls.destroy(); state.player.hls = null; }
    if (state.player.sessionId) {
      fetch(`/api/sessions/${state.player.sessionId}?keepCache=1`, { method: "DELETE" }).catch(() => {});
      state.player.sessionId = null;
    }
    const v = $("#videoEl");
    v.pause(); v.removeAttribute("src"); v.load();
    state.player.meta = null;
    if (hide) {
      $("#playerOverlay").classList.add("hidden");
      if (state.activeMeta && !$("#detailsOverlay").classList.contains("hidden")) {
        renderDetailsShell(state.activeMeta);
      }
    }
  }

  // --- Rendering ---
  function heroSlideHtml(item, idx) {
    const bg = item.background || item.banner || item.poster || "";
    const metaBits = [
      item.type ? item.type.toUpperCase() : "",
      item.releaseInfo || item.year || "",
      ...(item.genres || []).slice(0, 3),
    ].filter(Boolean);
    return `
      <div class="hero-slide ${idx === state.heroIndex ? "active" : ""}" data-hero-idx="${idx}">
        <img class="hero-bg" src="${esc(bg)}" alt="" />
        <div class="hero-scrim"></div>
        <div class="hero-content">
          ${item.logo ? `<img class="hero-logo" src="${esc(item.logo)}" alt="${esc(item.name)}" />` : `<h1 class="hero-title">${esc(item.name)}</h1>`}
          <div class="hero-meta-line">
            ${imdbBadgeHtml(item.imdbRating)}
            ${metaBits.map((b) => `<span>${esc(b)}</span>`).join('<span class="hero-meta-dot">•</span>')}
          </div>
          ${item.description ? `<p class="hero-desc">${esc(item.description)}</p>` : ""}
          <div class="hero-actions">
            <button class="btn-primary" data-hero-open="${idx}">▶ Watch Now</button>
            <button class="btn-outline" data-hero-open="${idx}">Details</button>
          </div>
        </div>
      </div>
    `;
  }

  function renderHomeHeroOnly() {
    const wrap = $(".hero-wrap");
    if (!wrap || !state.heroItems.length) return;
    wrap.querySelectorAll(".hero-slide").forEach((el) => el.remove());
    wrap.insertAdjacentHTML("afterbegin", state.heroItems.map((it, i) => heroSlideHtml(it, i)).join(""));
    wrap.querySelectorAll(".hero-dot").forEach((d, i) => d.classList.toggle("active", i === state.heroIndex));
    wrap.querySelectorAll("[data-hero-open]").forEach((b) => {
      b.onclick = () => openDetails(state.heroItems[Number(b.dataset.heroOpen)]);
    });
  }

  function setHeroIndex(idx) {
    if (!state.heroItems.length) return;
    state.heroIndex = (idx + state.heroItems.length) % state.heroItems.length;
    const wrap = $(".hero-wrap");
    if (!wrap) return;
    wrap.querySelectorAll(".hero-slide").forEach((s, i) => s.classList.toggle("active", i === state.heroIndex));
    wrap.querySelectorAll(".hero-dot").forEach((d, i) => d.classList.toggle("active", i === state.heroIndex));
  }

  function startHeroAutoRotate() {
    if (state.heroTimer) clearInterval(state.heroTimer);
    if (state.heroItems.length <= 1) return;
    state.heroTimer = setInterval(() => {
      if (state.view === "home" && $("#detailsOverlay").classList.contains("hidden")) {
        setHeroIndex(state.heroIndex + 1);
      }
    }, 8000);
  }

  function posterCardHtml(item, badge = "") {
    const isLand = state.settings.posterStyle === "landscape";
    const img = isLand ? (item.background || item.banner || item.poster) : item.poster;
    const hideLabels = Boolean(state.settings.hideLabels);
    const badgeHtml = item.imdbRating && !badge
      ? imdbBadgeHtml(item.imdbRating, "poster-badge")
      : (badge ? `<span class="poster-badge">${esc(badge)}</span>` : "");
    return `
      <div class="poster-card ${isLand ? "landscape" : ""}" data-preview='${esc(JSON.stringify(item))}'>
        <div class="poster-frame">
          ${img ? `<img src="${esc(img)}" loading="lazy" alt="" />` : ""}
          ${badgeHtml}
        </div>
        ${hideLabels ? "" : `
          <div class="poster-name">${esc(item.name)}</div>
          ${item.releaseInfo ? `<div class="poster-year">${esc(item.releaseInfo)}</div>` : ""}
        `}
      </div>
    `;
  }

  function buildContinueWatchingItems() {
    const out = [];
    const seenShowKeys = new Set();
    const candidates = state.progressItems.map(progressMeta);
    for (const { media: m, status } of state.libraryEntries) {
      if (status !== "CURRENT" || !m) continue;
      candidates.push({
        id: `anilist:${m.id}`, anilistId: m.id, malId: m.idMal, type: "anime",
        name: m.title?.userPreferred || m.title?.english || m.title?.romaji,
        poster: m.coverImage?.extraLarge || m.coverImage?.large,
        background: m.bannerImage, episodes: m.episodes,
        genres: m.genres || [], releaseInfo: String(m.seasonYear || ""),
      });
    }
    for (const preview of candidates) {
      const key = preview.anilistId ? `anilist:${preview.anilistId}` : preview.id;
      if (!key || seenShowKeys.has(key)) continue;
      seenShowKeys.add(key);
      const show = showProgress(preview);
      if (show.anilistId && key !== `anilist:${show.anilistId}`) {
        if (seenShowKeys.has(`anilist:${show.anilistId}`)) continue;
        seenShowKeys.add(`anilist:${show.anilistId}`);
      }
      const target = preferredEpisode(preview, show);
      if (!target) continue;
      const m = show.entry?.media;
      const poster = m?.coverImage?.extraLarge || m?.coverImage?.large || preview.poster;
      const img = (state.settings.cwStyle === "poster" ? poster : m?.bannerImage || preview.background) || poster;
      const title = preview.name || "Episode";
      const ep = `${target.season > 1 ? "S" + target.season + " · " : ""}Ep ${target.episode}`;
      if (target.kind === "resume") {
        out.push({
          preview: progressMeta(target), target, source: target.streamSource, title, img,
          sub: `${ep}${target.episodeTitle ? " · " + target.episodeTitle : ""}`,
          tag: `Resume · ${fmtTime(target.positionMs)}`,
          frac: target.durationMs ? Math.round(target.positionMs / target.durationMs * 100) : 0,
          updatedAt: target.updatedAtMs,
        });
      } else {
        out.push({
          preview, target, source: show.completed?.streamSource, title, img,
          sub: `Up Next · ${ep}${show.total ? " / " + show.total : ""}`,
          tag: show.completed ? `Watched Ep ${show.completed.episode}` : "Watching",
          frac: 0,
          updatedAt: show.completed?.updatedAtMs || Number(show.entry?.updatedAt || 0) * 1000,
        });
      }
    }
    return out.sort((a, b) => b.updatedAt - a.updatedAt).slice(0, 20);
  }

  function renderHome(cw) {
    const showHero = state.settings.heroEnabled !== false && state.heroItems.length > 0;
    return `
      ${showHero ? `
        <section class="hero-wrap">
          ${state.heroItems.map((it, i) => heroSlideHtml(it, i)).join("")}
          <button class="hero-arrow prev" id="heroPrev">‹</button>
          <button class="hero-arrow next" id="heroNext">›</button>
          <div class="hero-dots">
            ${state.heroItems.map((_, i) => `<button class="hero-dot ${i === state.heroIndex ? "active" : ""}" data-dot="${i}"></button>`).join("")}
          </div>
        </section>
      ` : `<div style="height:82px"></div>`}

      <div class="home-body">
        ${cw.length ? `
          <section class="shelf">
            <div class="shelf-head">
              <h2 class="shelf-title">Continue Watching</h2>
            </div>
            <div class="row-wrap">
              <button class="row-scroll-btn left" data-row-scroll="CW:-1">‹</button>
              <div class="cw-row" id="shelfRowCW">
                ${cw.map((item, index) => {
                  const cwCls = `style-${state.settings.cwStyle || "wide"}`;
                  return `
                    <div class="cw-card ${cwCls}" data-continue="${index}">
                      <div class="cw-media">
                        <img src="${esc(item.img)}" alt="" />
                        <span class="cw-top-tag">${esc(item.tag)}</span>
                        <div class="cw-overlay">
                          <div class="cw-title">${esc(item.title)}</div>
                          <div class="cw-sub">${esc(item.sub)}</div>
                          <div class="prog-track"><span style="width:${item.frac}%"></span></div>
                        </div>
                      </div>
                    </div>
                  `;
                }).join("")}
              </div>
              <button class="row-scroll-btn right" data-row-scroll="CW:1">›</button>
            </div>
          </section>
        ` : ""}

        ${state.catalogsLoading && !state.catalogSections.length ? `
          <section class="shelf">
            <h2 class="shelf-title">Loading Catalogs…</h2>
            <div class="skel-row">${Array.from({ length: 8 }).map(() => `<div class="skel-card"></div>`).join("")}</div>
          </section>
        ` : state.catalogSections.length ? state.catalogSections.map((sec, sIdx) => `
          <section class="shelf">
            <div class="shelf-head">
              <div>
                <h2 class="shelf-title" style="display:inline">${esc(sec.title)}${state.settings.showCatalogType ? ` · ${esc(sec.type.toUpperCase())}` : ""}</h2>
                <span class="shelf-sub">${esc(sec.addonName)}</span>
              </div>
            </div>
            <div class="row-wrap">
              <button class="row-scroll-btn left" data-row-scroll="${sIdx}:-1">‹</button>
              <div class="poster-row" id="shelfRow${sIdx}">
                ${sec.items.map((it) => posterCardHtml(it)).join("")}
              </div>
              <button class="row-scroll-btn right" data-row-scroll="${sIdx}:1">›</button>
            </div>
          </section>
        `).join("") : `
          <div class="empty-state">
            <h3 style="margin-top:0;color:var(--text)">No catalog add-ons loaded</h3>
            <p>Export all your add-ons from Anivio Mobile and paste them in <strong>Profile → Add-ons</strong>.</p>
            <button class="btn-primary btn-sm" id="emptyOpenAddons">Open Add-ons</button>
          </div>
        `}
      </div>
    `;
  }

  function renderSearch() {
    return `
      <div class="page-pad">
        <h1 class="page-title">Search</h1>
        <input class="search-bar-lg" id="searchInput" type="search" value="${esc(state.searchQuery)}" placeholder="Search anime across your add-ons…" autofocus />
        ${state.searching ? `<div class="empty-state">Searching add-ons…</div>` :
          state.searchResults.length ? `<div class="poster-grid ${state.settings.posterStyle === "landscape" ? "landscape" : ""}">${state.searchResults.map((it) => posterCardHtml(it, it.addonName)).join("")}</div>` :
          state.searchQuery ? `<div class="empty-state">No results for “${esc(state.searchQuery)}”.</div>` :
          `<div class="empty-state">Type an anime title above to search across all enabled catalog add-ons.</div>`
        }
      </div>
    `;
  }

  function renderLibrary() {
    if (!state.settings.anilistToken) {
      return `
        <div class="page-pad">
          <h1 class="page-title">Library</h1>
          <div class="empty-state">
            <img src="/app/assets/anilist.svg" width="38" height="38" alt="AniList" style="margin-bottom:10px" />
            <h3 style="margin:0 0 8px;color:var(--text)">Connect AniList</h3>
            <p>Sign in with AniList to sync your Watching, Planning, Completed, Paused, and Dropped lists across Mobile and PC.</p>
            <button class="btn-primary btn-sm" id="libConnectAlBtn">Connect AniList</button>
          </div>
        </div>
      `;
    }
    const items = state.libraryEntries.filter((e) => e.status === state.libraryTab);
    return `
      <div class="page-pad">
        <div class="shelf-head">
          <h1 class="page-title">Library</h1>
          <button class="btn-outline btn-sm" id="libRefreshBtn">↻ Refresh</button>
        </div>
        <div class="chip-row">
          ${LIB_TABS.map((t) => {
            const c = state.libraryEntries.filter((e) => e.status === t.key).length;
            return `<button class="chip ${state.libraryTab === t.key ? "active" : ""}" data-lib-tab="${t.key}">${t.label} (${c})</button>`;
          }).join("")}
        </div>
        ${items.length ? `<div class="poster-grid ${state.settings.posterStyle === "landscape" ? "landscape" : ""}">${items.map((e) => {
          const m = e.media;
          const prev = {
            id: `anilist:${m.id}`, anilistId: m.id, type: "anime",
            name: m.title?.userPreferred || m.title?.english || m.title?.romaji || "Untitled",
            poster: m.coverImage?.extraLarge || m.coverImage?.large || "",
            background: m.bannerImage || m.coverImage?.extraLarge || "",
            description: stripHtml(m.description || ""),
            releaseInfo: m.seasonYear ? String(m.seasonYear) : "",
            genres: m.genres || [],
          };
          const show = showProgress(prev);
          const episode = show.resume?.episode || show.completed?.episode || 0;
          return posterCardHtml(prev, `Ep ${episode}${m.episodes ? "/" + m.episodes : ""}`);
        }).join("")}</div>` : `<div class="empty-state">Nothing in this list yet.</div>`}
      </div>
    `;
  }

  function renderSettings() {
    if (state.settingsSubPage === "shortcuts") return renderShortcutSettings();
    if (state.settingsSubPage === "addons") return renderAddonsPage();
    if (state.settingsSubPage === "anilist") return renderAniListPage();
    if (state.settingsSubPage === "playback" || state.settingsSubPage === "pc") return renderPlaybackSettingsPage();
    if (state.settingsSubPage === "subtitles") return renderSubtitlesSettingsPage();
    if (state.settingsSubPage === "skip") return renderSkipSettingsPage();
    if (state.settingsSubPage === "anime4k") return renderAnime4kSettingsPage();
    if (state.settingsSubPage === "layout") return renderLayoutSettingsPage();
    if (state.settingsSubPage === "posters") return renderPosterSettingsPage();
    if (state.settingsSubPage === "details") return renderDetailsSettingsPage();
    if (state.settingsSubPage === "appearance") return renderAppearancePage();
    if (state.settingsSubPage === "backup") return renderBackupPage();

    const s = state.settings;
    return `
      <div class="page-pad" style="max-width:860px">
        <h1 class="page-title">Settings</h1>

        <div class="settings-cat-label">You</div>
        <div class="nuvio-group">
          <div class="nuvio-row clickable" data-sub="anilist">
            <div>
              <strong>AniList Tracking</strong>
              <div class="muted small">${s.anilistUser ? `Connected as ${esc(s.anilistUser.name)}` : "Sign in to sync anime lists &amp; watched status"}</div>
            </div>
            <span class="muted">›</span>
          </div>
        </div>

        <div class="settings-cat-label">Look</div>
        <div class="nuvio-group">
          <div class="nuvio-row clickable" data-sub="appearance">
            <div>
              <strong>Appearance</strong>
              <div class="muted small">Theme: ${esc(s.theme)} ${s.amoled ? "· AMOLED Black" : ""}</div>
            </div>
            <span class="muted">›</span>
          </div>
          <div class="nuvio-row clickable" data-sub="layout">
            <div>
              <strong>Home Layout</strong>
              <div class="muted small">Hero: ${s.heroEnabled !== false ? "On" : "Off"} · CW: ${esc(s.cwStyle || "wide")} · Live preview</div>
            </div>
            <span class="muted">›</span>
          </div>
          <div class="nuvio-row clickable" data-sub="posters">
            <div>
              <strong>Poster Cards</strong>
              <div class="muted small">${esc(s.posterStyle || "portrait")} · ${esc(s.posterRadius || "rounded")} · ${Number(s.posterWidth || 168)}px · Live preview</div>
            </div>
            <span class="muted">›</span>
          </div>
        </div>

        <div class="settings-cat-label">Watch</div>
        <div class="nuvio-group">
          <div class="nuvio-row clickable" data-sub="details">
            <div>
              <strong>Details Screen &amp; Fillers</strong>
              <div class="muted small">Episodes: ${esc(s.episodeCardStyle || "horizontal")} · Filler: ${esc(s.fillerVisibility || "filler_only")} (${esc(s.fillerBadgeStyle || "amber_pill")})</div>
            </div>
            <span class="muted">›</span>
          </div>
          <div class="nuvio-row clickable" data-sub="playback">
            <div>
              <strong>Playback &amp; Tracks</strong>
              <div class="muted small">Audio: ${esc((Array.isArray(s.preferredAudio) ? s.preferredAudio[0] : "jpn").toUpperCase())} · Subtitles: ${esc((s.preferredSubLang || "eng").toUpperCase())} · Speed: ${Number(s.playbackSpeed || 1)}×</div>
            </div>
            <span class="muted">›</span>
          </div>
          <div class="nuvio-row clickable" data-sub="shortcuts">
            <div>
              <strong>Keyboard Shortcuts</strong>
              <div class="muted small">Fullscreen · ${esc(window.playerShortcuts.describe(window.playerShortcuts.bindings(s).fullscreen) || "Unassigned")}</div>
            </div>
            <span class="muted">›</span>
          </div>
          <div class="nuvio-row clickable" data-sub="subtitles">
            <div>
              <strong>Subtitles &amp; Auto-Sync</strong>
              <div class="muted small">Auto-Sync: ${s.autoSyncSubs !== false ? "On" : "Off"} · Fast MKV Cues (incl. PGS) + Audio fallback</div>
            </div>
            <span class="muted">›</span>
          </div>
          <div class="nuvio-row clickable" data-sub="skip">
            <div>
              <strong>Skip Segments</strong>
              <div class="muted small">IntroDB · SkipDB · AniSkip · Outro card: ${s.showNextAtOutro !== false ? "On" : "Off"}</div>
            </div>
            <span class="muted">›</span>
          </div>
          <div class="nuvio-row clickable" data-sub="anime4k">
            <div>
              <strong>Anime4K Enhancement</strong>
              <div class="muted small">${s.anime4kEnabled ? `Enabled · ${esc(s.anime4kPreset || "ULTRA")} · ${esc(s.anime4kResolution || "P2160")}` : "Disabled"}</div>
            </div>
            <span class="muted">›</span>
          </div>
        </div>

        <div class="settings-cat-label">Services</div>
        <div class="nuvio-group">
          <div class="nuvio-row clickable" data-sub="addons">
            <div>
              <strong>Add-ons</strong>
              <div class="muted small">${state.addons.length} installed · Export &amp; Import bundle</div>
            </div>
            <span class="muted">›</span>
          </div>
        </div>

        <div class="settings-cat-label">Transfer &amp; Companion</div>
        <div class="nuvio-group">
          <div class="nuvio-row clickable" data-sub="backup">
            <div>
              <strong>Backup &amp; Transfer</strong>
              <div class="muted small">Export or import all add-ons, theme, Anime4K &amp; skip API keys</div>
            </div>
            <span class="muted">›</span>
          </div>
          <a class="nuvio-row clickable" href="/pair" target="_blank" style="text-decoration:none;color:inherit">
            <div>
              <strong>Phone Pairing QR</strong>
              <div class="muted small">${esc(state.status?.gpu || "PC Companion")} · Pair mobile for Continue on PC &amp; LAN sync</div>
            </div>
            <span class="muted">↗</span>
          </a>
        </div>
      </div>
    `;
  }

  function renderShortcutSettings() {
    const shortcuts = window.playerShortcuts;
    const keys = shortcuts.bindings(state.settings);
    return `
      <div class="page-pad shortcut-page">
        <div class="row-flex">
          <button class="circle-btn" data-sub="root" aria-label="Back to Settings">←</button>
          <h1 class="page-title">Keyboard Shortcuts</h1>
          <button class="btn-outline btn-sm" id="resetShortcuts">Reset defaults</button>
        </div>
        <div class="muted small">Add a key or combination, then press it. Select a shortcut to remove it. Esc cancels.</div>
        <div class="nuvio-group" id="shortcutList">
          ${shortcuts.actions.filter(action => window.anivioDesktop?.isDesktop || action.web || action.id.startsWith("volume")).map(action => `
            <div class="nuvio-row shortcut-row" data-action="${action.id}">
              <strong>${action.label}</strong>
              <div class="shortcut-keys">
                ${keys[action.id].map(key => `
                  <button class="shortcut-key" data-remove="${esc(key)}" aria-label="Remove ${esc(shortcuts.label(key))} from ${action.label}">
                    <kbd>${esc(shortcuts.label(key))}</kbd><span aria-hidden="true">×</span>
                  </button>
                `).join("")}
                <button class="btn-outline btn-sm" data-add aria-label="Add shortcut for ${action.label}">+ Add key</button>
              </div>
            </div>
          `).join("")}
        </div>
        <div class="muted small" role="status" id="shortcutStatus"></div>
      </div>
    `;
  }

  function bindShortcutSettings() {
    const list = $("#shortcutList");
    const shortcuts = window.playerShortcuts;
    const keys = shortcuts.bindings(state.settings);
    let capture = null;

    async function save(next) {
      const buttons = [...viewport.querySelectorAll(".shortcut-page button")];
      buttons.forEach(button => { button.disabled = true; });
      try {
        const saved = await api("/api/settings", { method: "POST", body: JSON.stringify({ playerShortcuts: next }) });
        if (!saved.playerShortcuts) throw new Error("Restart PC Companion to save shortcuts.");
        state.settings.playerShortcuts = saved.playerShortcuts;
        if (list.isConnected) render();
      } catch (error) {
        buttons.forEach(button => { button.disabled = false; });
        toast(error.message);
      }
    }

    function stopCapture() {
      if (!capture) return;
      capture.abort();
      capture = null;
      const button = list.querySelector("[data-recording]");
      button.removeAttribute("data-recording");
      button.textContent = "+ Add key";
    }

    function startCapture(button, id) {
      stopCapture();
      capture = new AbortController();
      const options = { capture: true, signal: capture.signal };
      const status = $("#shortcutStatus");
      status.textContent = "";
      button.dataset.recording = "";
      button.textContent = "Press a key…";
      button.focus();
      window.addEventListener("blur", stopCapture, options);
      button.addEventListener("blur", stopCapture, options);
      window.addEventListener("keydown", event => {
        if (event.key === "Tab") {
          stopCapture();
          return;
        }
        event.preventDefault();
        event.stopImmediatePropagation();
        if (event.key === "Escape") {
          stopCapture();
          return;
        }
        const key = shortcuts.keyFor(event);
        if (!key || event.repeat) return;
        const owner = shortcuts.actions.find(action => keys[action.id].includes(key));
        if (owner) {
          button.textContent = `${shortcuts.label(key)} · ${owner.label}`;
          status.textContent = "Remove the existing shortcut first, or press another key.";
          return;
        }
        stopCapture();
        save({ ...keys, [id]: [...keys[id], key] });
      }, options);
    }

    list.querySelectorAll("[data-action]").forEach(row => {
      const id = row.dataset.action;
      const add = row.querySelector("[data-add]");
      add.onclick = () => startCapture(add, id);
      row.querySelectorAll("[data-remove]").forEach(button => {
        button.onclick = () => save({ ...keys, [id]: keys[id].filter(key => key !== button.dataset.remove) });
      });
    });
    $("#resetShortcuts").onclick = () => save(shortcuts.bindings({}));
  }

  function renderAddonsPage() {
    const activeCount = state.addons.filter((a) => a.enabled).length;
    const catCount = state.addons.reduce((sum, a) => sum + ((a.enabled && state.manifests.get(a.url)?.catalogs?.length) || 0), 0);
    return `
      <div class="page-pad" style="max-width:920px">
        <div class="row-flex">
          <button class="circle-btn" data-sub="root">←</button>
          <h1 class="page-title">Add-ons</h1>
        </div>

        <div class="nuvio-card">
          <div class="stats-strip">
            <div class="stat-item"><div class="stat-num">${state.addons.length}</div><div class="stat-lbl">Add-ons</div></div>
            <div class="stat-item"><div class="stat-num">${activeCount}</div><div class="stat-lbl">Active</div></div>
            <div class="stat-item"><div class="stat-num">${catCount}</div><div class="stat-lbl">Catalogs</div></div>
          </div>
          <div class="row-flex" style="border-top:1px solid var(--outline);padding-top:14px">
            <button class="btn-outline btn-sm" id="expBundleBtn">⧉ Export All</button>
            <button class="btn-outline btn-sm" id="impBundleBtn">⧠ Import Bundle</button>
          </div>
        </div>

        <div class="nuvio-card">
          <strong>Add add-on</strong>
          <div class="row-flex">
            <input class="field-input" id="addonUrlInput" placeholder="https://…/manifest.json or paste bundle" style="flex:1;min-width:240px" />
            <button class="btn-primary" id="installAddonBtn">Install</button>
          </div>
        </div>

        <div class="stack">
          ${state.addons.map((addon, idx) => {
            const m = state.manifests.get(addon.url);
            const loaded = m && !m._error;
            const title = addon.name || m?.name || addon.url;
            return `
              <div class="addon-card">
                <div class="addon-logo">${loaded && m.logo ? `<img src="${esc(m.logo)}" style="width:100%;height:100%;object-fit:cover;border-radius:16px" onerror="this.remove()" />` : "⊞"}</div>
                <div class="addon-meta">
                  <div class="addon-title">${esc(title)}</div>
                  <div class="addon-sub">${esc(addon.url)}</div>
                  <div class="badge-row">
                    <span class="badge ${addon.enabled ? "ok" : ""}">${addon.enabled ? "Active" : "Disabled"}</span>
                    ${loaded ? `<span class="badge">v${esc(m.version || "1.0")}</span><span class="badge">${(m.catalogs || []).length} catalogs</span>` : ""}
                  </div>
                </div>
                <div class="row-flex">
                  <label class="switch"><input type="checkbox" data-addon-toggle="${idx}" ${addon.enabled ? "checked" : ""} /><span class="slider"></span></label>
                  <button class="btn-danger" data-addon-del="${idx}">Remove</button>
                </div>
              </div>
            `;
          }).join("")}
        </div>
      </div>
    `;
  }

  function renderAniListPage() {
    const s = state.settings;
    return `
      <div class="page-pad" style="max-width:760px">
        <div class="row-flex">
          <button class="circle-btn" data-sub="root">←</button>
          <h1 class="page-title">AniList Tracking</h1>
        </div>
        <div class="nuvio-card">
          <p class="muted small" style="margin:0">${s.anilistUser ? `Connected as <strong>${esc(s.anilistUser.name)}</strong>.` : "Link AniList to sync your anime lists and watched episode counts with Anivio Mobile."}</p>
          <input class="field-input" id="alClientIdInput" placeholder="AniList Client ID" value="${esc(s.anilistClientId || "")}" />
          <div class="row-flex">
            <button class="btn-outline btn-sm" id="alOpenAuthBtn">Open AniList Authorize</button>
            ${s.anilistUser ? `<button class="btn-danger" id="alDisconnectBtn">Disconnect</button>` : ""}
          </div>
          <input class="field-input" id="alTokenInput" type="password" placeholder="Paste access_token or full redirect URL" />
          <button class="btn-primary" id="alSaveBtn">Connect AniList</button>
        </div>
      </div>
    `;
  }

  function renderLayoutSettingsPage() {
    const s = state.settings;
    const sample = state.catalogSections[0]?.items[0] || { name: "Sample Anime", poster: "", background: "", releaseInfo: "2026" };
    const cwCls = `style-${s.cwStyle || "wide"}`;
    return `
      <div class="page-pad" style="max-width:860px">
        <div class="row-flex">
          <button class="circle-btn" data-sub="root">←</button>
          <h1 class="page-title">Home Layout</h1>
        </div>

        <div class="live-preview-box">
          <div class="preview-label">Live Continue Watching Preview</div>
          <div class="preview-row">
            <div class="cw-card ${cwCls}" style="cursor:default">
              <div class="cw-media">
                ${(sample.background || sample.poster) ? `<img src="${esc(sample.background || sample.poster)}" alt="" />` : ""}
                <span class="cw-top-tag">From Phone · 12:34</span>
                <div class="cw-overlay">
                  <div class="cw-title">${esc(sample.name)}</div>
                  <div class="cw-sub">Ep 4 · Continue</div>
                  <div class="prog-track"><span style="width:52%"></span></div>
                </div>
              </div>
            </div>
          </div>
        </div>

        <div class="nuvio-group">
          <div class="nuvio-row">
            <div><strong>Hero Carousel</strong><div class="muted small">Full-bleed featured anime banner on Home</div></div>
            <label class="switch"><input type="checkbox" id="layHeroToggle" ${s.heroEnabled !== false ? "checked" : ""} /><span class="slider"></span></label>
          </div>
          <div class="nuvio-row">
            <div><strong>Show Catalog Type</strong><div class="muted small">Append type tag (e.g. · ANIME) to shelf titles</div></div>
            <label class="switch"><input type="checkbox" id="layCatType" ${s.showCatalogType ? "checked" : ""} /><span class="slider"></span></label>
          </div>
          <div class="nuvio-row">
            <div><strong>Continue Watching Style</strong><div class="muted small">Switch between Wide (16:9), Card (4:3), and Poster (2:3)</div></div>
            <div class="chip-row">
              ${["wide", "card", "poster"].map((st) => `<button class="chip ${(s.cwStyle || "wide") === st ? "active" : ""}" data-cw-style="${st}">${st[0].toUpperCase() + st.slice(1)}</button>`).join("")}
            </div>
          </div>
        </div>
      </div>
    `;
  }

  function renderPosterSettingsPage() {
    const s = state.settings;
    const sample = state.catalogSections[0]?.items[0] || { name: "Sample Anime", poster: "", background: "", releaseInfo: "2026", imdbRating: "8.8" };
    return `
      <div class="page-pad" style="max-width:860px">
        <div class="row-flex">
          <button class="circle-btn" data-sub="root">←</button>
          <h1 class="page-title">Poster Cards</h1>
        </div>

        <div class="live-preview-box">
          <div class="preview-label">Live Poster Card Preview</div>
          <div class="preview-row">
            ${posterCardHtml(sample)}
          </div>
        </div>

        <div class="nuvio-group">
          <div class="nuvio-row">
            <div><strong>Card Orientation</strong><div class="muted small">Portrait (2:3) or Landscape (16:9 backdrop)</div></div>
            <div class="chip-row">
              <button class="chip ${s.posterStyle !== "landscape" ? "active" : ""}" data-poster-style="portrait">Portrait</button>
              <button class="chip ${s.posterStyle === "landscape" ? "active" : ""}" data-poster-style="landscape">Landscape</button>
            </div>
          </div>
          <div class="nuvio-row">
            <div><strong>Corner Radius</strong><div class="muted small">Classic (6px), Rounded (12px), or Pill (20px)</div></div>
            <div class="chip-row">
              ${["classic", "rounded", "pill"].map((r) => `<button class="chip ${(s.posterRadius || "rounded") === r ? "active" : ""}" data-poster-radius="${r}">${r[0].toUpperCase() + r.slice(1)}</button>`).join("")}
            </div>
          </div>
          <div class="nuvio-row" style="flex-direction:column;align-items:stretch">
            <div class="row-flex" style="justify-content:space-between">
              <strong>Card Width</strong>
              <span class="muted small" id="posterWidthVal">${Number(s.posterWidth || 168)}px</span>
            </div>
            <div class="range-row">
              <input type="range" id="posterWidthRange" min="136" max="220" step="4" value="${Number(s.posterWidth || 168)}" />
            </div>
          </div>
          <div class="nuvio-row">
            <div><strong>Card Depth Edge</strong><div class="muted small">Subtle glass rim &amp; shadow depth on posters, episodes &amp; CW</div></div>
            <label class="switch"><input type="checkbox" id="posterDepthToggle" ${s.cardDepthEnabled !== false ? "checked" : ""} /><span class="slider"></span></label>
          </div>
          <div class="nuvio-row">
            <div><strong>Hide Poster Labels</strong><div class="muted small">Show artwork only without title or year below</div></div>
            <label class="switch"><input type="checkbox" id="layHideLabels" ${s.hideLabels ? "checked" : ""} /><span class="slider"></span></label>
          </div>
        </div>
      </div>
    `;
  }

  function renderDetailsSettingsPage() {
    const s = state.settings;
    const isList = s.episodeCardStyle === "list";
    return `
      <div class="page-pad" style="max-width:860px">
        <div class="row-flex">
          <button class="circle-btn" data-sub="root">←</button>
          <h1 class="page-title">Details Screen &amp; Fillers</h1>
        </div>

        <div class="live-preview-box">
          <div class="preview-label">Live Episode &amp; Filler Badge Preview</div>
          <div class="episode-grid ${isList ? "ep-list" : ""}" style="grid-template-columns:repeat(auto-fill,minmax(260px,1fr))">
            <div class="ep-card ${isList ? "ep-list-item" : ""}" style="cursor:default">
              <div class="ep-thumb-wrap">
                <img class="${s.blurUnwatched ? "blurred" : ""}" src="${esc(state.catalogSections[0]?.items[0]?.background || state.catalogSections[0]?.items[0]?.poster || "")}" alt="" />
                <span class="ep-num-badge">EP 29</span>
              </div>
              <div class="ep-info">
                <div class="row-flex" style="justify-content:space-between">
                  <div class="ep-name">Recap / Filler Episode</div>
                  ${fillerBadgeHtml({ filler: false, recap: true })}
                </div>
                <div class="ep-air">Preview badge style &amp; blur</div>
              </div>
            </div>
            <div class="ep-card ${isList ? "ep-list-item" : ""}" style="cursor:default">
              <div class="ep-thumb-wrap">
                <img class="${s.blurUnwatched ? "blurred" : ""}" src="${esc(state.catalogSections[0]?.items[1]?.background || state.catalogSections[0]?.items[1]?.poster || "")}" alt="" />
                <span class="ep-num-badge">EP 30</span>
              </div>
              <div class="ep-info">
                <div class="row-flex" style="justify-content:space-between">
                  <div class="ep-name">Canon Story Episode</div>
                  ${fillerBadgeHtml({ filler: false, recap: false })}
                </div>
                <div class="ep-air">Canon indicator when "Both" is selected</div>
              </div>
            </div>
          </div>
        </div>

        <div class="nuvio-group">
          <div class="nuvio-row">
            <div><strong>Episode Card Style</strong><div class="muted small">Horizontal grid cards or vertical list rows</div></div>
            <div class="chip-row">
              <button class="chip ${!isList ? "active" : ""}" data-ep-style="horizontal">Horizontal</button>
              <button class="chip ${isList ? "active" : ""}" data-ep-style="list">List</button>
            </div>
          </div>
          <div class="nuvio-row">
            <div><strong>Filler Badges</strong><div class="muted small">Choose which episodes show a badge</div></div>
            <div class="chip-row">
              <button class="chip ${(s.fillerVisibility || "filler_only") === "filler_only" ? "active" : ""}" data-filler-vis="filler_only">Filler only</button>
              <button class="chip ${s.fillerVisibility === "both" ? "active" : ""}" data-filler-vis="both">Filler &amp; Canon</button>
              <button class="chip ${s.fillerVisibility === "hidden" ? "active" : ""}" data-filler-vis="hidden">Off</button>
            </div>
          </div>
          <div class="nuvio-row">
            <div><strong>Filler Badge Style</strong><div class="muted small">Bold Amber pill, Outline, or Compact Dot</div></div>
            <div class="chip-row">
              <button class="chip ${(s.fillerBadgeStyle || "amber_pill") === "amber_pill" ? "active" : ""}" data-filler-style="amber_pill">Bold Amber</button>
              <button class="chip ${s.fillerBadgeStyle === "outline" ? "active" : ""}" data-filler-style="outline">Outline</button>
              <button class="chip ${s.fillerBadgeStyle === "compact" ? "active" : ""}" data-filler-style="compact">Compact Dot</button>
            </div>
          </div>
          <div class="nuvio-row">
            <div><strong>Include Recap Episodes as Filler</strong><div class="muted small">Count recap episodes (e.g. Black Clover Ep 29) as filler</div></div>
            <label class="switch"><input type="checkbox" id="detIncludeRecap" ${s.includeRecapAsFiller !== false ? "checked" : ""} /><span class="slider"></span></label>
          </div>
          <div class="nuvio-row">
            <div><strong>Blur Unwatched Episodes</strong><div class="muted small">Spoiler-free thumbnails until hovered or watched</div></div>
            <label class="switch"><input type="checkbox" id="detBlurUnwatched" ${s.blurUnwatched ? "checked" : ""} /><span class="slider"></span></label>
          </div>
        </div>
      </div>
    `;
  }

  function renderPlaybackSettingsPage() {
    const s = state.settings;
    return `
      <div class="page-pad" style="max-width:760px">
        <div class="row-flex">
          <button class="circle-btn" data-sub="root">←</button>
          <h1 class="page-title">Playback &amp; Tracks</h1>
        </div>
        <div class="nuvio-group">
          <div class="nuvio-row">
            <div><strong>Default Audio Language</strong><div class="muted small">Preferred audio track selected automatically when playing</div></div>
            <select id="vidPrefAudioLang" style="width:auto">
              ${[
                ["jpn", "Japanese"],
                ["eng", "English"],
                ["ara", "Arabic"],
                ["spa", "Spanish"],
                ["fra", "French"],
                ["deu", "German"],
                ["kor", "Korean"],
                ["zho", "Chinese"],
              ].map(([code, lbl]) => `<option value="${code}" ${(Array.isArray(s.preferredAudio) ? s.preferredAudio[0] : "jpn") === code ? "selected" : ""}>${lbl}</option>`).join("")}
            </select>
          </div>
          <div class="nuvio-row">
            <div><strong>Default Subtitle Language</strong><div class="muted small">Selected automatically in player and prioritized for add-on subtitles</div></div>
            <select id="vidPrefSubLang" style="width:auto">
              ${[
                ["eng", "English"],
                ["ara", "Arabic"],
                ["jpn", "Japanese"],
                ["spa", "Spanish"],
                ["fre", "French"],
                ["ger", "German"],
                ["por", "Portuguese"],
                ["ita", "Italian"],
                ["rus", "Russian"],
                ["kor", "Korean"],
                ["tur", "Turkish"],
                ["off", "Off"],
              ].map(([code, lbl]) => `<option value="${code}" ${(s.preferredSubLang || "eng") === code ? "selected" : ""}>${lbl}</option>`).join("")}
            </select>
          </div>
          <div class="nuvio-row">
            <div><strong>Default Playback Speed</strong><div class="muted small">Applied automatically when opening an episode</div></div>
            <select id="vidSpeed" style="width:auto">${["0.75", "1", "1.25", "1.5", "2"].map((sp) => `<option value="${sp}" ${String(s.playbackSpeed || 1) === sp ? "selected" : ""}>${sp}×</option>`).join("")}</select>
          </div>
          <div class="nuvio-row">
            <div><strong>Continue on PC Target</strong><div class="muted small">Where phone handoffs open on this PC</div></div>
            <select id="pcHandoff" style="width:auto"><option value="web" ${s.handoffTarget === "web" ? "selected" : ""}>Anivio Desktop / Web</option><option value="mpv" ${s.handoffTarget === "mpv" ? "selected" : ""}>External MPV + Anime4K</option></select>
          </div>
        </div>
      </div>
    `;
  }

  const DEFAULT_SUB_STYLE = {
    font: "Inter",
    fontSize: 52,
    bold: false,
    italic: false,
    letterSpacing: 0,
    lineHeight: 1.35,
    alignX: "center",
    alignY: "bottom",
    color: "#FFFFFF",
    textOpacity: 1.0,
    outlineEnabled: true,
    outlineColor: "#000000",
    outlineOpacity: 1.0,
    outlineWidth: 2.5,
    shadowEnabled: true,
    shadowColor: "#000000",
    shadowOpacity: 0.75,
    shadowOffset: 1.5,
    shadowBlur: 0.0,
    bgEnabled: false,
    bgStyle: "background-box",
    bgColor: "#000000",
    bgOpacity: 0.65,
    boxPadding: 8,
    boxRadius: 6,
    marginY: 42,
    marginX: 22,
  };

  const SUB_STYLE_PRESETS = [
    { id: "classic", label: "Classic", style: { ...DEFAULT_SUB_STYLE } },
    { id: "netflix", label: "Netflix", style: { ...DEFAULT_SUB_STYLE, font: "Segoe UI", fontSize: 54, bold: true, letterSpacing: 0.5, outlineEnabled: true, outlineWidth: 1.5, shadowOffset: 3.0, shadowOpacity: 0.85, marginY: 54 } },
    { id: "yellow_anime", label: "Yellow Anime", style: { ...DEFAULT_SUB_STYLE, font: "Trebuchet MS", fontSize: 54, bold: true, color: "#FFE26A", outlineWidth: 3.5, shadowOffset: 2.0, marginY: 44 } },
    { id: "cinema_box", label: "Cinema Box", style: { ...DEFAULT_SUB_STYLE, fontSize: 50, outlineEnabled: false, shadowEnabled: false, bgEnabled: true, bgStyle: "background-box", bgColor: "#0A0A0E", bgOpacity: 0.72, boxPadding: 10, boxRadius: 10, marginY: 46 } },
    { id: "arabic_clean", label: "Arabic Clean", lang: "ara", style: { ...DEFAULT_SUB_STYLE, font: "Cairo", fontSize: 56, bold: true, outlineWidth: 3.0, shadowOffset: 2.0, marginY: 48 } },
    { id: "high_contrast", label: "High Contrast", style: { ...DEFAULT_SUB_STYLE, font: "Arial", fontSize: 54, bold: true, color: "#FFF176", outlineEnabled: false, shadowEnabled: false, bgEnabled: true, bgStyle: "opaque-box", bgColor: "#000000", bgOpacity: 0.9, boxPadding: 10, boxRadius: 4, marginY: 46 } },
  ];

  let subPreviewLang = "ara";

  function hexToRgba(hex, alpha = 1) {
    const clean = String(hex || "#000000").replace("#", "").padEnd(6, "0").slice(0, 6);
    const r = parseInt(clean.slice(0, 2), 16) || 0;
    const g = parseInt(clean.slice(2, 4), 16) || 0;
    const b = parseInt(clean.slice(4, 6), 16) || 0;
    return `rgba(${r}, ${g}, ${b}, ${alpha})`;
  }

  function applySubPreviewStyles(st) {
    const el = $("#subPreviewText");
    const stage = $("#subPreviewStage");
    if (!el || !stage) return;
    const s = { ...DEFAULT_SUB_STYLE, ...(st || {}) };
    const isAr = subPreviewLang === "ara";
    el.dir = isAr ? "rtl" : "ltr";
    el.textContent = isAr
      ? "مرحباً بكم في نادي الثور الأسود!\nلن تتوقف معركتنا اليوم."
      : "Welcome to the Black Bulls!\nOur battle doesn't end today.";

    const stageW = stage.clientWidth || 680;
    const scale = stageW / 1280;
    const scaledPx = Math.max(12, Math.round(Number(s.fontSize || 52) * scale * 1.15));
    const mY = Math.round(Number(s.marginY ?? 42) * scale * 0.9);
    const mX = Math.round(Number(s.marginX ?? 22) * scale * 1.1);
    const alignY = ["top", "center", "bottom"].includes(s.alignY) ? s.alignY : "bottom";
    const alignX = ["left", "center", "right"].includes(s.alignX) ? s.alignX : "center";

    stage.style.alignItems = alignY === "top" ? "flex-start" : (alignY === "center" ? "center" : "flex-end");
    stage.style.justifyContent = alignX === "left" ? "flex-start" : (alignX === "right" ? "flex-end" : "center");
    el.style.textAlign = alignX;
    el.style.marginTop = alignY === "top" ? `${mY}px` : "0";
    el.style.marginBottom = alignY === "bottom" ? `${mY}px` : "0";
    el.style.marginLeft = `${mX}px`;
    el.style.marginRight = `${mX}px`;

    el.style.fontFamily = `"${s.font || "Inter"}", "Segoe UI", Arial, sans-serif`;
    el.style.fontSize = `${scaledPx}px`;
    el.style.lineHeight = String(Number(s.lineHeight ?? 1.35));
    el.style.fontWeight = s.bold ? "700" : "500";
    el.style.fontStyle = s.italic ? "italic" : "normal";
    el.style.letterSpacing = `${Number(s.letterSpacing ?? 0)}px`;
    el.style.color = hexToRgba(s.color || "#FFFFFF", Number(s.textOpacity ?? 1.0));

    // True smooth CSS stroke outline (independent of background box!)
    const outlineOn = s.outlineEnabled !== false && Number(s.outlineWidth ?? 2.5) > 0;
    const strokePx = outlineOn ? Math.max(0.5, Number(s.outlineWidth ?? 2.5) * 0.95) : 0;
    el.style.webkitTextStroke = outlineOn
      ? `${strokePx.toFixed(1)}px ${hexToRgba(s.outlineColor || "#000000", Number(s.outlineOpacity ?? 1.0))}`
      : "0px transparent";
    el.style.paintOrder = "stroke fill";

    // Drop shadow (independent toggle, color, opacity, offset, blur!)
    const shadowOn = s.shadowEnabled !== false && (Number(s.shadowOffset ?? 1.5) > 0 || Number(s.shadowBlur ?? 0) > 0);
    if (shadowOn) {
      const sh = Number(s.shadowOffset ?? 1.5) * 1.1;
      const bl = Number(s.shadowBlur ?? 0) * 1.6 + 1.0;
      el.style.textShadow = `${sh.toFixed(1)}px ${sh.toFixed(1)}px ${bl.toFixed(1)}px ${hexToRgba(s.shadowColor || "#000000", Number(s.shadowOpacity ?? 0.75))}`;
    } else {
      el.style.textShadow = "none";
    }

    // Background box (padding + corner radius + wrap vs block)
    const pad = Number(s.boxPadding ?? 8);
    el.style.background = s.bgEnabled ? hexToRgba(s.bgColor || "#000000", Number(s.bgOpacity ?? 0.65)) : "transparent";
    el.style.borderRadius = `${Number(s.boxRadius ?? 6)}px`;
    el.style.padding = s.bgEnabled ? `${Math.max(2, Math.round(pad * 0.55))}px ${Math.max(6, Math.round(pad * 1.35))}px` : "2px 8px";
    el.style.boxDecorationBreak = s.bgEnabled && s.bgStyle === "background-box" ? "clone" : "slice";
  }

  function renderSubtitlesSettingsPage() {
    const s = state.settings;
    const st = { ...DEFAULT_SUB_STYLE, ...(s.subStyle || {}) };
    if (subPreviewLang === "ara" && (s.preferredSubLang || "eng") === "eng") {
      subPreviewLang = "eng";
    }
    const sampleBg = state.heroItems?.[0]?.background || state.catalogSections?.[0]?.items?.[0]?.background || "";
    const FONTS = ["Inter", "Segoe UI", "Cairo", "Amiri", "Noto Sans Arabic", "Arial", "Tahoma", "Trebuchet MS", "Roboto", "Verdana", "Georgia", "Impact"];
    return `
      <div class="page-pad" style="max-width:860px">
        <div class="row-flex">
          <button class="circle-btn" data-sub="root">←</button>
          <h1 class="page-title">Subtitles &amp; Auto-Sync</h1>
        </div>

        <div class="live-preview-box sub-preview-sticky">
          <div class="row-flex" style="justify-content:space-between;align-items:center">
            <div class="preview-label">Live Subtitle Preview (stays visible while editing)</div>
            <button class="chip" id="setSubStyleResetBtn">Reset All</button>
          </div>
          <div class="sub-preview-stage" id="subPreviewStage">
            ${sampleBg ? `<img class="sub-preview-bg" src="${esc(sampleBg)}" alt="" />` : ""}
            <div class="sub-preview-scrim"></div>
            <div class="sub-preview-lang-bar">
              <button class="chip ${subPreviewLang === "eng" ? "active" : ""}" data-sub-prev-lang="eng">English</button>
              <button class="chip ${subPreviewLang === "ara" ? "active" : ""}" data-sub-prev-lang="ara">العربية</button>
            </div>
            <div class="sub-preview-text" id="subPreviewText"></div>
          </div>
          <div class="chip-row">
            ${SUB_STYLE_PRESETS.map((p) => `<button type="button" class="chip" data-sub-preset="${p.id}">${esc(p.label)}</button>`).join("")}
          </div>
        </div>

        <div class="nuvio-group">
          <div class="nuvio-row">
            <div><strong>Auto Sync Add-on Subtitles</strong><div class="muted small">Automatically align timing whenever you select an add-on subtitle</div></div>
            <label class="switch"><input type="checkbox" id="vidAutoSyncSubs" ${s.autoSyncSubs !== false ? "checked" : ""} /><span class="slider"></span></label>
          </div>
        </div>

        <div class="nuvio-card">
          <strong>Font &amp; Text</strong>
          <div class="style-grid-2">
            <label class="ctrl-col">
              <span>Font Family</span>
              <select id="setStFont">${FONTS.map((f) => `<option value="${f}" ${(st.font || "Inter") === f ? "selected" : ""}>${f}</option>`).join("")}</select>
            </label>
            <label class="ctrl-col">
              <span>Text Color</span>
              <input type="color" id="setStColor" value="${esc(st.color || "#FFFFFF")}" />
            </label>
          </div>
          <div class="style-grid-2">
            <div class="ctrl-col">
              <div class="row-flex" style="justify-content:space-between"><span>Font Size</span><strong id="setStFontSizeVal">${st.fontSize}px</strong></div>
              <div class="range-row"><input type="range" id="setStFontSize" min="24" max="100" step="2" value="${st.fontSize}" /></div>
            </div>
            <div class="ctrl-col">
              <div class="row-flex" style="justify-content:space-between"><span>Text Opacity</span><strong id="setStTextOpVal">${Math.round((st.textOpacity ?? 1) * 100)}%</strong></div>
              <div class="range-row"><input type="range" id="setStTextOp" min="0.1" max="1" step="0.05" value="${st.textOpacity ?? 1}" /></div>
            </div>
          </div>
          <div class="style-grid-2">
            <div class="ctrl-col">
              <div class="row-flex" style="justify-content:space-between"><span>Letter Spacing</span><strong id="setStSpaceVal">${Number(st.letterSpacing ?? 0)}</strong></div>
              <div class="range-row"><input type="range" id="setStSpacing" min="-2" max="8" step="0.5" value="${Number(st.letterSpacing ?? 0)}" /></div>
            </div>
            <div class="ctrl-col">
              <div class="row-flex" style="justify-content:space-between"><span>Line Height</span><strong id="setStLHVal">${Number(st.lineHeight ?? 1.35).toFixed(2)}</strong></div>
              <div class="range-row"><input type="range" id="setStLineHeight" min="0.9" max="1.9" step="0.05" value="${Number(st.lineHeight ?? 1.35)}" /></div>
            </div>
          </div>
          <div class="style-grid-2">
            <div class="nuvio-row" style="padding:4px 0;border:0"><strong>Bold</strong><label class="switch"><input type="checkbox" id="setStBold" ${st.bold ? "checked" : ""} /><span class="slider"></span></label></div>
            <div class="nuvio-row" style="padding:4px 0;border:0"><strong>Italic</strong><label class="switch"><input type="checkbox" id="setStItalic" ${st.italic ? "checked" : ""} /><span class="slider"></span></label></div>
          </div>
        </div>

        <div class="nuvio-card">
          <div class="nuvio-row" style="padding:0;border:0">
            <div><strong>Text Outline (Border)</strong><div class="muted small">Smooth stroke around every character</div></div>
            <label class="switch"><input type="checkbox" id="setStOutlineOn" ${st.outlineEnabled !== false ? "checked" : ""} /><span class="slider"></span></label>
          </div>
          <div class="style-grid-3">
            <label class="ctrl-col">
              <span>Outline Color</span>
              <input type="color" id="setStOutlineColor" value="${esc(st.outlineColor || "#000000")}" />
            </label>
            <div class="ctrl-col">
              <div class="row-flex" style="justify-content:space-between"><span>Width</span><strong id="setStOutWVal">${st.outlineWidth ?? 2.5}</strong></div>
              <div class="range-row"><input type="range" id="setStOutlineWidth" min="0" max="10" step="0.5" value="${st.outlineWidth ?? 2.5}" /></div>
            </div>
            <div class="ctrl-col">
              <div class="row-flex" style="justify-content:space-between"><span>Opacity</span><strong id="setStOutOpVal">${Math.round((st.outlineOpacity ?? 1) * 100)}%</strong></div>
              <div class="range-row"><input type="range" id="setStOutOp" min="0.1" max="1" step="0.05" value="${st.outlineOpacity ?? 1}" /></div>
            </div>
          </div>
        </div>

        <div class="nuvio-card">
          <div class="nuvio-row" style="padding:0;border:0">
            <div><strong>Drop Shadow</strong><div class="muted small">Adds depth behind text on bright scenes</div></div>
            <label class="switch"><input type="checkbox" id="setStShadowOn" ${st.shadowEnabled !== false ? "checked" : ""} /><span class="slider"></span></label>
          </div>
          <div class="style-grid-2">
            <label class="ctrl-col">
              <span>Shadow Color</span>
              <input type="color" id="setStShadowColor" value="${esc(st.shadowColor || "#000000")}" />
            </label>
            <div class="ctrl-col">
              <div class="row-flex" style="justify-content:space-between"><span>Opacity</span><strong id="setStShOpVal">${Math.round((st.shadowOpacity ?? 0.75) * 100)}%</strong></div>
              <div class="range-row"><input type="range" id="setStShOp" min="0.1" max="1" step="0.05" value="${st.shadowOpacity ?? 0.75}" /></div>
            </div>
          </div>
          <div class="style-grid-2">
            <div class="ctrl-col">
              <div class="row-flex" style="justify-content:space-between"><span>Offset</span><strong id="setStShadowVal">${st.shadowOffset ?? 1.5}</strong></div>
              <div class="range-row"><input type="range" id="setStShadow" min="0" max="8" step="0.5" value="${st.shadowOffset ?? 1.5}" /></div>
            </div>
            <div class="ctrl-col">
              <div class="row-flex" style="justify-content:space-between"><span>Blur</span><strong id="setStShBlurVal">${st.shadowBlur ?? 0}</strong></div>
              <div class="range-row"><input type="range" id="setStShBlur" min="0" max="8" step="0.5" value="${st.shadowBlur ?? 0}" /></div>
            </div>
          </div>
        </div>

        <div class="nuvio-card">
          <div class="nuvio-row" style="padding:0;border:0">
            <div><strong>Background Box</strong><div class="muted small">Translucent backdrop behind subtitles</div></div>
            <label class="switch"><input type="checkbox" id="setStBgEnabled" ${st.bgEnabled ? "checked" : ""} /><span class="slider"></span></label>
          </div>
          <div class="style-grid-2">
            <label class="ctrl-col">
              <span>Box Color</span>
              <input type="color" id="setStBgColor" value="${esc(st.bgColor || "#000000")}" />
            </label>
            <label class="ctrl-col">
              <span>Box Mode</span>
              <select id="setStBgStyle">
                <option value="background-box" ${st.bgStyle !== "opaque-box" ? "selected" : ""}>Wrap Text</option>
                <option value="opaque-box" ${st.bgStyle === "opaque-box" ? "selected" : ""}>Full Block</option>
              </select>
            </label>
          </div>
          <div class="style-grid-3">
            <div class="ctrl-col">
              <div class="row-flex" style="justify-content:space-between"><span>Opacity</span><strong id="setStBgOpVal">${Math.round((st.bgOpacity ?? 0.65) * 100)}%</strong></div>
              <div class="range-row"><input type="range" id="setStBgOpacity" min="0.05" max="1" step="0.05" value="${st.bgOpacity ?? 0.65}" /></div>
            </div>
            <div class="ctrl-col">
              <div class="row-flex" style="justify-content:space-between"><span>Padding</span><strong id="setStBoxPadVal">${Number(st.boxPadding ?? 8)}px</strong></div>
              <div class="range-row"><input type="range" id="setStBoxPad" min="0" max="22" step="1" value="${Number(st.boxPadding ?? 8)}" /></div>
            </div>
            <div class="ctrl-col">
              <div class="row-flex" style="justify-content:space-between"><span>Corners</span><strong id="setStBoxRadVal">${Number(st.boxRadius ?? 6)}px</strong></div>
              <div class="range-row"><input type="range" id="setStBoxRad" min="0" max="20" step="1" value="${Number(st.boxRadius ?? 6)}" /></div>
            </div>
          </div>
        </div>

        <div class="nuvio-card">
          <strong>Position &amp; Margins</strong>
          <div class="nuvio-row" style="padding:0;border:0">
            <div><strong>Vertical Position</strong></div>
            <div class="chip-row">
              ${[["bottom", "Bottom"], ["center", "Center"], ["top", "Top"]].map(([val, lbl]) => `<button type="button" class="chip ${(st.alignY || "bottom") === val ? "active" : ""}" data-sub-align="${val}">${lbl}</button>`).join("")}
            </div>
          </div>
          <div class="nuvio-row" style="padding:0;border:0">
            <div><strong>Horizontal Align</strong></div>
            <div class="chip-row">
              ${[["left", "Left"], ["center", "Center"], ["right", "Right"]].map(([val, lbl]) => `<button type="button" class="chip ${(st.alignX || "center") === val ? "active" : ""}" data-sub-align-x="${val}">${lbl}</button>`).join("")}
            </div>
          </div>
          <div class="style-grid-2">
            <div class="ctrl-col">
              <div class="row-flex" style="justify-content:space-between"><span>Edge Margin (Vertical)</span><strong id="setStMarginYVal">${st.marginY ?? 42}px</strong></div>
              <div class="range-row"><input type="range" id="setStMarginY" min="0" max="180" step="4" value="${st.marginY ?? 42}" /></div>
            </div>
            <div class="ctrl-col">
              <div class="row-flex" style="justify-content:space-between"><span>Side Margin (Horizontal)</span><strong id="setStMarginXVal">${st.marginX ?? 22}px</strong></div>
              <div class="range-row"><input type="range" id="setStMarginX" min="0" max="120" step="4" value="${st.marginX ?? 22}" /></div>
            </div>
          </div>
        </div>

        <div class="nuvio-card">
          <strong>3-Tier Sync Engine (matches Anivio Mobile)</strong>
          <div class="muted small" style="line-height:1.6">
            1. <b>MKV Cues HTTP-Range Index</b> — reads only the small Matroska header &amp; Cues table (no full video download!). Works on <b>image-based PGS</b>, ASS, SSA &amp; SRT tracks, prefetched in the background when playback starts.<br/>
            2. <b>Embedded Text Track</b> — FFmpeg fallback for MP4/AVI or files without Cues.<br/>
            3. <b>Audio Speech Match (VAD)</b> — NumPy FFT cross-correlation against the 250–3400 Hz speech band if no subtitle index exists.
          </div>
        </div>
      </div>
    `;
  }

  function renderSkipSettingsPage() {
    const s = state.settings;
    return `
      <div class="page-pad" style="max-width:760px">
        <div class="row-flex">
          <button class="circle-btn" data-sub="root">←</button>
          <h1 class="page-title">Skip Segments</h1>
        </div>
        <div class="nuvio-group">
          <div class="nuvio-row">
            <div>
              <strong>Timeline Segment Colors</strong>
              <div class="muted small">Color Intro, Recap, Outro, Preview &amp; Post-Credits on the progress bar</div>
              <div class="badge-row" style="margin-top:8px">
                <span class="badge"><span style="display:inline-block;width:8px;height:8px;border-radius:50%;background:#53d8ff;margin-right:5px"></span>Intro</span>
                <span class="badge"><span style="display:inline-block;width:8px;height:8px;border-radius:50%;background:#ffc65c;margin-right:5px"></span>Recap</span>
                <span class="badge"><span style="display:inline-block;width:8px;height:8px;border-radius:50%;background:#ba98ff;margin-right:5px"></span>Outro / Credits</span>
                <span class="badge"><span style="display:inline-block;width:8px;height:8px;border-radius:50%;background:#ff8699;margin-right:5px"></span>Preview</span>
                <span class="badge"><span style="display:inline-block;width:8px;height:8px;border-radius:50%;background:#56e3ad;margin-right:5px"></span>Post-Credits</span>
              </div>
            </div>
            <label class="switch"><input type="checkbox" id="vidShowSegments" ${s.showTimelineSegments !== false ? "checked" : ""} /><span class="slider"></span></label>
          </div>
          <div class="nuvio-row">
            <div><strong>Next Episode Popup at Outro</strong><div class="muted small">Show mobile-style Next Episode card when the outro starts</div></div>
            <label class="switch"><input type="checkbox" id="vidNextOutro" ${s.showNextAtOutro !== false ? "checked" : ""} /><span class="slider"></span></label>
          </div>
          <div class="nuvio-row clickable" data-sub="shortcuts">
            <strong>Skip Segment Key</strong>
            <span>${esc(window.playerShortcuts.describe(window.playerShortcuts.bindings(s).skip) || "Unassigned")} ›</span>
          </div>
          <div class="nuvio-row" style="flex-direction:column;align-items:stretch;gap:10px">
            <div>
              <strong>Auto-Skip Segments</strong>
              <div class="muted small">Choose which segments skip automatically (IntroDB, SkipDB &amp; AniSkip)</div>
            </div>
            <div class="chip-row">
              ${[
                ["intro", "Intro"],
                ["mixed-op", "Mixed Intro"],
                ["recap", "Recap"],
                ["outro", "Outro"],
                ["mixed-ed", "Mixed Outro"],
                ["preview", "Preview"],
                ["movie-credits", "Movie Credits"],
              ].map(([key, label]) => {
                const activeSet = new Set(Array.isArray(s.autoSkipTypes) ? s.autoSkipTypes : []);
                if (s.autoSkipIntro) activeSet.add("intro");
                if (s.autoSkipOutro) activeSet.add("outro");
                if (s.autoSkipRecap) activeSet.add("recap");
                return `<button type="button" class="chip ${activeSet.has(key) ? "active" : ""}" data-autoskip-type="${key}">${label}</button>`;
              }).join("")}
            </div>
          </div>
        </div>
        <div class="nuvio-card">
          <strong>Skip Provider API Keys (optional)</strong>
          <label class="small muted">IntroDB API Key (optional for submissions)</label>
          <input class="field-input" id="skipIntroDbKey" type="password" value="${esc(s.introDbApiKey || "")}" placeholder="Paste IntroDB API key" />
          <label class="small muted">Anime-Skip Client ID (optional)</label>
          <input class="field-input" id="skipAnimeSkipId" type="password" value="${esc(s.animeSkipClientId || "")}" placeholder="Paste Anime-Skip Client ID" />
          <button class="btn-primary" id="skipSaveBtn">Save API Keys</button>
        </div>
      </div>
    `;
  }

  function renderAnime4kSettingsPage() {
    const s = state.settings;
    return `
      <div class="page-pad" style="max-width:760px">
        <div class="row-flex">
          <button class="circle-btn" data-sub="root">←</button>
          <h1 class="page-title">Anime4K Enhancement</h1>
        </div>
        <div class="nuvio-card">
          <p class="muted small" style="margin:0">Real-time GPU GLSL upscaling inside MPV. You can quickly toggle Anime4K on/off inside the player HUD, while preset quality is controlled here.</p>
          <label class="small muted">Anime4K Upscaling</label>
          <select id="pcA4kOn"><option value="true" ${s.anime4kEnabled ? "selected" : ""}>On</option><option value="false" ${!s.anime4kEnabled ? "selected" : ""}>Off</option></select>
          <label class="small muted">Shader Preset</label>
          <select id="pcA4kPreset">${["FAST", "BALANCED", "HIGH", "ULTRA"].map((p) => `<option value="${p}" ${(s.anime4kPreset || "ULTRA") === p ? "selected" : ""}>${p}</option>`).join("")}</select>
          <label class="small muted">Target Resolution</label>
          <select id="pcA4kRes"><option value="ORIGINAL" ${s.anime4kResolution === "ORIGINAL" ? "selected" : ""}>Original</option><option value="P1440" ${s.anime4kResolution === "P1440" ? "selected" : ""}>1440p (2K)</option><option value="P2160" ${(s.anime4kResolution || "P2160") === "P2160" ? "selected" : ""}>2160p (4K)</option></select>
          <button class="btn-primary" id="a4kSaveBtn">Save Anime4K Settings</button>
        </div>
      </div>
    `;
  }

  function renderAppearancePage() {
    const s = state.settings;
    return `
      <div class="page-pad" style="max-width:760px">
        <div class="row-flex">
          <button class="circle-btn" data-sub="root">←</button>
          <h1 class="page-title">Appearance</h1>
        </div>
        <div class="nuvio-card">
          <strong>Theme</strong>
          <div class="theme-grid">
            ${THEMES.map((t) => `<button class="theme-swatch ${s.theme === t.id ? "active" : ""}" data-theme-pick="${t.id}"><span class="swatch-dot" style="background:${t.color}"></span>${t.label}</button>`).join("")}
          </div>
          <div class="nuvio-row" style="padding:10px 0 0;border:0">
            <div><strong>AMOLED Black</strong><div class="muted small">Pure #000000 background</div></div>
            <label class="switch"><input type="checkbox" id="amoledToggle" ${s.amoled ? "checked" : ""} /><span class="slider"></span></label>
          </div>
        </div>
      </div>
    `;
  }

  function renderBackupPage() {
    return `
      <div class="page-pad" style="max-width:760px">
        <div class="row-flex">
          <button class="circle-btn" data-sub="root">←</button>
          <h1 class="page-title">Backup &amp; Transfer</h1>
        </div>
        <div class="nuvio-card">
          <p class="muted small" style="margin:0">Paste an <code>anivio-backup://v1:…</code> string from Anivio Mobile (or an add-ons bundle) to bring over all your add-ons, theme, AMOLED, Anime4K preset, and AniList setup at once.</p>
          <div class="row-flex">
            <button class="btn-primary" id="bkExportAllBtn">⧉ Export Everything</button>
            <button class="btn-outline" id="bkOpenImportBtn">⧠ Import Backup / Bundle</button>
          </div>
        </div>
      </div>
    `;
  }

  // --- Full-screen Details View ---
  async function openDetails(preview) {
    const overlay = $("#detailsOverlay");
    overlay.classList.remove("hidden");
    overlay.scrollTop = 0;

    const meta = { ...preview, videos: [] };
    state.activeMeta = meta;
    state.activeSeason = preferredEpisode(meta, showProgress(meta))?.season ?? 1;
    renderDetailsShell(meta, true);

    const refresh = () => {
      if (state.activeMeta === meta && !overlay.classList.contains("hidden")) {
        renderDetailsShell(meta);
      }
    };
    const mappings = resolveAnimeMappings(preview.id).then(maps => {
      meta._mappings = maps;
      meta.anilistId ||= maps?.anilist_id;
      meta.malId ||= maps?.mal_id;
      return maps;
    });
    const fetched = await fetchMetaDetails(preview);
    if (state.activeMeta !== meta) return;
    if (fetched) Object.assign(meta, fetched, { videos: fetched.videos || [] });
    refresh();
    const maps = await mappings;
    if (state.activeMeta !== meta) return;
    refresh();
    meta._fillerMap = await fetchFillerMap(preview.id, maps);
    refresh();
  }

  function renderDetailsShell(meta, loading = false) {
    const overlay = $("#detailsOverlay");
    const bg = meta.background || meta.banner || meta.poster || "";
    const videos = orderedEpisodes(meta);
    const show = showProgress(meta);
    const target = preferredEpisode(meta, show);
    const nextSuggestedEp = target?.episode;
    const nextSeason = Number(target?.season ?? state.activeSeason);
    const label = target?.kind === "resume" ? "Resume" : target ? "Up Next" : "Play";
    const episodeLabel = nextSuggestedEp ? ` ${nextSeason > 1 ? "S" + nextSeason + " · " : ""}Ep ${nextSuggestedEp}` : "";
    const seasons = [...new Set(videos.map((v) => v.season ?? 1))].sort((a, b) => a - b);
    if (seasons.length && !seasons.includes(state.activeSeason)) state.activeSeason = seasons[0];
    const seasonVideos = videos.filter(v => v.season === state.activeSeason);
    const descending = state.settings.episodeOrder === "desc";
    if (descending) seasonVideos.reverse();
    const isList = state.settings.episodeCardStyle === "list";
    const fillerMap = meta._fillerMap || {};

    overlay.innerHTML = `
      <button class="circle-btn detail-back" id="detailCloseBtn" aria-label="Back">←</button>
      <div class="detail-hero">
        <img class="detail-hero-bg" src="${esc(bg)}" alt="" />
        <div class="detail-hero-scrim"></div>
        <div class="detail-hero-inner">
          ${meta.logo ? `<img class="detail-logo" src="${esc(meta.logo)}" alt="${esc(meta.name)}" />` : `<h1 class="detail-title">${esc(meta.name)}</h1>`}
          <div class="hero-meta-line" style="justify-content:flex-start">
            ${imdbBadgeHtml(meta.imdbRating)}
            ${show.completed ? `<span class="badge ok">${show.finished ? "Completed" : "Watched"} · Ep ${show.completed.episode}${show.total ? "/" + show.total : ""}</span>` : ""}
            ${[meta.releaseInfo, meta.runtime, ...(meta.genres || []).slice(0, 4)].filter(Boolean).map((b) => `<span>${esc(b)}</span>`).join('<span class="hero-meta-dot">•</span>')}
          </div>
          <div class="hero-actions">
            <button class="btn-primary" id="detailPlayBtn" ${loading ? "disabled" : ""}>▶ ${label}${episodeLabel}</button>
          </div>
        </div>
      </div>

      <div class="detail-body">
        ${meta.description ? `<p class="detail-desc">${esc(stripHtml(meta.description))}</p>` : ""}

        ${seasons.length > 1 ? `
          <div class="chip-row">
            ${seasons.map((s) => `<button class="chip ${s === state.activeSeason ? "active" : ""}" data-season="${s}">${s === 0 ? "Specials" : `Season ${s}`}</button>`).join("")}
          </div>
        ` : ""}

        <div class="row-flex episode-heading">
          <h3>Episodes ${seasonVideos.length ? `(${seasonVideos.length})` : ""}</h3>
          ${seasonVideos.length > 1 ? `
            <div class="chip-row" role="group" aria-label="Episode order">
              <button class="chip ${descending ? "" : "active"}" data-episode-order="asc" aria-pressed="${!descending}">Low to high</button>
              <button class="chip ${descending ? "active" : ""}" data-episode-order="desc" aria-pressed="${descending}">High to low</button>
            </div>
          ` : ""}
        </div>
        ${loading ? `<div class="empty-state">Loading episode list…</div>` :
          seasonVideos.length ? `
            <div class="episode-grid ${isList ? "ep-list" : ""}">
              ${seasonVideos.map((v, idx) => {
                const epNum = Number(v.episode ?? v.number ?? (idx + 1));
                const season = Number(v.season ?? 1);
                const prog = episodeProgress(show, epNum, season);
                const isWatched = isEpisodeWatched(show, epNum, season);
                const isTarget = epNum === nextSuggestedEp && season === nextSeason;
                const air = v.released ? new Date(v.released).toLocaleDateString() : "";
                const cls = fillerMap[epNum] || ((v.filler !== undefined || v.recap !== undefined) ? { filler: Boolean(v.filler), recap: Boolean(v.recap) } : null);
                const shouldBlur = Boolean(state.settings.blurUnwatched && !isWatched);
                const progPct = (!isWatched && prog && prog.durationMs > 0 && prog.positionMs > 0)
                  ? Math.min(100, Math.max(2, Math.round((prog.positionMs / prog.durationMs) * 100)))
                  : 0;
                const remainingMs = (!isWatched && prog && prog.durationMs > prog.positionMs)
                  ? (prog.durationMs - prog.positionMs)
                  : 0;
                const resumeLabel = (!isWatched && prog && prog.positionMs > 0)
                  ? (prog.durationMs > prog.positionMs
                      ? `${fmtTime(prog.positionMs)} / ${fmtTime(prog.durationMs)} · ${Math.ceil(remainingMs / 60000)}m left`
                      : `Resume ${fmtTime(prog.positionMs)}`)
                  : "";
                return `
                  <div class="ep-card ${isList ? "ep-list-item" : ""} ${isTarget ? "ep-current" : ""}" data-ep-idx="${idx}" tabindex="0" role="button" aria-haspopup="menu">
                    <div class="ep-thumb-wrap">
                      <img class="${shouldBlur ? "blurred" : ""}" src="${esc(v.thumbnail || bg)}" loading="lazy" alt="" />
                      <span class="ep-num-badge">${isTarget ? label + " · " : ""}EP ${esc(epNum)}</span>
                      ${isWatched ? `<span class="ep-watched-badge">✓</span>` : ""}
                      ${progPct > 0 ? `<div class="ep-prog-track"><span style="width:${progPct}%"></span></div>` : ""}
                    </div>
                    <div class="ep-info">
                      <div class="row-flex" style="justify-content:space-between;align-items:flex-start;flex-wrap:nowrap">
                        <div class="ep-name">${esc(v.title || v.name || `Episode ${epNum}`)}</div>
                        ${fillerBadgeHtml(cls)}
                      </div>
                      <div class="row-flex" style="gap:8px;align-items:center">
                        ${air ? `<span class="ep-air">${esc(air)}</span>` : ""}
                        ${resumeLabel ? `<span class="ep-resume-pill">${esc(resumeLabel)}</span>` : ""}
                      </div>
                      ${v.overview ? `<div class="ep-overview">${esc(stripHtml(v.overview))}</div>` : ""}
                    </div>
                  </div>
                `;
              }).join("")}
            </div>
          ` : `<div class="empty-state">No episode list provided — tap <strong>Play</strong> above to search streams for this title.</div>`
        }
      </div>
    `;

    $("#detailCloseBtn").onclick = () => overlay.classList.add("hidden");
    $("#detailPlayBtn").onclick = () => {
      if (target?.kind === "resume" && target.streamUrl) {
        resumeEpisode(target, meta);
        return;
      }
      const targetEp = nextSuggestedEp || 1;
      const vid = target?.video || videos.find(v => Number(v.episode ?? v.number) === targetEp && Number(v.season ?? 1) === nextSeason)
        || (nextSuggestedEp ? { episode: targetEp, season: nextSeason } : videos.find(v => v.season === state.activeSeason));
      openStreamsForEpisode(meta, vid, vid?.episode ?? vid?.number ?? targetEp);
    };
    overlay.querySelectorAll("[data-episode-order]").forEach(btn => {
      btn.onclick = () => {
        const episodeOrder = btn.dataset.episodeOrder;
        if (episodeOrder === state.settings.episodeOrder) return;
        state.settings.episodeOrder = episodeOrder;
        renderDetailsShell(meta);
        overlay.querySelector(`[data-episode-order="${episodeOrder}"]`).focus({ preventScroll: true });
        api("/api/settings", { method: "POST", body: JSON.stringify({ episodeOrder }) })
          .catch(() => toast("Couldn’t save episode order."));
      };
    });
    overlay.querySelectorAll("[data-season]").forEach((btn) => {
      btn.onclick = () => {
        state.activeSeason = Number(btn.dataset.season);
        renderDetailsShell(meta);
      };
    });
    overlay.querySelectorAll("[data-ep-idx]").forEach((card) => {
      const vid = seasonVideos[Number(card.dataset.epIdx)];
      const epNum = Number(vid.episode ?? vid.number ?? (Number(card.dataset.epIdx) + 1));
      card.onclick = () => openStreamsForEpisode(meta, vid, epNum);
      card.oncontextmenu = event => openEpisodeMenu(event, meta, vid);
      card.onkeydown = event => {
        if (event.key === "Enter" || event.key === " ") {
          event.preventDefault();
          card.click();
        }
      };
    });
  }

  function resumeEpisode(p, meta) {
    const video = meta.videos?.find(v => p.videoId && v.id === p.videoId)
      || { id: p.videoId, season: p.season, title: p.episodeTitle };
    return startWebPlayer(
      { ...p.streamSource, url: p.streamUrl, headers: p.headers || {} },
      meta, video, p.episode || 1, (p.positionMs || 0) / 1000, state.settings.anime4kEnabled
    );
  }

  async function playContinueWatching({ preview, target, source }) {
    const meta = { ...preview };
    if (target.streamUrl) {
      const result = await resumeEpisode(target, meta).catch(() => null);
      if (result?.ok) return;
    }

    const epNum = Number(target.episode || 1);
    const season = Number(target.season ?? 1);
    let video = { id: target.videoId, season, episode: epNum, title: target.episodeTitle };
    const context = showStreamSearch(meta, video, epNum);
    await state.manifestsReady?.catch(() => {});
    if (state.streamsContext !== context) return;
    const details = await fetchMetaDetails(meta, AbortSignal.timeout(5000));
    if (state.streamsContext !== context) return;
    if (details) Object.assign(meta, details);
    video = orderedEpisodes(meta).find(v => v.season === season && v.episode === epNum) || video;

    let requests = searchStreams(meta, video, epNum);
    let stream = await firstMatchingStream(requests, source);
    if (!stream) stream = (await Promise.all(requests)).flat()[0];
    if (state.streamsContext !== context) return;

    // AniList library entries may only have an AniList ID, while add-ons use Kitsu or MAL.
    if (!stream && meta.id?.startsWith("anilist:") && state.addons.some(a => a.enabled)) {
      const maps = await resolveAnimeMappings(meta.id, AbortSignal.timeout(5000));
      if (state.streamsContext !== context) return;
      meta._mappings = maps;
      const malId = maps.mal_id || meta.malId;
      const ids = [maps.kitsu_id && `kitsu:${maps.kitsu_id}`, malId && `mal:${malId}`].filter(Boolean);
      requests = ids.flatMap(id => searchStreams({ ...meta, id }, video, epNum));
      stream = await firstMatchingStream(requests);
      if (state.streamsContext !== context) return;
    }

    if (stream) {
      closeStreams();
      const result = await startWebPlayer(stream, meta, video, epNum, (target.positionMs || 0) / 1000)
        .catch(() => null);
      if (result?.ok || state.streamsContext) return;
    }
    openStreamsForEpisode(meta, video, epNum, requests);
  }

  function render() {
    updateHeader();
    const cw = state.view === "home" ? buildContinueWatchingItems() : [];
    if (state.view === "home") viewport.innerHTML = renderHome(cw);
    else if (state.view === "search") viewport.innerHTML = renderSearch();
    else if (state.view === "library") viewport.innerHTML = renderLibrary();
    else if (state.view === "settings") viewport.innerHTML = renderSettings();
    bindViewEvents(cw);
    if (state.view === "home") startHeroAutoRotate();
  }

  function bindViewEvents(cw) {
    viewport.querySelectorAll("[data-preview]").forEach((el) => {
      el.onclick = () => openDetails(JSON.parse(el.dataset.preview));
    });
    viewport.querySelectorAll("[data-continue]").forEach(el => {
      el.onclick = () => playContinueWatching(cw[Number(el.dataset.continue)]);
    });

    const prev = $("#heroPrev"), next = $("#heroNext");
    if (prev) prev.onclick = () => setHeroIndex(state.heroIndex - 1);
    if (next) next.onclick = () => setHeroIndex(state.heroIndex + 1);
    viewport.querySelectorAll("[data-dot]").forEach((d) => { d.onclick = () => setHeroIndex(Number(d.dataset.dot)); });
    viewport.querySelectorAll("[data-hero-open]").forEach((b) => { b.onclick = () => openDetails(state.heroItems[Number(b.dataset.heroOpen)]); });

    viewport.querySelectorAll("[data-row-scroll]").forEach((btn) => {
      btn.onclick = () => {
        const [idx, dir] = btn.dataset.rowScroll.split(":");
        const row = $(`#shelfRow${idx}`);
        if (row) row.scrollBy({ left: Number(dir) * Math.max(480, row.clientWidth * 0.78), behavior: "smooth" });
      };
    });

    const emptyAddons = $("#emptyOpenAddons");
    if (emptyAddons) emptyAddons.onclick = () => { state.view = "settings"; state.settingsSubPage = "addons"; render(); };

    const sInput = $("#searchInput");
    if (sInput) {
      let t = null;
      sInput.oninput = (e) => {
        clearTimeout(t);
        t = setTimeout(() => performSearch(e.target.value), 360);
      };
    }

    const libConn = $("#libConnectAlBtn");
    if (libConn) libConn.onclick = () => { state.view = "settings"; state.settingsSubPage = "anilist"; render(); };
    const libRef = $("#libRefreshBtn");
    if (libRef) libRef.onclick = async () => { await loadAniListLibrary(); render(); toast("Library refreshed"); };
    viewport.querySelectorAll("[data-lib-tab]").forEach((c) => { c.onclick = () => { state.libraryTab = c.dataset.libTab; render(); }; });

    viewport.querySelectorAll("[data-sub]").forEach((el) => {
      el.onclick = () => { state.settingsSubPage = el.dataset.sub; render(); };
    });
    if ($("#shortcutList")) bindShortcutSettings();

    // Add-ons page events
    const expBtn = $("#expBundleBtn");
    if (expBtn) expBtn.onclick = async () => {
      if (!state.addonBundle) return toast("No add-ons installed.");
      await navigator.clipboard.writeText(state.addonBundle);
      toast(`Copied ${state.addons.length} add-ons bundle!`);
    };
    const impBtn = $("#impBundleBtn");
    if (impBtn) impBtn.onclick = () => openImportModal("");
    const instBtn = $("#installAddonBtn");
    if (instBtn) instBtn.onclick = async () => {
      const val = ($("#addonUrlInput").value || "").trim();
      if (!val) return;
      if (val.toLowerCase().startsWith(BUNDLE_PREFIX.toLowerCase()) || val.startsWith("{") || val.startsWith("[")) {
        openImportModal(val);
        return;
      }
      try {
        await api("/api/addons", { method: "POST", body: JSON.stringify({ bundle: val, mode: "merge" }) });
        await loadAddonsAndCatalogs();
        render();
        toast("Add-on installed!");
      } catch (e) { toast(e.message); }
    };
    viewport.querySelectorAll("[data-addon-toggle]").forEach((chk) => {
      chk.onchange = async () => {
        state.addons[Number(chk.dataset.addonToggle)].enabled = chk.checked;
        await api("/api/addons", { method: "POST", body: JSON.stringify({ addons: state.addons, mode: "replace" }) });
        await loadAddonsAndCatalogs();
        render();
      };
    });
    viewport.querySelectorAll("[data-addon-del]").forEach((btn) => {
      btn.onclick = async () => {
        state.addons.splice(Number(btn.dataset.addonDel), 1);
        await api("/api/addons", { method: "POST", body: JSON.stringify({ addons: state.addons, mode: "replace" }) });
        await loadAddonsAndCatalogs();
        render();
      };
    });

    // AniList settings
    const alAuth = $("#alOpenAuthBtn");
    if (alAuth) alAuth.onclick = () => {
      const cid = ($("#alClientIdInput").value || "").trim();
      if (!cid) return toast("Enter your AniList Client ID first.");
      api("/api/settings", { method: "POST", body: JSON.stringify({ anilistClientId: cid }) }).catch(() => {});
      state.settings.anilistClientId = cid;
      window.open(`https://anilist.co/api/v2/oauth/authorize?client_id=${encodeURIComponent(cid)}&response_type=token`, "_blank");
    };
    const alSave = $("#alSaveBtn");
    if (alSave) alSave.onclick = async () => {
      const raw = ($("#alTokenInput").value || "").trim();
      if (!raw) return;
      const m = raw.match(/access_token=([^&]+)/);
      const token = m ? decodeURIComponent(m[1]) : raw;
      try { await verifyAniListToken(token); } catch (e) { toast(e.message); }
    };
    const alDisc = $("#alDisconnectBtn");
    if (alDisc) alDisc.onclick = async () => {
      await api("/api/settings", { method: "POST", body: JSON.stringify({ anilistToken: "", anilistUser: null }) });
      state.settings.anilistToken = ""; state.settings.anilistUser = null; state.libraryEntries = [];
      render(); toast("Disconnected AniList");
    };

    // Layout, Poster Card & Details Screen settings
    const saveLayoutPatch = async (patch, rerender = true) => {
      Object.assign(state.settings, patch);
      applyTheme();
      await api("/api/settings", { method: "POST", body: JSON.stringify(patch) }).catch(() => {});
      if (rerender) render();
    };
    const layHero = $("#layHeroToggle");
    if (layHero) layHero.onchange = () => saveLayoutPatch({ heroEnabled: layHero.checked }, false);
    const layCatType = $("#layCatType");
    if (layCatType) layCatType.onchange = () => saveLayoutPatch({ showCatalogType: layCatType.checked }, false);
    viewport.querySelectorAll("[data-cw-style]").forEach((b) => {
      b.onclick = () => saveLayoutPatch({ cwStyle: b.dataset.cwStyle });
    });

    const layHide = $("#layHideLabels");
    if (layHide) layHide.onchange = () => saveLayoutPatch({ hideLabels: layHide.checked });
    const posterDepth = $("#posterDepthToggle");
    if (posterDepth) posterDepth.onchange = () => saveLayoutPatch({ cardDepthEnabled: posterDepth.checked }, false);
    viewport.querySelectorAll("[data-poster-style]").forEach((b) => {
      b.onclick = () => saveLayoutPatch({ posterStyle: b.dataset.posterStyle });
    });
    viewport.querySelectorAll("[data-poster-radius]").forEach((b) => {
      b.onclick = () => saveLayoutPatch({ posterRadius: b.dataset.posterRadius });
    });
    const pwRange = $("#posterWidthRange");
    if (pwRange) {
      pwRange.oninput = () => {
        const val = Number(pwRange.value);
        state.settings.posterWidth = val;
        applyTheme();
        const lbl = $("#posterWidthVal");
        if (lbl) lbl.textContent = `${val}px`;
      };
      pwRange.onchange = () => saveLayoutPatch({ posterWidth: Number(pwRange.value) }, false);
    }

    viewport.querySelectorAll("[data-ep-style]").forEach((b) => {
      b.onclick = () => saveLayoutPatch({ episodeCardStyle: b.dataset.epStyle });
    });
    viewport.querySelectorAll("[data-filler-vis]").forEach((b) => {
      b.onclick = () => saveLayoutPatch({ fillerVisibility: b.dataset.fillerVis });
    });
    viewport.querySelectorAll("[data-filler-style]").forEach((b) => {
      b.onclick = () => saveLayoutPatch({ fillerBadgeStyle: b.dataset.fillerStyle });
    });
    const detRecap = $("#detIncludeRecap");
    if (detRecap) detRecap.onchange = () => saveLayoutPatch({ includeRecapAsFiller: detRecap.checked });
    const detBlur = $("#detBlurUnwatched");
    if (detBlur) detBlur.onchange = () => saveLayoutPatch({ blurUnwatched: detBlur.checked });

    // Auto-skip segment chip toggles (exact 7 mobile types)
    viewport.querySelectorAll("[data-autoskip-type]").forEach((btn) => {
      btn.onclick = async () => {
        const key = btn.dataset.autoskipType;
        const set = new Set(Array.isArray(state.settings.autoSkipTypes) ? state.settings.autoSkipTypes : []);
        if (state.settings.autoSkipIntro) set.add("intro");
        if (state.settings.autoSkipOutro) set.add("outro");
        if (state.settings.autoSkipRecap) set.add("recap");
        if (set.has(key)) set.delete(key);
        else set.add(key);
        const list = [...set];
        const patch = {
          autoSkipTypes: list,
          autoSkipIntro: set.has("intro"),
          autoSkipOutro: set.has("outro"),
          autoSkipRecap: set.has("recap"),
        };
        Object.assign(state.settings, patch);
        await api("/api/settings", { method: "POST", body: JSON.stringify(patch) }).catch(() => {});
        render();
      };
    });

    // PC & Video settings (instant-save quick toggles/dropdowns + explicit save button)
    const buildPrefAudioList = (code) => {
      const map = {
        jpn: ["jpn", "ja", "eng"],
        eng: ["eng", "en", "jpn"],
        ara: ["ara", "ar", "jpn", "eng"],
        spa: ["spa", "es", "jpn", "eng"],
        fra: ["fra", "fr", "jpn", "eng"],
        deu: ["deu", "de", "jpn", "eng"],
        kor: ["kor", "ko", "jpn", "eng"],
        zho: ["zho", "zh", "jpn", "eng"],
      };
      return map[code] || [code, "jpn", "eng"];
    };
    const saveVideoPatch = async (patch, msg) => {
      Object.assign(state.settings, patch);
      const saved = await api("/api/settings", { method: "POST", body: JSON.stringify(patch) }).catch(() => null);
      if (saved) Object.assign(state.settings, saved);
      if (msg) toast(msg);
    };
    const bindInstant = (sel, fn) => { const el = $(sel); if (el) el.onchange = fn; };
    bindInstant("#vidShowSegments", () => saveVideoPatch({ showTimelineSegments: $("#vidShowSegments").checked }));
    bindInstant("#vidNextOutro", () => saveVideoPatch({ showNextAtOutro: $("#vidNextOutro").checked }));
    bindInstant("#vidAutoSyncSubs", () => saveVideoPatch({ autoSyncSubs: $("#vidAutoSyncSubs").checked }, "Auto-sync updated!"));
    bindInstant("#vidPrefAudioLang", () => saveVideoPatch({ preferredAudio: buildPrefAudioList($("#vidPrefAudioLang").value) }, "Default audio updated!"));
    bindInstant("#vidPrefSubLang", () => saveVideoPatch({ preferredSubLang: $("#vidPrefSubLang").value }, "Default subtitles updated!"));
    bindInstant("#vidSpeed", () => saveVideoPatch({ playbackSpeed: Number($("#vidSpeed").value || 1) }, "Playback speed updated!"));
    bindInstant("#pcHandoff", () => saveVideoPatch({ handoffTarget: $("#pcHandoff").value }, "Handoff target updated!"));
    bindInstant("#pcA4kOn", () => saveVideoPatch({ anime4kEnabled: $("#pcA4kOn").value === "true" }).then(updateHeader));
    bindInstant("#pcA4kPreset", () => saveVideoPatch({ anime4kPreset: $("#pcA4kPreset").value }).then(updateHeader));
    bindInstant("#pcA4kRes", () => saveVideoPatch({ anime4kResolution: $("#pcA4kRes").value }));

    const skipSave = $("#skipSaveBtn");
    if (skipSave) skipSave.onclick = () => saveVideoPatch({
      introDbApiKey: ($("#skipIntroDbKey").value || "").trim(),
      animeSkipClientId: ($("#skipAnimeSkipId").value || "").trim(),
    }, "Skip API keys saved!");

    const a4kSave = $("#a4kSaveBtn");
    if (a4kSave) a4kSave.onclick = async () => {
      await saveVideoPatch({
        anime4kEnabled: $("#pcA4kOn").value === "true",
        anime4kPreset: $("#pcA4kPreset").value,
        anime4kResolution: $("#pcA4kRes").value,
      }, "Anime4K settings saved!");
      updateHeader();
    };

    // Subtitle Appearance Studio (live preview + debounced save synced with player HUD)
    if ($("#subPreviewText")) {
      let subSaveTimer = null;
      const patchSubStyle = (patch) => {
        const next = { ...DEFAULT_SUB_STYLE, ...(state.settings.subStyle || {}), ...patch };
        state.settings.subStyle = next;
        applySubPreviewStyles(next);
        clearTimeout(subSaveTimer);
        subSaveTimer = setTimeout(() => {
          api("/api/settings", { method: "POST", body: JSON.stringify({ subStyle: next }) }).catch(() => {});
        }, 120);
      };
      applySubPreviewStyles(state.settings.subStyle);
      viewport.querySelectorAll("[data-sub-prev-lang]").forEach((b) => {
        b.onclick = () => {
          subPreviewLang = b.dataset.subPrevLang;
          viewport.querySelectorAll("[data-sub-prev-lang]").forEach((x) => x.classList.toggle("active", x === b));
          applySubPreviewStyles(state.settings.subStyle);
        };
      });
      bindInstant("#setStFont", () => patchSubStyle({ font: $("#setStFont").value }));
      bindInstant("#setStBold", () => patchSubStyle({ bold: $("#setStBold").checked }));
      bindInstant("#setStItalic", () => patchSubStyle({ italic: $("#setStItalic").checked }));
      bindInstant("#setStOutlineOn", () => patchSubStyle({ outlineEnabled: $("#setStOutlineOn").checked }));
      bindInstant("#setStShadowOn", () => patchSubStyle({ shadowEnabled: $("#setStShadowOn").checked }));
      bindInstant("#setStBgEnabled", () => patchSubStyle({ bgEnabled: $("#setStBgEnabled").checked }));
      bindInstant("#setStBgStyle", () => patchSubStyle({ bgStyle: $("#setStBgStyle").value }));
      viewport.querySelectorAll("[data-sub-preset]").forEach((b) => {
        b.onclick = async () => {
          const preset = SUB_STYLE_PRESETS.find((p) => p.id === b.dataset.subPreset);
          if (!preset) return;
          if (preset.lang) subPreviewLang = preset.lang;
          await saveVideoPatch({ subStyle: { ...preset.style } }, `Applied "${preset.label}" subtitle preset!`);
          render();
        };
      });
      viewport.querySelectorAll("[data-sub-align]").forEach((b) => {
        b.onclick = () => {
          viewport.querySelectorAll("[data-sub-align]").forEach((x) => x.classList.toggle("active", x === b));
          patchSubStyle({ alignY: b.dataset.subAlign });
        };
      });
      viewport.querySelectorAll("[data-sub-align-x]").forEach((b) => {
        b.onclick = () => {
          viewport.querySelectorAll("[data-sub-align-x]").forEach((x) => x.classList.toggle("active", x === b));
          patchSubStyle({ alignX: b.dataset.subAlignX });
        };
      });
      const onIn = (sel, fn) => { const el = $(sel); if (el) el.oninput = fn; };
      onIn("#setStColor", () => patchSubStyle({ color: $("#setStColor").value }));
      onIn("#setStBgColor", () => patchSubStyle({ bgColor: $("#setStBgColor").value }));
      onIn("#setStOutlineColor", () => patchSubStyle({ outlineColor: $("#setStOutlineColor").value }));
      onIn("#setStShadowColor", () => patchSubStyle({ shadowColor: $("#setStShadowColor").value }));
      onIn("#setStFontSize", () => { const v = Number($("#setStFontSize").value); $("#setStFontSizeVal").textContent = `${v}px`; patchSubStyle({ fontSize: v }); });
      onIn("#setStTextOp", () => { const v = Number($("#setStTextOp").value); $("#setStTextOpVal").textContent = `${Math.round(v * 100)}%`; patchSubStyle({ textOpacity: v }); });
      onIn("#setStSpacing", () => { const v = Number($("#setStSpacing").value); $("#setStSpaceVal").textContent = String(v); patchSubStyle({ letterSpacing: v }); });
      onIn("#setStLineHeight", () => { const v = Number($("#setStLineHeight").value); $("#setStLHVal").textContent = v.toFixed(2); patchSubStyle({ lineHeight: v }); });
      onIn("#setStOutlineWidth", () => { const v = Number($("#setStOutlineWidth").value); $("#setStOutWVal").textContent = String(v); patchSubStyle({ outlineWidth: v }); });
      onIn("#setStOutOp", () => { const v = Number($("#setStOutOp").value); $("#setStOutOpVal").textContent = `${Math.round(v * 100)}%`; patchSubStyle({ outlineOpacity: v }); });
      onIn("#setStShadow", () => { const v = Number($("#setStShadow").value); $("#setStShadowVal").textContent = String(v); patchSubStyle({ shadowOffset: v }); });
      onIn("#setStShOp", () => { const v = Number($("#setStShOp").value); $("#setStShOpVal").textContent = `${Math.round(v * 100)}%`; patchSubStyle({ shadowOpacity: v }); });
      onIn("#setStShBlur", () => { const v = Number($("#setStShBlur").value); $("#setStShBlurVal").textContent = String(v); patchSubStyle({ shadowBlur: v }); });
      onIn("#setStBgOpacity", () => { const v = Number($("#setStBgOpacity").value); $("#setStBgOpVal").textContent = `${Math.round(v * 100)}%`; patchSubStyle({ bgOpacity: v }); });
      onIn("#setStBoxPad", () => { const v = Number($("#setStBoxPad").value); $("#setStBoxPadVal").textContent = `${v}px`; patchSubStyle({ boxPadding: v }); });
      onIn("#setStBoxRad", () => { const v = Number($("#setStBoxRad").value); $("#setStBoxRadVal").textContent = `${v}px`; patchSubStyle({ boxRadius: v }); });
      onIn("#setStMarginY", () => { const v = Number($("#setStMarginY").value); $("#setStMarginYVal").textContent = `${v}px`; patchSubStyle({ marginY: v }); });
      onIn("#setStMarginX", () => { const v = Number($("#setStMarginX").value); $("#setStMarginXVal").textContent = `${v}px`; patchSubStyle({ marginX: v }); });
      const resetStyleBtn = $("#setSubStyleResetBtn");
      if (resetStyleBtn) resetStyleBtn.onclick = async () => {
        await saveVideoPatch({ subStyle: { ...DEFAULT_SUB_STYLE } }, "Subtitle style reset!");
        render();
      };
    }

    // Appearance
    viewport.querySelectorAll("[data-theme-pick]").forEach((b) => {
      b.onclick = async () => {
        state.settings.theme = b.dataset.themePick;
        applyTheme();
        await api("/api/settings", { method: "POST", body: JSON.stringify({ theme: state.settings.theme }) }).catch(() => {});
        render();
      };
    });
    const amoled = $("#amoledToggle");
    if (amoled) amoled.onchange = async () => {
      state.settings.amoled = amoled.checked;
      applyTheme();
      await api("/api/settings", { method: "POST", body: JSON.stringify({ amoled: state.settings.amoled }) }).catch(() => {});
    };

    const bkExp = $("#bkExportAllBtn");
    if (bkExp) bkExp.onclick = async () => {
      try {
        const res = await api("/api/backup/export");
        await navigator.clipboard.writeText(res.backup);
        toast("Copied full Anivio backup to clipboard!");
      } catch (e) { toast(e.message); }
    };
    const bkImp = $("#bkOpenImportBtn");
    if (bkImp) bkImp.onclick = () => openImportModal("");
  }

  function openImportModal(prefill) {
    $("#importTextarea").value = prefill;
    updateImportPreview();
    $("#importModal").classList.remove("hidden");
  }

  function updateImportPreview() {
    const raw = $("#importTextarea").value.trim();
    const out = $("#importPreview");
    if (!raw) { out.textContent = ""; return; }
    try {
      let arr = null;
      if (raw.toLowerCase().startsWith(BACKUP_PREFIX.toLowerCase())) {
        let b64 = raw.slice(BACKUP_PREFIX.length).replace(/\s+/g, "").replace(/-/g, "+").replace(/_/g, "/");
        while (b64.length % 4) b64 += "=";
        const bk = JSON.parse(atob(b64));
        const n = Array.isArray(bk.addons) ? bk.addons.length : 0;
        out.textContent = `Full Anivio backup detected (${n} add-on(s) + theme/settings).`;
        return;
      }
      if (raw.toLowerCase().startsWith(BUNDLE_PREFIX.toLowerCase())) {
        let b64 = raw.slice(BUNDLE_PREFIX.length).replace(/\s+/g, "").replace(/-/g, "+").replace(/_/g, "/");
        while (b64.length % 4) b64 += "=";
        arr = JSON.parse(atob(b64)).addons;
      } else if (raw.startsWith("{") || raw.startsWith("[")) {
        const j = JSON.parse(raw);
        arr = Array.isArray(j) ? j : j.addons;
      } else {
        arr = raw.split(/[\r\n,]+/).map((s) => s.trim()).filter((s) => s && !s.startsWith("#"));
      }
      out.textContent = Array.isArray(arr) && arr.length ? `Ready to import ${arr.length} add-on(s).` : "No add-ons found.";
    } catch {
      out.textContent = "Invalid bundle format.";
    }
  }

  function connectEvents() {
    const es = new EventSource("/api/events");
    es.addEventListener("handoff", (e) => {
      try {
        const h = JSON.parse(e.data);
        if (window.anivioDesktop?.bringToFront) window.anivioDesktop.bringToFront();
        toast(`Continue on PC: ${h.title || "Episode"} @ ${fmtTime(h.positionMs || 0)}`);
        if (h.streamUrl) {
          startWebPlayer(
            { url: h.streamUrl, headers: h.headers || {} },
            { id: h.parentMetaId || `anilist:${h.anilistId}`, anilistId: h.anilistId, name: h.title, background: h.poster },
            { title: h.episodeTitle },
            h.episode || 1,
            (h.positionMs || 0) / 1000,
            state.settings.anime4kEnabled
          );
        }
      } catch {}
    });
    function onProgress(entries) {
      if (storeProgress(entries) && !desktopEpisode && !state.player.meta) refreshWatchingViews();
    }
    es.addEventListener("progress", e => onProgress([JSON.parse(e.data)]));
    es.addEventListener("progress_batch", e => onProgress(JSON.parse(e.data).items));
    es.addEventListener("addons", async () => {
      await loadAddonsAndCatalogs();
      render();
      toast("Add-ons synced from phone!");
    });
  }

  async function init() {
    viewport.addEventListener("scroll", () => {
      $("#floatingHeader").classList.toggle("scrolled", viewport.scrollTop > 40);
    });

    $("#brandHomeBtn").onclick = () => { state.view = "home"; render(); viewport.scrollTop = 0; };
    $("#addonsQuickBtn").onclick = () => { state.view = "settings"; state.settingsSubPage = "addons"; render(); };
    $("#anime4kPill").onclick = async () => {
      state.settings.anime4kEnabled = !state.settings.anime4kEnabled;
      await api("/api/settings", { method: "POST", body: JSON.stringify({ anime4kEnabled: state.settings.anime4kEnabled }) }).catch(() => {});
      updateHeader();
      toast(state.settings.anime4kEnabled ? `Anime4K ${state.settings.anime4kPreset} on` : "Anime4K off");
    };

    document.querySelectorAll(".fnav-item").forEach((b) => {
      b.onclick = () => {
        state.view = b.dataset.view;
        if (state.view === "settings") state.settingsSubPage = "root";
        render();
        viewport.scrollTop = 0;
      };
    });

    $("#streamsCloseBtn").onclick = closeStreams;
    $("#importCloseBtn").onclick = () => $("#importModal").classList.add("hidden");
    $("#importCancelBtn").onclick = () => $("#importModal").classList.add("hidden");
    $("#importTextarea").oninput = updateImportPreview;
    $("#importConfirmBtn").onclick = async () => {
      const raw = $("#importTextarea").value;
      const mode = document.querySelector("input[name='importMode']:checked")?.value || "merge";
      try {
        const res = await api("/api/backup/import", { method: "POST", body: JSON.stringify({ backup: raw, mode }) });
        if (res.settings) {
          Object.assign(state.settings, res.settings);
          applyTheme();
          updateHeader();
        }
        $("#importModal").classList.add("hidden");
        await loadAddonsAndCatalogs();
        if (res.settings?.anilistToken && !res.settings?.anilistUser) {
          try { await verifyAniListToken(res.settings.anilistToken); } catch {}
        }
        render();
        toast(res.type === "backup"
          ? `Restored full backup (${res.addonsAdded} add-ons + settings)!`
          : `Imported ${res.addonsAdded} add-ons (${res.addonsSkipped} skipped)`);
      } catch (e) { toast(e.message); }
    };

    const v = $("#videoEl");
    $("#playerBackBtn").onclick = () => closePlayer(true);
    $("#playerA4kToggle").onclick = () => {
      const p = state.player;
      if (!p.meta) return;
      startWebPlayer({ ...p.streamSource, url: p.originalUrl, headers: p.originalHeaders }, p.meta, p.video, p.epNumber, v.currentTime || 0, !p.anime4kActive);
    };
    $("#playerMpvBtn").onclick = () => {
      const p = state.player;
      if (!p.meta) return;
      const pos = v.currentTime || 0;
      closePlayer(true);
      launchMpv({ url: p.originalUrl, headers: p.originalHeaders }, p.meta, p.video, p.epNumber, pos);
    };
    $("#playerWatchedBtn").onclick = () => {
      const p = state.player;
      if (p.meta?.anilistId) saveAniListProgress(p.meta.anilistId, p.epNumber);
    };
    v.addEventListener("timeupdate", () => {
      syncProgress(false);
      updatePlayerTimelineAndSkip();
    });
    v.addEventListener("loadedmetadata", () => {
      renderSkipMarkers();
      updatePlayerTimelineAndSkip();
    });
    v.addEventListener("pause", () => {
      syncProgress(true);
      revealPlayerControls();
      updatePlayerTimelineAndSkip();
    });
    v.addEventListener("play", () => {
      revealPlayerControls();
      updatePlayerTimelineAndSkip();
    });

    $("#playerStage").addEventListener("mousemove", revealPlayerControls);
    $("#playerStage").addEventListener("click", (e) => {
      if (e.target === v) { v.paused ? v.play() : v.pause(); }
    });
    $("#pPlayPauseBtn").onclick = () => { v.paused ? v.play() : v.pause(); };
    $("#pBack10Btn").onclick = () => { v.currentTime = Math.max(0, v.currentTime - 10); };
    $("#pFwd10Btn").onclick = () => { v.currentTime = Math.min(v.duration || 99999, v.currentTime + 10); };
    $("#pMuteBtn").onclick = () => {
      v.muted = !v.muted;
      localStorage.setItem("anivio_muted", v.muted ? "1" : "0");
      $("#pMuteBtn").textContent = v.muted ? "🔇" : "🔊";
    };
    $("#pVolRange").oninput = (e) => {
      v.volume = Number(e.target.value);
      v.muted = v.volume === 0;
      localStorage.setItem("anivio_vol", String(v.volume));
      localStorage.setItem("anivio_muted", v.muted ? "1" : "0");
      $("#pMuteBtn").textContent = v.muted ? "🔇" : "🔊";
    };
    // Restore saved volume/mute for web player
    try {
      const sv = localStorage.getItem("anivio_vol");
      const sm = localStorage.getItem("anivio_muted");
      if (sv !== null && !Number.isNaN(Number(sv))) {
        v.volume = Math.max(0, Math.min(1, Number(sv)));
        $("#pVolRange").value = String(v.volume);
      }
      if (sm === "1") v.muted = true;
      $("#pMuteBtn").textContent = v.muted ? "🔇" : "🔊";
    } catch {}
    $("#pFullscreenBtn").onclick = () => {
      document.fullscreenElement ? document.exitFullscreen() : $("#playerStage").requestFullscreen?.();
    };
    $("#timelineRange").oninput = (e) => {
      if (!v.duration) return;
      v.currentTime = (Number(e.target.value) / 1000) * v.duration;
      updatePlayerTimelineAndSkip();
    };
    $("#playerSpeedSelect").onchange = (e) => {
      v.playbackRate = Number(e.target.value || 1);
    };
    const triggerNextEpisode = () => {
      const p = state.player;
      if (!p.meta) return;
      const nextEp = (p.epNumber || 1) + 1;
      const meta = p.meta;
      closePlayer(true);
      const vid = (meta.videos || []).find((x) => (x.episode ?? x.number) === nextEp) || { id: meta.id };
      openStreamsForEpisode(meta, vid, nextEp);
    };
    $("#playerNextBtn").onclick = triggerNextEpisode;
    $("#nextEpFloatBtn").onclick = triggerNextEpisode;

    document.addEventListener("keydown", (e) => {
      if ($("#episodeMenu").matches(":popover-open")) return;
      if (["INPUT", "TEXTAREA", "SELECT"].includes(e.target.tagName)) return;
      if (!$("#playerOverlay").classList.contains("hidden")) {
        if (e.key === "Escape") {
          closePlayer(true);
          return;
        }
        const compact = window.playerShortcuts.handle(e, state.player.keys, "web", delta => {
          const slider = $("#pVolRange");
          slider.value = String(Math.max(0, Math.min(1, v.volume + delta / 100)));
          slider.dispatchEvent(new Event("input"));
          return Math.round(v.volume * 100);
        }, !v.paused);
        if (compact) {
          clearTimeout(state.player.hideControlsTimer);
          $("#playerStage").classList.add("controls-hidden");
        } else if (e.defaultPrevented) revealPlayerControls();
      } else if (e.key === "F11" && window.anivioDesktop) {
        e.preventDefault();
        if (!e.repeat) window.anivioDesktop.toggleFullscreen();
      } else if (e.key === "Escape") {
        closeStreams();
        $("#importModal").classList.add("hidden");
        $("#detailsOverlay").classList.add("hidden");
      }
    });

    try {
      const s = await api("/api/settings");
      Object.assign(state.settings, s);
    } catch {}
    applyTheme();
    updateHeader();

    // Render loading shell immediately while catalogs load
    render();

    try {
      state.status = await api("/api/status");
      $("#pcStatusText").textContent = state.status.hostname || "PC";
    } catch {}

    if (state.settings.anilistToken && !state.settings.anilistUser?.id) {
      try { await verifyAniListToken(state.settings.anilistToken); } catch {}
    }

    await Promise.all([
      api("/api/progress?history=1").then((d) => {
        state.progressItems = d.items || [];
        refreshWatchingViews();
      }).catch(() => {}),
      loadAddonsAndCatalogs().catch(() => {}),
      loadAniListLibrary(),
    ]);

    render();
    connectEvents();

    // Listen for events from Anivio Desktop embedded MPV player
    if (window.anivioDesktop?.onPlayerEvent) {
      window.anivioDesktop.onPlayerEvent(async (ev) => {
        if (ev.type === "watched" && ev.anilistId) {
          const st = ev.totalEpisodes && ev.episode >= ev.totalEpisodes ? "COMPLETED" : "CURRENT";
          await saveAniListProgress(ev.anilistId, ev.episode, st);
        } else if (ev.type === "closed") {
          if (desktopEpisode?.sessionId === ev.meta?.sessionId) desktopEpisode = null;
          await api("/api/progress?history=1").then(d => {
            storeProgress(d.items || []);
          }).catch(() => {});
          if (desktopEpisode) return;
          refreshWatchingViews();
        } else if (desktopEpisode && desktopEpisode.sessionId === ev.sessionId) {
          if (ev.type === "preload-next") desktopEpisode.preload ||= prepareNextEpisode(desktopEpisode);
          if (ev.type === "next") await playNextDesktopEpisode(desktopEpisode);
        }
      });
    }

    // Auto-resume handoff if opened via ?handoff=
    const hId = new URLSearchParams(location.search).get("handoff");
    if (hId && state.status?.lastHandoff?.handoffId === hId) {
      const h = state.status.lastHandoff;
      if (h.streamUrl) {
        startWebPlayer(
          { url: h.streamUrl, headers: h.headers || {} },
          { id: h.parentMetaId || `anilist:${h.anilistId}`, anilistId: h.anilistId, name: h.title, background: h.poster },
          { title: h.episodeTitle },
          h.episode || 1,
          (h.positionMs || 0) / 1000,
          state.settings.anime4kEnabled
        );
      }
    }
  }

  init();
})();
