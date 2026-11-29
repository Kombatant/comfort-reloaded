# Comfort Reloaded (`comfort-reloaded`)

Automatic seat and steering-wheel comfort, and startup-notice dismissal, for **Hyundai, Kia and Genesis Gen5W**
widescreen head units running **NEMESIS**. A ccNC-style screen lives on the car's `1920×720` display.

Comfort Reloaded is a fork of **[Comfort & Startup](https://github.com/lemoyneiv/hmgapi-comfort)** by lemoyneiv,
reworked to run on NEMESIS alone. It doesn't use or support HMG-API.

---

## Features

- **Seat and wheel heat on cold starts.** Three winter tiers for the driver seat, plus the steering wheel, from
  the outside temperature (defaults `≤ -4 °C / 25 °F` High, `≤ 3 °C / 38 °F` Medium, `≤ 10 °C / 50 °F` Low,
  wheel `≤ 7 °C / 45 °F`). Works on EV Ready starts and in plugged-in Ignition ON cabin sessions.
- **Seat ventilation on hot starts.** Three summer tiers for the front seats (`≥ 24 / 29 / 35 °C`,
  `75 / 85 / 95 °F`), on trims that have ventilated seats.
- **Follow outside temperature** *(off by default)*. Keeps stepping the seats and wheel during the drive when
  the temperature crosses a threshold. It needs a 1 °C / 2 °F margin past the threshold, held for a minute, so
  a reading hovering on a threshold doesn't toggle anything. Any seat or wheel change you make by hand turns
  it off.
- **Passenger and rear seats.** The front passenger can be Off, one step gentler than the driver, or match the
  driver, and only when the seat sensors detect someone (also when they sit down later). Rear heated seats
  have the same choices.
- **Trim-aware.** Reads the car's seat option codes and hides ventilation or rear-seat controls the car
  doesn't have.
- **°C and °F.** Follows the car's own temperature unit setting.
- **Never overrides you.** Seats or the wheel already on at the start (from Bluelink or by hand) are never
  turned down.
- **Startup notice dismissal** *(off by default)*. Confirms the Park safety notice on cold boot and QuickBoot
  wake. Only in Park, once per start.
- **ccNC-style screen.** Full screen, with a category list (Overview, Seats & Wheel, Thresholds, Startup
  Notice) and the seats drawn as in ccNC's seat pop-up. With
  [ccnc-gen5w](https://github.com/JacobPantuso/ccnc-gen5w) installed it follows your ccNC theme, accent,
  wallpaper and fonts; without it, it uses the ccNC Nebula colours and the system font.

## Requirements

- A Hyundai, Kia or Genesis with a **Gen5W** head unit.
- **NEMESIS 1.17** or newer (tested on 1.17.2).

## Install

1. Download `NEMESIS.data` and `comfort-reloaded-<version>.zip` from the
   [latest release](https://github.com/Kombatant/comfort-reloaded/releases).
2. Copy **both** files, as they are, to the root of an empty FAT32 or exFAT USB stick. Don't unzip
   `comfort-reloaded-<version>.zip`, and don't rename it: `NEMESIS.data` points to it by name.
3. With Android up, plug the stick in and accept the install prompt. Remove the stick once it's queued.
4. Open it from **NEMESIS Manager → My Packages → Comfort Reloaded → Launch** (or from the app list).

NEMESIS won't install Comfort Reloaded next to packages that also drive the seats or the startup notice:
`hmgapi.hmgapi-comfort`, `coldstart.heat`, `local.hkmc.factory82` and the earlier test build `nemesis_comfort`.
Uninstall those first. Settings from `nemesis_comfort` are carried over.

### Check it works

1. **NEMESIS Manager → Services:** `comfort-reloaded/comfortd` is running.
2. Open Comfort Reloaded: the Overview shows the outside temperature and **Service connected**.
3. With the car on and in Park, tap **Run Now** on the Overview.

The daemon's log is in **NEMESIS Manager → Logs** (`comfort-reloaded/comfortd`), or on the unit at
`/data/nemesis/logs/comfort-reloaded/comfortd.log`. Every command and the car's answer is logged there.

## How it works

- **`comfortd`** is a NEMESIS service (`uid=system`) that runs `WelcomeDaemon` from the APK with `app_process`.
  It handles the startup-notice fast path, and reads and drives the car's own services by name: `USMManager`
  seat steps, `VRManager` wheel heat, `IMicomFactoryService` for the notice, BCM / SYS / HEV / HSCAN for
  readings, and DATC / BCM push listeners for outside temperature and wheel state. The full list is at the
  top of `GenFiveCar.java`.
- **The app** (`io.github.kombatant.comfortreloaded`) runs the climate logic and the screen. It talks to the
  daemon over a private abstract Unix socket (`@comfort-reloaded.carlink`). Only the app, system and root may
  connect.
- **Settings** are kept by the daemon in `/data/nemesis/userdata/comfort-reloaded/settings.json`, so they
  survive package updates. NEMESIS **Wipe** removes them.
- **Command guards:** only the levels a seat has, rear seats have no ventilation, and the startup notice only
  in Park, once per start, and only when its setting is on.

## Build

On Ubuntu 24.04:

```sh
sudo apt-get install aapt dalvik-exchange android-sdk-platform-23 apksigner zipalign mksh libandroid-json-java zip
./build.sh
```

This runs the host tests, then writes:

| Output | What it is |
|---|---|
| `dist/usb/NEMESIS.data` + `dist/usb/comfort-reloaded-<version>.zip` | the two files for a USB stick |
| `dist/comfort-reloaded-<version>.zip` | the NEMESIS package (for the Package Store or `nemesis install`) |
| `dist/SHA256SUMS` | checksums |

The APK is signed with `~/.comfort-reloaded/app.p12`, which is created on the first build. Set `COMFORT_KEY`,
`COMFORT_KEY_PASS` and `COMFORT_KEY_ALIAS` to use your own key.

## Releases

Push a tag that matches `package-version` in `pkg/NEMESIS.data` (for example `v0.3.0`). The **Release**
workflow builds, tests and publishes the files above. To sign with a fixed key, add the repository secrets
`APP_KEY_P12` (the base64-encoded PKCS#12 file), `APP_KEY_PASS` and, optionally, `APP_KEY_ALIAS`. Without
them each release gets a fresh key; that's fine on NEMESIS, which removes the old version before installing
the new one.

## Credits and license

- **[Comfort & Startup](https://github.com/lemoyneiv/hmgapi-comfort)** by lemoyneiv: the original app, climate
  logic and screen. AGPL-3.0.
- **[Open-HMG/HMG-API](https://github.com/Open-HMG/HMG-API)**: the command guards and the stock-method map
  that `CarCommands` and `GenFiveCar` are ported from. AGPL-3.0.
- **[ccnc-gen5w](https://github.com/JacobPantuso/ccnc-gen5w)** by Jacob Pantuso: the ccNC look (theme table,
  background, top bar, switch). MIT.
- **[NEMESIS](https://github.com/xwtk/hmg_nemesis)**: the package format and service manager, and
  `tools/make_nemesis_package.py`. AGPL-3.0.

Comfort Reloaded is licensed under the **GNU AGPL-3.0** (see `LICENSE`). It isn't affiliated with or endorsed
by Hyundai, Kia, Genesis or Mobis.
