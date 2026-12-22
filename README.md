# Filex

Bump the tops of two Android phones together to send photos, videos and documents.
No ads, no account, no internet, no telemetry. Needs Android 13 or newer.

## Install

On both phones, open [the latest release](../../releases/latest), download `Filex.apk` and open it.
Android asks once whether to allow installs from your browser.

## Use

1. Open Filex on both phones. The first time, check that both show the same code and tap **Yes**.
2. Choose files, or share them to Filex from any other app.
3. Bump the top edges together.

Photos go to `Pictures/Filex`, videos to `Movies/Filex` and everything else to `Download/Filex`.
Turn Wi-Fi on for speed; it doesn't have to be connected to anything.

## Privacy

- Files go straight from one phone to the other. There is no server, analytics or crash reporting.
- Filex uses no Google Play services and no third-party libraries, only Android's and Kotlin's own
  open-source toolkits. The build fails if anything else gets in (`checkPrivacy` in `app/build.gradle.kts`).
- Android shows a network permission because even a direct link between two phones needs it.
  `WifiDirect.kt` is the only code that uses it, and it refuses addresses outside that link.
- Everything between the phones is encrypted. The announcement that lets them find each other is a
  random number that changes each time Filex starts.

## How it works

- `BleRadio` finds the other phone over Bluetooth and connects to it.
- `WifiDirect` then opens a private Wi-Fi network between the two, for speed. If that isn't possible,
  files go over Bluetooth, which is much slower.
- `Handshake` and `Pipe` agree on keys and encrypt (P-256 key exchange, AES-256-GCM).
- `BumpDetector` spots the jolt in the motion sensor. `BumpMatcher` checks that both phones felt it
  within 0.3 seconds, allowing for their clocks being different.
- `Session` checks that the other phone is the one you paired with, then sends the files.

Every push to `main` is tested and built by GitHub Actions. To publish a new release, open **Actions**,
choose **Build APK** and press **Run workflow**.

## Signing

Without a signing key each build gets a throwaway one, and you have to uninstall Filex before
installing a newer build. To avoid that, add the repository secrets `FILEX_KEYSTORE_BASE64` (a keystore
with a key called `filex`) and `FILEX_KEYSTORE_PASSWORD`.
