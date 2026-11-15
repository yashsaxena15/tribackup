# TriBackup

A lightweight Android app backup tool with three operating modes:

| Feature | Normal | ADB (Shizuku) | Root |
|---|:-:|:-:|:-:|
| Back up APKs (base + splits) | ✅ | ✅ | ✅ |
| Restore APKs | ✅ asks per app | ✅ silent | ✅ silent |
| App data (`/data/data`, `/data/user_de`) | ❌ | ❌ | ✅ |
| External data (`Android/data`) | ❌ | ✅ | ✅ |
| Expansion files (`Android/obb`) | ❌ | ✅ | ✅ |
| Restore runtime permissions | ❌ | ✅ | ✅ |

Android doesn't let the shell user read other apps' private data, so app data needs root.
Swift Backup has the same limit.

**Storage:** any local folder you pick (internal, SD card, USB) or a WebDAV server.
**Archives:** `tar` → zstd (levels 1–19) → optional AES-256-GCM (PBKDF2-SHA256 key).
**Scheduling:** WorkManager, with charging and Wi-Fi conditions.

## Backup layout

```
TriBackup/apps/<package>/<yyyyMMdd_HHmmss>/
    base.apk, split_*.apk
    data.tar.zst[.enc]       root
    data_de.tar.zst[.enc]    root
    ext_data.tar.zst[.enc]   ADB / root
    obb.tar.zst[.enc]        ADB / root
    meta.json                written last; folders without it are incomplete
```

Unencrypted archives can be inspected on a PC with `zstd -d data.tar.zst && tar -tf data.tar`.

## Code map

| Path | What |
|---|---|
| `shell/` | `PrivilegedShell` interface; `RootShell` (`su -c`), `ShizukuShell` + `ShizukuShellService` (AIDL user service), `ShellManager` picks the mode |
| `backup/BackupEngine.kt` | Backup/restore of one app: streams tar → zstd → crypto → storage |
| `backup/BackupCrypto.kt` | Chunked AES-GCM streaming format |
| `backup/NormalInstaller.kt` | PackageInstaller session install for Normal mode |
| `backup/BackupWorker.kt` | Background/scheduled backups (foreground service) |
| `storage/` | `LocalSafStorage` (Storage Access Framework), `WebDavStorage` (OkHttp) |
| `settings/` | DataStore settings, Keystore-sealed secrets |
| `ui/` | Jetpack Compose screens |

## Build

CI builds on every push (`.github/workflows/build.yml`). Download the APKs from the run's
artifacts. Locally: `./gradlew assembleDebug` (JDK 17+, Android SDK 35).

`app/dev.keystore` is a development signing key so CI builds can update each other.
Replace it with a private key before publishing.

## Using ADB mode

1. Install [Shizuku](https://shizuku.rikka.app/) and start it (wireless debugging on Android 11+, or `adb`).
2. Open TriBackup → Home → **Grant Shizuku**.

## License

GPL-3.0
