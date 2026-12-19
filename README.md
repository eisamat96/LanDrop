# LanDrop

[![CI](https://github.com/eisamat96/LanDrop/actions/workflows/ci.yml/badge.svg)](https://github.com/eisamat96/LanDrop/actions/workflows/ci.yml)

Send text, links and files between an Android phone and a Linux desktop over your home network.
No cloud, no account: items go straight from one device to the other and never leave the LAN.

<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/screenshots/desktop-dark.png">
    <img src="docs/screenshots/desktop-light.png" alt="LanDrop desktop window: history grouped by day, a file being sent" width="560">
  </picture>
  &nbsp;
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/screenshots/phone-dark.png">
    <img src="docs/screenshots/phone-light.png" alt="LanDrop phone app: the same history" width="240">
  </picture>
</p>

- **Desktop** (tray app): drag files, folders, text or links onto the window, type a message, or send the
  clipboard from the tray or a keyboard shortcut. Received files go to `~/Downloads/LanDrop`.
- **Phone**: share anything to LanDrop from the share sheet (the paired desktop shows up as a direct-share
  target), or open the app. Received files go to `Download/LanDrop`.
- **History** on both sides, like a private pastebin: every item stays listed with copy, open and share actions.
  Optional auto-clean after 30 days.
- **No always-on service on the phone.** It syncs when you open the app or share something, from the
  Quick Settings tile, every ~15 min on Wi-Fi (WorkManager), and, if you set it up, when the desktop sends
  an empty wake ping (see [Wake ping](#optional-wake-ping-fcm)).

Status: a personal project that I use every day. Linux (tested on Fedora + GNOME) and Android 10+ only.
No prebuilt releases: build it yourself, as shown below. Built with Claude Code: I designed it, reviewed every
change and use it daily.

**One phone per desktop.** LanDrop is designed for a single paired phone. You can pair more than one, but they
share one outbox: whichever phone syncs first receives the pending items and marks them delivered for all.
Support for several phones is planned for later.

## How it works

The desktop runs an HTTPS server (port 47820) with an outbox; the phone is a client that only pulls.
Pairing is a QR code shown by the desktop (or a one-time `landrop://pair` link). After that the phone finds
the desktop by its last known address, then mDNS (`_landrop._tcp`), then the addresses in the QR.

Modules: `core` (protocol, Room database, pinned TLS client, sync engine) · `ui` (shared Compose screens) ·
`desktopApp` (Ktor/Netty server, D-Bus tray, notifications, CLI) · `androidApp`.

## Security model

LanDrop assumes your LAN is not fully trusted.

- **TLS 1.3 only, with certificate pinning.** The desktop creates a self-signed EC P-256 identity on first run.
  The pairing QR carries its SHA-256 fingerprint, and the phone accepts no other certificate. There is no
  plain-HTTP fallback.
- **Per-phone tokens.** Each paired phone gets a random bearer token; the desktop stores only its hash.
  Pairing codes are single use and expire after 5 minutes. Phones can be unpaired from either side.
- **LAN only.** The server refuses every connection that isn't loopback, private IPv4, link-local, IPv6 ULA
  or your own IPv6 /64, before the TLS handshake. Desktops with a public IPv6 address are not reachable
  from the internet even without a firewall. "Local" still means anyone on the same network: on public Wi-Fi
  (a café, a hotel) other people can reach the server. They can't pair without the code shown on your screen,
  or read anything without a phone's token, but on untrusted networks it's best to quit the app or block port 47820.
- **Limits.** Every request body has a size cap; network-triggered audit entries are rate-limited.
- **Audit log.** Pairings, transfers and refusals are written to `<data dir>/audit/` (no contents, no tokens).
  Read it with `landrop --audit`.
- **Private storage.** The desktop data directory is mode 700 (files 600). The Android app opts out of cloud
  backup and device transfer.
- **Identity rotation** only happens when you ask for it (settings or `landrop --rotate-identity`); it unpairs
  every phone.

## Build

Requirements: JDK 17 or newer to run Gradle, and the Android SDK (platform 37) for the phone app
(set `ANDROID_HOME` or `sdk.dir` in `local.properties`). Packaging the desktop needs a full JDK 25 with
`jpackage`; Gradle downloads Temurin 25 by itself the first time.

```bash
./gradlew check                                  # unit + end-to-end tests, Android lint
./gradlew :desktopApp:run                        # run the desktop from source (--args="--hidden" starts in the tray)
./gradlew :desktopApp:createReleaseDistributable # self-contained app in desktopApp/build/compose/binaries/main-release/app/landrop/
./gradlew :desktopApp:packageReleaseRpm          # RPM in desktopApp/build/compose/binaries/main-release/rpm/
./gradlew :androidApp:assembleRelease            # APK in androidApp/build/outputs/apk/release/
```

The release APK is minified and signed with your local debug key, so install it with
`adb install androidApp/build/outputs/apk/release/androidApp-release.apk`.

### Firewall

The phone connects to the desktop on **TCP 47820**, and discovery uses mDNS (**UDP 5353**). On Fedora:

```bash
sudo firewall-cmd --permanent --add-port=47820/tcp
sudo firewall-cmd --permanent --add-service=mdns
sudo firewall-cmd --reload
```

## Pair

1. Start the desktop app and click the QR button in the window (or **Pair a phone…** in the tray menu).
2. In the phone app, scan the QR code. If the phone can't scan, run `landrop --pair-link` on the desktop and
   open the link on the phone.
3. On Android 17+, allow **Nearby devices** when asked: Android blocks local-network connections without it.

## Desktop CLI

Talks to the running instance over D-Bus (`dev.emili.LanDrop`):

```bash
landrop --send "some text"        # or: echo text | landrop --send
landrop --send-file a.pdf folder/ # folders are sent as <name>.zip
landrop --send-clipboard          # text, link or copied files; bind it to a keyboard shortcut
landrop --pair-link               # one-time landrop://pair link
landrop --audit                   # read the audit log
```

Launching `landrop` again just shows the window. **Start at login** is in Devices and settings.

### Quick sharing on GNOME

- **Files:** the installed app adds a Nautilus script, so right-click files or folders → **Scripts → Send to phone**.
- **Clipboard shortcut:** Settings → Keyboard → Custom Shortcuts, command `landrop --send-clipboard`
  (for example on Super+Shift+V).

## Data

`$XDG_DATA_HOME/landrop/` (usually `~/.local/share/landrop/`):

| File | What |
|---|---|
| `identity.p12` | TLS identity. Paired phones pin it: deleting it unpairs them. |
| `landrop.db` | History, outbox and paired phones. |
| `audit/` | Monthly audit log files. |
| `fcm-key.json` | Optional, for the wake ping. |

Environment overrides: `LANDROP_PORT`, `LANDROP_INBOX` (where received files go).

## Optional: wake ping (FCM)

Without it, items sent from the desktop reach the phone the next time it syncs: when you open the app,
use the tile or share something, or within ~15 minutes on Wi-Fi. With it, the desktop sends an empty
Firebase Cloud Messaging message and the phone syncs within a few seconds. The message carries no data,
and the phone never acts on its content: it only triggers a normal sync over the LAN.

The feature is off unless you set up your own Firebase project:

1. Create a Firebase project and add an Android app with the package name `dev.emili.landrop`.
2. Copy its ids into `local.properties` in the repo (never committed):
   ```properties
   fcm.appId=1:…:android:…
   fcm.apiKey=AIza…
   fcm.projectId=your-project
   fcm.senderId=…
   ```
   Then rebuild and reinstall the APK.
3. In Google Cloud (same project), create a service account with only the **Firebase Cloud Messaging API Admin**
   role, create a JSON key for it, and save it on the desktop as `~/.local/share/landrop/fcm-key.json` (`chmod 600`).
   Restart the desktop app.

The APK's ids and the desktop key must come from the same project. Optionally, restrict the API key in Google
Cloud to Android apps with your package name and signing certificate.

## Windows and macOS

Not supported yet. The core, the server and the UI are cross-platform, but the tray, notifications,
single instance and CLI use D-Bus, and file permissions, paths and autostart are Linux-specific.
Contributions are welcome.

## Security

To report a vulnerability, see [SECURITY.md](SECURITY.md).

## License

[MIT](LICENSE)
