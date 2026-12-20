# Third-Party Notices

Sciopticon is based on [Silo Android](https://github.com/Silo-Server/silo-android), licensed under `AGPL-3.0-or-later`. The shared code and native Linux port were imported from the Silo Android port at `3b1457277` (upstream base `6e1a13ceb`). Third-party dependencies keep their original licenses.

## Linux TV

The [interface translations](https://github.com/Silo-Server/silo-android/tree/ee5370fbe436bac748aa22a1513ad194ed6f81ee/android-shared/src/androidMain/res)
come from Silo Android's `strings_catalog.xml` files (AGPL-3.0-or-later).
Sciopticon uses a subset in UTF-8 properties files and adapts some English
labels to the Linux interface.

The Linux build includes [VLCJ 4.12.1](https://github.com/caprica/vlcj)
and [VLCJ natives 4.12.0](https://github.com/caprica/vlcj-natives) by Caprica
Software Limited, under the GNU GPL v3. It includes
[JNA 5.16.0](https://github.com/java-native-access/jna) under the Apache
License 2.0 or LGPL 2.1 or later, and [ZXing Core 3.5.4](https://github.com/zxing/zxing)
under the Apache License 2.0 for sign-in QR codes. The [mpv](https://mpv.io/) player runs as a separate process.

Remote Control uses [JmDNS 3.6.5](https://github.com/jmdns/jmdns) (Apache
License 2.0) for discovery and [Bouncy Castle 1.87](https://www.bouncycastle.org/licence.html)
(MIT license) for the SiloCast TLS connection.

Controller prompts use [ControllerImage](https://github.com/icculus/ControllerImage/tree/0460d85ff3241f193df59617c51d5c90eba31679)
by Ryan C. Gordon (zlib), including NanoSVG by Mikko Mononen (zlib), and
the [SDL 3.4.14](https://github.com/libsdl-org/SDL/tree/147a8ee32dbf9ac02f3794964490687b6bbda1bc)
Linux binary distributed with LWJGL 3.4.3 (SDL license: zlib). Their licenses
and artwork credits are in the app JAR under `controllers/`. ControllerImage's
public-domain artwork includes the Kenney and standard themes. Keyboard icons
are [Kenney Input Prompts](https://kenney.nl/assets/input-prompts) (CC0),
from [OpenNOW's copy](https://github.com/OpenCloudGaming/OpenNOW/tree/6099270dca3e9b0f59b9f889c0666d3f0e9adca8/opennow-qt/res/input-prompts).

The Steam Deck archive ships unmodified Debian 13 binaries for mpv, FFmpeg, SDL2, libsecret and their dependencies. `resources/player/licenses/` contains the Debian copyright files and common licenses. `resources/player/sources.txt` lists each binary package, version and a Debian Snapshot link to its corresponding source, including Debian build instructions. The packaging script is [bundle-player.sh](https://zxq.co/howl/sciopticon/src/branch/main/scripts/bundle-player.sh). Host graphics drivers, Secret Service and optional libvlc plugins are external.

The Debian package and Linux archive include a reduced OpenJDK runtime with its own legal notices in `lib/runtime/legal`. For release builds, see [Debian OpenJDK 21 source](https://tracker.debian.org/pkg/openjdk-21).

For redistribution, keep the applicable notices and licenses and supply
corresponding source for the covered components, including the build
scripts. GPLv3 and AGPLv3 section 13 describe combining works under these
licenses. The repository's [trademark policy](TRADEMARK.md) also applies.

## ThumbHash

The Linux artwork preview decoder adapts Silo Android's Kotlin port of
[ThumbHash](https://github.com/evanw/thumbhash) (MIT).

Copyright (c) 2023 Evan Wallace

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.

## Lucide icons

The card badges in `OverlayIconMapping.kt` use [Lucide](https://lucide.dev)
0.576.0 icons from the Silo Android renderer (`cc4fd6662`).

ISC License

Copyright (c) for portions of Lucide are held by Cole Bemis 2013-2026 as part of Feather (MIT). All other copyright (c) for Lucide are held by Lucide Contributors 2026.

Permission to use, copy, modify, and/or distribute this software for any
purpose with or without fee is hereby granted, provided that the above
copyright notice and this permission notice appear in all copies.

THE SOFTWARE IS PROVIDED "AS IS" AND THE AUTHOR DISCLAIMS ALL WARRANTIES
WITH REGARD TO THIS SOFTWARE INCLUDING ALL IMPLIED WARRANTIES OF
MERCHANTABILITY AND FITNESS. IN NO EVENT SHALL THE AUTHOR BE LIABLE FOR
ANY SPECIAL, DIRECT, INDIRECT, OR CONSEQUENTIAL DAMAGES OR ANY DAMAGES
WHATSOEVER RESULTING FROM LOSS OF USE, DATA OR PROFITS, WHETHER IN AN
ACTION OF CONTRACT, NEGLIGENCE OR OTHER TORTIOUS ACTION, ARISING OUT OF
OR IN CONNECTION WITH THE USE OR PERFORMANCE OF THIS SOFTWARE.

---

The MIT License (MIT) (for portions derived from Feather)

Copyright (c) 2013-2026 Cole Bemis

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.

## Gradle Wrapper

The Gradle wrapper scripts retain their upstream Apache-2.0 license.
