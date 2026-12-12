const { contextBridge, ipcRenderer } = require("electron");

contextBridge.exposeInMainWorld("siloDeck", {
  isApp: true,
  saveServer: (url) => ipcRenderer.invoke("silo-deck:save-server", url),
  exit: () => ipcRenderer.send("silo-deck:exit"),
  openSetup: () => ipcRenderer.send("silo-deck:open-setup"),
});
