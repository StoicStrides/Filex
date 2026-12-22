# Filex

Bump the tops of two Android phones together to send photos, videos and documents.
No ads, no account, no internet. Needs Android 13 or newer with Google Play services.

## Install

On both phones, open [the latest release](../../releases/latest), download `Filex.apk` and open it.
Android asks once whether to allow installs from your browser.

## Use

1. Open Filex on both phones. The first time, check that both show the same code and tap **Yes**.
2. Choose files, or share them to Filex from any other app.
3. Bump the top edges together.

Photos go to `Pictures/Filex`, videos to `Movies/Filex` and everything else to `Download/Filex`.
Turn Wi-Fi on for speed; it doesn't have to be connected to anything.

## How it works

- `NearbyLink` finds the other phone and keeps an encrypted connection open, using Google's
  Nearby Connections (Bluetooth to find it, direct Wi-Fi to send).
- `BumpDetector` spots the jolt in the motion sensor. `BumpMatcher` checks that both phones felt it
  within 0.3 seconds, allowing for their clocks being different.
- `Session` checks that the other phone is the one you paired with, then sends the files.

Every push to `main` is tested, built and published as a release by GitHub Actions.

## Signing

Without a signing key each build gets a throwaway one, and you have to uninstall Filex before
installing a newer build. To avoid that, add the repository secrets `FILEX_KEYSTORE_BASE64` (a keystore
with a key called `filex`) and `FILEX_KEYSTORE_PASSWORD`.
