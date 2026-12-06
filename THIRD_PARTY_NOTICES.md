# Third-party notices

Comfort Reloaded is licensed under the GNU AGPL-3.0 (see `LICENSE`). It contains work from the projects
below. This file is also packed into the APK as `assets/THIRD_PARTY_NOTICES.md`.

## Comfort & Startup — AGPL-3.0

<https://github.com/lemoyneiv/hmgapi-comfort> by lemoyneiv. Comfort Reloaded is a fork of it: the original
app, climate logic and screen, and the app icons (`app/res/drawable-xhdpi/ic_app.png`, `pkg/icon.png`).

## HMG-API — AGPL-3.0

<https://github.com/Open-HMG/HMG-API> by Open-HMG. `CarCommands` and `GenFiveCar` are ported from its command
guards and stock-method map.

## NEMESIS — AGPL-3.0

<https://github.com/xwtk/hmg_nemesis>. The package format, and `tools/make_nemesis_package.py`.

## ccnc-gen5w — MIT

<https://github.com/JacobPantuso/ccnc-gen5w> by Jacob Pantuso. `CcncLook` and `CcncViews` follow its code:
the theme table, theme packs and fonts, the background, top bar, pill switch and seat pop-up.

```text
MIT License

Copyright (c) 2026 Jacob Pantuso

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
```

## Not included: Hyundai and Kia artwork and fonts

When ccNC is installed, Comfort Reloaded reads ccNC's seat and steering-wheel icons, wallpapers and fonts
from the ccNC apps on the head unit while it runs. They are Hyundai and Kia artwork and fonts, which belong
to their owners. They aren't part of Comfort Reloaded's source or packages. Without ccNC, Comfort Reloaded
draws its own icons and uses the system font.
