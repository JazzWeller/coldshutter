# ColdShutter: handoff brief

Written 29 December 2026 for whoever picks this up on a PC, person or coding agent. It holds what the owner asked for,
what was decided and why, what is known to be true, and what still has to be tested. The code in this folder matches it.

## Where things stand

- Version 0.1 is written in Kotlin, with 25 unit tests, all passing.
- **It builds.** Debug and release, on Windows with JDK 17. It uses Android Gradle Plugin 8.11.1, Gradle 8.14.9, Kotlin
  2.2.20 and SDK 36, with Android 14 (API 34) as the minimum. If you move to plugin version 9, read its notes on built-in
  Kotlin first.
- **It has run on emulators, never on a real phone.** On an Android 15 phone and an Android 16 tablet, on 29 December 2026.
  These worked: the checks, creating a vault, wrong and right passphrases, photos front and back, deleting, notes, keeping
  a half-written note on Home, locking on Home, on Wi-Fi and when idle, black screenshots, the network block, and the report.
- **Not tried anywhere:** a real camera, a separate security chip, unlock time on a real phone, turning the phone while
  taking photos, 100 or more photos, `tools/watch_camera.py`, and Android 14 and 17. Lint finds nothing too new for 14.
- The owner wants it to work on every device and every current Android version, not only the Pixel.

So: run it on the phone, fix what breaks, and only then add to it.

## Start here

Needed: Android Studio (or JDK 17 and the command-line SDK with platform 36), `adb`, and the phone with USB debugging on.

    ./gradlew test                 # 25 tests, no phone needed
    ./gradlew assembleRelease      # first real build
    ./gradlew installRelease       # needs the phone

On Windows, use `gradlew.bat` instead of `./gradlew`.

The owner's signing key exists. It is kept outside this folder and must never be committed. Changing keys later means
uninstalling, and that destroys the vault.

Confirm the finished app kept its main promise. This must not list `android.permission.INTERNET`. `aapt2` is in the SDK's
`build-tools` folder:

    aapt2 dump permissions app/build/outputs/apk/release/app-release.apk

## What the owner asked for

The first target is a Pixel 10a on Google's own Android, used by its owner. It should also work on other devices. Moving to GrapheneOS is ruled out.

| Request | Status | Where |
|---|---|---|
| Open source, with only open-source libraries | Done. One library, Bouncy Castle. GPL-3.0, confirmed by the owner | `LICENSE`, `app/build.gradle.kts` |
| Block screenshots | Done. Also covers the screen when anything else is in front | `MainActivity.kt` |
| Store images in an encrypted format unique to this app | Done. The file format is its own, the ciphers inside are public standards, and files open only with this phone's chip | `core/Vault.kt` |
| Take photos, encrypt at once, then delete and overwrite the original and wipe every record of it | Done another way. No original is ever written, so there is nothing to overwrite | `device/StillCamera.kt` |
| Kill background apps and block data from leaving while it runs | Half done. It won't open unless every radio is off, and it can swallow and count what apps try to send. A normal app isn't allowed to stop other apps. Device Owner mode could, and isn't built | `device/Radios.kt`, `device/NetworkBlock.kt` |
| Watch Google's camera code for extra copies or network use, stop both, and undo any extra copy | Partly possible. See "Watching Google's camera code" | `device/StorageWatch.kt`, `tools/watch_camera.py` |
| Fully secure notes | Done. Same vault, own keyboard | `ui/SealedEdit.kt`, `ui/Keypad.kt` |
| Any other protection that helps | See "Decisions" | |

## What it has to stand up to

The owner set these assumptions. Judge changes against them.

1. Every company keeps whatever data it can reach, whatever its privacy policy says. So do governments.
2. That collection has to stay secret. Copying everyone's photos would be noticed, so expect rare, targeted attacks and
   very small leaks instead.
3. Every publicly known hole is still open unless its fix was open source.
4. The phone has to be able to go online again afterwards.

## How a session works

1. The owner turns on airplane mode, checks Wi-Fi and Bluetooth are off, and restarts the phone. That clears spyware that
   lives only in memory, and it can't come back with the radios off.
2. The app checks all of that, including Android's count of data sent and received since the restart. It refuses to
   unlock otherwise.
3. The passphrase is typed on the app's own keyboard. While the vault is open, any radio, network or traffic locks it.
4. Finish measures what other apps stored, locks, and shows a report.
5. The owner restarts again before going online, so anything held only in memory is gone.

## Code map

    core/            Plain Kotlin, no Android. Fully unit tested.
      Crypto.kt        The only file that touches ciphers
      Vault.kt         File format, keys, saving, deleting, crash recovery. The only file that writes to storage
      ChipKeys.kt      What the security chip has to do, as an interface so tests can fake it
      Words.kt         Six-word passphrases, passphrase tidying
      Watch.kt         Compares two storage measurements
      Packets.kt       Reads where a packet was going
    device/          Thin wrappers around Android. Type-checked only.
      AndroidChipKeys.kt   Android Keystore, separate security chip if there is one
      Radios.kt            Radio and traffic checks, and the tripwire that locks the vault
      NetworkBlock.kt      Dead-end VPN that swallows and counts packets by app
      StorageWatch.kt      How much each app is storing
      StillCamera.kt       Camera2, straight to memory
    ui/              Hand-built views, no layout files. Type-checked only.
    MainActivity.kt  Every screen, plus covering and locking
    tools/           watch_camera.py runs on the PC

README.md has the exact file format and key derivation.

## Decisions, and why

Ask the owner before undoing any of these.

- **No original on disk.** Overwriting one file on flash storage doesn't reliably erase it, so save-then-wipe can't work.
- **Airplane mode is the wall, the VPN is extra.** Android's VPN block has known leaks, and Google says privileged system
  apps can skip it.
- **Passphrase and chip key together.** The chip can be broken, and a passphrase can be copied. Needing both also means
  every guess has to go through this one phone.
- **Standard ciphers, run inside the app.** ChaCha20-Poly1305 comes from Bouncy Castle at a fixed version. Android's
  built-in crypto module is one Google can update by itself. Never replace these with anything home-made.
- **Chip keys aren't tied to the screen lock or a fingerprint.** Android can permanently invalidate keys like that when the
  lock or fingerprint changes, which would destroy the vault.
- **Deleting renews the keys.** A new chip key and master key are made and the old chip key is deleted, so an old index
  left in flash won't open. Editing a note does the same to the old text.
- **Own keyboard, and a text box with everything cut off.** Google's keyboard, spell checker, clipboard, autofill and smart
  text selection are all other programs that would read what is typed.
- **Covered on losing focus, locked on leaving.** Blocking screenshots doesn't stop attacks like Pixnapping, which need our
  window drawn underneath theirs.
- **No AndroidX, CameraX, ML Kit, Firebase or Play services.** Less code to trust, and nothing that phones home.
- **Release builds die quietly on a crash.** Android's crash reports can end up with Google. Debug builds crash normally.
- **`dependenciesInfo` is off.** By default the build adds a library list to the app that only Google can decrypt.
- **No obfuscation.** Readable names make the finished app easier to check.

## Watching Google's camera code

**Which code it is.** Google's Camera app isn't involved. The app asks Android's camera service, which is open source, and
that asks a closed Google process, usually named something like `android.hardware.camera.provider@2.7-service-google`.

**What the phone already forbids.** These are SELinux rules, enforced by the kernel:

- *Network:* none. Android's `hal_camera.te` has
  `neverallow hal_camera_server { domain ... }:{ tcp_socket udp_socket rawip_socket } *;`
- *Files:* on the Pixel 9 family it may create files in two folders, `/data/vendor/camera` and
  `/mnt/vendor/persist/camera`. The 10a has the same Tensor G4 chip, but Google hasn't published the 10a's rules.
- *A gap:* it can still talk to some other system programs, such as the ones for statistics, the AI processor and video
  encoding. The rules close the direct routes, not every route.

**What the app can see.** Storage growth per app, if the owner allows usage access, plus one approximate total for Android
itself, which includes the camera process. It counts packets other apps try to send, if the network block is allowed. It
can't see file names or open anyone else's folders.

**What a PC can see.** With USB debugging on, Android's tracer records each ordinary file write and which program made it,
with no root. `tools/watch_camera.py` does this and totals it by program. It misses memory-mapped writes. Its parsing is
tested on sample output, and the script itself has never been run against a phone.

**What can be stopped.** Network, yes: the kernel rule, plus radios off. Storage writes by other programs, no.

**What can be undone.** An app's whole storage can be cleared, by hand from the report or automatically in Device Owner mode
with `clearApplicationUserData`. A single hidden file can't be, and the system's own folders are out of reach without root.
A factory reset clears `/data`. As far as we know it doesn't clear `/mnt/vendor/persist`.

**Check the rules on the owner's phone** (this closes the "not published" gap above). With `sesearch` from SETools:

    adb pull /sys/fs/selinux/policy
    sesearch --allow -s hal_camera_default -c tcp_socket policy        # expect nothing
    sesearch --allow -s hal_camera_default -c udp_socket policy        # expect nothing
    sesearch --allow -s hal_camera_default -c file -p create policy    # every kind of file it may create

## First run on the phone

Use throwaway photos. Go in this order, because later steps need the earlier ones. Use a debug build
(`./gradlew installDebug`) to find problems, since release builds hide crashes, then repeat the important ones on release.

1. **It opens.** The list of checks shows, and nothing sits under the status bar.
2. **The checks tell the truth.** Toggle each radio and watch its row change. Restart in airplane mode, then see whether
   "Fresh restart" passes. The limit is 2,000 bytes (`Radios.NOTHING_MUCH`). If housekeeping traffic goes over it, find the
   interface responsible before raising the limit.
3. **Creating a vault.** The final report should say the key is in the separate security chip.
4. **Unlock time.** Aim for 0.5 to 2 seconds. If it's far off, change `Cost.DEFAULT` before the owner has a real vault. The
   cost is saved in each vault and there's no way to raise it later yet.
5. **Camera.** Preview is upright and not stretched, and photos are the right way up in every phone position, front and
   back. Try fast repeated taps, flipping mid-shot, and leaving mid-shot.
6. **Photos.** Zoom, drag, delete, and a vault with 100 or more photos.
7. **Notes.** Typing speed, moving the cursor by tapping, long notes, and that the system keyboard never appears. Press Home
   in the middle of a sentence and check that the text is there after unlocking.
8. **Locking.** Home, screen off, two idle minutes, and switching on Wi-Fi each lock it. Pulling down the notification
   shade covers it.
9. **Screenshots.** `adb exec-out screencap -p > shot.png` must not show the contents, and the app must not be in Recents.
10. **Network block.** Android asks once to allow a VPN. Check that our own VPN doesn't trip the "a network is connected"
    check, that the VPN icon disappears after locking, and that the report names the apps that tried.
11. **Storage watch.** Open the vault, take nothing, and read the report to learn what's normal. `Growth.worthALook` flags
    50 KB and up, which is a guess.
12. **What's on disk.** On a debug build, `adb shell run-as app.coldshutter ls -la no_backup/vault` should list one file
    called `vault` and others with 32-character random names. None should contain readable text or start with `ff d8 ff`.
13. **The camera process.** Run `python3 tools/watch_camera.py --idle`, then again while taking photos, and compare.

## Known weak spots

- Memory can't be wiped for certain. Android copies things around, and note text lives in a normal text box while it's
  being edited. The restart afterwards is the real answer.
- Deletion depends on the old chip key's record being gone. The chip hands Android an encrypted record of each key to keep,
  so someone who recovered an old record from flash, got past Android's own storage encryption, and had both the phone and
  the passphrase could open an old index.
- Locking waits up to three seconds for a photo that is still being saved.
- The traffic count and radio checks come from Android. A compromised system could lie to them.
- Android records that the app and the camera were used, and when. No app can erase that.
- No way to change the passphrase, and no backup. Losing the phone or the passphrase loses everything.

## Public holes this was built around

| Hole | What the app does | Source |
|---|---|---|
| Overwritten files survive in flash storage | Never writes an original | [USENIX FAST 2011](https://static.usenix.org/event/fast11/tech/full_papers/Wei.pdf) |
| Police tools pull data from locked stock Pixels (6 to 9 on a leaked 2025 chart) | Own passphrase, and keys leave memory on lock | [Overview](https://maxintel.org/cellebrite-phone-forensics.html), [Android Authority](https://www.androidauthority.com/cellebrite-leak-google-pixel-grapheneos-security-3611794/) |
| Google's older Titan M chip was broken into in 2022 | Chip key isn't enough alone | [Quarkslab](https://blog.quarkslab.com/attacking-titan-m-with-only-one-byte.html) |
| Pixnapping reads other apps' screens despite screenshot blocking | Covers itself on losing focus | [Guardsquare](https://www.guardsquare.com/blog/mititgate-pixnapping-attack-risks), [CMU](https://cylab.cmu.edu/news/2025/10/13-pixnapping.html) |
| Android's VPN block leaks, and privileged apps skip it | Airplane mode required | [Google's tracker](https://issuetracker.google.com/issues/366932318), [2026 leak](https://www.androidauthority.com/grapheneos-fixed-android-vpn-flaw-3664926/) |
| Pixels taken over with no tap, through audio messages | Restart with radios off first | [Project Zero, part 1](https://projectzero.google/2026/01/pixel-0-click-part-1.html), [part 3](https://projectzero.google/2026/01/pixel-0-click-part-3.html) |
| Modem attacks needing only a phone number | Same | [Project Zero, 2023](https://projectzero.google/2023/03/multiple-internet-to-baseband-remote-rce.html) |
| Pixel's screenshot editor left cropped parts in the file | No outside editing. Cropping isn't built yet | [Kaspersky](https://kaspersky.com/blog/windows-11-google-pixel-image-editing-bug/47650) |
| Apps can't stop other apps since Android 14 | Doesn't rely on it | [Android docs](https://developer.android.com/about/versions/14/behavior-changes-all) |
| Play Protect can send sideloaded apps to Google | Nothing in the app is secret | [Google](https://support.google.com/android/answer/2812853) |

## After it works

In rough order. Check with the owner before starting any of them.

1. **Pin the downloads.** `./gradlew --write-verification-metadata sha256 test assembleRelease`, then commit
   `gradle/verification-metadata.xml`.
2. **Phone settings for the owner.** After installing, turn on Android's Advanced Protection mode, which switches on memory
   tagging against the no-tap attacks above. It blocks sideloading, so updates need it off for a moment
   ([Google](https://support.google.com/android/answer/16339980)). Turn USB debugging off.
3. **Changing the passphrase**, which also allows a higher unlock cost later.
4. **Cropping inside the app**, always re-encoding from pixels.
5. **Device Owner mode**, the strongest control Android gives an app without root. It needs an admin receiver in the app,
   every account removed from the phone first, then `adb shell dpm set-device-owner app.coldshutter/.AdminReceiver`. While
   the vault is open it could:
   - hide or suspend other apps (`setApplicationHidden`, `setPackagesSuspended`)
   - lock the phone to this app (`setLockTaskPackages`)
   - force the dead-end VPN (`setAlwaysOnVpnPackage` with lockdown)
   - cut USB data (`setUsbDataSignalingEnabled`)
   - turn off screen capture and other accessibility apps everywhere (`setScreenCaptureDisabled`,
     `setPermittedAccessibilityServices`)
   - turn on memory tagging (`setMtePolicy`)
   - restart the phone when finished (`reboot`)
   - clear an app that stored too much (`clearApplicationUserData`)

   All of these exist in Android 16's published API. None has been tried here. Everything must be undone on lock and after a
   crash, or the owner is left with a crippled phone. Hiding Play services may sign out Google accounts, so test that on a
   spare phone. [Android docs](https://developer.android.com/reference/android/app/admin/DevicePolicyManager),
   [OwnDroid](https://github.com/BinTianqi/OwnDroid) is an open-source example.

Rooting isn't on the list. It weakens the startup check that the system hasn't been changed, and the restarts depend on it.

Installing over USB with `adb` is exempt from the developer ID checks Google starts rolling out worldwide in January 2027
([summary](https://blog.ostorlab.co/android-requires-developer-verification-starting-from-2026.html)).

## Where the system facts came from

Read directly from source on 29 December 2026:

- Camera network rule: [platform_system_sepolicy](https://github.com/GrapheneOS/platform_system_sepolicy), branch `17-qpr2`,
  `private/hal_camera.te`
- Camera file rules: [device_google_zumapro-sepolicy](https://github.com/GrapheneOS/device_google_zumapro-sepolicy), branch
  `16-qpr1`, `vendor/hal_camera_default.te` and `vendor/file_contexts`. Every change to the first file is by a Google
  engineer. The `/data/vendor/camera` path is in
  [device_google_gs-common](https://github.com/GrapheneOS/device_google_gs-common), `camera/sepolicy/vendor/file_contexts`
- Tracing without root: [android_frameworks_native](https://github.com/LineageOS/android_frameworks_native), branch
  `lineage-23.0`, `cmds/atrace/atrace.rc` and `atrace.cpp`, plus `private/genfs_contexts` and `private/shell.te` in the first
  repository
- Pulling the live rules with `adb`: `private/adbd.te` in the first repository
- Traffic since restart covers every interface: [android_packages_modules_Connectivity](https://github.com/LineageOS/android_packages_modules_Connectivity),
  branch `lineage-23.0`, `service-t/native/libs/libnetworkstats/BpfNetworkStats.cpp`
