<p align="center">
  <img src="docs/icon.png" alt="fOCUS app icon" height="160">
</p>

<h1 align="center">fOCUS</h1>

<p align="center">An Android app that blocks distracting apps so you can focus.<br>No account. No internet permission. Everything stays on your phone.</p>

## Features

**Focus sessions**
- **Selected apps:** block only the apps you choose.
- **Full focus:** block everything except essential apps.
- **Call only:** keep only calls and emergency functions.
- **Scheduled focus:** repeat a session on chosen days and times.
- **Always allowed:** apps that are never blocked by a session.

**Control tools**
- **Kill all:** close running apps from the app, a home screen shortcut or a Quick Settings tile.
- **Daily limit:** limit how long you use your phone each day.
- **Reels block:** stop short videos in YouTube, Instagram and TikTok.
- **Website blocking:** DNS filter and a Chrome block list.
- **Auto tasks:** start tasks at a set time or after a restart.
- **App manager:** search, disable, remove and restore apps.
- **Users and profiles:** create and manage profiles and a Second space.

**Safety and extras**
- Emergency button that always works.
- Trusted person who can end a session with a PIN.
- History, statistics, screen time, widget, and light or dark theme.

## How to use

### 1. Choose a setup

| Setup | What you get |
|---|---|
| Normal install | Limited. Apps cannot be blocked. |
| With [Shizuku](https://shizuku.rikka.app/) | App blocking without a factory reset. |
| Device Owner | Strongest control. Needed for website blocking. |

**Shizuku:** install it, start it, then open fOCUS > **Settings > Permissions and managed device > Allow Shizuku access**. Shizuku stops after a restart, so start it again.

**Device Owner:** see the ADB command below. The phone must have no accounts, usually right after a factory reset.

### 2. Start a session

1. Tap **New session**.
2. Pick a mode.
3. Choose apps and a duration (or a schedule).
4. Check the review screen and tap **Start session**.

A session ends when its time is up. To end it early you need a **Trusted person**, so set one up **before** you start.

## ADB commands

Turn on **USB debugging**, connect the phone to a computer, and run `adb devices` to check the connection.

**Install**
```bash
adb install -r fOCUS.apk
```

**Start Shizuku**

Open Shizuku, tap **View command**, and run the command shown there. It is different on every phone.

**Set Device Owner**
```bash
adb shell dpm set-device-owner com.focus.app/.device.FocusDeviceAdminReceiver
adb shell dpm list-owners
```

**Give permissions (optional)**
```bash
# Screen time and daily limit
adb shell appops set com.focus.app GET_USAGE_STATS allow

# Do Not Disturb (Call only mode)
adb shell cmd notification allow_dnd com.focus.app

# If a setting is greyed out (Android 13+)
adb shell appops set com.focus.app ACCESS_RESTRICTED_SETTINGS allow
```

## Fix problems with ADB

Try the app first: **Settings > Recovery status**. Use these commands only if that does not work.

To find a package name:
```bash
adb shell pm list packages | grep -i youtube
```

| Problem | Command |
|---|---|
| One app is stuck blocked | `adb shell pm unsuspend --user 0 <package>` |
| Shizuku is blocked | `adb shell pm unsuspend --user 0 moe.shizuku.privileged.api` |
| Cannot uninstall apps | `adb shell pm set-user-restriction --user 0 no_uninstall_apps 0` |
| Cannot force stop or clear data | `adb shell pm set-user-restriction --user 0 no_control_apps 0` |
| An app is disabled | `adb shell pm enable <package>` |
| An app is hidden | `adb shell pm unhide --user 0 <package>` |
| A system app was removed | `adb shell cmd package install-existing <package>` |
| Do Not Disturb stays on | `adb shell cmd notification set_dnd off` |
| Internet fails after website blocking | `adb shell settings put global private_dns_mode opportunistic` |

**Unblock all your installed apps**
```bash
adb shell 'for p in $(pm list packages -3 | cut -d: -f2); do pm unsuspend --user 0 $p; done'
```

**Remove fOCUS completely (Shizuku setup)**
```bash
adb shell pm set-user-restriction --user 0 no_control_apps 0
adb shell pm set-user-restriction --user 0 no_uninstall_apps 0
adb shell am force-stop com.focus.app
adb shell 'for p in $(pm list packages | cut -d: -f2); do pm unsuspend --user 0 $p; done'
adb uninstall com.focus.app
```

**Device Owner setup:** ADB cannot undo blocks made by Device Owner. Use **Stop managing this device** in the app (not available during a session). For debug builds only, this also works:
```bash
adb shell dpm remove-active-admin com.focus.app/.device.FocusDeviceAdminReceiver
```

## ⚠️ Warning

This app can strongly restrict your phone. Use it at your own risk.

- You may be **locked out of apps** until the session ends.
- With a **release build as Device Owner**, the only ways out are **Stop managing this device** or a **factory reset**, which erases your data.
- Removing apps or deleting a profile can **permanently delete data**.
- **Kill all** can lose unsaved work and delay messages or alarms. Add important apps to the whitelist.
- Some phone brands behave differently, so a block or release may fail.
- Test on a **spare phone** and **back up your data** first.
- fOCUS is **not** an unbreakable lock.

## Author

**Saimum** ([@saimum10](https://github.com/saimum10))

## License

Copyright (C) 2026 Saimum (saimum10)

Licensed under the [GNU General Public License v3.0 or later](LICENSE). This program comes with no warranty.
