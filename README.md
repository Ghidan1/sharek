# شارِك Sharek

Offline file sharing for Android — phone-to-phone and phone-to-laptop, no internet, no accounts, no ads.

- **Phone ↔ phone:** one side taps Send/Receive, the other taps Connect and scans the QR in-app.
- **Phone ↔ laptop (Windows/Mac/Linux):** the phone hosts a local page; the laptop scans the QR or opens the address in any browser. Nothing to install on the laptop.
- Confirm-before-receive always; files save to `Downloads/Sharek` via MediaStore (no broad storage permission).
- Each session has a secret code in the QR; both devices must share Wi-Fi or the phone hotspot.
- Arabic RTL + English, dark navy/green.

Kotlin + Jetpack Compose. Embedded dependency-free HTTP server with streaming upload/download and Range support. Package `com.ahmed.sharek`.
