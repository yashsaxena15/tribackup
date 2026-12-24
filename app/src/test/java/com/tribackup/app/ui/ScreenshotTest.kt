package com.tribackup.app.ui

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
import com.tribackup.app.backup.AppEntry
import com.tribackup.app.backup.BackupMeta
import com.tribackup.app.backup.BackupPart
import com.tribackup.app.backup.BackupRef
import com.tribackup.app.backup.BackupStatus
import com.tribackup.app.backup.Operations
import com.tribackup.app.backup.Operations.AppResult
import com.tribackup.app.backup.Operations.Outcome
import com.tribackup.app.backup.PartSizes
import com.tribackup.app.backup.PartType
import com.tribackup.app.backup.PhoneData
import com.tribackup.app.settings.AppSettings
import com.tribackup.app.settings.ModePreference
import com.tribackup.app.settings.StorageType
import com.tribackup.app.shell.PrivilegeMode
import com.tribackup.app.shell.ShellManager
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Draws each screen with made-up apps into app/build/screens. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w390dp-h844dp-xhdpi")
class ScreenshotTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val now = System.currentTimeMillis()
    private val day = 86_400_000L
    private val names = listOf("Calculator", "Camera", "Maps", "Music player with a very long name indeed", "Notes", "Podcasts", "Recipes", "Weather", "Wallet")
    private val apps = names.mapIndexed { i, n -> AppEntry("org.example.app$i", n, "1.$i", 10, false, emptyList(), 10_000 + i, now - i * day) }

    private fun meta(i: Int, version: Long = 10, age: Long = 1, tag: String? = "Poco X8 Pro") = BackupMeta(
        packageName = "org.example.app$i", label = names.getOrElse(i) { "Old game" }, versionName = "1.$i", versionCode = version,
        timestamp = now - age * day, mode = "ROOT", tag = tag, apks = listOf("base.apk"),
        parts = listOf(BackupPart(PartType.DATA, "data.tar.zst.enc", 4_000_000), BackupPart(PartType.EXTERNAL_DATA, "ext_data.tar.zst.enc", 9_000_000)),
        permissions = listOf("android.permission.CAMERA"), encrypted = true, sizeBytes = 25_000_000,
    )

    private val statuses = mapOf(0 to 10L, 1 to 9L, 2 to 10L, 5 to 10L, 6 to 9L, 8 to 10L)
        .map { (i, v) -> "org.example.app$i" to BackupStatus(
            buildMap {
                put(if (i == 2) StorageType.WEBDAV else StorageType.TELESTORE, meta(i, v))
                if (i in setOf(0, 1)) put(StorageType.LOCAL, meta(i, v, 3))
            }
        ) }.toMap() + ("org.example.app4" to BackupStatus(emptyMap(), mapOf(StorageType.TELESTORE to meta(4, tag = "Redmi Note 9"))))
    private val telegram = AppSettings(
        storageType = StorageType.TELESTORE, telestoreUrl = "https://example.com", telestoreUser = "someone", telestoreTokenSealed = "x",
        encryption = true, encryptionPasswordSealed = "x", phoneTag = "Poco X8 Pro",
    )
    private val root = ShellManager.State(active = PrivilegeMode.ROOT, rootGranted = true, checking = false)
    private val basic = ShellManager.State(checking = false)
    private val place = PlaceActions({}, {}, {})
    private val running = Operations.Progress(
        running = true, title = "Backup", place = StorageType.TELESTORE, current = 4, total = 9, item = "Weather", packageName = "org.example.app7", step = "Sending to Telegram… 35%",
        results = listOf(
            AppResult("org.example.app1", "Camera", Outcome.DONE), AppResult("org.example.app0", "Calculator", Outcome.SKIPPED),
            AppResult("org.example.app4", "Notes", Outcome.FAILED, "Not enough space in the backup folder"),
        ),
    )

    private fun shot(name: String, dark: Boolean = true, tab: Int? = null, tap: String? = null, dialog: Boolean = false, content: @Composable () -> Unit) {
        rule.setContent {
            TriBackupTheme(dark) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Column {
                        Box(Modifier.weight(1f)) { content() }
                        if (tab != null) NavBar(tab) {}
                    }
                }
            }
        }
        tap?.let { rule.onNodeWithText(it).performClick() }
        // Icons load on another thread, and endless progress bars never let the app go idle.
        rule.mainClock.advanceTimeBy(500)
        val node = if (dialog) rule.onNode(isDialog()) else rule.onRoot()
        node.captureRoboImage("build/screens/$name.png")
    }

    @Composable
    private fun Home(s: AppSettings, shell: ShellManager.State, known: Map<String, BackupStatus>, p: Operations.Progress = Operations.Progress()) =
        HomeContent(shell, s, apps, known, false, p, {}, {}, {}, {}, {})

    @Composable
    private fun Apps(selected: Set<String>) =
        AppsContent(apps, listOf(meta(20)), false, selected, statuses, false, LazyListState(), {}, {}, {}, {}, {}, {})

    private val allSafe = apps.indices.associate { "org.example.app$it" to BackupStatus(mapOf(StorageType.TELESTORE to meta(it))) }

    @Test fun home() = shot("01-home", tab = 0) { Home(telegram, root, statuses) }
    @Test fun homeLight() = shot("02-home-light", dark = false, tab = 0) { Home(telegram, root, statuses) }
    @Test fun homeNew() = shot("03-home-no-place", tab = 0) { Home(AppSettings(), basic, emptyMap()) }
    @Test fun homeSafe() = shot("04-home-all-safe", tab = 0) { Home(telegram.copy(scheduleEnabled = true), root, allSafe) }
    @Test fun homeRunning() = shot("05-home-running", tab = 0) { Home(telegram, root, statuses, running) }
    @Test fun setup() = shot("06-setup") { SetupContent(AppSettings(), basic, place, {}, {}, {}) }
    @Test fun setupDone() = shot("07-setup-done", dark = false) { SetupContent(telegram, root, place, {}, {}, {}) }
    @Test fun list() = shot("08-apps", tab = 1) { Apps(emptySet()) }
    @Test fun listSelecting() = shot("09-apps-selecting", dark = false, tab = 1) { Apps(setOf("org.example.app1", "org.example.app3")) }

    private val detail = MainViewModel.Detail(
        "org.example.app1", "Camera", apps[1], PartSizes(12_000_000, 4_000_000, 9_000_000, null), false,
        listOf(BackupRef("a", meta(1, 9, 12), StorageType.TELESTORE), BackupRef("b", meta(1, 9, 26, "Redmi Note 9"), StorageType.LOCAL)),
    )

    @Test fun app() = shot("10-app") { AppDetailContent(detail, telegram.phoneTag, PrivilegeMode.ROOT, {}, {}, {}, {}) }
    @Test fun appBasic() = shot("11-app-basic", dark = false) {
        AppDetailContent(detail.copy(backups = emptyList()), telegram.phoneTag, PrivilegeMode.NORMAL, {}, {}, {}, {})
    }

    private val phones = MainViewModel.Phones(
        list = listOf(
            MainViewModel.Phone("Poco X8 Pro", List(6) { BackupRef("a$it", meta(it), StorageType.TELESTORE) }),
            MainViewModel.Phone("Redmi Note 9", listOf(BackupRef("b", meta(1), StorageType.TELESTORE), BackupRef("c", meta(1), StorageType.LOCAL))),
            MainViewModel.Phone(null, listOf(BackupRef("d", meta(1, tag = null), StorageType.LOCAL))),
        )
    )

    @Composable
    private fun Sheet(content: @Composable () -> Unit) =
        Surface(color = MaterialTheme.colorScheme.surfaceContainer) { Box(Modifier.padding(top = 28.dp)) { content() } }

    @Test fun backupSheet() = shot("12-backup-sheet") {
        Sheet { BackupSheetContent(MainViewModel.BackupRequest(apps.map { it.packageName }), telegram, PrivilegeMode.ROOT, apps, statuses, place) {} }
    }
    @Test fun backupSheetMore() = shot("13-backup-sheet-more", dark = false, tap = "More options") {
        Sheet { BackupSheetContent(MainViewModel.BackupRequest(apps.map { it.packageName }), telegram, PrivilegeMode.ADB, apps, statuses, place) {} }
    }
    @Test fun restoreSheet() = shot("14-restore-sheet") { Sheet { RestoreSheetContent(BackupRef("a", meta(1, tag = "Redmi Note 9"), StorageType.TELESTORE), telegram.phoneTag, PrivilegeMode.ADB, true) {} } }
    @Test fun progress() = shot("15-progress") { ProgressScreen(running, {}, {}, {}, {}) }
    @Test fun progressDone() = shot("16-progress-done", dark = false) {
        ProgressScreen(running.copy(running = false, summary = "Backed up 7 of 9 apps, 1 already backed up, 1 failed", errors = listOf("x")), {}, {}, {}, {})
    }
    @Test fun restoreBlocked() = shot("17-restore-blocked") {
        ProgressScreen(Operations.Progress(summary = "Camera was not installed", errors = listOf("The phone blocked the install."), installBlocked = true), {}, {}, {}, {})
    }
    @Test fun settings() = shot("18-settings", tab = 2) { SettingsList(telegram, PrivilegeMode.ROOT) {} }
    @Test fun placePage() = shot("19-place") { PlacePageContent(telegram, place, {}, {}, {}) }
    @Test fun contentPage() = shot("20-content", dark = false) { ContentPage(telegram, PrivilegeMode.ADB, {}, {}) }
    @Test fun schedulePage() = shot("21-schedule") { SchedulePage(telegram.copy(scheduleEnabled = true), {}, {}) }
    @Test fun passwordPage() = shot("22-password") { PasswordPage(telegram, {}, {}, {}) }
    @Test fun accessPage() = shot("23-access") { AccessPage(basic, ModePreference.AUTO, {}, {}, {}) }
    private fun phoneBackup(kind: PhoneData, note: String, tag: String = "Poco X8 Pro") = BackupRef(
        note + tag, BackupMeta(packageName = kind.id, label = kind.title, versionCode = 0, timestamp = now - day, mode = "ADB", tag = tag, encrypted = true, sizeBytes = 420_000, note = note), StorageType.TELESTORE,
    )

    @Composable
    private fun Phone(p: MainViewModel.PhonePage, s: AppSettings = telegram) = PhoneDataContent(p.copy(loading = false), s, place, {}, {}, {}, {}, {}, {})

    @Test fun messages() = shot("32-messages") {
        Phone(
            MainViewModel.PhonePage(PhoneData.MESSAGES, found = "8412 messages", remark = "3 picture or group messages (MMS) can't be saved yet.", backups = listOf(phoneBackup(PhoneData.MESSAGES, "8390 messages"))),
            telegram.copy(encryption = false),
        )
    }
    @Test fun calls() = shot("27-calls") {
        Phone(MainViewModel.PhonePage(PhoneData.CALLS, found = "5205 calls", backups = listOf(phoneBackup(PhoneData.CALLS, "5190 calls"), phoneBackup(PhoneData.CALLS, "312 calls", "Redmi Note 9"))))
    }
    @Test fun callsPermission() = shot("28-calls-permission", dark = false) { Phone(MainViewModel.PhonePage(PhoneData.CALLS, need = MainViewModel.Need.PERMISSION)) }
    @Test fun wifiNoRoot() = shot("29-wifi-no-root") {
        Phone(MainViewModel.PhonePage(PhoneData.WIFI, need = MainViewModel.Need.ROOT, backups = listOf(phoneBackup(PhoneData.WIFI, "14 networks", "Redmi Note 9"))))
    }
    @Test fun wifiPassword() = shot("30-wifi-password", dark = false) {
        Phone(MainViewModel.PhonePage(PhoneData.WIFI, need = MainViewModel.Need.PASSWORD, found = "14 networks", remark = "1 can't be saved, such as networks with a company or school sign-in"))
    }
    @Test fun wallpaper() = shot("31-wallpaper") {
        fun picture(color: Int) = java.io.ByteArrayOutputStream().also {
            android.graphics.Bitmap.createBitmap(400, 800, android.graphics.Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
                .compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }.toByteArray()
        Phone(MainViewModel.PhonePage(PhoneData.WALLPAPER, found = "Home and lock screen", busy = "Saving to Telegram…", pictures = mapOf("home.img" to picture(0xFF3A6EA5.toInt()), "lock.img" to picture(0xFF8A5A44.toInt()))))
    }
    @Test fun tagPage() = shot("25-tag") { TagPageContent(telegram.phoneTag, phones, {}, {}, {}) }
    @Test fun tagDialog() = shot("26-tag-other", tap = "Redmi Note 9", dialog = true) { TagPageContent(telegram.phoneTag, phones, {}, {}, {}) }
    @Test fun advancedPage() = shot("24-advanced", dark = false) { AdvancedPage(telegram, {}, {}) }
}
