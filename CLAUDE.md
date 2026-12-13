# CLAUDE.md

Notes for agents. Plan and progress: `~/Vault/projects/landrop/2026-10-31-landrop-plan.md`.
Project note: `~/Vault/projects/landrop/landrop.md`. Build conventions copied from `~/Code/mediastream-kmp`.

## Build and run

- `export JAVA_HOME=~/.local/share/JetBrains/Toolbox/apps/android-studio/jbr` before `./gradlew`.
- Run the desktop with scratch data, never the real identity:
  `XDG_DATA_HOME=<scratch>/appdata ./gradlew :desktopApp:run`; kill with `pkill -f "dev.emili.landrop.[M]ainKt"`.
- Emulator reaches the host at `10.0.2.2:47820`.
- Real phone: install `assembleRelease`, not debug.

## Rules

- **TLS only.** The server has no plain-HTTP connector. Clients must use `pinnedHttpClient(fingerprint)`
  (`core/src/jvmCommonMain/.../net/PinnedTls.kt`); never add a trust-all fallback.
- `identity.p12` is created on first run and replaced only by `Identity.rotate`, which only the user starts (settings or
  `--rotate-identity`): phones pin it, so it unpairs them. Never rotate automatically. New identities are EC P-256 + SHA-256.
- Never log pairing codes, tokens, text/link contents or query strings (Kermit and the audit log).
- `jvmCommonMain` is a custom source set shared by `desktopMain` and `androidMain` for JVM-only code.
- Tray = our own StatusNotifierItem + dbusmenu over dbus-java (`desktopApp/.../dbus/`). AWT `Tray` is not
  used (GNOME only shows it through a legacy XEmbed bridge). The watcher disappears on the lock screen
  (GNOME disables extensions there); we re-register on `NameOwnerChanged`. dbus-java needs generic
  `Tuple` types (`Pair2<A, B>`) for multi-value returns and `@JvmField` + `@Position` on struct fields.
- jlinked runtime modules come from `./gradlew :desktopApp:suggestRuntimeModules`; dbus SASL needs
  `jdk.security.auth`. Test the packaged app (`createReleaseDistributable`, then
  `desktopApp/build/compose/binaries/main-release/app/landrop/bin/landrop`), not only `run`.
- Stop a test instance with `pkill -x landrop` (packaged) or `pkill -f "dev.emili.landrop.[M]ainKt"` (gradle run).
  Never `pkill -f` a pattern that also appears in your own shell command.
- Drive a running desktop from scripts: `landrop --send`, `--send-file`, `--pair-link` (D-Bus).
- Android: POST_NOTIFICATIONS checks must be guarded with SDK >= 33. Keep `mipmap-anydpi-v26`
  (AAPT rejects the adaptive icon in plain `mipmap-anydpi` despite lint's ObsoleteSdkInt hint).
- Emulator: ask first. gnome-shell crashed twice with an emulator window open (see vault pending.md).
- Network calls from UI must be in `withContext(Dispatchers.IO)`.
- Android 17 (API 37) local network protection: LAN connections need the runtime permission
  `ACCESS_LOCAL_NETWORK` (Nearby devices group). Without it sockets fail even though `adb shell nc` works.
  `Permissions.kt` requests it; the worker skips syncing without it.
- QR scanning uses the Google code scanner (Play services, no CAMERA permission). R8: ML Kit/Firebase registrars are built by reflection; keep their constructors
  (`androidApp/proguard-rules.pro`). Retrace phone crashes with
  `~/Android/Sdk/cmdline-tools/*/bin/retrace androidApp/build/outputs/mapping/release/mapping.txt <log>`.

## UI / Material 3 Expressive
- `material3` is pinned to the **alpha** `1.12.0-alpha03` on purpose: stable 1.9.0 has no Expressive APIs
  (MaterialExpressiveTheme, MotionScheme.expressive, LoadingIndicator, wavy progress, MaterialShapes, IconButton shapes).
  Move to the first stable release that has them. Opt-in `ExperimentalMaterial3ExpressiveApi` is set in every module.
- Design language: segmented list grouped by day (24dp outer / 6dp inner corners), kind badges in MaterialShapes
  (text = Cookie9Sided, link = Clover4Leaf, file = Square), pill composer, Delivered/Waiting labels.
- Phone UI lives in `ui/.../ui/phone/` (`PhoneScreen`), the desktop window in `ui/.../ui/desktop/DesktopScreen` (built from the phone's
  components, minus drawer and pull to sync; keeps the ⋮ item menu, Enter sends, Ctrl+F, max 720dp wide); both share `HistoryList`.
  `EdgeToEdgeScreen` must not use `BoxWithConstraints` (subcomposition: `LaunchedEffect` focus requests would run before the fields exist). `EdgeToEdgeScreen`
  replaces Scaffold there: it draws the scrims, blocks taps under the bars and must set `LocalContentColor` (text is black in dark theme otherwise).
- The status pill is the only sync feedback on the phone (no toast for pull / pill / drawer syncs). Pinned statuses (identity changed, unauthorized)
  never collapse: they need the user.
- Check UI without a device: render `PhoneScreen` / `DesktopScreen` in an `ImageComposeScene` from a throwaway desktopApp test, light and dark, empty and full.
  Desktop keyboard behaviour is covered by `DesktopScreenTest` (Compose UI test); the `LANDROP_SHOT_DIR` key injector only works while the window has OS focus.

## Network exposure
- The desktop has a public IPv6 address and the server listens on all interfaces: `LocalOnly.kt` refuses
  every client that isn't loopback / private IPv4 / link-local / ULA / the machine's own IPv6 /64. Never remove it.
- Data dir is forced to 700 (files 600); the Android app opts out of backup and device transfer.
- `ConnectionGuard` applies the same check to accepted sockets, before TLS; `LocalOnly` stays as a second layer.
- TLS 1.3 only, HTTP/2 off. `BodyLimits` caps every request body: a new route with a body needs an entry there.
- Answers that leave a request body unread must use `refuse()`: Ktor keeps the connection open otherwise and the sender hangs.

## Audit log
- `<data dir>/audit/audit-YYYY-MM.jsonl` (`AuditLog.kt`), read with `landrop --audit`. New security-relevant actions need an event.
- Network-triggered events go in `FAILURES` or `TRAFFIC` so they're rate-limited. Print entries only through `printable()`.
- Test the packaged app with `LANDROP_PROFILE`, scratch `XDG_DATA_HOME`, and `JAVA_TOOL_OPTIONS=-Duser.home=<scratch>` (it writes a Nautilus script).
  Run `createReleaseDistributable` first: `packageReleaseRpm` does not refresh `binaries/main-release/app`.

## Wake ping (FCM)
- Desktop → phone only: `WakePing` decides when, `FcmSender` sends an empty message (`data: {t: sync}`). Never put item data in it, and never act
  on its content on the phone: it only triggers `Sync.now`. `FcmSender` is the only code that talks to the internet (normal CA checks, fixed hosts).
- `fcm-key.json` (service account, FCM role only) lives in the desktop data dir; no key = feature off. Firebase ids for the APK are `fcm.*` in
  `local.properties`. Neither goes in git or logs, and neither do push tokens, access tokens or Google's response bodies.
- The phone only gets a Google token when a paired desktop's `/ping` says `needsPushToken`; `peers.push_token` is cleared by re-pairing.
- A collapsed `/wait` can outlive the app by 25 s, so a "connected" phone is pinged after 8 s if it hasn't called `/outbox`.

## Packaged launcher
- jpackage's launcher segfaults in `setenv` when new pipes are 8 KB (user over `fs.pipe-user-pages-soft`, e.g. a Proton game with hundreds of
  wineserver pipes): it passes ~12 KB of config through one. Not our code; run the runtime's classes with a matching JDK's `java` to test meanwhile.
