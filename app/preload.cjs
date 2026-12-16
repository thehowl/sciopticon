const { contextBridge, ipcRenderer } = require("electron");

// Prevent Chromium restoring the previous session's scroll offset when the app
// opens; the app should always start at the top of Home.
window.history.scrollRestoration = "manual";

contextBridge.exposeInMainWorld("siloDeck", {
  isApp: true,
  saveServer: (url) => ipcRenderer.invoke("silo-deck:save-server", url),
  exit: () => ipcRenderer.send("silo-deck:exit"),
  openSetup: () => ipcRenderer.send("silo-deck:open-setup"),
  updates: {
    getState: () => ipcRenderer.invoke("sciopticon:updates:get-state"),
    check: () => ipcRenderer.invoke("sciopticon:updates:check"),
    apply: () => ipcRenderer.invoke("sciopticon:updates:apply"),
  },
});
