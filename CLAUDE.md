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
- Never regenerate or delete `identity.p12` in code paths other than first run: phones pin it.
- Never log pairing codes or tokens.
- `jvmCommonMain` is a custom source set shared by `desktopMain` and `androidMain` for JVM-only code.
- Tray: AWT `Tray` only shows via GNOME AppIndicator's legacy XEmbed bridge (no left-click, ugly menu).
  Phase 3 replaces it with a StatusNotifierItem over D-Bus.
- Network calls from UI must be in `withContext(Dispatchers.IO)`.
