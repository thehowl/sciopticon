import { app, BrowserWindow } from "electron";
import crypto from "node:crypto";
import fs from "node:fs";
import path from "node:path";
import { execFile, spawn } from "node:child_process";
import { once } from "node:events";
import { Readable } from "node:stream";
import { promisify } from "node:util";

const execFileAsync = promisify(execFile);
const UPDATE_OWNER = "howl";
const UPDATE_REPO = "sciopticon";
const DEFAULT_UPDATE_BASE = "https://zxq.co";
const STABLE_LAUNCHER = `#!/usr/bin/env bash
set -euo pipefail
DIR="$(cd "$(dirname "\${BASH_SOURCE[0]}")" && pwd)"
exec "$DIR/current/run-sciopticon.sh" "$@"
`;

function normalizeBase(value) {
  const url = new URL(String(value).trim());
  if (url.protocol !== "https:" && url.protocol !== "http:") {
    throw new Error("Update server must use http:// or https://");
  }
  return url.href.replace(/\/+$/, "");
}

export function parseVersion(value) {
  const match = String(value)
    .trim()
    .match(/^v?(\d+)\.(\d+)\.(\d+)(?:[-+].*)?$/);
  return match ? match.slice(1, 4).map(Number) : null;
}

export function isNewerVersion(latest, current) {
  const a = parseVersion(latest);
  const b = parseVersion(current);
  if (!a || !b) return false;
  for (let i = 0; i < 3; i += 1) {
    if (a[i] !== b[i]) return a[i] > b[i];
  }
  return false;
}

function resolveAllowedUrl(base, candidate) {
  const baseUrl = new URL(base);
  const url = new URL(String(candidate), base + "/");
  if (url.origin !== baseUrl.origin) {
    throw new Error("Update URL is outside the update server");
  }
  if (baseUrl.protocol === "https:" && url.protocol !== "https:") {
    throw new Error("Update URL must use HTTPS");
  }
  return url.href;
}

async function fetchJson(url) {
  const response = await fetch(url, {
    headers: { Accept: "application/json" },
    signal: AbortSignal.timeout(10000),
  });
  if (!response.ok) throw new Error(`HTTP ${response.status} from ${url}`);
  return response.json();
}

export function createUpdater() {
  const base = normalizeBase(process.env.SCIOPTICON_UPDATE_BASE || DEFAULT_UPDATE_BASE);
  const installRootOverride = process.env.SCIOPTICON_UPDATE_ROOT
    ? path.resolve(process.env.SCIOPTICON_UPDATE_ROOT)
    : null;

  let state = {
    status: "idle",
    currentVersion: app.getVersion(),
    version: null,
    notes: null,
    error: null,
  };
  let pendingUpdate = null;
  let checkPromise = null;
  let applyPromise = null;

  function broadcast() {
    for (const win of BrowserWindow.getAllWindows()) {
      if (!win.isDestroyed()) {
        win.webContents.send("sciopticon:updates:state", state);
      }
    }
  }

  function setState(patch) {
    state = { ...state, ...patch };
    broadcast();
  }

  function getState() {
    return { ...state };
  }

  async function checkForUpdates() {
    if (checkPromise) return checkPromise;
    if (applyPromise || ["downloading", "installing", "restarting"].includes(state.status)) {
      return getState();
    }
    checkPromise = (async () => {
      setState({ status: "checking", version: null, notes: null, error: null });
      try {
        const release = await fetchJson(
          `${base}/api/v1/repos/${UPDATE_OWNER}/${UPDATE_REPO}/releases/latest`,
        );
        const assets = Array.isArray(release.assets) ? release.assets : [];
        const manifestAsset = assets.find((asset) => asset && asset.name === "latest.json");
        if (!manifestAsset?.browser_download_url) {
          throw new Error("The latest release has no latest.json manifest");
        }
        const manifest = await fetchJson(
          resolveAllowedUrl(base, manifestAsset.browser_download_url),
        );
        const version = String(manifest.version ?? "").replace(/^v/, "");
        if (!parseVersion(version)) throw new Error("Update manifest has an invalid version");
        if (!/^[a-f0-9]{64}$/i.test(manifest.sha256 ?? "")) {
          throw new Error("Update manifest has an invalid SHA-256");
        }
        const url = resolveAllowedUrl(base, manifest.url);
        if (!isNewerVersion(version, app.getVersion())) {
          pendingUpdate = null;
          setState({ status: "uptodate", version: null, notes: null, error: null });
          return getState();
        }
        pendingUpdate = {
          version,
          url,
          sha256: String(manifest.sha256).toLowerCase(),
          size: Number.isFinite(Number(manifest.size)) ? Number(manifest.size) : null,
          notes: typeof manifest.notes === "string" ? manifest.notes : "",
        };
        setState({
          status: "available",
          version,
          notes: pendingUpdate.notes,
          error: null,
        });
      } catch (error) {
        pendingUpdate = null;
        setState({
          status: "error",
          version: null,
          notes: null,
          error: error instanceof Error ? error.message : String(error),
        });
      } finally {
        checkPromise = null;
      }
      return getState();
    })();
    return checkPromise;
  }

  function resolveInstallRoot() {
    if (installRootOverride) return installRootOverride;
    const realExe = fs.realpathSync(process.execPath);
    const versionDir = path.dirname(realExe);
    const versionsDir = path.dirname(versionDir);
    const root = path.dirname(versionsDir);
    if (path.basename(versionsDir) !== "versions" || path.basename(root) !== "sciopticon") {
      throw new Error(
        "Automatic updates require the managed ~/apps/sciopticon layout; reinstall from a release.",
      );
    }
    return root;
  }

  async function downloadFile(url, dest, expectedSha, expectedSize) {
    const response = await fetch(url, { signal: AbortSignal.timeout(15 * 60 * 1000) });
    if (!response.ok || !response.body) {
      throw new Error(`Update download failed with HTTP ${response.status}`);
    }
    const part = `${dest}.part`;
    const out = fs.createWriteStream(part);
    const hash = crypto.createHash("sha256");
    let size = 0;
    try {
      for await (const chunk of Readable.fromWeb(response.body)) {
        const buffer = Buffer.isBuffer(chunk) ? chunk : Buffer.from(chunk);
        hash.update(buffer);
        size += buffer.length;
        if (!out.write(buffer)) await once(out, "drain");
      }
      out.end();
      await once(out, "finish");
      if (expectedSize && size !== expectedSize) {
        throw new Error(`Update size mismatch: expected ${expectedSize}, got ${size}`);
      }
      const digest = hash.digest("hex");
      if (digest !== expectedSha) {
        throw new Error("Downloaded update failed SHA-256 verification");
      }
      fs.renameSync(part, dest);
    } catch (error) {
      out.destroy();
      fs.rmSync(part, { force: true });
      throw error;
    }
  }

  function ensureStableLauncher(root) {
    const launcher = path.join(root, "run-sciopticon.sh");
    if (!fs.existsSync(launcher) || fs.readFileSync(launcher, "utf8") !== STABLE_LAUNCHER) {
      fs.writeFileSync(launcher, STABLE_LAUNCHER, { mode: 0o755 });
      fs.chmodSync(launcher, 0o755);
    }
  }

  async function installArchive(tarPath, root, version) {
    const versionsDir = path.join(root, "versions");
    fs.mkdirSync(versionsDir, { recursive: true });
    const tempDir = path.join(
      versionsDir,
      `.incoming-${version}-${process.pid}-${Date.now()}`,
    );
    fs.mkdirSync(tempDir, { recursive: true });
    try {
      await execFileAsync("tar", ["-xzf", tarPath, "-C", tempDir]);
      const entries = fs.readdirSync(tempDir);
      let source = tempDir;
      if (entries.length === 1) {
        const only = path.join(tempDir, entries[0]);
        if (fs.statSync(only).isDirectory()) source = only;
      }
      if (
        !fs.existsSync(path.join(source, "sciopticon")) ||
        !fs.existsSync(path.join(source, "resources"))
      ) {
        throw new Error("Update archive does not look like a Sciopticon package");
      }
      const target = path.join(versionsDir, version);
      const currentLink = path.join(root, "current");
      const currentReal = fs.existsSync(currentLink) ? fs.realpathSync(currentLink) : null;
      if (currentReal === target) throw new Error("This version is already current");
      if (fs.existsSync(target)) fs.rmSync(target, { recursive: true, force: true });
      if (source === tempDir) {
        fs.renameSync(tempDir, target);
      } else {
        fs.renameSync(source, target);
        fs.rmSync(tempDir, { recursive: true, force: true });
      }
      const runScript = path.join(target, "run-sciopticon.sh");
      if (fs.existsSync(runScript)) fs.chmodSync(runScript, 0o755);
      const linkTmp = path.join(root, `.current-${process.pid}`);
      fs.rmSync(linkTmp, { force: true });
      fs.symlinkSync(path.join("versions", version), linkTmp, "dir");
      fs.renameSync(linkTmp, currentLink);
      ensureStableLauncher(root);
      return target;
    } catch (error) {
      fs.rmSync(tempDir, { recursive: true, force: true });
      throw error;
    }
  }

  function relaunch(root) {
    const launcher = path.join(root, "run-sciopticon.sh");
    const child = spawn("/bin/sh", ["-c", 'sleep 1; exec "$0"', launcher], {
      detached: true,
      stdio: "ignore",
    });
    child.unref();
  }

  async function applyUpdate() {
    if (applyPromise) return applyPromise;
    if (state.status !== "available" || !pendingUpdate) {
      await checkForUpdates();
      if (state.status !== "available" || !pendingUpdate) return getState();
    }
    applyPromise = (async () => {
      const update = pendingUpdate;
      const workDir = path.join(app.getPath("userData"), "updates", update.version);
      const tarPath = path.join(workDir, `sciopticon-${update.version}-linux-x64.tar.gz`);
      try {
        fs.rmSync(workDir, { recursive: true, force: true });
        fs.mkdirSync(workDir, { recursive: true });
        setState({ status: "downloading", version: update.version, error: null });
        await downloadFile(update.url, tarPath, update.sha256, update.size);
        setState({ status: "installing", version: update.version, error: null });
        const root = resolveInstallRoot();
        await installArchive(tarPath, root, update.version);
        pendingUpdate = null;
        setState({ status: "restarting", version: update.version, error: null });
        if (process.env.SCIOPTICON_UPDATE_NO_RELAUNCH !== "1") {
          relaunch(root);
          setTimeout(() => app.exit(0), 250);
        }
      } catch (error) {
        pendingUpdate = null;
        setState({
          status: "error",
          version: update.version,
          error: error instanceof Error ? error.message : String(error),
        });
      } finally {
        try {
          fs.rmSync(workDir, { recursive: true, force: true });
        } catch {
          // Best-effort cleanup.
        }
        applyPromise = null;
      }
      return getState();
    })();
    return applyPromise;
  }

  return { getState, checkForUpdates, applyUpdate };
}
