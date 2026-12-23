# Filex

Bump the tops of two Android phones together to send photos, videos and documents, or swap files with a
Windows PC. No ads, no account, no internet, no telemetry. Needs Android 13 or newer, and Windows 10 or 11.

## Install

Open the latest run under **Actions**, download **Filex-apk** and install the `Filex.apk` inside it on
both phones. Both need the same version.

## Use

1. Open Filex on both phones. The first time, check that both show the same code and tap **Yes**.
2. Choose files, or share them to Filex from any other app.
3. Bump the top edges together. The glow runs around both screens and your files fan out.
4. Swipe up. The files leave through the top of your phone and arrive through the top of the other.

Files are copied byte for byte. Photos go to `Pictures/Filex`, videos to `Movies/Filex`, music to
`Music/Filex` and everything else to `Download/Filex`. Whole folders arrive with everything in its
place. An album goes with the music, and any other folder to `Download/Filex`. After something
arrives it can be moved to another folder, and **Settings** has a place to save for each kind.

Turn Wi-Fi on for speed; it doesn't have to be connected to anything. Glow colour, thickness, haptics and theme are in **Settings**.

## With a Windows PC

1. Under **Actions**, download **Filex-Windows** and run the `Filex-Setup.msi` inside it.
2. On the phone, open **Settings** in Filex and tap **Pair a computer**. Both need the same home network.
3. Check that both show the same code.

Drop files on the window to send them to the phone, or choose files on the phone and swipe up.
They arrive in `Downloads\Filex`. Closing the window keeps Filex by the clock, so the phone can reach it.

A phone can be connected to several computers at once, and picks which one to send to.

**Without opening Filex:** in Settings on the phone, set **When Filex is closed** to **Stay connected**. On the
PC, Filex can start along with Windows.

**Copied text:** in Settings on the PC, choose **Send it to my phone**. From the phone it takes one tap,
because Android doesn't let apps read the clipboard in the background: use the **Send clipboard** tile, or
select text and choose **Send to PC**. What password managers mark as private is never sent from the PC.

## Privacy

- Files go straight from one phone to the other. There is no server, analytics or crash reporting.
- Filex uses no Google Play services and no third-party libraries, only Android's and Kotlin's own
  open-source toolkits. The build fails if anything else gets in (`gradle/privacy.gradle.kts`).
- Android shows a network permission because even a direct link between two phones needs it.
  `WifiDirect.kt` and `Lan.kt` are the only code that uses it, and they refuse addresses on the internet.
- Everything between the phones is encrypted. The announcement that lets them find each other is a
  random number that changes each time Filex starts.

- A phone only listens for a computer after you've paired one, and only on the home network.
- Copied text goes straight to the paired device, encrypted, and is never stored or logged.

## How it works

`shared` holds the engine and the look, which both apps are built from. `app` is the phone and `desktop`
is Windows.

- `BleRadio` finds the other phone over Bluetooth and connects to it.
- `WifiDirect` then opens a private Wi-Fi network between the two, for speed. Files wait a
  few seconds for it, and move over halfway if it takes longer. If it isn't possible, they go over
  Bluetooth, which is much slower.
- `Handshake` and `Pipe` agree on keys and encrypt (P-256 key exchange, AES-256-GCM).
- `BumpDetector` spots the jolt in the motion sensor. `BumpMatcher` checks that both phones felt it
  within 0.3 seconds, allowing for their clocks being different.
- `Session` checks that the other phone is the one you paired with, checks that there's room, sends the
  files, and knows which ones still need another try.
- `Glow` draws the light around the screen with a shader. `Stack` is the pile of cards, and while you
  swipe it, its position goes to the other phone so that the two screens move as one.
- `LanCaller` on the PC calls out to the home network, `LanDoor` on the phone answers, and the PC connects.
  That way round, Windows Firewall doesn't have to let anything in.
- `Hub` looks after the connections to computers. When the phone is out of sight they check on each other
  once a minute, and the phone only answers, so it can sleep in between.
- `LinkService` keeps a transfer or a connection going when you leave the app.

Every push to `main` is tested and built by GitHub Actions. To publish a new release, open **Actions**,
choose **Build Filex** and press **Run workflow**.

## Signing

Builds are signed with a key kept in the repository secrets `FILEX_KEYSTORE_BASE64` and
`FILEX_KEYSTORE_PASSWORD`, so each one installs over the last. The build checks that the right key was used.
Never put the key itself in this repository.
