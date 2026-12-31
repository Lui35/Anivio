const { contextBridge, ipcRenderer } = require("electron");

contextBridge.exposeInMainWorld("anivioDesktop", {
  isDesktop: true,
  play: (payload) => ipcRenderer.invoke("anivio:play", payload),
  updateEpisode: (sessionId, data) => ipcRenderer.send("anivio:episode-data", sessionId, data),
  closePlayer: (sessionId) => ipcRenderer.invoke("anivio:close-player", sessionId),
  bringToFront: () => ipcRenderer.invoke("anivio:bring-to-front"),
  toggleFullscreen: () => ipcRenderer.invoke("anivio:toggle-fullscreen"),
  onPlayerEvent: (cb) => {
    const handler = (_, event) => cb(event);
    ipcRenderer.on("anivio:player-event", handler);
    return () => ipcRenderer.removeListener("anivio:player-event", handler);
  },
});
