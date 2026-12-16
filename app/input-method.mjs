/**
 * SteamOS Game Mode launches apps with GTK_IM_MODULE=Steam and
 * QT_IM_MODULE=steam for the Steam on-screen keyboard. Chromium loads that
 * module through GTK, and each character can arrive both as a normal key event
 * and as a Steam input-method commit, inserting it twice.
 *
 * Remove the Steam input-method variables before GTK initializes. Desktop
 * input methods such as ibus and fcitx are left untouched.
 */
export function dropSteamInputMethod(env = process.env, platform = process.platform) {
  if (platform !== "linux") return false;
  let dropped = false;
  for (const name of ["GTK_IM_MODULE", "QT_IM_MODULE"]) {
    if (String(env[name] ?? "").trim().toLowerCase() === "steam") {
      delete env[name];
      dropped = true;
    }
  }
  return dropped;
}
