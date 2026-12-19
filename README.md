<p align="center">
  <img src="docs/media/logo.svg" width="112" alt="SmartDeck logo">
</p>

<h1 align="center">SmartDeck</h1>

<p align="center">
  <b>A real desktop, on a Xiaomi tablet, without root: windows, taskbar, search, a shell bridge the tablet starts itself — and updates from this repo.</b>
</p>

<p align="center">
  <a href="https://github.com/Grohle/SmartDeck/releases/latest"><img src="https://img.shields.io/github/v/release/Grohle/SmartDeck?color=FF8800&label=release" alt="Latest release"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-MIT-333333" alt="MIT licence"></a>
  <img src="https://img.shields.io/badge/tested%20on-Xiaomi%20Pad%208%20Pro-000000" alt="Tested on the Xiaomi Pad 8 Pro">
  <img src="https://img.shields.io/badge/tested%20on-Xiaomi%2017%20Ultra-000000" alt="Tested on the Xiaomi 17 Ultra">
  <img src="https://img.shields.io/badge/HyperOS%203%2F4%20%C2%B7%20Android%2016%2F17-no%20root-555555" alt="HyperOS 3 and 4, Android 16 and 17, no root">
  <img src="https://img.shields.io/badge/Kotlin%20%C2%B7%20Compose-miuix-555555" alt="Kotlin, Compose, miuix">
</p>

<p align="center">
  <a href="https://buymeacoffee.com/grohle"><img src="docs/media/donate.svg" height="56" alt="Buy me a coffee"></a>
</p>

---

SmartDeck turns the **Xiaomi Pad 8 Pro** (HyperOS 3, Android 16) into a proper
work machine: every app in a real window with a taskbar, a keyboard-driven
launcher, saved workspaces, RAM cleaning, and a full desktop on an external
monitor — or on a *virtual* display inside the tablet itself, no cable needed.
It also runs on Xiaomi phones (tested on the **Xiaomi 17 Ultra**, HyperOS 4 /
Android 17): there it puts the Lupa first, hides the tablet-only desktop
options and adds a phone debloat list.
It works **without root** by starting its own privileged helper (the *bridge*)
from the tablet's own debug service, which the app drives by itself, so the PC
is only needed to install the APK the first time.

![virtual desktop](shots/01-escritorio-virtual.png)
![window with dialog](shots/02-ventana-con-dialogo.png)
![window with SmartDeck's caption bar](shots/03-barra-de-titulo.png)

## What it does

- **Lupa** — a launcher over everything. Swipe up from the home screen and
  it slides in over the wallpaper: the launcher never reloads, because the
  gesture is detected by the bridge at the raw-input level — it works even
  when it starts on an app icon (the stray icon tap is dismissed), and from
  the keyboard case's touchpad with a two-finger vertical swipe. Or press
  `Alt+Space`. It searches apps, system settings, files by name,
  calculations (`12.5*4+3`), SmartDeck actions and the web, with
  most-used-first suggestions; arrows and Enter work with a physical
  keyboard. The swipe feels native: the bridge watches it through a system
  gesture monitor and, once it is the Lupa's, takes the touch away from the
  launcher (`pilferPointers`), so an icon under the finger never opens.
- **Four tabs** — *Deck* (everything about the desktop, as an icon menu with
  sub-pages), *Lupa*, *Debloat* and *Ajustes* (status, updates, bridge, root,
  hotkeys).
- **Deck** — HyperOS desktop mode on demand (quick-settings tile), saved
  **spaces** (a set of apps relaunched in one tap, optionally after a RAM
  clean), **window tiling** (halves, thirds, 2×2, "one big + two stacked",
  snap of the focused window by hotkey) and a dock that respects the mosaic.
- **Desktop on an external display** — when a monitor is connected, it stops
  being a mirror and becomes a desktop: wallpaper and icons, a **taskbar with
  tray and clock**, and apps in **real-size windows with caption bars**
  (drag, minimize, maximize, close). The pointer crosses displays by screen
  edge or hotkey; the physical keyboard follows the pointer, so it types
  where you work. A notification on connect opens the **touch panel** that
  turns the tablet screen into the monitor's mouse — leaving room for
  **Gboard**, which writes into the external display through its IME policy.
- **Virtual desktop inside the tablet** — `Escritorio virtual` creates a real
  VirtualDisplay from the bridge, hosted fullscreen on the tablet: the same
  desktop, taskbar and windows, no monitor and no HyperOS freeform scaling.
  Apps launched there are real tasks; on exit they are moved back to the
  tablet and the display is released.
- **RAM** — one tile (or hotkey) frees cached processes, with a report of
  what was freed.
- **Global keyboard shortcuts** (read from raw events by the bridge, they
  work anywhere): mosaics, window to column, maximize, show desktop, pointer
  routing, touch panel, `Alt+Space` for the Lupa.
- **Self-hosted bridge** — the privileged helper runs as the shell uid and is
  started by the app itself through the tablet's local debug service
  (`127.0.0.1`), without a PC. It re-establishes itself after reboot, after
  the debug service restarts, and after every app update, re-applying its own
  permissions (`appops`, `WRITE_SECURE_SETTINGS`) each time.
- **Root mode (optional)** — with `su` (Magisk, KernelSU, APatch) the bridge is
  started as root instead of through the debug service: no debugging, Wi‑Fi or
  PC needed, and it survives debug-service restarts. Off by default; without
  `su` the switch stays disabled.
- **Debloat panel** — lists every system package removed for the user or
  disabled (the `debloat.sh` list and anything else), each with a switch to
  reinstall (`install-existing`) / re-enable it or remove it again, plus the
  telemetry settings. Nothing is ever deleted from `/system`.
- **In-app updater** — `Ajustes › Actualización` checks the releases of this
  repo every time you open the app, downloads the APK with a progress bar
  (asking first for the *install unknown apps* permission) and hands it to the
  system installer. The downloaded APK is kept until the new version is
  confirmed installed, so a cancelled install can be retried without
  downloading again. Same signing key, so it installs on top without losing
  data, and the bridge picks up the new code when it restarts.
- **Four languages** — Spanish (default), English, French and Chinese,
  following the tablet's language automatically.

## Requirements

- **Xiaomi Pad 8 Pro** (`piano_global`, HyperOS 3 / Android 16) or **Xiaomi
  17 Ultra** (`nezha_eea_global`, HyperOS 4 / Android 17). It should run on other
  HyperOS 3/4 tablets and phones; nothing else has been tested.
- On HyperOS 4 phones, also **Developer options → USB debugging (Security
  settings)** (needs a Xiaomi account): without it the bridge cannot change
  settings such as the home-screen swipe-down gesture.
- **Developer options → Wireless debugging** enabled once, so the app can talk
  to the tablet's own debug service. No root, no unlocked bootloader.
- Optional: a keyboard case or any USB/Bluetooth keyboard and mouse, and a
  monitor over USB-C (the Pad 8 Pro outputs DisplayPort).

## Installation

1. **Install the APK** — from a PC: `adb install SmartDeck.apk`
   (or copy it to the tablet and open it from the Files app; Play Protect may
   warn about a home-compiled app — choose *install without scanning*).
2. **Start it once** — with wireless debugging on, SmartDeck connects to the
   tablet's own debug service and starts the bridge by itself. The bridge
   grants the app the permissions that only adb can give; from then on the
   app repairs them on its own whenever they are lost.
3. **Optional first grant** — if the quick-settings tiles or overlays do not
   appear, allow *Display over other apps* for SmartDeck and add its tiles
   from the control center.
4. **Updates** — `Ajustes › Actualización` inside the app, or the APK from
   the [releases](https://github.com/Grohle/SmartDeck/releases/latest) page.
   Nothing else to redo: the bridge restarts itself with the new code.

### The bridge (how it works)

`Daemon.java` is a tiny process with **shell uid** that the app starts through
the local adb (a minimal ADB client speaks the protocol over `127.0.0.1`, no PC
involved). The app hands it no data — it exposes a binder that only accepts
calls from SmartDeck's uid, and does what only adb can: launch apps in windowed
mode with exact bounds, move/resize/hide tasks, associate input devices with
displays, inject input, create virtual displays, set each display's IME policy,
route the audio output, and read raw input to detect home-screen swipes and
global hotkeys. If the system kills it, the app brings it back by itself.

## Debloat

`debloat/debloat.sh` is the reversible debloat applied to the Pad 8 Pro before
installing SmartDeck: 15 packages (Qualcomm and Google telemetry, ad services,
carrier provisioning, China-region biometry stubs, Windows-link broker…) are
removed **for user 0 only** — the APKs stay in `/system`, so
`debloat/restore.sh` brings every one of them back. It also turns off the
telemetry/advertising settings it finds. Run it from a PC with `adb` in `PATH`
(`ADB=` to point elsewhere), and review the list before running it on any other
model. Everything it does lands in `debloat.log`. Inside the app, the
**Debloat** tab shows the same packages and brings any of them back with a
switch.

`debloat/xiaomi-17-ultra.sh` is the phone version: preinstalled third-party
apps (Facebook, TikTok, Netflix, Amazon, AliExpress, WPS…), Xiaomi ads and
analytics, GetApps, Mi Browser/Music/Video, Google News/TV/One/Meet, Link to
Windows and carrier extras. HyperOS 4 refuses to uninstall or disable system
apps without root (`only root can delete system app for a particular user`), so
those are **frozen** with `pm suspend` instead: they can't open or notify.
`--restore` undoes everything. Frozen apps still show a grey icon on the HyperOS
home screen; the app also adds them to the launcher's own hidden list
(`miui_home_hide_app_list`), which the launcher reads when it restarts. The app's **Debloat** tab does the same with
*Remove everything recommended*, and its switches unfreeze any of them.

## Tested on

- **Xiaomi Pad 8 Pro** — 25091RP04G, `piano_global`, HyperOS 3.0.304.0
  (Android 16, SDK 36). Verified on the device: HyperOS desktop mode, spaces,
  tiling and hotkeys, external display not mirrored (simulated and virtual
  displays), virtual desktop end to end (creation, taskbar, windows with
  caption bars, touch injection, clean exit with tasks moved back), pointer
  routing, in-app update flow.
- **Xiaomi 17 Ultra** — 2512BPNDAG, `nezha_eea_global`, HyperOS OS4.0.3.0
  (Android 17). Verified on the device: install and update, bridge start
  over wireless debugging, touchscreen gesture reader, phone layout (tab
  order, Lupa grid), debloat with uninstall + freeze fallback and the Debloat
  tab states, the swipe-down choice (Lupa instead of HyperOS search, with
  *USB debugging (Security settings)* on) and hiding frozen apps from the home
  screen.

Pending verification on hand (see `docs/escritorio-virtualdisplay.md`): typing
with Gboard into an external display's field, and a keyboard-case's physical
keys routing to the display where the pointer is.

## Build

```bash
gradle assembleRelease   # any Gradle 8.x + JDK 17; Android SDK with platform 36
```

Kotlin + Jetpack Compose over [miuix](https://github.com/miuix-kotlin-multiplatform/miuix)
(the HyperOS-styled component set). No bundled wrapper: use your own Gradle and
point `local.properties` at your SDK. The release APK is signed with the
**debug keystore** of the maintainer's machine — Android refuses an update
signed with a different key, so a third-party build must be uninstalled first
(the release APK from this repo always updates cleanly over itself).

## License

MIT — see [LICENSE](LICENSE).
