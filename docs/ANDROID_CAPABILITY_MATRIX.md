# Android capability matrix — Phase 2 operations only

Target: Realme RMX3710, Android 14. **Nothing here has been verified on a device.**
The app-level capabilities are assessed in the later phase sections below; shortcuts are in the Phase 6 section.

| Capability | Standard APK | Device Owner | Shizuku (user-granted shell) | How |
|---|---|---|---|---|
| CanListUsers | Own profile group only | Plus secondary users | AVAILABLE | `UserManager.getUserProfiles`, `DevicePolicyManager.getSecondaryUsers`, `cmd user list -v` |
| CanCreateFullUser | REQUIRES_DEVICE_OWNER | AVAILABLE (API 28+) | AVAILABLE | `createAndManageUser`, `pm create-user` |
| CanCreateManagedProfile | REQUIRES_PRIVILEGED_PERMISSION | Not through fOCUS | AVAILABLE, system may refuse | `pm create-user --profileOf 0 --managed` |
| CanCreateCloneProfile | REQUIRES_OEM_API | REQUIRES_OEM_API | REQUIRES_OEM_API | The launcher source only shows getters on `OplusMultiAppManager` |
| CanRemoveUser | REQUIRES_DEVICE_OWNER | AVAILABLE (secondary users) | AVAILABLE | `DevicePolicyManager.removeUser`, `pm remove-user` |

Notes:
- "AVAILABLE" means fOCUS offers the operation. The system can still refuse it, and fOCUS then shows what it said.
- A work profile made through Shizuku has no profile owner. If fOCUS can no longer manage it: `adb shell pm remove-user <id>`.
- In Device Owner mode without Shizuku, other profiles' type, state or app count may show as unknown.
- fOCUS can delete any full or work profile, also one it did not create (the user id must then be typed). Never user 0, the current user or a clone profile.

## Phase 3 — apps in other users (Device Owner). Not verified on a device.

| Operation | Full user created by fOCUS | Clone / work profile | Other full users |
|---|---|---|---|
| List apps | Agent in that user | `LauncherApps` (launcher apps only) | Unavailable |
| Install existing | `installExistingPackage` | Unavailable | Unavailable |
| Uninstall (non-system) | `PackageInstaller.uninstall` | Unavailable | Unavailable |
| Enable / disable | `setApplicationHidden` | Unavailable | Unavailable |

The Device Owner reaches the agent with `bindDeviceAdminServiceAsUser` between affiliated users.
The list holds apps visible to fOCUS through the manifest queries; `QUERY_ALL_PACKAGES` is not used.

## Phase 4 — launch from the main user. Not verified on a device.

| Target | CanLaunchCrossUserApp | How |
|---|---|---|
| Main user | AVAILABLE | `startActivity` with the launcher component |
| Clone or work profile of the main user (standard APK) | AVAILABLE, system or OEM may refuse | `LauncherApps.startMainActivity`, as in the launcher's `AppLauncher.java` |
| Separate full user | UNSUPPORTED from the main user | Its apps can be shown only after switching to it (Phase 5) |

- No permission, hidden API or Shizuku is used. A `SecurityException` is shown as "not allowed" and nothing else is tried.
- Checked first: profile paused, stopped or locked; app installed and enabled; launcher activity present.
- While a focus session runs, or today's phone limit is reached, fOCUS opens nothing in another profile: the suspension covers the main user only, so the copy in a profile would get round it.
- To check on the RMX3710: Telegram in user 999 opens from fOCUS > Profiles > Apps > Launch.

## Phase 5 — profile switching. Not verified on a device.

| Target | CanSwitchUser | How |
|---|---|---|
| Full user, fOCUS is Device Owner (API 28+) | AVAILABLE | `DevicePolicyManager.switchUser` |
| Full user, Shizuku allowed | AVAILABLE, system may refuse | `am switch-user`, checked with `am get-current-user` |
| Full user, standard APK | REQUIRES_DEVICE_OWNER | — |
| Main user, from inside a user fOCUS made | AVAILABLE (API 28+) | `DevicePolicyManager.logoutUser` |
| Work profile | No screen to switch to | `requestQuietModeEnabled` (default launcher only), `am start-user` with Shizuku, then its apps |
| Clone profile | No screen to switch to | `am start-user` with Shizuku if stopped, then its apps |

- The target is looked up again by user id and serial number before anything is done.
- A switch is reported as done only when it was seen; otherwise as "requested".
- fOCUS does not leave the main user while a focus session runs or today's phone limit is reached. The way back to the main user is never held.
- A paused work profile cannot be turned on by an ordinary app: the person uses the Quick Settings switch.
- The launcher source has `ActivityManagerNative.switchUser`, an Oplus compatibility wrapper around restricted calls. fOCUS does not use it.

## Phase 6 — home screen shortcuts. Not verified on a device.

| Operation | Status | How |
|---|---|---|
| CanCreateCrossProfileShortcut, on the launcher of the user fOCUS runs in | AVAILABLE where the launcher supports pinning | `ShortcutManager.requestPinShortcut` |
| Put a shortcut on the launcher of another user from user 0 | UNSUPPORTED | No public API. fOCUS must run inside that user and pin there |
| Shortcut on user 0's launcher that acts on user 10 or 999 | As the underlying operation (Phases 3 to 5) | `ProfileShortcutActivity` |

- Kinds: switch to profile, profile apps, profile dashboard, and one app in one user. The id holds the user id and serial number, so the same package in two users is two shortcuts.
- A tap checks the serial number first. A shortcut of a deleted profile does nothing, even if the user id was reused. Deleting a profile in fOCUS also greys its shortcuts out.
- A tap goes through `ProfileSwitcher` and `ProfileAppLauncher`, so the focus session and daily limit rules still apply.
- An app of a separate full user cannot be launched from user 0, so no shortcut is offered for it there.
- Inside a user that fOCUS created, "Add shortcut to main user" pins the way back on that user's home screen.
- Oplus launcher source (`AddItemActivity`): it can refuse by a per-app shortcut permission, for an already pinned shortcut, for hidden apps and in super power saving mode. fOCUS is told only that the launcher was asked.

## Phase 7 — Oplus / Realme clone profile. Not verified on a device.

| Item | Status | How |
|---|---|---|
| Clone profile type | From the system with Shizuku | `cmd user list -v`; without it, user 999 on an Oplus phone if it is in `userProfiles` |
| Parent user | Shown when known | `dumpsys user` (`parentId`), or membership of the main user's `userProfiles` |
| Cloned apps | Launcher apps only | `LauncherApps.getActivityList`, bulk and package by package as in `OplusLauncherAppsCompat` |
| Enabled state | AVAILABLE | `LauncherApps.isPackageEnabled`; disabled activities are not listed at all |
| Locked or stopped clone | Said as such | `UserManager.isUserRunning`, `isUserUnlocked` |
| Updates | Best effort | `LauncherApps.Callback`, profile broadcasts, Oplus `MULTI_APP_*` broadcasts |
| `OplusMultiAppManager` (clone list, alias) | REQUIRES_OEM_API | Not called: the class is not in the launcher source. No alias is shown |
| Add or remove a clone, create a clone profile | REQUIRES_OEM_API | The person uses the phone's app cloner |

- The package-by-package query covers packages the main user still has; a clone whose original was removed
  relies on the bulk call.
- It is not known whether the phone delivers the Oplus or profile broadcasts to fOCUS. The list is also read
  again when the screen resumes, and there is a Refresh button.
- "Check this phone" (Users and profiles > Phone maker integration) runs read-only commands through Shizuku
  and gives a report: the cloner package, matching features, services, permissions and settings keys, and the
  framework jars that mention `OplusMultiAppManager`. It is the input for any later OEM API work.

To check on the RMX3710: user 999 carries the Clone badge and parent 0; its apps include every app shown in the
phone's app cloner; cloning and removing an app updates the open list; the report is produced.
