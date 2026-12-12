#!/usr/bin/env bash
# Boot the disposable SteamOS VM with the recovery image as USB media and a
# 64G NVMe target disk. The web viewer is on 127.0.0.1:8006; no local window.
set -euo pipefail
DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
RIG="$(cd "$DIR/.." && pwd)"
mkdir -p "$DIR/qemu" "$RIG/logs"

ZIP="$DIR/steamos-recovery.zip"
if [[ ! -s "$ZIP" ]]; then
  echo "Downloading SteamOS recovery image..."
  curl -fL --retry 3 -o "$ZIP" \
    https://steamdeck-images.steamos.cloud/recovery/steamdeck-oobe-repair-20260707.10-3.8.14.img.zip
fi

if ! curl -fsS --max-time 1 http://127.0.0.1:8092/steamos-recovery.zip >/dev/null 2>&1; then
  (cd "$DIR" && nohup python3 -m http.server 8092 --bind 0.0.0.0 >"$RIG/logs/vm-http.log" 2>&1 &)
  sleep 1
fi

docker rm -f silo-steamos-vm >/dev/null 2>&1 || true
PAD_ARGS=()
if [[ -e /dev/input/event16 ]]; then
  PAD_ARGS=(
    --device /dev/input/event16
    -e ARGUMENTS="-device virtio-input-host-pci,evdev=/dev/input/event16"
  )
else
  echo "warning: /dev/input/event16 not found; the guest will have no passed-through pad" >&2
fi
docker run -d --name silo-steamos-vm \
  --device /dev/kvm \
  --device /dev/net/tun \
  --device /dev/dri \
  "${PAD_ARGS[@]}" \
  --cap-add NET_ADMIN \
  --add-host=host.docker.internal:host-gateway \
  -p 8006:8006 \
  -p 5900:5900 \
  -e BOOT="http://host.docker.internal:8092/steamos-recovery.zip" \
  -e DISK_SIZE=64G \
  -e DISK_FMT=qcow2 \
  -e DISK_TYPE=nvme \
  -e BOOT_MODE=uefi \
  -e KVM=Y \
  -e CPU_CORES=6 \
  -e RAM_SIZE=8G \
  -e DISPLAY=web \
  -e WEB_PORT=8006 \
  -e VGA=virtio \
  -e GPU=Y \
  -e RENDERNODE=/dev/dri/renderD128 \
  -e USER_PORTS=2222:22 \
  -v "$DIR/qemu:/storage" \
  qemux/qemu:latest >/dev/null

echo "SteamOS VM starting. Web viewer: http://127.0.0.1:8006"
echo "VNC: 127.0.0.1:5900"
echo "Logs: docker logs -f silo-steamos-vm"
