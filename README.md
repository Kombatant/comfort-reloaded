# Comfort Reloaded (`comfort-reloaded`)

> [!IMPORTANT]  
> Used various LLMs as a playground for code generation and assistance in forking/structuring/coding the project.

Automatic seat, steering-wheel and rear-window heat, front defrost, and startup-notice dismissal, for **Hyundai, Kia and Genesis Gen5W**
widescreen head units running **NEMESIS**. 

Comfort Reloaded is a fork of **[Comfort & Startup](https://github.com/lemoyneiv/hmgapi-comfort)** by lemoyneiv,
reworked to run on NEMESIS alone and with an interface that follows a ccNC-style design for the app, instead of the original's Material 3 design. It doesn't use or support HMG-API anymore.

**Consider this an early alpha release, use at your own risk!**

![Overview: outside temperature, car status, the heat level of each seat and the steering wheel, and the front defrost and rear window buttons](docs/screenshots/overview.png)

![Cabin Options: automatic climate, follow outside temperature, steering wheel heat, front defrost and rear window heat switches](docs/screenshots/cabin-options.png)

![Cabin Options, further down: rear seat choices, closing the front windows when the car is switched off, and the driver's seat side (left or right-hand drive)](docs/screenshots/cabin-options-other-seats.png)

---

## Features

- **Seat and wheel heat on cold starts.** Three winter tiers for the driver seat, plus the steering wheel, from
  the outside temperature (defaults `≤ -4 °C / 25 °F` High, `≤ 3 °C / 38 °F` Medium, `≤ 10 °C / 50 °F` Low,
  wheel `≤ 7 °C / 45 °F`). Works on EV Ready starts and in plugged-in Ignition ON cabin sessions.
- **Seat ventilation on hot starts.** Three summer tiers for the front seats (`≥ 24 / 29 / 35 °C`,
  `75 / 85 / 95 °F`), on trims that have ventilated seats.
- **Heated rear window** *(off by default)*. Switches the rear window heater (and the mirrors, which the car
  heats with it) on at the start of a drive at or below its threshold (default `≤ 3 °C / 37 °F`). Comfort never
  switches it off; the car does after about 20 minutes. The Overview also has a button for it. It needs the car
  on (Ignition ON or EV Ready).
- **Front defrost** *(on by default)*. Switches the climate's front defrost (air on the windshield) on at the
  start of a drive at or below its threshold (default `≤ -3 °C / 27 °F`). The car's climate picks the fan, fresh
  air and A/C for it as usual. Comfort never switches it off; you do, with the button in the car or on the
  Overview. The electric windshield heater (the wires in the glass, on trims that have it) can't be controlled:
  the head unit neither sees its button nor has a command for it.
- **Close front windows when switched off** *(on by default)*. The moment you switch the car off, Comfort closes
  the driver's and the front passenger's windows (the driver's first, the passenger's 1.5 s later), with the
  same full-close command as the car's voice control. It has to be quick: the car takes the command only for a
  moment after it is switched off (a minute later it ignores it), so it happens before you open a door. The
  rear windows can't be controlled. Turn it off under Cabin Options → Windows.
- **Follow outside temperature** *(off by default)*. Keeps stepping the seats and wheel during the drive when
  the temperature crosses a threshold. Heat comes on (or up) at the threshold and goes off (or down) only 1 °C /
  2 °F past it, and a change waits a minute first, so a reading hovering on a threshold doesn't toggle anything.
  If the temperature keeps moving the same way during that minute (say it crosses 7 °C and drops to 3 °C), the
  minute keeps running and Comfort then applies what 3 °C asks for. Adjust a seat or the wheel by hand and Comfort
  leaves just that control alone until the head unit restarts (including QuickBoot). For a seat, this covers
  both heating and ventilation. The other controls keep following the temperature, and the Follow switch stays on.
- **Passenger and rear seats.** The front passenger can be Off, one step gentler than the driver, or match the
  driver, and only when the seat sensors detect someone (also when they sit down later). Rear heated seats
  have the same choices.
- **Trim-aware.** Reads the car's seat option codes and hides ventilation or rear-seat controls the car
  doesn't have.
- **Left or right-hand drive.** A Driver's seat setting (Left by default) puts the driver's cell on the right
  side of the Overview, with the seat icons mirrored to match.
- **°C and °F.** Follows the car's own temperature unit setting.
- **Never overrides you.** Seats or the wheel already on at the start (from Bluelink or by hand) are never
  turned down.
- **Startup notice dismissal** *(off by default)*. Confirms the Park safety notice on cold boot and QuickBoot
  wake. Only in Park, once per start.
- **ccNC-style screen.** Full screen, with a category list (Overview, Cabin Options, Thresholds, Startup
  Notice) and the seats drawn as in ccNC's seat pop-up. With
  [ccnc-gen5w](https://github.com/JacobPantuso/ccnc-gen5w) installed it follows your ccNC theme, accent,
  wallpaper and fonts, including installed theme packs and their fonts, and shows ccNC's seat and wheel icons;
  without it, it uses the ccNC Nebula colours, the system font and its own line icons.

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
`hmgapi.hmgapi-comfort`, `coldstart.heat`, `local.hkmc.factory82` must be uninstalled first.

## Credits and license

- **[Comfort & Startup](https://github.com/lemoyneiv/hmgapi-comfort)** by lemoyneiv: the original app, climate
  logic and screen. AGPL-3.0.
- **[Open-HMG/HMG-API](https://github.com/Open-HMG/HMG-API)**: the command guards and the stock-method map
  that `CarCommands` and `GenFiveCar` are ported from. AGPL-3.0.
- **[carplay-ultra-lite-gen5w](https://github.com/SafariForest/carplay-ultra-lite-gen5w)** by SafariForest:
  found that the voice service's rear-window command (`set_RrDefogger_Cmd_AVN`) and the climate's front-defrost
  flag (`getVRClimateStatus` / `setVRClimateStatus`) work from an app. No code is taken from it.
- **[ccnc-gen5w](https://github.com/JacobPantuso/ccnc-gen5w)** by Jacob Pantuso: the awesome ccNC look (theme table,
  background, top bar, switch). MIT.
- **[NEMESIS](https://github.com/xwtk/hmg_nemesis)**: the package format and service manager, and
  `tools/make_nemesis_package.py`. AGPL-3.0.

Comfort Reloaded is licensed under the **GNU AGPL-3.0** (see `LICENSE`); the licence notices of the projects
above are in [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md). Hyundai and Kia artwork and fonts (ccNC's
icons, wallpapers and fonts) aren't included: with ccNC installed, they're read from the ccNC apps on the car.
Comfort Reloaded isn't affiliated with or endorsed by Hyundai, Kia, Genesis or Mobis.
