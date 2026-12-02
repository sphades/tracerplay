# <img src="docs/assets/tracerplay-icon.svg" width="80" alt="TracerPlay icon"> TracerPlay

TracerPlay shows Apple CarPlay on the 7-inch TFT dash of compatible Yamaha motorcycles and scooters. It runs on an Android phone kept on the bike, such as a spare phone stored inside the bike's USB-powered phone compartment. The Android phone receives wireless CarPlay from your iPhone and sends the video stream to the dash. The dash joystick controls CarPlay.

Once set up, you do not touch the Android phone. Switch the bike on and CarPlay appears on the dash. Switch the bike off and it stops.

> TracerPlay is an independent project. It is not made, approved, or supported by Yamaha, Apple, or Garmin. CarPlay is a trademark of Apple Inc.

## Screenshots

<table>
  <tr>
    <td align="center"><img src="docs/screenshots/setup-welcome.png" width="240" alt="TracerPlay setup welcome screen"></td>
    <td align="center"><img src="docs/screenshots/setup-wifi.png" width="240" alt="TracerPlay bike Wi-Fi password step"></td>
    <td align="center"><img src="docs/screenshots/main-waiting.png" width="240" alt="TracerPlay main screen waiting for the bike"></td>
  </tr>
  <tr>
    <td align="center">First-run setup welcome screen</td>
    <td align="center">Bike Wi-Fi password setup step</td>
    <td align="center">Main screen waiting for the bike, with iPhone, Bike Wi-Fi, Permissions checklist, and status-bar icon</td>
  </tr>
</table>

## Compatible bikes

TracerPlay works on Yamaha models with the 7-inch TFT dash, Garmin Motorize support, and the `LB#` LinkBox Wi-Fi or SmartDeviceLink USB accessory link.

### Supported models

| Model | Model years | Notes |
|---|---|---|
| Tracer 9 GT+ | 2023 to present | 2023 and later in Europe and global markets, 2024 and later in North America |
| Tracer 9 GT+ Y-AMT | 2025 to present | Added Y-AMT to the GT+ in 2025 with the same 7-inch TFT and Garmin Motorize system |
| Tracer 9 | 2025 to present | Added the 7-inch TFT and Garmin Motorize in 2025 |
| Tracer 9 GT | 2025 to present | Added the 7-inch TFT and Garmin Motorize in 2025 |
| Tracer 9 Y-AMT | 2025 to present | Same 7-inch TFT and Garmin Motorize system |
| Tracer 9 GT Y-AMT | 2025 to present | Same 7-inch TFT and Garmin Motorize system |
| TMAX | 2022 to present | Eighth-generation 7-inch TFT from 2022, including 2025 and later models |
| TMAX Tech MAX | 2022 to present | Eighth-generation 7-inch TFT from 2022, including 2025 and later models |
| Niken GT | 2023 to present | Same 7-inch TFT and Garmin Motorize system |

### Incompatible models

- **2021 to 2024 Tracer 9 and Tracer 9 GT.** These models use dual 3.5-inch split TFT displays and do not support Garmin Motorize.
- **2020 to 2021 TMAX 560 and earlier TMAX models.** These models lack the 7-inch TFT dash and Garmin Motorize.
- **Garmin StreetCross and basic MyRide bikes.** Models that use Garmin StreetCross or turn-by-turn MyRide arrows, such as the 2024 and later MT-09, XSR900 GP, XMAX, and Tracer 7, do not use the LinkBox protocol.

TracerPlay has been tested on a OnePlus 7T (Android 12) with a Tracer 9 GT+ and a 2025 Tracer 9 GT. The other listed Garmin Motorize bikes speak the same LinkBox Wi-Fi and SDL protocol and are expected to work, though not all have been tested directly.

## Dedicated compartment setup

The ideal setup leaves a spare or older Android phone with Android 10 or later permanently plugged in inside the bike's covered phone compartment. Both the Tracer 9 front fairing pocket and the TMAX front glovebox include a covered USB power socket.

- **Keep your iPhone protected.** Your daily iPhone stays in your jacket pocket or tank bag, away from rain, heat, theft, and handlebar vibration that can damage iPhone camera optical stabilization.
- **Keep headset audio simple.** Your helmet headset stays paired directly to your iPhone for music, calls, and Siri. The Android phone acts only as a headless CarPlay-to-dash bridge.
- **Ignition power triggers scanning.** Switch the ignition on to power the compartment USB port and start fast Wi-Fi scanning for the dash's `LB#` network. If TracerPlay does not find the bike within 5 minutes, it falls back to 30-second checks.
- **Zero-touch start and stop.** Once the Android phone joins the dash network, TracerPlay starts wireless CarPlay from your iPhone automatically without unlocking or touching the Android phone. Switch the ignition off and CarPlay stops at once.
- **Automatic recovery after reboot.** If the Android phone reboots, TracerPlay restarts into standby by itself unless you tapped **Stop**.
- **USB data port or power-only socket.** If your bike exposes a data-capable dash USB port, plug the Android phone in there to connect over USB accessory mode. USB accessory mode takes priority over Wi-Fi. Power-only compartment USB sockets work over the bike's `LB#` Wi-Fi network.

Before you place a dedicated phone in the compartment, complete the one-time setup while the phone is unlocked. Grant every permission, including **Location: Allow all the time**, **Display over other apps**, **Battery: Unrestricted**, and **Auto launch** on OnePlus, OPPO, Xiaomi, and similar phones. Connect to the bike once while unlocked so you can accept Android's first-join Wi-Fi dialog and your iPhone's **Use CarPlay** prompt.

## What you need

- A compatible Yamaha motorcycle or scooter from the [Compatible bikes](#compatible-bikes) list.
- An Android phone with Android 10 or later, Wi-Fi, and Bluetooth. This phone stays on the bike, either in the phone compartment or in a mount. Power it from the bike's USB socket. **Garmin Motorize must not be installed** on this phone. TracerPlay uses the dash's Motorize slot for its SmartDeviceLink session. If you keep Garmin Motorize installed, both apps compete for the dash link.
- An iPhone with wireless CarPlay, paired with the Android phone over Bluetooth.

## Install

1. On the Android phone, open the [latest release](../../releases/latest) and download `TracerPlay-<version>.apk`.
2. Open the file. If Android asks, allow your browser or file app to install unknown apps.
3. Open TracerPlay. Setup starts by itself.

To update, install a newer APK over the old one. Your settings stay.

## Set up

Setup shows one step per page. Each page says what to choose in Android's dialog.

1. **Choose your iPhone.** First pair the iPhone with the Android phone in Android's Bluetooth settings. Then pick it from the list.
2. **Enter the bike's Wi-Fi password.** The dash makes its own Wi-Fi network, named `LB#` followed by numbers. Switch the bike on and open the dash's menu for the smartphone connection (where Garmin Motorize is paired). The dash shows the network name and password there. The exact menu differs by model and year. See your owner's manual.
3. **Allow each permission.** Setup asks for each one in turn. The [Permissions](#permissions) section lists them and why each is needed.
4. **Set battery use to Unrestricted.** Android asks whether TracerPlay may always run in the background. Choose **Allow**.
5. **Allow auto launch** (only on OnePlus, OPPO, realme, Xiaomi, Huawei, Honor and vivo phones). These phones block apps from restarting in the background. In TracerPlay's app settings, open **Battery** (or **Battery usage**) and turn on **Allow auto launch** and **Allow background activity**.
6. **Tap Start.**

The first time the Android phone joins the bike's Wi-Fi, Android may ask to allow the connection. Tap **Allow** or **Connect**. Later joins need no tap.

The first time CarPlay starts, the iPhone may ask whether to use CarPlay with this accessory. Tap **Use CarPlay**.

To change any of this later, open TracerPlay. The main screen shows the iPhone, the Wi-Fi password and a permission checklist. **Run setup again** repeats the whole setup.

## Riding

1. Leave the Android phone plugged into the bike's USB power, locked, in its compartment or mount.
2. Switch the bike on. The Android phone joins the dash's Wi-Fi and starts CarPlay, or connects over the dash USB data port if plugged in there. On the test bike, CarPlay showed about 15 seconds after the dash's Wi-Fi came up.
3. Use the dash joystick: left, right, up and down move the focus, the centre button selects, and Back goes back.
4. Switch the bike off. CarPlay stops at once.

**Stop** in the app turns all of this off until you tap **Start** again, including after a reboot.

Do not long-press Back on the dash while CarPlay shows. On the dash, a long Back closes the navigation app.

## Auto-reconnect, healing, and auto-disconnect

### Auto-reconnect

- After the first join, TracerPlay saves the bike's `LB#` SSID, BSSID, and security mode (WPA2 or WPA3). Android then reconnects without a confirmation dialog, even with the screen off.
- Ignition USB power clears retry back-off and opens a 5-minute fast scan window with a partial CPU wake lock. After 5 minutes without finding the bike, TracerPlay releases that wake lock and checks every 30 seconds.
- Once on the bike's Wi-Fi, TracerPlay probes and redials the dash every 3 seconds. If the dash session drops while the bike's Wi-Fi stays up, TracerPlay keeps CarPlay open for a 20-second grace window while redialling.
- TracerPlay resumes automatically on boot, app restart, or app update unless you tapped **Stop**.
- USB accessory mode takes priority over Wi-Fi when you plug into a data-capable dash USB port. When you unplug, TracerPlay returns to Wi-Fi immediately.

### Self-healing

- TracerPlay runs the SDL session, OpenGL and H.264 video pipeline, and ride state machine on dedicated threads off Android's main thread. UI stalls do not freeze dash video or handlebar controls.
- A watchdog checks Android's main thread every 500 ms and removes leaked `MessageQueue` sync barriers if the thread stalls for 2 seconds past a frame redraw. This restores CarPlay touch responsiveness.
- TracerPlay clears stale Wi-Fi Direct groups before starting CarPlay. It restarts CarPlay if no video frame arrives within 45 seconds, and retries every 30 seconds while the dash is connected.
- While connected, TracerPlay holds a dimmed screen wake lock with the lock screen active. If the screen turns off, it pulses the screen back on for 3 seconds off the main thread. This prevents display-output freezes on phones such as the OnePlus 7T.
- TracerPlay keeps static CarPlay screens alive at 4 fps with keyframes every 2 seconds. If the 30-frame video queue fills up, it drops incoming frames until the next IDR keyframe, which clears queued frames and prepends cached SPS and PPS parameter sets. It also steps down H.264 encoder profile or constant bitrate settings if a device refuses them.

### Auto-disconnect

- When the bike's Wi-Fi disappears, or when the socket closes after the network has already vanished, TracerPlay stops the dash link and CarPlay immediately without waiting out the grace timer and releases wake locks.
- Charger or USB power loss starts a 20-second grace timer so brief cranking voltage dips keep CarPlay running. If power stays off, CarPlay stops and TracerPlay returns to standby.
- Tapping **Stop** is a deliberate opt-out. TracerPlay stays stopped across power events and reboots until you tap **Start**.

## Permissions

TracerPlay asks for these during setup. The main screen's checklist shows which are allowed.

| Permission | Shown in Android as | Why TracerPlay needs it |
|---|---|---|
| `ACCESS_FINE_LOCATION`, `ACCESS_COARSE_LOCATION` | Location | Android shows Wi-Fi network names only to apps with location access. TracerPlay uses it to find the bike's network. It does not record or send your location. |
| `ACCESS_BACKGROUND_LOCATION` | Location: Allow all the time | Finds the bike's network while the phone is locked in its compartment or mount. |
| `BLUETOOTH_CONNECT` (Android 12+) | Nearby devices | Lists paired devices to choose the iPhone, and starts wireless CarPlay over Bluetooth. |
| `NEARBY_WIFI_DEVICES` (Android 13+) | Nearby devices | Sets up the Wi-Fi link that carries CarPlay from the iPhone. |
| `ACCESS_LOCAL_NETWORK` (Android 17+) | Local network | Connects to the dash and the iPhone on the local network. |
| `POST_NOTIFICATIONS` (Android 13+) | Notifications | Shows the notification that the ride is running. Optional. |
| `SYSTEM_ALERT_WINDOW` | Display over other apps | Opens the CarPlay screen while the phone is locked. Android blocks this for background apps without it. |
| `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | Battery: Unrestricted | Turns off battery optimisation for TracerPlay, so Android does not pause it while it waits for the bike. |

Android grants these without asking:

| Permission | Why |
|---|---|
| `INTERNET`, `ACCESS_NETWORK_STATE`, `CHANGE_NETWORK_STATE` | Connects to the dash over the bike's Wi-Fi. |
| `ACCESS_WIFI_STATE`, `CHANGE_WIFI_STATE`, `CHANGE_WIFI_MULTICAST_STATE` | Joins the bike's network and finds the iPhone. |
| `BLUETOOTH`, `BLUETOOTH_ADMIN` (Android 11 and earlier) | Bluetooth on older Android. |
| `FOREGROUND_SERVICE` and its `SPECIAL_USE`, `CONNECTED_DEVICE`, `LOCATION` and `MICROPHONE` types | Keeps the ride and the CarPlay session running with the screen off. |
| `WAKE_LOCK` | Keeps the CPU awake while it looks for the bike, only while the phone is charging. |
| `RECEIVE_BOOT_COMPLETED` | Restarts the ride after the phone restarts, unless you tapped Stop. |
| `MODIFY_AUDIO_SETTINGS`, `MANAGE_OWN_CALLS` | Used by the CarPlay engine for audio routing. |

`RECORD_AUDIO` is declared by the CarPlay engine for Siri and calls through the car. TracerPlay never asks for it, because the dash has no microphone. Siri and calls stay on the iPhone and your helmet headset.

TracerPlay has no account, no analytics and no ads. It sends nothing over the internet.

## Troubleshooting

**CarPlay does not start when I switch the bike on.**
Open TracerPlay and check that the status says **Waiting for the bike** and the permission checklist is complete. On OnePlus, OPPO, Xiaomi and similar phones, check auto launch (Set up, step 5). Keep the Android phone on the bike's power. TracerPlay keeps the phone awake to look for the bike only while it is charging. If the bike was not found within 5 minutes, TracerPlay checks only every 30 seconds. Switching the bike off and on again unplugs and replugs the phone's power and restarts fast scanning.

**Android keeps asking to allow the bike's network.**
Tap **Allow** once with the screen on. If it keeps asking, check the password in TracerPlay.

**The dash shows "Waiting for CarPlay".**
CarPlay has not started on the iPhone. Check that the iPhone has Wi-Fi and Bluetooth on, and that it is the iPhone chosen in TracerPlay.

**Logs.** TracerPlay keeps a log of the last 7 days on the phone, in `Android/data/com.tracerplay.next/files/logs/`. Copy it to a computer (over USB file transfer, or `adb pull`) and attach it to an issue.

## FAQ

### Does TracerPlay use mobile data or send anything over the internet?

No. TracerPlay sends nothing over the internet and has no account, analytics, or ads. Its request for the bike's `LB#` Wi-Fi omits internet capability, so your Android phone keeps mobile data active for other tasks.

### How does audio work for calls, music, and Siri?

Audio stays between your iPhone and your helmet headset. TracerPlay configures CarPlay to keep audio on the iPhone's Bluetooth output and never asks for microphone access, so your iPhone keeps music, calls, and Siri on your headset.

### Can I leave the Android phone locked inside a pocket or compartment?

Yes. Complete the setup permissions first, including **Location: Allow all the time**, **Display over other apps**, **Battery: Unrestricted**, and **Auto launch** on devices that require it. While connected, TracerPlay holds a dimmed wake lock with the lock screen active so pocket fabric or bumps cannot trigger taps.

### Can I keep Garmin Motorize installed on the Android phone?

No. Uninstall Garmin Motorize from the Android phone that runs TracerPlay. TracerPlay registers its SmartDeviceLink session in the dash's Motorize slot. If both apps stay on the phone, they compete for the same dash session and USB accessory or Wi-Fi connection.

### What is the difference between a power-only compartment USB port and a data-capable dash USB port?

A power-only compartment USB port powers the phone and triggers fast Wi-Fi scanning for the bike's `LB#` network. A data-capable dash USB port runs the dash link over USB accessory mode and takes priority over Wi-Fi. Unplugging from the data port returns to Wi-Fi immediately.

### Why does the Android screen turn on dimly while connected?

Phones such as the OnePlus 7T stop rendering display output when the screen turns off. Without display output, CarPlay video freezes on the dash. TracerPlay holds a dimmed wake lock while connected and wakes the screen back up if it turns off, while keeping the lock screen active.

### Why do 2021 to 2024 Tracer 9 GT or MT-09 models not work?

Only Yamaha models with the 7-inch TFT dash and Garmin Motorize use the LinkBox Wi-Fi and SmartDeviceLink protocol. Dual 3.5-inch TFT displays on 2021 to 2024 Tracer 9 and Tracer 9 GT models and Garmin StreetCross models such as the 2024 and later MT-09 do not use LinkBox or SDL.

### Why does my self-built APK connect to the dash without starting CarPlay?

The DiPlay CarPlay engine requires an `offline-mfi/` accessory identity folder that is not included in this repository. Without it, the app connects to the dash, but the iPhone refuses to start CarPlay. Pass a folder containing `offline-mfi/` through `DIPLAY_AUTH_ASSETS_DIR` when building.

### What happens if I long-press Back on the handlebar?

Long-pressing Back closes the active navigation app on the Yamaha dash. Use a short press on Back to navigate inside CarPlay.

## Building

Requirements: JDK 21, Android SDK with platform 37, build-tools 36 and NDK 28.2.13676358.

```sh
./gradlew :app:testDebugUnitTest :app:assembleDebug
```

### The CarPlay accessory identity

An iPhone starts CarPlay only with an accessory that proves its identity. TracerPlay uses the [DiPlay](https://github.com/shihabal3amri/DiPlay) CarPlay engine, which reads this identity from an `offline-mfi/` asset folder. This repository does not contain that folder. A build without it installs and connects to the dash, but the iPhone refuses CarPlay.

To include it in a local build, point `DIPLAY_AUTH_ASSETS_DIR` at a folder that contains `offline-mfi/`:

```sh
DIPLAY_AUTH_ASSETS_DIR=/path/to/assets ./gradlew :app:assembleDebug
```

Read DiPlay's README about where its identity comes from and the limits of distributing it.

### Releases

`.github/workflows/release.yml` builds, signs and publishes a release when a tag such as `v2.1.0` is pushed:

```sh
git tag v2.1.0 && git push origin v2.1.0
```

It needs these repository secrets: `TRACERPLAY_KEYSTORE_B64`, `TRACERPLAY_KEYSTORE_PASSWORD`, `TRACERPLAY_KEY_ALIAS` and `TRACERPLAY_KEY_PASSWORD`. `CARPLAY_AUTH_ASSETS_B64` (a base64 `.tar.gz` of `offline-mfi/`) is optional. Without it, the release APK cannot start CarPlay. `.github/workflows/ci.yml` runs the unit tests and a debug build on every push and pull request.

### Project layout

| Path | Contents |
|---|---|
| `app/` | The Android app: setup, the ride state machine (`bike/`), the dash link (`dash/`), CarPlay wiring. |
| `sdl/` | The SmartDeviceLink protocol that the Yamaha dash speaks, over Wi-Fi or USB. |
| `vendor/diplay/` | The DiPlay CarPlay engine (GPL-3.0). |
| `tools/mockdash/` | A stand-in dash for testing on a computer, without the bike. |

## Licence

GPL-3.0, the same as DiPlay, which TracerPlay includes. See [LICENSE](LICENSE) and `vendor/diplay/docs/THIRD_PARTY_NOTICES.md`.
