# ColdShutter

A camera and notebook for Android that only opens while the phone is offline. Photos and notes are encrypted in
memory before anything reaches storage, and the keys need both your passphrase and this phone's security chip.

**Status: 0.1, never run on a real phone yet.** The encryption, vault and helper code is covered by 25 tests. The app has
been built and used on emulators: an Android 15 phone and an Android 16 tablet. A real camera, security chip and radios
haven't been tried, and neither have Android 14 or 17. Try it with throwaway photos first.

It is meant for any phone or tablet with a camera on Android 14 or later.

## What it does

- Refuses to open unless airplane mode is on, Wi-Fi and Bluetooth are off, and the phone hasn't been online since it
  last restarted. Locks the moment any of that changes.
- Takes photos straight into memory. There is never an unencrypted file to delete.
- Notes are typed on the app's own keyboard, with no clipboard, spell checker, autofill or suggestions.
- Blocks screenshots, and covers the screen whenever another window is in front. Locks when you leave the app or after
  two minutes without a touch.
- Deleting something, or editing a note, throws away the old keys, so leftovers in flash storage don't open.
- Has no internet permission. An optional dead-end VPN throws away and counts what other apps try to send meanwhile.
- With usage access allowed, reports which apps stored more data while the vault was open.
- Uses one library, [Bouncy Castle](https://www.bouncycastle.org), for ChaCha20-Poly1305, Argon2id and HKDF.

## What it can't do

- Protect you from Android itself. The system handles each photo before this app gets it and again when it is shown.
- Undo what other programs store. The report can take you to an app's settings to clear its storage, but no app may
  open the system's own folders. Only a factory reset clears `/data`.
- Wipe memory for certain. It overwrites what it can, but Android may have made copies. Restarting the phone does it.
- Hide that it was used. Android records when this app and the camera ran.
- Promise deletion against everyone. Someone with this phone and your passphrase, who also dug the old chip key's record
  out of flash storage and got past Android's own encryption, could open what you deleted.
- Recover anything. Lose the passphrase or the phone, or uninstall the app, and the vault is gone.

## Build and install

You need [Android Studio](https://developer.android.com/studio), or JDK 17 and Google's command-line tools, and a phone
on Android 14 or later with USB debugging on.

1. **Make your own signing key first.** Changing keys later means uninstalling, which destroys the vault.

       keytool -genkeypair -keystore coldshutter.jks -alias coldshutter -keyalg RSA -keysize 4096 -validity 10000

   Then create `signing.properties` next to this file. Git ignores both files.

       storeFile=coldshutter.jks
       storePassword=...
       keyAlias=coldshutter
       keyPassword=...

2. Run the tests: `./gradlew test`
3. Install: `./gradlew installRelease`. Don't keep real photos in a debug build, because anyone with a USB cable can
   look inside one.
4. Turn USB debugging off again.

To make sure a library can't change under you, run `./gradlew --write-verification-metadata sha256 test assembleRelease`
once and commit `gradle/verification-metadata.xml`. After that a build fails if any download differs.

## Using it

1. Turn on airplane mode, check that Wi-Fi and Bluetooth are off, and restart the phone.
2. Open the app and go down the list. Storage watch and network block each need allowing once.
3. Unlock, use it, tap Finish, and read the report.
4. Restart again before you turn the radios back on.

## Google's camera code

Google's Camera app isn't involved. This app asks Android's camera service, which is open source, and that asks a closed
Google process that runs the sensor. Android's security rules, enforced by the kernel, limit that process:

- **Network: none.** `hal_camera.te` in Android's source says
  `neverallow hal_camera_server { domain ... }:{ tcp_socket udp_socket rawip_socket } *;`
- **Files: two folders.** Google's published rules for the Pixel 9 family let it create files in `/data/vendor/camera`
  and `/mnt/vendor/persist/camera`. The Pixel 10a has the same Tensor G4 chip, but Google hasn't published its rules.

It can still pass data to a few other system programs, so this closes the direct routes and not every one.

**Check the rules on your own phone.** With `sesearch` from [SETools](https://github.com/SELinuxProject/setools):

    adb pull /sys/fs/selinux/policy
    sesearch --allow -s hal_camera_default -c tcp_socket policy
    sesearch --allow -s hal_camera_default -c udp_socket policy
    sesearch --allow -s hal_camera_default -c file -p create policy

The first two should print nothing. The third lists every kind of file it may create.

**Watch it work.** `tools/watch_camera.py` uses Android's built-in tracer over USB to show how much every program wrote
to storage while you took a photo. Run it with `--idle` first to see what's normal.

## File format

Everything is in the app's private `no_backup/vault` folder. Numbers are big-endian.

`vault` is a 128-byte header followed by the sealed index:

| Bytes | Content |
|---|---|
| 8 | `COLDSH01` |
| 12 | Argon2id memory in KiB, passes, lanes |
| 32 | Salt |
| 16 | Name of the key in the security chip |
| 60 | Master key, sealed with the wrapping key. Bound to the 68 bytes above |

"Sealed" means ChaCha20-Poly1305 with a random 12-byte nonce in front and a 16-byte tag behind.

    stretched    = Argon2id(passphrase, salt)
    from chip    = HMAC-SHA256(chip key, "coldshutter chip 1" + stretched)
    wrapping key = HKDF-SHA256(stretched + from chip, salt, "coldshutter wrapping key 1")

The index is sealed with the master key and bound to the header. It lists every item with its date, a random 32-byte
key, and a note's first line. Every other file is one photo, thumbnail or note, sealed with its own key and bound to its
own random name (`coldshutter file 1 ` followed by the name). File dates are set to zero.

Before sealing, the index, photos, thumbnails and notes get their length in 8 bytes in front and zeros behind, up to a
multiple of 1 MiB for photos, 16 KiB for the index and 64 KiB for the rest.

The index itself is a version byte (1) and a 4-byte count, then for each item: 1 byte for photo (0) or note (1), the file's
16-byte name and 32-byte key, 1 byte saying whether there's a thumbnail, the thumbnail's name and key if so, the date as
8 bytes of milliseconds, and the title with a 2-byte length.

Deleting an item makes a new chip key and a new master key, writes a new index, and deletes the old chip key.

## License

GPL-3.0, in `LICENSE`. The word list in `app/src/main/resources/words.txt` is the
[EFF long word list](https://www.eff.org/dice), CC BY 3.0 US. Bouncy Castle has its own MIT-style license.
