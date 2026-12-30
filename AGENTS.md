# For coding agents

Read `HANDOFF.md` before changing anything. It has the goals, the decisions and their reasons, and what still needs
testing on a phone.

Rules that always hold:

- Never add the INTERNET permission, or a library that uses the network, logs, or belongs to Google Play services.
- Only `core/Vault.kt` writes files, and it only writes sealed bytes.
- Only `core/Crypto.kt` touches ciphers. Published standards only, and the published test values must keep passing.
- Never put anything from a photo, note or passphrase into a log, an exception message or a toast.
- All typing goes through `ui/Keypad.kt`, never the system keyboard.
- Once anyone has a real vault, don't change the file format without a new version number and a way to read the old one.
- Run `./gradlew test` before saying something works, and say plainly what hasn't been tried on a phone.
