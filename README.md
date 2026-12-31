<p align="center">
  <img src="docs/icon.png" alt="fOCUS app icon" height="160">
</p>

# fOCUS

Android focus and device-restriction app. Package `com.focus.app` · Kotlin · Jetpack Compose (Material 3) · MVVM with clean layers.

**Status: NOT READY for release.** No APK has been built or device-tested. See [progress.txt](progress.txt) and [RELEASE_NOTES.md](RELEASE_NOTES.md).

## Profile shortcuts (prompt.txt, multi-profile Phase 6)

Device tab > Users and profiles: "Add home screen shortcut" on a profile (switch, apps, dashboard), and "Shortcut" on an app in a profile's app list. Android pins them on the home screen of the user fOCUS runs in, never on another user's. Details: [capability matrix](docs/ANDROID_CAPABILITY_MATRIX.md). Not device-verified.

- [ ] Shortcuts for user 10 and user 999 appear on the Realme home screen with the user id badge
- [ ] Each kind opens the right profile, also after a cold start and a reboot
- [ ] During a focus session a switch or profile app shortcut is refused
- [ ] After deleting a profile its shortcuts are greyed out

## One tap Kill (redesign Phase 3)

"Kill all" on Home and the Device tab, a pinned Home screen shortcut and a Quick Settings tile all run one use case (`session/KillEngine`).

- **Shizuku:** `am force-stop`, counted as closed only when the system then reports the package as stopped.
- **Device Owner:** suspend, then release. Used only after Kill settings > "Check Device Owner method" (needs Shizuku once) showed on this system build that it ends processes. Suspensions are journaled first and released after a crash or restart.
- **Never touched:** protected and "Always allowed" apps, apps already suspended, the live wallpaper, apps without a launcher icon. System apps only if turned on.
- **Screen off (off by default):** a `specialUse` foreground service. Skipped during calls.
- **New permissions:** `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_SPECIAL_USE`, `WAKE_LOCK`.

Not verified on a device: see the checklist below.

- [ ] Shizuku kill; whitelisted apps and the dialer keep running
- [ ] Device Owner test result, then Device Owner kill with Shizuku stopped
- [ ] Shortcut and tile, with and without confirmation
- [ ] Screen-off kill, also after a restart and an app update
- [ ] Release build (R8) starts and kills

## Recovery hardening (prompt.txt Phase 1)

**Contract.** The stored session (end time on two clocks, boot counter, plan) and the write-ahead journal (changed packages, backend, previous Do Not Disturb state, session end, last release attempt; format version 3, versions 1 and 2 still read) are the only sources of truth. `DevicePolicyManager` is not a timer.

- **Start:** the journal is saved and read back before anything is changed. A start fails and rolls back if the journal cannot be confirmed, or if an app the system accepted does not read back as suspended. Apps the system *refuses* are still reported as a partial result (Selected apps: the start fails).
- **Release:** progress is saved after each step, so a crash resumes. A release that is not confirmed shows as "Release not finished" and is retried.
- **Unreadable or damaged records** are never cleared or overwritten. A copy is kept (`*.corrupt-<time>`, or a quarantined value for an undecodable session). Unreadable session state blocks new sessions and releases by itself only after the end time recorded in the journal.
- **Manual release** (Settings > Recovery status) is offered only when a record is unreadable. With an unreadable journal it un-suspends every launchable app, which can also lift a suspension fOCUS did not make, and it cannot restore the old Do Not Disturb state (on Android 15+ it can still switch off the rule of fOCUS).
- **Device Owner:** a session applied by Device Owner is never continued through Shizuku. Losing ownership ends it.

**Wake-ups** (none is exact or guaranteed): in-process timer, WorkManager, `AlarmManager.setAndAllowWhileIdle` (no new permission), boot, app update, time and time-zone change, and every app start.

**Limits.** A force stop cancels alarms and jobs until fOCUS is opened again. Some manufacturers delay or drop background work. Nothing runs before the first unlock after a restart. Device Owner suspensions stay in force meanwhile, so a restriction can outlast its end time. If Device Owner is removed and fOCUS cannot read the suspension state, the journal is kept and reported.

**Optional Shizuku backend.** Unchanged: its shell timer does not survive a restart, and suspensions can.

**Diagnostic codes:** FC-S01 session unreadable, FC-J01 journal unreadable, FC-J02 journal write failed, FC-R01 apps still blocked, FC-R02 Lock Task, FC-R03 uninstall protection, FC-R04 Do Not Disturb, FC-B01 Device Owner lost.

**Verification.** Android-independent code (`domain`, `session`, `recovery`, codecs): 291 JVM tests passed with kotlinc 2.2.21. **Not compiled or run:** the changes in `device`, `data/DataStore*`, `ui`, the manifest and resources (no Android SDK). **NOT DEVICE-VERIFIED:** everything on a real Device Owner phone, including reboot, force stop, Doze and the read-back of suspended apps.

## Restriction reconciliation (prompt.txt Phase 2)

This section replaces older text below about session protection being on by default and about the Shizuku app being blockable.

- Apps already suspended before fOCUS touched them are not journalled and not released. If one is freed during a session, fOCUS takes it over and releases it at the end.
- An app that becomes protected during a session (new home, dialer, keyboard) is freed at the next check and leaves the journal only after read-back.
- The Shizuku manager is protected from blocking.
- Session protection (uninstall, force stop, clear data) is **off by default**: Settings, Session protection. It cannot be changed during a session.

- Release reads back every app. A protected app that cannot be freed is shown on the active screen.
- Restrictions that existed before session protection was set are recorded and left in place. One added by someone else during a session can still be cleared. Updating from a Phase 1 build in the middle of a protected session records fOCUS's own restrictions as pre-existing, so update only between sessions.
- Enabled accessibility services are protected. Anyone who turns one on for another app exempts that app.

Android code (`device`, `ui`, resources) is not compiled or device-tested.

## Shizuku backend modernization (prompt.txt Phase 3)

Device Owner is still the primary backend and never binds the Shizuku service. This section replaces older text below about `Shizuku.newProcess`.

- **No private API.** Commands run in a Shizuku **user service** (`ShellUserService`, `IShellService.aidl`), bound with `Shizuku.bindUserService`. The reflection call is gone. The service is not a daemon: it ends with the fOCUS process, and is bound again after it died. Requires Shizuku server API 12 or newer.
- **Bounded commands.** Time limit (in the service, plus a second one in fOCUS), bounded output, cancellation and exit status. Arguments are passed as a list; package names are validated. Every script ends with a marker, so a cut-off or refused command counts as failed.
- **State before wording.** `pm suspend` is confirmed by the package manager's `FLAG_SUSPENDED` (with `dumpsys` as fallback), not by an English output line. A state that cannot be read is neither "protected" nor "released": a release keeps it in the journal.
- **User restrictions.** If `dumpsys user` cannot be read, removal is only accepted when the `pm set-user-restriction` commands themselves succeeded, and "not listed" is never assumed.
- **Shell timer.** A token stops a replaced timer from acting. Cancel confirms the process is gone. At expiry it also lifts the user restrictions that fOCUS itself added (never ones that were there before). A status that cannot be checked is shown as unknown. A reboot still ends the timer; boot recovery handles it.
- **Guidance.** Not installed, not running, too old, permission needed, permission denied and a failed command each have their own text.

**Checked:** JVM unit tests (commands, parsing, connection handling, process limits, coordinator) and the three timer scripts in a Linux shell with a fake `pm`. The `device` package was type-checked against an android-35 `android.jar` and the Shizuku API sources.
**Not checked:** a Gradle build (Compose UI, AIDL task, R8), and anything on a device: binding the user service, survival of the `setsid` timer when the service process ends, and Android's own shell, `pm` and `dumpsys` output.

## Do Not Disturb and app discovery (prompt.txt Phase 4)

**Android 15 and newer** (the app targets 36). An app can no longer change the global Do Not Disturb state: `setNotificationPolicy` and `setInterruptionFilter` create and switch a rule that belongs to fOCUS ([behavior change](https://developer.android.com/about/versions/15/behavior-changes-15)). Release therefore only switches that rule off and never writes over the person's settings. Before this phase a release could leave the rule on when the person's own Do Not Disturb was active.

**Android 14 and older.** The journal stores the state before the session and, separately, the state fOCUS set (read back from the system). Release restores the filter and the policy independently, and only the parts that still equal what fOCUS set; `categories` and visual effects are compared bit by bit (`InterruptionRestore`). After a restart fOCUS does not write over a state the person changed; a Call only session on a regular device then ends as "enforcement lost".

**Other fixes.** Android 10 no longer reads the API 30 conversation field. Nothing is silenced unless the earlier state could be recorded. On Device Owner the status stops saying "silenced" once access or Do Not Disturb is gone.

**Role changes.** A new default keyboard, accessibility service or dialer triggers a re-check (best effort), the app list reloads when its screen is resumed, and the Lock Task allowlist follows the change during a session. An app that becomes protected is freed at once; if it stops being protected during the same session it is blocked again. In the *saved* selection, an app that becomes protected is removed and is not added back automatically.

**Limits.**
- Android 15+: the system combines all rules and the strictest wins, so the person's own stricter Do Not Disturb (for example total silence) can stop calls during Call only. fOCUS cannot override it.
- Android 14 and older: a change that ends in exactly the state fOCUS set cannot be told apart from no change.
- No new permission; `QUERY_ALL_PACKAGES` is still not used.

**Verification.** 318 JVM tests (domain, session, recovery, the two codecs) passed with kotlinc 2.3.10. The new Do Not Disturb functions, `RoleChanges` and `PackageInstalledAppsSource` were type-checked against an API 33 `android.jar` with a stub for `ContextCompat`. **No Gradle build:** the other changes in `device` and `ui` and the resources were not compiled. **NOT DEVICE-VERIFIED:** Do Not Disturb behavior, role-change signals and Lock Task on a real phone.

## Build system, CI and APK verification (prompt.txt Phase 5)

**Toolchain.** The old set was not a supported one: API 37.1 needs [AGP 9.3.1 or later](https://developer.android.com/build/releases/about-agp) and the project used 9.2.1 with the warning suppressed. The catalog's Kotlin 2.3.10 is also only listed up to AGP 9.0. New set: AGP 9.3.3, Gradle 9.5.1, Kotlin 2.4.21, KSP 2.3.15 (see Versions).

**Wrapper.** `gradlew`, `gradlew.bat` and `gradle-wrapper.jar` are now committed. They were generated by the Gradle 9.5.1 distribution after its SHA-256 matched the one Gradle publishes; the JAR matches the published wrapper checksum, and `distributionSha256Sum` is set. Distribution URL validation was skipped during generation (no access to `services.gradle.org`) and is switched on in the properties file.

**CI.** Uses the wrapper, runs the script self-test, unit tests and `lintDebug` before building, checks the keystore and alias early, and no longer leaves the write token in the git config. Action versions moved to their Node 24 releases; the Gradle cache uses the open source `basic` provider.

**APK verification** now also checks: version and SDK levels, CPU type inside each `.so`, no `INTERNET` or `QUERY_ALL_PACKAGES`, zip alignment (16 KB pages for libraries), one signing key across APKs, and no two identical files. The merged permission list goes into the run summary. `test-collect-and-verify-apks.sh` covers these cases with fake APKs.

**R8.** The keep rules were reviewed and not changed: Shizuku's user service is the only class of our own created by name, and stored enums use `name`/`valueOf`. Room, WorkManager and Compose rely on the rules their libraries ship. **The minified build has not been run**, so this is a review, not a result.

**Verification.** 318 JVM tests (domain, session, recovery, the two codecs) pass with kotlinc 2.4.21. The verification script was run with real `aapt2` (2.19) and `apksigner` (0.9) on small signed test APKs, and `zipalign` without the `-P` option that version lacks; CI uses newer build-tools. The workflow passes `actionlint`, and the root build script compiles with Gradle 9.5.1 up to dependency download.

**Not done here:** no Android build, lint, R8 run or APK of this app (Google's Maven repository was not reachable), and the workflow has not run on GitHub. All of that belongs to the single Phase 08 run: push the repository, add the four signing secrets (below), and read the run summary.

## What fOCUS can and cannot do

fOCUS never promises an unbreakable lock.

- **Regular device:** a normal app cannot stop force-stop, uninstall, reboot or safe mode, and call handling differs by Android version and manufacturer. `UsageStatsManager` alone cannot block apps. Whatever a regular device cannot enforce is shown as "unsupported", with the safest alternative.
- **Device Owner / managed device:** only when the device is properly provisioned (initial setup or factory reset). Uses `DevicePolicyManager` and Lock Task only where available. No privilege escalation.
- Emergency calling/info and system recovery are never blocked. fOCUS itself and essential system apps are never restricted.

These two modes are separated behind capability interfaces (`DeviceControl`, `ModeSupport`; Phase 5).

## Requirements

- JDK 17 or newer (CI uses 21)
- Android Studio with support for AGP 9.3 (or the command line)
- Android SDK platform 37.1 (`android-37.1`) and build-tools 36.0.0

## Build

```
./gradlew :app:assembleDebug
```

The wrapper downloads Gradle 9.5.1 and checks its SHA-256. If the file lost its executable bit (for example after a web upload), use `sh ./gradlew`.

## Versions

| Component | Version | Why this one |
|---|---|---|
| Android Gradle Plugin | 9.3.3 (built-in Kotlin) | API 37.1 needs 9.3.1+; 9.3.3 has later bug fixes of the same line |
| Gradle | 9.5.1 | AGP 9.3 needs 9.5.0+; Kotlin 2.4.21 is listed up to 9.7.0 |
| Kotlin / Compose compiler plugin | 2.4.21 | Set on the root buildscript classpath; AGP alone would use 2.2.10 |
| KSP | 2.3.15 | |
| Compose BOM | 2026.11.01 | Needs compileSdk 37.1 |
| Activity Compose | 1.13.0 | |
| Navigation Compose | 2.10.2 | |
| Lifecycle (ViewModel, runtime-compose) | 2.11.1 | |
| DataStore (Preferences) | 1.3.0 | |
| Room (runtime, ktx, compiler via KSP) | 2.8.5 | |
| WorkManager | 2.12.0 | |
| compileSdk / targetSdk / minSdk | 37.1 / 36 / 26 | |

The [Kotlin compatibility table](https://kotlinlang.org/docs/gradle-configure-project.html) lists Kotlin 2.4.20 to 2.4.21 with AGP up to 9.3.1, so 9.3.3 is a patch release past that figure. Library versions come from the release pages (checked in Phases 2 and 4). No Gradle build has confirmed the set yet. Room 3 (`androidx.room3`) is a different package and is not used. Coroutines/Flow arrive transitively through Lifecycle and DataStore.

## Project structure

```
app/src/main/java/com/focus/app/
  FocusApplication.kt   composition root (only place that picks data/device/session implementations)
  ui/        Compose screens, ViewModels, navigation, theme, shared components
  domain/    pure Kotlin models and interfaces (no Android imports)
  data/      Room / DataStore implementations (local only)
  device/    Android platform adapters (app discovery, icons), capability detection
  session/   SessionEngine: state machine driver, timer, schedules, history
  recovery/  emergency access, trusted-person recovery, audit log
```

Dependency rule: `domain` depends on nothing. `data`, `device`, `session` and `recovery` depend on `domain`. `ui` talks to `domain`, `session` and `recovery`, and never imports `data` or `device` implementations directly. Each package has a short `README.md` with its rule.

## Permissions

Besides the three used by Kill (see "One tap Kill"), fOCUS declares two permissions: `RECEIVE_BOOT_COMPLETED` (normal, install-time), to resume a session after a restart, and `PACKAGE_USAGE_STATS` (the person grants it under Usage access), only to show today’s screen time. There is no `INTERNET` permission, and CI fails the build if one appears.

`USE_BIOMETRIC` (normal, install-time) is declared only to ask for the phone’s screen lock before giving up Device Owner: **Stop managing** first asks for the word `FOCUS`, then the PIN, pattern or password.

Libraries merge in more. Their source manifests (read on their main branches, not from a build of this app) list `WAKE_LOCK`, `ACCESS_NETWORK_STATE`, `RECEIVE_BOOT_COMPLETED` and `FOREGROUND_SERVICE` (WorkManager) and `moe.shizuku.manager.permission.API_V23` (Shizuku provider). AndroidX may also add an app-private receiver permission. The exact list for a build is in the CI run summary under "Merged permissions".

Phase 3 adds a `<queries>` block to the manifest. It is not a permission: it declares which apps fOCUS may see on Android 11+ (apps with a launcher entry, plus the intents that identify the home, phone, emergency and settings apps). `QUERY_ALL_PACKAGES` is deliberately not used.

## UI (Phase 2)

Flow: first launch shows a three-step introduction (purpose, limitations, privacy). After that: dashboard -> mode -> (app selection | schedule | duration) -> review. The review screen lists what is missing, shows the exact end time, and keeps **Start disabled** because this build has no session or restriction engine (`BuildCapabilities.SESSION_START_AVAILABLE = false`; Phase 4/5 replace it with real state and capability detection). The active-session screen renders a running session from `SessionStateSource`; in this build that source is always Idle, so the screen cannot be reached.

State: the onboarding flag is stored with DataStore (local). The in-progress session draft lives in an activity-scoped ViewModel and is intentionally not persisted; only the chosen apps are persisted (see below).

Design tokens: palette in `ui/theme/Color.kt` (spec colors plus two derived tokens: hairline and, for the light theme, a slightly darker secondary text color because the specified `#747B70` is below 4.5:1 for small text), type scale in `Type.kt`, spacing and shapes in `Spacing.kt`. Shared components are in `ui/components`. Vector icons and flat cards; no gradients or shadows. Theme, accent color and layout density are chosen in Settings > Appearance.

## App discovery (Phase 3)

The app-selection screen lists apps that have a launcher entry in the current user profile, with label and icon, sorted by label. Search matches the label. Tapping a row selects or deselects it; the selection is saved locally (DataStore, a set of package names) and remembered for the next session.

How it works:

- **Package visibility:** `PackageManager.queryIntentActivities` for the launcher intent, allowed by the manifest `<queries>` block. No `QUERY_ALL_PACKAGES`, no permission prompt. Apps without a launcher entry (services, libraries) are not listed because they cannot be opened by the person anyway. Apps in a work or private profile are not listed.
- **Install / remove / update:** while the screen is visible, a package-change receiver triggers a reload (debounced by 500 ms so an update's remove+add burst is one refresh). Role changes (keyboard, accessibility, dialer) and returning to the screen reload it too. The receivers are registered only while the screen is shown.
- **Selection stays consistent:** after each successful reload, stored packages that are no longer installed, or that became protected, are removed from the selection. If the list cannot be read, the stored selection is left untouched and the screen shows an error with a retry.
- **Protected apps:** fOCUS itself, the home screen app(s), the default dialer and system dialers, emergency information/assistance, system settings, and a few core AOSP components are shown in a separate "Can't be restricted" section with the reason and have no checkbox. The primary signal is role detection on the device (intent resolution and `TelecomManager`); a short AOSP package list is only a fallback because manufacturers rename packages. The view model also refuses to add a protected package to the selection.
- **Icons:** loaded off the main thread when a row first appears, rendered (adaptive icons included) to pixels, kept in a small LRU cache that is cleared on each reload.

Known limits: protection by role detection is best effort and varies by Android version and manufacturer; apps in other profiles are not covered; the selection is validated again when a session starts (Phase 4/5), because an app may be installed or change role between choosing and starting.

Tests written in Phase 3 (run in Phase 8): `AppListLogicTest`, `ProtectionPolicyTest`, `DataStoreAppSelectionRepositoryTest` (JVM, temporary DataStore file). Behavior on a real device or emulator (package visibility, receiver, role detection, icons) is verified in Phase 8.

## Session engine (Phase 4)

`SessionEngine` (package `session`) implements the `SessionController` interface from `domain`. The UI only talks to that interface.

**States** (`SessionState`): Idle, Configuring, Starting, Active, RecoveryPending, Completed, Interrupted, Failed. A ninth, `Restoring`, is the in-memory placeholder shown until stored state has been read, so a running session is never briefly shown as Idle. `SessionMachine.reduce` is the single table of legal transitions; anything else returns null and is refused. Configuring and Restoring are never stored.

**Honesty rule:** a session becomes Active only after the `RestrictionEnforcer` reported *applied* **and** the Active state was stored. If applying fails, or the state cannot be stored, restrictions are released and the result is Failed (recorded in history with the reason). Phase 4 shipped `NoRestrictionEnforcer` (every mode unavailable); Phase 5 replaced it with `RestrictionCoordinator`, and `NoRestrictionEnforcer` remains only as the truthful stand-in for tests.

**Timer, clock changes and restarts:** the end of a session is tracked on two clocks (`SessionTiming`):
- Within one boot, remaining time comes from `elapsedRealtime` (monotonic). Changing the wall clock or the time zone cannot shorten or extend a session; the displayed end time is corrected on the next reconcile.
- After a restart the wall clock is the only option: remaining = stored end time minus now, never later than the full duration, and never reading the clock as earlier than the last time fOCUS saw it (devices can boot with an unsynced clock). The session is then re-anchored to the new boot. The boot counter is `Settings.Global.BOOT_COUNT` (no permission); without it the monotonic clock going backwards is used.
- Known limits: time the device spends switched off is not counted if the clock is unsynced right after boot (the session ends later, by at most that downtime); and a wall-clock change made *while the device is off* cannot be detected.

**Recovery after process death:** the state is stored atomically (one DataStore value) before it is published. On start-up `reconcile()` restores it, ends it if the time is up, and otherwise re-applies the restrictions (the enforcer's `apply` must be idempotent). If re-applying fails the session is Interrupted with the reason. A stored `Starting` means the process died mid-start: it is released and recorded as Failed. If the stored state cannot be read at all, the screen says so (Failed, internal error) instead of showing Idle.

**Wake-ups:** `reconcile()` is called on process start, every time the app comes to the foreground, by one unique WorkManager request (survives process death and restarts; delivered "at or after", not exactly), and by an in-process timer while the process lives. The decision to end a session always comes from the stored end time, never from when a worker happened to run. A session end can therefore be noticed late if the app is not running; restrictions are only removed by the engine once it has run. Phase 5 makes that robust with a write-ahead journal and a start-up cleanup (see Restriction engine).

**One session at a time, no overlaps:** a second start is rejected while one is running. A manual session cannot overlap a scheduled window, a schedule cannot overlap another schedule or a running session. Overlap between schedules is checked on a circular week of minutes (midnight and week-end crossings, time-zone independent).

**Schedules:** stored in Room. A due window starts a session for the rest of that window (skipped if less than 5 minutes remain). Each window is marked handled *before* it starts, so it can never start twice, even if its session was interrupted while the window is still open. A schedule saved while its window is already open starts next time. Window times follow the device time zone and DST (a start time that does not exist on a DST day moves forward). There is no schedule list screen yet; schedules can be created from the Scheduled Focus flow once the engine reports the mode as available.

**History:** every finished session (completed, interrupted, or failed to start) is written to Room with its outcome and an `EndReason` (permission lost, policy failure, device unsupported, enforcement lost, recovery used, internal error). Settings > History lists them and can clear them. The write is idempotent and repeated when the result is dismissed, in case the first attempt failed. Recovery transitions (`RecoveryPending`) exist in the state machine and engine; their screens and rules are Phase 6 (see Emergency and trusted recovery).

Tests written in Phase 4 (JVM, run in Phase 8): `SessionTimingTest`, `SessionMachineTest`, `ScheduleMathTest` (DST, midnight, overlaps), `SessionEngineTest` (start rules, failures, expiry, clock change, process death, restart, schedules), `SessionStateCodecTest`, `DraftPlanTest`, room `MappersTest`. Not covered by JVM tests: the Room DAOs and the WorkManager worker (they need an Android runtime; checked on a device in Phase 8).

## APKs and CI

Gradle ABI splits produce real, separate APKs: `arm64-v8a`, `armeabi-v7a`, `x86`, `x86_64`, plus a `universal` APK. Each ABI APK contains only its own native libraries.

`.github/workflows/build.yml` runs only when started by hand: **Actions → Build APKs → Run workflow**, then type a version such as `1.2.0`. Pushing code does not build anything. It first runs the JVM unit tests and Android lint; if either fails, no APK is built or published and the failure is in the run log. It then publishes **10 separate artifacts**:

```
fOCUS-debug-arm64-v8a    fOCUS-release-arm64-v8a
fOCUS-debug-armeabi-v7a  fOCUS-release-armeabi-v7a
fOCUS-debug-x86          fOCUS-release-x86
fOCUS-debug-x86_64       fOCUS-release-x86_64
fOCUS-debug-universal    fOCUS-release-universal
```

`.github/scripts/collect-and-verify-apks.sh` checks the APK contents, not file names (see the prompt.txt Phase 5 section for the full list).

Which one to install: `arm64-v8a` on almost all current phones, `armeabi-v7a` on old 32-bit phones, `x86`/`x86_64` on emulators, `universal` if unsure.

### GitHub Releases

After a successful build, the APKs are attached to a **draft** release tagged `v<version>` (three or four numbers; versionCode is (major×1000000 + minor×1000 + patch)×100 + fourth number, major at most 20). Review it under **Releases** and publish it; GitHub creates the tag at that point. An existing tag or release with the same version stops the run.

### Release signing secrets

Debug APKs need no secrets. Release APKs are built and published only if **all four** repository secrets exist; otherwise only the 5 debug APKs are published, and an unsigned release APK is never published.

1. Create a keystore (keep it private, never commit it; `.gitignore` blocks `*.keystore` and `*.jks`):
   ```
   keytool -genkeypair -v -keystore release.keystore -alias focus -keyalg RSA -keysize 4096 -validity 10000
   ```
2. Encode it: `base64 -w0 release.keystore` (macOS: `base64 -i release.keystore`).
3. In the repository: **Settings → Secrets and variables → Actions → New repository secret**, add:

   | Secret | Value |
   |---|---|
   | `ANDROID_KEYSTORE_BASE64` | the base64 text from step 2 |
   | `ANDROID_KEYSTORE_PASSWORD` | keystore password |
   | `ANDROID_KEY_ALIAS` | `focus` (or your alias) |
   | `ANDROID_KEY_PASSWORD` | key password |

Secrets are exposed only to the steps that need them. The decoded keystore lives in the runner's temp directory and is deleted at the end of the job. Pull requests from forks have no access to secrets, so they build debug APKs only.

**Signing identity and Device Owner.** Android only installs an update signed with the same key, so a Device Owner install can only be updated by APKs from this keystore. Keep a backup: a lost key means removing Device Owner (possibly by factory reset) before a new build can be installed. When the secrets exist, **debug APKs are signed with this key too**. A debug APK is debuggable and `testOnly`, so treat it as sensitive: it is published next to the release APKs, and installing it over a release build may open ways around the restrictions (not tested on a device).

### Downloading artifacts

Open the **Actions** tab, choose a run, and scroll to **Artifacts**. Each artifact is a zip containing one APK. The run summary lists size, ABIs, package and signer of every APK.

The workflow has not been run yet. The first real run happens in Phase 08.

## Shizuku (added after the first device test)

A normal install cannot block other apps, so Selected apps, Full focus and Scheduled focus were "Not available" on a regular phone. fOCUS can now also block apps through **Shizuku**, with no factory reset and no Device Owner:

- Install Shizuku, start it (Android 11+: Developer options, Wireless debugging), then open fOCUS, Settings, Permissions and managed device, and tap **Allow Shizuku access**.
- With Shizuku allowed, the level shows "Regular device with Shizuku" and all four modes suspend apps. This is the same `pm suspend` an adb connection runs, started through a Shizuku user service (`device/ShizukuShell.kt`). A suspension counts only if the system shows the new state. Lock Task is not available this way (Device Owner only).
- Shizuku stops when the phone restarts. If it stops during a session, the session does **not** end: the suspensions are held by the system, the active screen says Shizuku has stopped, and checks resume when Shizuku is back (`RestrictionStatus.shizukuStopped`; a lost Device Owner still ends the session). If the end time passes while Shizuku is stopped, the journal keeps the blocked apps and the uninstall block, and the cleanup runs when Shizuku comes back (a device-change listener in `FocusApplication`) or at the next start. `suspendedAmong` throws instead of answering "none" when neither Device Owner nor Shizuku is usable, so the journal is never cleared while apps may still be suspended.
- **Stop first, then block:** before suspending, fOCUS force-stops (`am force-stop`) every app it is about to block: all apps except the protected ones in Full focus, Call only and Scheduled focus, and only the chosen apps in Selected apps. fOCUS, the Shizuku app, home, phone, emergency and settings are never stopped. A failed stop is not fatal, because suspending stops the app as well. The Shizuku app is also covered by the `no_control_apps` restriction below (no force stop or disable from Settings, Android 11+). Not covered: the Stop button inside Shizuku itself, battery managers of some manufacturers, and a computer with adb.
- **Session protection (off by default, Settings):** while a session runs, **fOCUS and the Shizuku app cannot be uninstalled, force-stopped or have their data cleared** from Settings or the launcher. At Shizuku level fOCUS sets the user-wide `no_uninstall_apps` and `no_control_apps` restrictions with `pm set-user-restriction` (they cover both apps; the system stores them, so they survive a restart). On a Device Owner it protects exactly these two packages: `setUninstallBlocked` per package, plus `setUserControlDisabledPackages` (Android 11+, force stop and clear data); before Android 11 there is no per-package switch, so the `no_control_apps` restriction is tried and the status says honestly if the system does not confirm it. The protection is recorded in the write-ahead journal, re-asserted after every restart, retried by the one-minute check if it could not be confirmed, and removed only when the system confirmed the removal; if it cannot be removed (for example Shizuku is stopped) the journal keeps it and the cleanup removes it later. Not covered: the Stop button inside Shizuku itself, battery managers of some manufacturers, and a computer with adb. It can be switched off in code with `RestrictionCoordinator(blockUninstall = false)`.

- **Debug log:** `domain/DebugLog` keeps the last 80 lines (in memory only) from the restriction engine and the Shizuku shell: plan sizes, refused/confirmed counts, how long each step took, timeouts and swallowed errors. Settings > Permissions guide shows it under "Debug log", with a "Copy log" button.
- **Restart recovery (Shizuku and Device Owner).** A session is stored (end time on two clocks, boot counter, plan) and so is the write-ahead journal, so a restart loses neither. `BootRecoveryReceiver` (`BOOT_COMPLETED`, `MY_PACKAGE_REPLACED`; adds the normal permission `RECEIVE_BOOT_COMPLETED`) starts a WorkManager recovery job right after boot, and `FocusApplication` reconciles on every process start and every device change (Shizuku started or stopped, Device Owner changed). `reconcile()` then:
  1. works out the remaining time (`SessionTiming`: wall clock after a restart, never earlier than the last time fOCUS saw it, never more than the full duration) and ends the session if it is over;
  2. calls `RestrictionEnforcer.restore(plan)`. With **Device Owner** this works **without Shizuku**: suspensions and protection are re-established directly. With **Shizuku** not running yet, `restore` answers `EnforcementResult.Deferred`: nothing is changed or cleared, the apps the system still holds stay blocked, the session stays active on its stored end time, the active screen says so (`RestrictionStatus.recoveryPending`), and the engine retries on every device change and on a back-off timer (30 s, 60 s, 2 min, 4 min, then every 5 min). When Shizuku is back, `restore` re-applies, protection and the shell timer come back with the remaining time, and the recovery is complete. Only a genuine failure (for example the Device Owner was removed and nothing is held) still ends the session;
  3. if the end time passes while Shizuku is stopped, the session completes, the release cannot be finished, the journal keeps every undo (`hasPendingRelease`), and every later reconcile (Shizuku back, worker, timer, next app start) retries it until the system confirmed everything undone.
  While a session runs, the stored "last seen" time is refreshed about once a minute (in-process tick), so a restart with an unsynced clock cannot stretch the remaining time by more than about a minute. The recovery information is cleared only after every undo was confirmed; a failing timer, a failing release or an unreadable journal never clears it, and a failing tick or loss check can neither end the process nor stop the timer chain.
- The Shizuku app (`moe.shizuku.privileged.api`) is protected and never blocked. The Shizuku service itself is a separate shell process and is expected to keep running (unverified on a device: check the debug log, `verify` must still work after the start). Known risk: if Shizuku stops during a session (for example a restart), it cannot be opened to start it again, so fOCUS cannot release the blocked apps until it runs again. Way out with a computer: start Shizuku with its `start.sh` over adb, or `adb shell pm unsuspend --user 0 <package>` (also for `moe.shizuku.privileged.api`).
- Manifest: `ShizukuProvider` (receives the connection; not a permission request), and a `<queries>` entry for the Shizuku package. Dependencies: `dev.rikka.shizuku:api` and `provider` 13.1.5.
- Not verified yet (no build tools were available): the first CI compile, the Shizuku user service on a real device, and the `dumpsys` output format on each Android version.

## Restriction engine (Phase 5)

Three layers, so the logic can be tested without a device: `domain` (`DeviceCapabilities`, `ModeSupport`, `RestrictionPlanner`, the `DeviceControl` and `RestrictionJournal` ports, all pure Kotlin), `session.RestrictionCoordinator` (the real `RestrictionEnforcer`, pure Kotlin over those ports) and `device.AndroidDeviceControl` (the only code that calls `DevicePolicyManager` and `NotificationManager`).

**What each device can do** (detected on every call, never assumed):

| Mode | Device Owner | Regular device |
|---|---|---|
| Selected apps | chosen apps suspended | unsupported |
| Full focus | every app except protected ones suspended | unsupported |
| Call only | same as Full focus, plus Do Not Disturb (calls only) if access was granted | limited: notifications silenced except calls, **apps can still be opened**; needs Do Not Disturb access |
| Scheduled focus | Full focus during each window | unsupported |

"Suspended" means `DevicePolicyManager.setPackagesSuspended`: the app cannot be opened and shows no notifications until released. Protected apps (fOCUS, home, phone, emergency, settings, core system) are re-classified at start and are never suspended. On a Device Owner device fOCUS also sets a Lock Task allowlist (the protected apps; home and the power menu stay available) and the activity enters Lock Task while fOCUS is open. This is an extra layer: it is only active while fOCUS is on screen, and the app reports it as "requested", never as a guarantee. Apps installed during a Full focus session are suspended too.

**Not used:** no AccessibilityService, no overlays, no `UsageStatsManager` blocking. They cannot enforce reliably or are not allowed for this purpose, so a regular device simply cannot block apps.

**Honesty and safety rules** (covered by `RestrictionCoordinatorTest`):
- `apply` reports Applied only after the system confirmed the suspension (`isPackageSuspended`). A refused app in Selected apps fails the whole start and undoes everything; in the other modes partial results are shown on the active screen ("N apps could not be restricted"), and zero is a failure.
- Write-ahead journal (`DataStoreRestrictionJournal`): everything fOCUS may change (suspended packages, Lock Task, the previous Do Not Disturb state) is saved before it is changed and cleared only after the undo was confirmed. If the journal cannot be read or written, nothing is changed.
- `release` is idempotent and retries: whatever the system refuses stays in the journal. On every process start, if no session is running, `releaseIfNotApplied` undoes leftovers of a crash or a failed release. If the journal itself is unreadable at release time, only what the current process knows can be undone.
- Loss detection: on system events (ownership, Do Not Disturb, installed apps) and once a minute while a session runs, the real state is compared with what was applied. A withdrawn permission or lost ownership ends the session with the matching `EndReason`. An app that is no longer suspended (reinstalled, or freed from outside) is suspended again and never ends the session.
- The person's own Do Not Disturb change during a session is never overwritten.
- "Stop managing this device" (guide screen) releases everything and gives up Device Owner status; refused while a session runs.

**Setting up Device Owner:** Android only allows it on a device with no accounts, typically right after a factory reset. With fOCUS installed and USB debugging on: `adb shell dpm set-device-owner com.focus.app/.device.FocusDeviceAdminReceiver`. fOCUS cannot promote itself. The guide screen shows the detected level and refreshes when you return from system settings. Android 14+ and some manufacturers tighten provisioning further; the command may be refused, and then fOCUS stays a regular app.

**Known limits (unverified until Phase 8):**
- Suspension survives reboot and fOCUS being closed, but the end of a session is only noticed when fOCUS runs again (WorkManager is delivered "at or after"); restrictions can therefore outlast the session by a short, bounded time. The next start also cleans up.
- Behavior of suspended apps, Lock Task, Do Not Disturb policy changes and `clearDeviceOwnerApp` varies by Android version and manufacturer and was not run on any device.
- On Android 14 and older the Do Not Disturb policy is replaced during a Call only session and restored from the journal afterwards (see Phase 4 above); a manufacturer that stores Do Not Disturb differently may restore it imperfectly.
- Device Owner status cannot be removed by `adb` on a normal build; use "Stop managing this device" in the app while no session runs, or a factory reset.
- Emergency calling is never blocked by fOCUS. Whether *incoming* calls ring during Call only is governed by the Do Not Disturb policy fOCUS sets (calls from anyone); this is verified on a device in Phase 8.

Tests written in Phase 5 (JVM, run in Phase 8): `ModeSupportTest`, `RestrictionPlannerTest`, `InterruptionSnapshotTest`, `RestrictionCoordinatorTest` (fakes for device, journal and apps), `DataStoreRestrictionJournalTest`. Not covered by JVM tests: `AndroidDeviceControl`, the receiver, Lock Task in the activity (checked on a Device Owner device and a regular device in Phase 8).

## Emergency and trusted recovery (Phase 6)

**Two separate paths, on purpose.**

1. **Emergency access** (Settings > Emergency, and a button on the dashboard and the active-session screen, whether or not a session runs). It opens the phone's own dialer with `112` filled in (a number most phones accept as an emergency number; you press call) and the system's emergency-information screen when the device has one. It needs no PIN, has no waiting time, is never rate-limited and is **deliberately not logged**. fOCUS places no call itself and holds no call permission. It does not end the session: the phone, home and settings apps are never restricted, so calling is never blocked in the first place.
2. **Trusted-person recovery** (the only way to end a session early; there is no ordinary unlock button). Someone you choose sets a PIN once; only they can end a running session with it.

**Setup (Settings > Trusted person).** The screen explains everything before anything is activated. You enter a name and an optional phone number (used only for a "Call" button), then hand the phone to the trusted person, who types a 6 to 12 digit PIN twice (masked; the window is excluded from screenshots, recordings and the recent-apps preview with `FLAG_SECURE`). Only a salted PBKDF2-HMAC-SHA256 hash is stored (310,000 iterations, stored per hash so it can be raised later); fOCUS cannot show the PIN to anyone. Nobody is contacted: there is no internet permission and nothing is sent. The confirm screen of every session says before it starts whether anyone can end it early.

**Ending a session.** "End with trusted person" appears on the active-session screen only when a PIN exists. It moves the session to `RecoveryPending` (restrictions unchanged, time keeps running). A right PIN ends the session, releases the restrictions and records it in history as ended through recovery. Backing out returns to Active. The PIN works **once**: afterwards the person is remembered but must set a new PIN before they can end another session. The session is ended first and the PIN used up afterwards, so a crash between the two can never trap anyone (worst case the PIN works once more).

**Rate limit.** Three wrong PINs are free; then entry is locked for 1, 5, 15, 30, then 60 minutes after each further wrong PIN. The count is stored, so closing or killing the app does not reset it, and it is shared with the settings screen (changing or removing the trusted person asks for the PIN too). The lock runs on the monotonic clock within one boot, so changing the clock or time zone does not shorten it; after a restart it falls back to the wall clock, so a clock set forward while the device was off cannot be detected (same limit as session timing). The lock never touches emergency access.

**What recovery can and cannot override.** It ends the running session and lifts its restrictions. It does not cancel schedules for later days, does not remove Device Owner status or the app, and is not a bypass for anything else. Trusted-person settings and the audit log cannot be changed while a session runs.

**Forgotten PIN.** "Request removal" starts a 24-hour wait (same two-clock rule). When it is over and no session is running, the trusted person can be removed without the PIN. The request can be cancelled and is recorded.

**If there is no trusted person.** The session can only end when its time is up (at most 24 hours; emergency calling stays available). This is stated before starting and on the active screen. It is the owner's choice and is not hidden.

**Crash, restart, permission loss.** `RecoveryPending` is stored like any session state, so after a process death or restart it comes back, restrictions are re-applied, and the PIN still works. If a permission or the device policy is lost while recovery is pending, the engine ends the session as interrupted (the PIN is not used up). If the session reaches its end time while recovery is pending, it completes normally. If the recovery data cannot be read, no PIN can be checked and the screens say so; the session then ends at its time. A recovery that is left open (for example the app was closed) simply stays pending: nothing is released.

**Audit log** (Settings > Recovery log). Local only, newest 200 events: trusted person set, changed, removed; PIN replaced; removal requested or cancelled; recovery opened, cancelled, succeeded, failed or locked. It records what and when, never a PIN, name or number, and never emergency use. It can be cleared only while no session runs. A failed log write never blocks recovery.

**Honest limits (unverified until Phase 8).** A 6-digit PIN has only a million values; the hash helps only against someone who can already read the app's private storage, and the real protection is the lockout. If the trusted person tells the PIN over the phone, the person holding the phone learns it; the PIN is single use, but the better practice is for them to be present. A person with `adb`, a factory reset or root is outside what any app can prevent. Typed-PIN screens and `FLAG_SECURE` behavior are checked on a device in Phase 8.

Tests written in Phase 6 (JVM, run in Phase 8): `RecoveryPoliciesTest` (PIN, name, phone, lockout schedule, two-clock timer), `Pbkdf2PinHasherTest`, `RecoveryServiceTest` (against the real `SessionEngine`: right and wrong PIN, lockout, clock change, restart, permission loss, expiry, unreadable storage, failing audit, removal wait), `DataStoreRecoveryRepositoryTest`, `DataStoreAuditLogTest`. Not covered by JVM tests: the Compose screens, `FLAG_SECURE` and the dialer intents.

## Statistics, optimization, testing (Phase 7)

### Statistics (Settings > Statistics)

Real numbers from the session history, nothing else, and nothing new is stored: **time restricted**, how many sessions **completed**, **ended early** (and, only if there were any, **did not start**), the last **7 days** and the last **8 weeks**. Each day or week is a label, the time written out, and a thin bar for a quick glance (the text carries the meaning, so large text sizes and screen readers read it in full; each row is announced as one item). With no history it says so instead of showing zeros.

How it is calculated (`domain/Statistics.kt`, pure Kotlin):

- **All-time totals** are counted by the database (`GROUP BY outcome`), so they cover everything stored. The History screen still lists only the newest 200 sessions.
- **Days and weeks** come from one indexed query for the last 8 weeks. Weeks run Monday to Sunday, like the schedule screen.
- A session counts from its start for the time its restrictions were really in force, not until the moment the app noticed it had ended. A session that runs across midnight (or across Sunday into Monday) is **split at local midnight**, DST days included. Sessions that never started count as no time.
- While the screen is open the numbers update when history changes and move on after local midnight. The queries and the midnight timer run only while the screen is started.
- Clearing the history clears the statistics.

**Not built, on purpose: "most-restricted apps".** History stores only how many apps a session restricted, not which ones. Showing a ranking would mean storing the package names of every session (new per-app data and a schema change), and it could only cover Selected Apps sessions, since Full Focus has no list. The brief allowed it only with little data collection, so it is left out. If you want it anyway, it is a small, contained addition (one column and a migration).

### Optimization and lifecycle

- **Database:** version 2 adds an index on `session_history.endedAtMillis` (newest-first list and the statistics window). The migration only creates the index and touches no data; there is no destructive fallback, so a failed migration can never silently wipe history.
- **Battery:** the clock on the dashboard, active-session, review and duration screens used to keep ticking while the app was in the background (a composition stays alive there). `rememberNowMillis` now runs only while the screen is started and sets the current time first when it resumes. Already fine and unchanged: the once-a-minute loss check is an in-process timer (no wake lock, no alarm), there is one unique WorkManager request, and package-change and policy receivers exist only while their screen or a session needs them.
- **Memory:** the app-icon cache is limited by bytes (6 MiB) instead of by number of icons, so it no longer grows with screen density.
- **Layout:** on wide windows (tablets, foldables, landscape) screen content is centered and limited to 600 dp instead of stretching text lines across the screen. Phones in portrait look as before.

### Found in review and fixed

- If the history database could not be read, the error went uncaught into the view-model scope and ended the app. The History and Statistics screens now show "could not be read" with **Try again**; a failed **Clear history** says so.
- An uncaught error in the start-up or on-resume `reconcile()` would have ended the process on every launch. Both are now guarded; the next return to the app retries, and the engine still never shows a session as running that it could not confirm.

### Tests written (JVM, run in Phase 8)

`StatsCalculatorTest` (empty history, one day, across midnight, across Sunday, failed and interrupted sessions, window edges, DST spring-forward and fall-back, window start), `ObserveFocusStatsTest` (window query, live update, day change), and two new `MappersTest` cases for the per-outcome totals. Not covered by JVM tests: the Room queries and migration, the Compose screens and `StatsViewModel` (they need a device or an extra test dependency). No UI test framework was added: it would be a new dependency that cannot be checked before Phase 8.

### Checklist for the Phase 8 device run

- **Screens:** small phone (about 320 dp wide), normal phone, tablet and a foldable, portrait and landscape; rotate on Statistics, History and the active screen.
- **Text and accessibility:** font size at the largest setting and display size at the largest; TalkBack through Statistics, History, mode and app lists; contrast in dark and light.
- **Android versions:** API 26 (minimum), a mid release (10 to 12), 14 and the newest (target 36); Device Owner and regular device.
- **Error cases:** Statistics and History with no data, with data, with the database unreadable (cannot be forced without a rooted device; check the code path), clear history; time zone and clock changes; midnight with Statistics open; a session ending while the app is closed; process death during a session.
- **Battery:** a long session with fOCUS in the background; the device should show no wake-ups from fOCUS apart from the one reconcile request.

## Phase 8: what was checked and what is still open

### Checked by reading and scripts (no build tools were available)

- **Dependencies:** every library in `libs.versions.toml` is used by the code (DataStore, Room with KSP, WorkManager, Navigation, Lifecycle, Compose). Nothing was removed because nothing is unused. Test code uses JUnit only.
- **Versions:** replaced by the prompt.txt Phase 5 work (see that section). The earlier statement here that AGP 9.2.1 depends on Kotlin 2.3.10 was wrong: AGP 9.0 to 9.5 bring 2.2.10.
- **Resources:** all 293 string resources used in code or XML exist, with no duplicates. One unused string (`result_planned`) was removed.
- **Structure:** every Kotlin file's `package` matches its folder; every `com.focus.app` import in main and test code resolves to a declaration; the manifest's classes and the `device_admin.xml` resource exist.
- **Leftovers:** no TODO, FIXME, stub or logging calls in main code. One style fix: `AndroidDeviceControl.setLockTaskAllowlist` no longer uses `!!` (the null check now smart-casts).
- **CI gap fixed:** the workflow only built APKs and never ran the unit tests. It now runs `gradle :app:testDebugUnitTest` before building (no extra artifact is uploaded, so the count stays at 10).
- **Layers:** `domain`, `session` and `recovery` import no Android classes, so their tests can run on the plain JVM; `data` uses only DataStore (and Room for the database classes, which no JVM test touches). Tests use only JUnit, coroutines core and DataStore, all already on the test classpath.
- **DSL:** the `splits { abi { isEnable, reset, include, isUniversalApk } }` block matches the current Android documentation.
- **Reviewed for logic, nothing wrong found:** `SessionEngine` (locking, restore, expiry, schedules), `RestrictionCoordinator` (write-ahead journal, idempotent apply, release, loss checks; no lock-order problem between the engine and the coordinator), `AndroidDeviceControl` (API-level guards for Do Not Disturb, suspension and Lock Task), the Room schema and the 1→2 migration, resources (theme, icon, `device_admin.xml`).
- **Privacy:** no `INTERNET` permission, `allowBackup="false"`, no logging, PIN stored only as a salted PBKDF2 hash, `FLAG_SECURE` on PIN screens, no `QUERY_ALL_PACKAGES`.

### Still open (cannot be done without a machine that can build)

1. **Gradle wrapper:** done in prompt.txt Phase 5.
2. **Clean build and unit tests:** `gradle :app:testDebugUnitTest :app:assembleDebug`. Nothing has been compiled yet, so compile errors are possible anywhere, including in the 29 test files.
3. **First CI run:** push to GitHub and read the run summary; fix whatever fails. The release APKs need the four signing secrets.
4. **APK checks:** the CI script checks size, package id, ABIs and signature. Version (`versionName` 0.1.0, `versionCode` 1), installability and the merged permission list still need a look, for example with `aapt2 dump badging` / `aapt2 dump permissions` and an install on an emulator.
5. **Device run:** the checklist in the Phase 7 section above.
6. **Native library assumption:** the per-ABI APKs only exist if some dependency ships native code (expected: `libandroidx.graphics.path.so` through Compose). If none does, Gradle may produce only the universal APK and `collect-and-verify-apks.sh` will fail with "must contain only '<abi>' native libs, found: 'none'". That would be a real finding about the build, not a script bug.
7. **R8:** release builds use minification and shrinking with no custom keep rules. Run a release build and open every screen; add keep rules only if something breaks.

## Phases

| # | Phase | State |
|---|---|---|
| 01 | Foundation | written |
| 02 | UI system and core screens | written, approved |
| 03 | App discovery | written, approved |
| 04 | Session engine and timer | written, approved |
| 05 | Restriction engine | written, approved |
| 06 | Emergency and trusted recovery | written, approved |
| 07 | Statistics, optimization, testing | written, approved |
| 08 | Finalization and release (first build, tests and CI run) | static review done; build, tests, CI run open |

## Device Owner: signing, testing and "Always allowed"

**Set the four signing secrets before making any build Device Owner.** Android only updates an app with an APK signed by the same key, and a Device Owner app cannot simply be uninstalled. With the secrets set, CI signs debug and release APKs with your key; without them a debug APK gets a throwaway key.

- **Debug APKs are `testOnly`.** Install with `adb install -r -t fOCUS-debug-universal.apk` (tapping the file does not work). A computer can then remove Device Owner: `adb shell dpm remove-active-admin com.focus.app/.device.FocusDeviceAdminReceiver`.
- **Release APKs are not.** The only ways out are "Stop managing this device" in the app (no session running) or a factory reset.
- Test on a spare phone or an emulator first.

**Never restricted:** fOCUS, home, phone, emergency, settings, the default keyboard, the system clock and the apps on Settings, "Always allowed" (locked while a session runs). On a Device Owner, Lock Task allows the same essential apps and keeps the lock screen.


## Phase 6 (partial): home dashboard

The home screen shows the Device Owner state (active, enforcement failed, admin only, not configured), Shizuku separately, the saved selection count and, during a session, suspended and failed counts. Not yet done: profiles, routines, app-selection filters, extra statistics, tile/widget, Recovery Center. Not built or device-verified.

## License

Copyright (C) 2026 Saimum (saimum10)

This program is free software: you can redistribute it and/or modify it under the terms of the
GNU General Public License as published by the Free Software Foundation, either version 3 of the
License, or (at your option) any later version. It is distributed WITHOUT ANY WARRANTY; without
even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See [LICENSE](LICENSE).

SPDX-License-Identifier: GPL-3.0-or-later

## Phase 7 (partial): privacy, security, accessibility

- Cloud backup and device-to-device transfer are excluded (`data_extraction_rules.xml`).
- New PINs use 600,000 PBKDF2 iterations; existing hashes keep their stored count.
- TalkBack: settings rows are plain buttons, label and value are read together, placeholder icon letters are skipped.
- Home screen device queries run off the main thread.

Not done: battery and memory measurement, large-list and database tests, dependency review, contrast/font-scale/orientation testing, merged-permission check.

## Website blocking (redesign Phase 7)

Device tab (and Home) > Website blocking. Needs **Device Owner** and Android 10+; Shizuku alone shows "Unsupported".

- **DNS:** system Private DNS set to Cloudflare Family, AdGuard Family, CleanBrowsing Adult or your own hostname. The earlier setting is saved and put back on turn-off. If it was "Off", only "Automatic" can be restored (Android gives no API for Off).
- **Chrome:** `URLBlocklist` (your sites), incognito off, built-in DoH off. Key types are read from the installed Chrome's restriction schema.
- **Options:** lock Private DNS settings, suspend other browsers, lock VPN settings (off by default).
- **Strict lock:** up to 30 days. Only stricter changes are accepted; date/time settings are locked. The only early exit is the trusted person's PIN (once per PIN), which can pause DNS for 10 minutes or end the lock. No PIN can be set while the lock runs.
- Removing Device Owner turns the filter off first, and is refused during a Strict lock.
- No filter is 100% effective: VPNs and apps with their own DNS can bypass it.

Device checklist (none of this has been run on a device):

1. Turn on with `example.com` in the list: it is blocked in Chrome (check `chrome://policy`); a known adult test domain of the chosen DNS provider does not resolve.
2. Turn off: Private DNS returns to its earlier value, the Chrome list is gone, browsers open.
3. Strict 1h: turn-off and site removal refused, Private DNS and date/time greyed out in Settings; still so after a reboot.
4. Pause with PIN on a sign-in Wi-Fi: DNS returns after 10 minutes (may be a few minutes late, or at once when fOCUS is opened).
5. With the VPN lock on, check that an existing always-on VPN still behaves as expected.

## Release checklist (redesign Phase 9, none run on a device)

1. `./gradlew lintDebug testDebugUnitTest assembleRelease`, signed with the same keystore as the installed app.
2. Update over the old APK; then reboot with suspended and disabled apps, web filter, limit and an auto task set.
3. Add the widget: status, countdown, Kill all.
4. With a disabled app and web filter on, use "Remove Device Owner": app and DNS come back. It is refused during Strict.

## Oplus clone profile (prompt.txt, multi-profile Phase 7)

Clone profiles are marked with a badge, show their parent user, and list their apps package by package as the
Oplus launcher does. Oplus-specific code is in `device/OplusMultiAppCompat.kt`. No OEM API, hidden API or
reflection is used. Details and the device checklist are in `docs/ANDROID_CAPABILITY_MATRIX.md`, Phase 7.
JVM tests: `OemCloneTest`, `OemInspectorTest`. Not built or run on a device.
