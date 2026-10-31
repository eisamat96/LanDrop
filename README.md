# LanDrop

Send text, links and files between my Android phone and my Linux desktop over the home Wi-Fi.
No cloud. The desktop runs an always-on HTTPS server with an outbox; the phone pulls (Wi-Fi-only
WorkManager job, on app open, Quick Settings tile, share sheet). Both sides keep a pastebin history.

- `core/`: shared models, protocol, pinned TLS client (KMP: desktop JVM + Android)
- `ui/`: shared Compose UI
- `desktopApp/`: Ktor/Netty HTTPS server, tray, window (Compose Desktop)
- `androidApp/`: Android client

## Build

```bash
export JAVA_HOME=~/.local/share/JetBrains/Toolbox/apps/android-studio/jbr
./gradlew :desktopApp:run            # desktop (add --args="--hidden" to start in the tray)
./gradlew :androidApp:assembleRelease
./gradlew check                      # tests
```

Data: `$XDG_DATA_HOME/landrop/` (TLS identity `identity.p12`, its fingerprint is what phones pin).
Port 47820 (override with `LANDROP_PORT`).
