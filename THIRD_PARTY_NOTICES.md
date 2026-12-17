# Third-Party Notices

Sciopticon is based on [Silo Android](https://github.com/Silo-Server/silo-android), licensed under `AGPL-3.0-or-later`. The shared code and native Linux port were imported from the Silo Android port at `3b1457277` (upstream base `6e1a13ceb`). Third-party dependencies keep their original licenses.

## Linux TV

The Linux build includes [VLCJ 4.12.1](https://github.com/caprica/vlcj)
and [VLCJ natives 4.12.0](https://github.com/caprica/vlcj-natives) by Caprica
Software Limited, under the GNU GPL v3. It includes
[JNA 5.16.0](https://github.com/java-native-access/jna) under the Apache
License 2.0 or LGPL 2.1 or later, and [ZXing Core 3.5.4](https://github.com/zxing/zxing)
under the Apache License 2.0 for sign-in QR codes. The [mpv](https://mpv.io/) player runs as a separate process.

Remote Control uses [JmDNS 3.6.5](https://github.com/jmdns/jmdns) (Apache
License 2.0) for discovery and [Bouncy Castle 1.87](https://www.bouncycastle.org/licence.html)
(MIT license) for the SiloCast TLS connection.

The Steam Deck archive ships unmodified Debian 13 binaries for mpv, FFmpeg, SDL2, libsecret and their dependencies. `resources/player/licenses/` contains the Debian copyright files and common licenses. `resources/player/sources.txt` lists each binary package, version and a Debian Snapshot link to its corresponding source, including Debian build instructions. The packaging script is [bundle-player.sh](https://zxq.co/howl/sciopticon/src/branch/main/scripts/bundle-player.sh). Host graphics drivers, Secret Service and optional libvlc plugins are external.

The Debian package and Linux archive include a reduced OpenJDK runtime with its own legal notices in `lib/runtime/legal`. For release builds, see [Debian OpenJDK 21 source](https://tracker.debian.org/pkg/openjdk-21).

For redistribution, keep the applicable notices and licenses and supply
corresponding source for the covered components, including the build
scripts. GPLv3 and AGPLv3 section 13 describe combining works under these
licenses. The repository's [trademark policy](TRADEMARK.md) also applies.

## Gradle Wrapper

The Gradle wrapper scripts retain their upstream Apache-2.0 license.
