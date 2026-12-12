# SteamOS VM

A disposable SteamOS 3.8 VM for testing the packaged app in the target OS. It
uses `qemux/qemu` with KVM, the official SteamOS recovery image as installation
media, and a 64G NVMe target disk (SteamOS's installer expects NVMe).

```bash
cd rig/vm
./start-vm.sh
# open http://127.0.0.1:8006 in a browser, or use a VNC client on :5900
```

The web viewer can be opened invisibly with the rig's Xvfb browser, or from
another machine. The installer image is `steamos-recovery.zip`; the VM disk lives
in `qemu/`; both are gitignored.

## Installed system

The VM now boots the **installed** SteamOS, not the installer. It is configured
to start Desktop Mode with Plasma and the virtio GPU. The installed SteamOS
originally stalled at the QEMU logo in Game Mode because gamescope had no working
display; `GPU=Y`/virtio-vga with the host render node fixed rendering. The sddm
session was set to `plasma.desktop` so the installed system is reachable while
Steam sign-in is unresolved.

```bash
docker run -d --name silo-steamos-vm \
  --device /dev/kvm --device /dev/net/tun --device /dev/dri \
  --device /dev/input/event16 \
  --cap-add NET_ADMIN --add-host=host.docker.internal:host-gateway \
  -p 8006:8006 -p 5900:5900 \
  -e BOOT="http://host.docker.internal:8092/steamos-recovery.zip" \
  -e DISK_SIZE=64G -e DISK_FMT=qcow2 -e DISK_TYPE=nvme \
  -e BOOT_MODE=uefi -e KVM=Y -e CPU_CORES=6 -e RAM_SIZE=8G \
  -e DISPLAY=web -e WEB_PORT=8006 -e VGA=virtio -e GPU=Y \
  -e RENDERNODE=/dev/dri/renderD128 \
  -e ARGUMENTS="-device virtio-input-host-pci,evdev=/dev/input/event16" \
  -v "$PWD/qemu:/storage" qemux/qemu:latest
```

The host's Silo rig is at `http://192.168.1.93:8091`. From the guest, use that
LAN address; `10.0.2.2` and `172.30.0.1` are not reachable in this setup.

## Install/update the app in the guest

The host serves `rig/vm` on port 8092. Build the tarball with
`cd app && npm run package`, then:

```bash
cd /home/deck/apps
curl -L -o /tmp/silo.tar.gz http://192.168.1.93:8092/silo-deck-linux-x64.tar.gz
rm -rf silo-deck-linux-x64
tar -xzf /tmp/silo.tar.gz
cd silo-deck-linux-x64
SILO_URL=http://192.168.1.93:8091 ./run-silo-deck.sh
```

To update only the navigation module while iterating:

```bash
cd /home/deck/apps/silo-deck-linux-x64
curl -fsSL -o resources/extension/tvnav.js http://192.168.1.93:8092/tvnav.js
curl -fsSL -o resources/app/preload.cjs http://192.168.1.93:8092/preload.cjs
```

## Gamescope (Game Mode compositor)

Gamescope works in the VM and is the practical Game Mode validation:

```bash
cd /home/deck/apps/silo-deck-linux-x64
SILO_URL=http://192.168.1.93:8091 \
  gamescope -W 1280 -H 800 -f -- ./run-silo-deck.sh
```

The app opens fullscreen, starts with the top card focused, and controller
Start/A/B still work. The virtual pad is passed through QEMU, so the app sees a
normal gamepad via the Gamepad API.

Screenshots: `../screenshots/steamos-gamescope-home.png`,
`steamos-gamescope-detail.png`, `steamos-gamescope-resume.png`,
`steamos-gamescope-player-playing.png`, `steamos-gamescope-player-paused.png`,
`steamos-gamescope-menu.png`.

## Real Game Mode and Steam sign-in

The installed Game Mode session starts Steam Big Picture, which needs a signed-in
Steam account. The host's Steam config contains only the saved username
(`dahhowl`); there is no `ConnectCache` token or `ssfn` sentry file to copy, so the
VM cannot reuse the host session. Sign in on the VM with a QR code (Steam Mobile)
or a Steam Guard code, then add the launcher as a non-Steam game:

```bash
steamos-add-to-steam /home/deck/apps/silo-deck-linux-x64/run-silo-deck.sh
```

Launch **Silo Deck** from Game Mode with a standard gamepad template. The Steam
button still opens Steam's overlay; the app's Start menu is used to resume,
change the server, or exit.

## Notes

- **Stop this VM before running the host test suites.** QEMU holds
  `/dev/input/event16`, so Chrome cannot see the virtual pad while the VM runs.
- `ARGUMENTS` passes the host event device into the guest; expose
  `/dev/input/event16` to the container and keep the device numbers in sync if
  the pad is recreated.
- Stop with `docker stop silo-steamos-vm` (use `docker rm -f` to delete the
  container). Delete `qemu/` to start over.
- VNC typing: `key minus` is `-`, `key shift-minus` is `_`; colon is
  `keydown shift key ';' keyup shift`.
