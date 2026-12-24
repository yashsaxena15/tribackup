package com.tribackup.app.backup

import android.app.Application
import com.tribackup.app.backup.WifiNetworks.Network
import com.tribackup.app.backup.WifiNetworks.Security
import com.tribackup.app.settings.AppSettings
import com.tribackup.app.settings.StorageType
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PhoneDataTest {
    private fun network(inner: String) = "<Network><WifiConfiguration>$inner</WifiConfiguration></Network>"
    private fun parse(vararg networks: String) = WifiNetworks.parse(
        ("<?xml version='1.0' encoding='utf-8' standalone='yes' ?><WifiConfigStoreData><int name=\"Version\" value=\"3\" /><NetworkList>" +
            networks.joinToString("") + "</NetworkList></WifiConfigStoreData>").byteInputStream()
    )
    private fun ssid(s: String) = "<string name=\"SSID\">&quot;$s&quot;</string>"
    private fun key(s: String) = "<string name=\"PreSharedKey\">$s</string>"
    private fun security(vararg types: Int) = "<SecurityParamsList>" +
        types.joinToString("") { "<SecurityParams><int name=\"SecurityType\" value=\"$it\" /></SecurityParams>" } + "</SecurityParamsList>"

    @Test fun `reads networks as Android 12 and newer save them`() {
        val found = parse(
            network(ssid("Home &amp; garden") + key("&quot;it's secret&quot;") + "<boolean name=\"HiddenSSID\" value=\"true\" />" + security(2, 4)),
            network(ssid("New") + key("&quot;password3&quot;") + security(4)),
            network(ssid("Cafe") + "<null name=\"PreSharedKey\" />" + security(0, 6)),
            network("<string name=\"SSID\">e0a498</string>" + security(0)),
        )
        assertEquals(
            listOf(
                Network("Home & garden", Security.WPA2, "it's secret", true), Network("New", Security.WPA3, "password3"),
                Network("Cafe", Security.OPEN), Network("\u0918", Security.OPEN),
            ),
            found.networks,
        )
        assertEquals(0, found.skipped)
    }

    @Test fun `reads networks as Android 11 and older save them`() {
        fun kinds(hex: String) = "<byte-array name=\"AllowedKeyMgmt\" num=\"${hex.length / 2}\">$hex</byte-array>"
        val found = parse(
            network(ssid("Old") + key("&quot;password&quot;") + kinds("02")),
            network(ssid("Open") + kinds("01")),
            network(ssid("Three") + key("&quot;password3&quot;") + kinds("0001")),
        )
        assertEquals(listOf(Security.WPA2, Security.OPEN, Security.WPA3), found.networks.map { it.security })
    }

    @Test fun `counts networks it can't restore instead of saving them wrong`() {
        val found = parse(
            network(ssid("Office") + security(3)).replace("</Network>", "<WifiEnterpriseConfiguration></WifiEnterpriseConfiguration></Network>"),
            network(ssid("Wep") + "<string-array name=\"WEPKeys\" num=\"1\"><item value=\"abcde\" /></string-array><byte-array name=\"AllowedKeyMgmt\" num=\"1\">01</byte-array>"),
            network(ssid("Computed") + key("a".repeat(64)) + security(2)),
            network(ssid("Encrypted") + "<PreSharedKey><byte-array name=\"EncryptedData\" num=\"1\">00</byte-array></PreSharedKey>" + security(2)),
        )
        assertEquals(emptyList<Network>(), found.networks)
        assertEquals(4, found.skipped)
    }

    @Test fun `names and passwords are quoted for the shell`() {
        assertEquals("cmd wifi add-network 'Bob'\\''s; reboot' wpa2 'a b' -h", WifiNetworks.command(Network("Bob's; reboot", Security.WPA2, "a b", true)))
    }

    @Test fun `reads the list of saved networks`() {
        val out = "Network Id      SSID                         Security type\n0            Home net                         wpa2-psk\n12           Cafe                             open\n"
        assertEquals(setOf("Home net", "Cafe"), WifiNetworks.parseList(out))
    }

    @Test fun `only missing calls are added, and only once`() {
        val a = CallLogs.Call("+100", 1, 5, 1)
        val b = CallLogs.Call("+100", 2, 5, 1)
        val voicemail = CallLogs.Call("+100", 3, 5, 4)
        assertEquals(listOf(b), CallLogs.missing(listOf(a, b, b, voicemail), listOf(a.copy(name = "Renamed"))))
    }

    @Test fun `only missing messages are added, and none can be sent again`() {
        val a = Messages.Message("+100", 1, type = 1, body = "Hello")
        val sameTime = a.copy(body = "Second part")
        val waiting = a.copy(type = 6)
        assertEquals(listOf(sameTime), Messages.missing(listOf(a, sameTime, sameTime, waiting), listOf(a.copy(read = false))))
        assertEquals(listOf(1, 2, null, 5, 5, 5), (1..6).map(Messages::savedType))
    }

    @Test fun `saved locked, read back, kept to the newest and apart from apps`() = runBlocking {
        val storage = MemoryStorage()
        val password = "secret password".toCharArray()
        fun engine(pw: CharArray) = BackupEngine(
            RuntimeEnvironment.getApplication(), storage, null, AppSettings(phoneTag = "Poco", keepBackups = 1), BackupCrypto.Session(pw), pw,
        )
        val secret = "wifi-password-123".toByteArray()
        engine(password).savePhoneData(PhoneData.WIFI, mapOf("wifi.json" to secret), "1 network")
        Thread.sleep(1100) // backups are named by the second
        engine(password).savePhoneData(PhoneData.WIFI, mapOf("wifi.json" to secret), "1 network")

        val catalog = BackupCatalog(storage, StorageType.LOCAL)
        val ref = catalog.list(PhoneData.WIFI.id).single()
        assertEquals("Poco", ref.meta.tag)
        assertEquals("1 network", ref.meta.note)
        assertEquals(emptyList<String>(), catalog.packages())
        assertTrue(storage.files.values.none { "wifi-password" in it.decodeToString() })
        assertEquals("wifi-password-123", engine(password).readPhoneData(ref, "wifi.json").decodeToString())
        assertThrows(IOException::class.java) { runBlocking { engine("wrong password".toCharArray()).readPhoneData(ref, "wifi.json") } }
        assertFalse(storage.files.isEmpty())
    }
}
