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

**Storage:** any local folder you pick (internal, SD card, USB), a WebDAV server, or **TeleStore (Telegram)**.

### Messages, call logs, Wi-Fi networks and wallpaper

They have their own pages, opened from Home, and lie in `TriBackup/phone/` next to `TriBackup/apps/`.

| | Back up | Restore |
|---|---|---|
| Messages (SMS) | Any mode, with the SMS permission | Root or Shizuku; only missing messages are added |
| Call logs | Any mode, with the call log permission | The same; only missing calls are added |
| Wi-Fi networks | Root only, and only locked with a password | Root or Shizuku from Android 12; otherwise Android asks, from Android 11 |
| Wallpaper | Any mode; needs "All files access" from Android 13 | Any mode |

TriBackup never becomes the SMS app: the shell lets it write messages (`WRITE_SMS`) only while it restores them.

Not saved: MMS, RCS chats, drafts, live wallpapers, voicemails, and Wi-Fi networks with WEP or a company sign-in. Automatic backups don't include any of this yet.

### Phone tags

Every backup carries the tag of the phone it was made on (Settings › Phone tag; the phone's own name to begin with), so several phones can share one place. A phone only clears out or replaces backups with its own tag. Versions before 0.4.0 beta 3 don't know tags and clear out any phone's backups, so update every phone that shares a place.

### TeleStore (Telegram)

Settings › Backup location › TeleStore (Telegram), then sign in:

1. **TeleStore**: server address, username and password.
2. **Telegram on this phone**: QR code or phone number, with the account that owns your TeleStore storage channel.

Backups then go straight from the phone to your own Telegram storage channel. The TeleStore server only records them, and they show in TeleStore's Files under **Home › TriBackup**, in the layout below. Each archive is prepared in the app's cache first, in pieces of up to 1.95 GB (Telegram's limit), so the phone needs that much free space. Restores fetch archives straight from Telegram, one piece at a time; small files such as `meta.json` come through the server.

App data goes to Telegram, so turn **Encryption** on. Telegram's library (TDLib) runs on 64-bit ARM phones only, so the APK is built for arm64-v8a.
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
| `storage/` | `LocalSafStorage` (Storage Access Framework), `WebDavStorage` (OkHttp), `TeleStoreStorage` (Telegram via TeleStore) |
| `telestore/` | `TeleStoreClient` (sign-in, folders, direct-upload steps), `TelegramAccount` (TDLib) |
| `settings/` | DataStore settings, Keystore-sealed secrets |
| `ui/` | Jetpack Compose screens |

## Build

CI builds on every push (`.github/workflows/build.yml`). It builds TDLib from Telegram's source with `tdlib/build.sh` once per `tdlib/VERSION` and caches it. The first build takes 30–60 minutes. Download the APKs from the run's
artifacts. Locally: `./gradlew assembleDebug` (JDK 17+, Android SDK 35).

`app/dev.keystore` is a development signing key so CI builds can update each other.
Replace it with a private key before publishing.

## Using ADB mode

1. Install [Shizuku](https://shizuku.rikka.app/) and start it (wireless debugging on Android 11+, or `adb`).
2. Open TriBackup → Home → **Grant Shizuku**.

## License

GPL-3.0
