# SteamOS VM

A disposable SteamOS VM for testing the actual app in the target OS. It uses
`qemux/qemu` with KVM, the official SteamOS OOBE repair image as USB installation
media, and a 64G NVMe target disk (SteamOS's installer expects NVMe).

```bash
cd rig/vm
./start-vm.sh
# open http://127.0.0.1:8006 in a browser, or use a VNC client on :5900
```

The web viewer can be opened invisibly with the rig's Xvfb browser, or from
another machine. Install SteamOS into the VM from the recovery desktop. The
installer image is downloaded to `steamos-recovery.zip` and the VM disk lives in
`qemu/`; both are gitignored.

Notes:

- The VM is for desktop-mode/app/controller testing. Game Mode with gamescope is
  not expected to work without GPU passthrough.
- The app can reach the host's Silo server through QEMU user networking
  (`10.0.2.2:8091`) or the host's LAN address.
- To pass the host's virtual gamepad into the guest, add `ARGUMENTS` with a
  `virtio-input-host-pci` evdev device and expose `/dev/input/event16` to the
  container. This is done after the base OS is installed and booting.
- Stop with `docker rm -f silo-steamos-vm`; delete `qemu/` to start over.

The VM is optional infrastructure: the browser/Electron rig already covers
client behaviour. SteamOS is used to verify the packaged app in the real OS,
Steam shortcut, desktop session, and packaging assumptions.
