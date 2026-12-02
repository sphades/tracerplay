# TracerPlay

TracerPlay shows Apple CarPlay on the TFT dash of a Yamaha motorcycle with the smartphone link, such as the Tracer 9 GT and Tracer 9 GT+. It runs on an Android phone mounted on the bike. The Android phone receives CarPlay from your iPhone and sends the picture to the dash. The dash's joystick controls CarPlay.

Once it is set up, you do not touch the Android phone. Switch the bike on and CarPlay appears on the dash. Switch the bike off and it stops.

> TracerPlay is an independent project. It is not made, approved or supported by Yamaha, Apple or Garmin. CarPlay is a trademark of Apple Inc.

## What you need

- A Yamaha with a TFT dash that works with Garmin Motorize (the dash's "LB#…" Wi-Fi network).
- An Android phone with Android 10 or later, Wi-Fi and Bluetooth. This phone stays on the bike. Power it from the bike's USB socket.
- An iPhone with wireless CarPlay, paired with the Android phone over Bluetooth.

TracerPlay has been tested on a OnePlus 7T (Android 12) with a Tracer 9 GT+. Other phones and bikes are expected to work but have not been tested.

## Install

1. On the Android phone, open the [latest release](../../releases/latest) and download `TracerPlay-<version>.apk`.
2. Open the file. If Android asks, allow your browser or file app to install unknown apps.
3. Open TracerPlay. Setup starts by itself.

To update, install a newer APK over the old one. Your settings stay.

## Set up

Setup shows one step per page. Each page says what to choose in Android's dialog.

1. **Choose your iPhone.** First pair the iPhone with the Android phone in Android's Bluetooth settings. Then pick it from the list.
2. **Enter the bike's Wi-Fi password.** The dash makes its own Wi-Fi network, named `LB#` followed by numbers. Switch the bike on and open the dash's menu for the smartphone connection (where Garmin Motorize is paired). The dash shows the network name and password there. The exact menu differs by model and year; see your owner's manual.
3. **Allow each permission.** Setup asks for each one in turn. The [Permissions](#permissions) section lists them and why each is needed.
4. **Set battery use to Unrestricted.** Android asks whether TracerPlay may always run in the background. Choose **Allow**.
5. **Allow auto launch** (only on OnePlus, OPPO, realme, Xiaomi, Huawei, Honor and vivo phones). These phones block apps from restarting in the background. In TracerPlay's app settings, open **Battery** (or **Battery usage**) and turn on **Allow auto launch** and **Allow background activity**.
6. **Tap Start.**

The first time the Android phone joins the bike's Wi-Fi, Android may ask to allow the connection. Tap **Allow** or **Connect**. Later joins need no tap.

The first time CarPlay starts, the iPhone may ask whether to use CarPlay with this accessory. Tap **Use CarPlay**.

To change any of this later, open TracerPlay. The main screen shows the iPhone, the Wi-Fi password and a permission checklist. **Run setup again** repeats the whole setup.

## Riding

1. Put the Android phone on the bike's USB power. Lock it.
2. Switch the bike on. The Android phone joins the dash's Wi-Fi and starts CarPlay. On the test bike, CarPlay showed about 15 seconds after the dash's Wi-Fi came up.
3. Use the dash joystick: left, right, up and down move the focus, the centre button selects, and Back goes back.
4. Switch the bike off. CarPlay stops at once.

**Stop** in the app turns all of this off until you tap **Start** again, including after a reboot.

Do not long-press Back on the dash while CarPlay shows. On the dash, a long Back closes the navigation app.

## Permissions

TracerPlay asks for these during setup. The main screen's checklist shows which are allowed.

| Permission | Shown in Android as | Why TracerPlay needs it |
|---|---|---|
| `ACCESS_FINE_LOCATION`, `ACCESS_COARSE_LOCATION` | Location | Android shows Wi-Fi network names only to apps with location access. TracerPlay uses it to find the bike's network. It does not record or send your location. |
| `ACCESS_BACKGROUND_LOCATION` | Location: Allow all the time | Finds the bike's network while the phone is locked in its mount. |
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
Open TracerPlay and check that the status says **Waiting for the bike** and the permission checklist is complete. On OnePlus, OPPO, Xiaomi and similar phones, check auto launch (Set up, step 5). Keep the Android phone on the bike's power: TracerPlay keeps the phone awake to look for the bike only while it is charging. If the bike was not found within 5 minutes, TracerPlay checks only every 30 seconds; switching the bike off and on again (which unplugs and replugs the phone's power) makes it look quickly again.

**Android keeps asking to allow the bike's network.**
Tap **Allow** once with the screen on. If it keeps asking, check the password in TracerPlay.

**The dash shows "Waiting for CarPlay".**
CarPlay has not started on the iPhone. Check that the iPhone has Wi-Fi and Bluetooth on, and that it is the iPhone chosen in TracerPlay.

**Logs.** TracerPlay keeps a log of the last 7 days on the phone, in `Android/data/com.tracerplay.next/files/logs/`. Copy it to a computer (over USB file transfer, or `adb pull`) and attach it to an issue.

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
