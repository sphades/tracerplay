# Set up TracerPlay

This guide walks through the one-time setup on the Android phone that stays on your Yamaha motorcycle or scooter. After setup, you do not touch the Android phone to start or stop CarPlay.

## Before you start

Make sure you have all of the following ready.

- A compatible Yamaha with the 7-inch TFT dash and Garmin Motorize support (`LB#` LinkBox Wi-Fi or SmartDeviceLink USB accessory link). See the compatibility table in [README.md](../README.md#compatible-bikes).
- An Android phone running Android 10 or later, with Wi-Fi and Bluetooth.
- An iPhone with wireless CarPlay enabled.
- Your bike key, so you can read the dash's Wi-Fi password.

Prepare both phones before you open TracerPlay.

1. Uninstall Garmin Motorize from the Android phone. Garmin Motorize and TracerPlay register the same SmartDeviceLink slot on the dash, so keeping both causes connection conflicts.
2. Turn on Wi-Fi and Bluetooth on the iPhone.
3. Pair the iPhone with the Android phone in Android's Bluetooth settings.
4. On your Yamaha, switch the ignition on and open the dash's smartphone connection menu (where Garmin Motorize is paired). Note the password for the `LB#` Wi-Fi network.
5. Install the latest `TracerPlay-<version>.apk` from the releases page. Allow your browser or file manager to install unknown apps if Android prompts you.

## Complete the first-run setup

Open TracerPlay. The setup screens appear in order, one task per page.

1. On **CarPlay on your Yamaha dash**, tap **Set up**.
2. On **Choose your iPhone**, tap **Choose iPhone**. If Android asks for **Nearby devices**, tap **Allow**. Select your paired iPhone from the list, then tap **Next**.
3. On **The bike's Wi-Fi password**, enter the password shown on the dash. Tap the eye icon to verify it, then tap **Next**.
4. On **Location**, tap **Allow**. In the Android dialog, choose **While using the app** and keep **Precise** location turned on. Android only exposes Wi-Fi network names to apps with location access; TracerPlay does not record your location. Wait until the page shows **Allowed**, then tap **Next**.
5. On **Nearby devices** (Android 12 and later), tap **Allow**, then tap **Allow** in the Android dialog. Tap **Next**.
6. On **Local network** (Android 17 and later), tap **Allow**, then tap **Allow** in the Android dialog. Tap **Next**.
7. On **Notifications** (Android 13 and later, optional), tap **Allow** to show the ride status notification, or tap **Skip**. Tap **Next**.
8. On **Location: Allow all the time**, tap **Allow**. On Android 10, choose **Allow all the time** in the dialog. On Android 11 and later, Android opens TracerPlay's location permission page; choose **Allow all the time** and return to TracerPlay. Tap **Next**.
9. On **Display over other apps**, tap **Allow**. Android opens the overlay settings list. Select **TracerPlay**, turn on **Allow display over other apps**, return to TracerPlay, and tap **Next**.
10. On **Battery: Unrestricted**, tap **Allow**. In the Android dialog, tap **Allow** so Android does not pause TracerPlay while it waits for the bike. Tap **Next**.
11. If your phone shows **Allow auto launch**, tap **Open settings**. This page appears on OnePlus, OPPO, realme, Xiaomi, Redmi, POCO, Huawei, Honor, vivo, and iQOO phones. Open **Battery** (or **Battery usage**), turn on **Allow auto launch** and **Allow background activity**, return to TracerPlay, and tap **Done it**.
12. On **Ready to ride**, tap **Start**.

The main screen opens and shows **Waiting for the bike**. Expand **Permissions** to confirm every required row has a check mark.

## First connection on the bike

1. Plug the Android phone into the bike's USB port and lock the screen.
2. If you use a data-capable dash USB port and Android asks which app to open for the USB accessory, choose **TracerPlay** and tap **Always**.
3. On the first Wi-Fi join, unlock the phone if Android asks to allow the connection to the `LB#` network. Tap **Allow** or **Connect**. Later joins work with the screen locked.
4. On the first CarPlay start, unlock your iPhone if it asks to use CarPlay with the accessory. Tap **Use CarPlay**.

After these one-time confirmations, switching the bike on starts CarPlay automatically, and switching the bike off stops it.

## Everyday use and changing settings

- Use a short press on the dash **Back** button to navigate inside CarPlay. Do not long-press **Back**; the Yamaha dash uses a long press to close the navigation app.
- Tap **Stop** in TracerPlay to disable auto-start until you tap **Start** again. This choice persists across power events and reboots.
- Reopen TracerPlay at any time to change the selected iPhone, update the Wi-Fi password, check permissions, or tap **Run setup again**.
