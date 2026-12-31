const { contextBridge, ipcRenderer } = require("electron");

contextBridge.exposeInMainWorld("anivioHud", {
  command: (cmd, args = {}) => ipcRenderer.invoke("hud:command", cmd, args),
  onEpisodeData: (cb) => ipcRenderer.on("hud:episode-data", (_, data) => cb(data)),
  onInit: (cb) => {
    const handler = (_, data) => cb(data);
    ipcRenderer.on("hud:init", handler);
    return () => ipcRenderer.removeListener("hud:init", handler);
  },
  onState: (cb) => {
    const handler = (_, st) => cb(st);
    ipcRenderer.on("hud:state", handler);
    return () => ipcRenderer.removeListener("hud:state", handler);
  },
  onAutoSub: (cb) => {
    const handler = (_, info) => cb(info);
    ipcRenderer.on("hud:auto-sub", handler);
    return () => ipcRenderer.removeListener("hud:auto-sub", handler);
  },
});
