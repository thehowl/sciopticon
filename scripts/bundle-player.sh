#!/usr/bin/env bash
# Run in a Debian 13 amd64 build environment with mpv and libsecret-1-0 installed.
set -euo pipefail
cd "$(dirname "$0")/.."
. /etc/os-release
[[ $ID == debian && $VERSION_ID == 13 && $(dpkg --print-architecture) == amd64 ]] || {
  echo "Use the Debian 13 build environment described in README.md" >&2
  exit 1
}
out=linuxTvApp/build/player
rm -rf "$out"
mkdir -p "$out"/{bin,lib,graphics,licenses}
install -m755 /usr/bin/mpv "$out/bin/"
install -m755 scripts/mpv.sh "$out/mpv"

# Copy the ELF dependency closure by soname, including libpulsecommon in
# its private directory. Use the host libc, C++ runtime and GPU drivers.
ldd /usr/bin/mpv | awk '/=> \// {print $1, $3}' > "$out/dependencies"
echo /usr/bin/mpv > "$out/paths"
while read -r name path; do
  dest=lib
  case "$name" in
    libc.so.*|libm.so.*|libresolv.so.*|libpthread.so.*|librt.so.*|libdl.so.*|libgcc_s.so.*|libstdc++.so.*) continue ;;
    # A newer host Mesa can require symbols absent from Debian's libwayland.
    libwayland*|libdrm*|libgbm*|libEGL*|libGL*|libvulkan*|libva*|libsystemd*|libudev*) dest=graphics ;;
  esac
  cp -L "$path" "$out/$dest/$name"
  readlink -f "$path" >> "$out/paths"
done < "$out/dependencies"
rm "$out/dependencies"

# JNA can load these directly without changing Java's library search path.
secret=/usr/lib/x86_64-linux-gnu/libsecret-1.so.0
cp -L "$secret" "$out/lib/"
readlink -f "$secret" >> "$out/paths"
cp -Lr /usr/share/common-licenses "$out/licenses/"
# Record source package versions and download links for the shipped binaries.
sort -u "$out/paths" | xargs -r dpkg-query -S | cut -d: -f1 | sort -u |
while read -r pkg; do
  dpkg-query -W -f='${Package} ${Version} https://snapshot.debian.org/package/${source:Package}/${source:Version}/\n' "$pkg"
  cp -L "/usr/share/doc/$pkg/copyright" "$out/licenses/$pkg"
done > "$out/sources.txt"
rm "$out/paths"
"$out/mpv" --version
