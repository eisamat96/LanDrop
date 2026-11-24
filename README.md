# LanDrop

Send text, links and files between my Android phone and my Linux desktop over the home Wi-Fi.
Items never leave the LAN; no always-on service on the phone. Optional: an empty wake ping through FCM.

- **Desktop** (Compose Desktop, tray app): HTTPS-only server on port 47820 with an outbox. Drag and drop
  files onto the window, type text, or "Send clipboard" from the tray. Received files go to
  `~/Downloads/LanDrop` (XDG download dir). Notifications on arrival.
- **Phone**: a client that only pulls. Syncs on app open, after sharing, from the Quick Settings
  tile "LanDrop sync", when the desktop pings it (FCM, optional), and via WorkManager every ~15 min on Wi-Fi. Share sheet target for any
  text/file. Received files go to `Download/LanDrop`.
- **Pastebin history** on both sides; every item has a UUID, so retries never duplicate.
- **Security**: the desktop's self-signed cert is pinned by SHA-256 (from the pairing QR); each phone
  gets a random bearer token (stored hashed on the desktop). Pairing codes are single use, 5 min.
- **Discovery**: last known address → mDNS `_landrop._tcp` (TXT `fp` = fingerprint) → QR addresses.

## Modules

`core` (protocol, Room schema, pinned TLS client, `SyncEngine`) · `ui` (shared Compose history screen) ·
`desktopApp` (Netty server, D-Bus tray/notifications/single instance, CLI) · `androidApp`.

## Build

```bash
export JAVA_HOME=~/.local/share/JetBrains/Toolbox/apps/android-studio/jbr
./gradlew check                              # unit + end-to-end tests, Android lint
./gradlew :desktopApp:run                    # dev run (--args="--hidden" to start in the tray)
./gradlew :desktopApp:packageReleaseRpm      # → desktopApp/build/compose/binaries/main-release/rpm/
./gradlew :androidApp:assembleRelease        # R8 minify + shrinkResources, signed with the debug key
```


## Desktop CLI

Talks to the running instance over D-Bus (`dev.emili.LanDrop`):

```bash
landrop --send "some text"        # or: echo text | landrop --send
landrop --send-file a.pdf b.jpg
landrop --pair-link               # one-time landrop://pair link (paste on the phone if it can't scan)
```

Launching `landrop` again just shows the window. "Start at login" is in Devices and settings
(writes `~/.config/autostart/landrop.desktop` with `--hidden`).

## Data

`$XDG_DATA_HOME/landrop/`: `identity.p12` (TLS identity; paired phones pin it, don't delete) and
`landrop.db`. Overrides: `LANDROP_PORT`, `LANDROP_INBOX`.

## Quick sharing
- **Desktop:** right-click files/folders in Files → Scripts → **Send to phone** (installed automatically by the RPM app);
  **Super+Shift+V** sends the clipboard (GNOME custom shortcut running `landrop --send-clipboard`);
  drag files, folders, text or links onto the window. Folders are sent as `<name>.zip`.
- **Phone:** the paired desktop appears in the top row of the share sheet ("Send to …");
  the attach button offers Files or a Folder (zipped).
