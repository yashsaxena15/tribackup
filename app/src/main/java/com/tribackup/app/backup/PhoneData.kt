package com.tribackup.app.backup

import android.app.WallpaperManager
import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.CallLog.Calls
import android.provider.Telephony.Mms
import android.provider.Telephony.Sms
import android.util.Xml
import com.tribackup.app.shell.PrivilegeMode
import com.tribackup.app.shell.PrivilegedShell
import com.tribackup.app.shell.q
import kotlinx.serialization.Serializable
import org.xmlpull.v1.XmlPullParser
import java.io.IOException
import java.io.InputStream

/** Things that belong to the phone instead of an app. [id] takes the place of a package name. */
enum class PhoneData(val id: String, val title: String) {
    MESSAGES("@messages", "Messages"),
    CALLS("@calls", "Call logs"),
    WIFI("@wifi", "Wi-Fi networks"),
    WALLPAPER("@wallpaper", "Wallpaper"),
}

object Messages {
    const val FILE = "messages.json"

    @Serializable
    data class Message(
        val address: String,
        val date: Long,
        val dateSent: Long = 0,
        val type: Int,
        val body: String = "",
        val read: Boolean = true,
        val subject: String? = null,
        val serviceCenter: String? = null,
        val protocol: Int? = null,
        val status: Int = Sms.STATUS_NONE,
        val locked: Boolean = false,
    ) {
        /** Two entries with the same key are the same message. */
        val key get() = "$address|$date|$type|$body"
    }

    /** Text messages without drafts. Messages that were still being sent count as not sent. */
    fun read(ctx: Context): List<Message> {
        val cursor = ctx.contentResolver.query(Sms.CONTENT_URI, null, null, null, "${Sms.DATE} DESC")
            ?: throw IOException("Android didn't open the messages")
        return cursor.use { c ->
            val columns = c.columnNames.withIndex().associate { (i, name) -> name to i }
            fun text(column: String) = columns[column]?.let(c::getString)
            fun number(column: String) = columns[column]?.takeUnless(c::isNull)?.let(c::getLong)
            buildList {
                while (c.moveToNext()) {
                    val type = savedType(number(Sms.TYPE)?.toInt() ?: continue) ?: continue
                    add(
                        Message(
                            address = text(Sms.ADDRESS)?.ifEmpty { null } ?: continue,
                            date = number(Sms.DATE) ?: continue,
                            dateSent = number(Sms.DATE_SENT) ?: 0,
                            type = type,
                            body = text(Sms.BODY).orEmpty(),
                            read = number(Sms.READ) != 0L,
                            subject = text(Sms.SUBJECT),
                            serviceCenter = text(Sms.SERVICE_CENTER),
                            protocol = number(Sms.PROTOCOL)?.toInt(),
                            status = number(Sms.STATUS)?.toInt() ?: Sms.STATUS_NONE,
                            locked = number(Sms.LOCKED) == 1L,
                        )
                    )
                }
            }
        }
    }

    /** Null for what isn't saved. A restored message must never be sent again, so none is left as waiting. */
    internal fun savedType(type: Int): Int? = when (type) {
        Sms.MESSAGE_TYPE_INBOX, Sms.MESSAGE_TYPE_SENT, Sms.MESSAGE_TYPE_FAILED -> type
        Sms.MESSAGE_TYPE_OUTBOX, Sms.MESSAGE_TYPE_QUEUED -> Sms.MESSAGE_TYPE_FAILED
        else -> null
    }

    /** Picture and group messages, which aren't saved. */
    fun countMms(ctx: Context): Int = runCatching {
        ctx.contentResolver.query(Mms.CONTENT_URI, arrayOf(Mms._ID), "${Mms.MESSAGE_BOX} IN (1, 2)", null, null)?.use { it.count }
    }.getOrNull() ?: 0

    fun missing(saved: List<Message>, present: List<Message>): List<Message> {
        val known = present.mapTo(HashSet()) { it.key }
        return saved.filter { savedType(it.type) == it.type && known.add(it.key) }
    }

    /**
     * Adds the messages the phone doesn't have, and returns how many it added. Android lets only the
     * default SMS app write messages; the shell gives TriBackup the same right for as long as this takes.
     */
    fun restore(ctx: Context, sh: PrivilegedShell, saved: List<Message>, onStep: (done: Int, total: Int) -> Unit): Int {
        val add = missing(saved, read(ctx))
        if (add.isEmpty()) return 0
        val pkg = q(ctx.packageName)
        sh.exec("appops set $pkg WRITE_SMS allow").let { if (!it.ok) throw IOException("the phone doesn't let TriBackup add messages: $it") }
        try {
            var done = 0
            // Oldest first, so that conversations end up in the right order.
            add.sortedBy { it.date }.chunked(50).forEach { part ->
                onStep(done, add.size)
                ctx.contentResolver.bulkInsert(Sms.CONTENT_URI, part.map { it.values() }.toTypedArray())
                done += part.size
            }
        } finally {
            sh.exec("appops set $pkg WRITE_SMS default")
        }
        // Android drops refused messages without an error.
        val left = missing(add, read(ctx)).size
        if (left > 0) throw IOException("added ${add.size - left} messages, but the phone refused $left")
        return add.size
    }

    private fun Message.values() = ContentValues().apply {
        put(Sms.ADDRESS, address)
        put(Sms.DATE, date)
        put(Sms.DATE_SENT, dateSent)
        put(Sms.TYPE, type)
        put(Sms.BODY, body)
        put(Sms.READ, if (read) 1 else 0)
        put(Sms.SEEN, 1)
        put(Sms.SUBJECT, subject)
        put(Sms.SERVICE_CENTER, serviceCenter)
        protocol?.let { put(Sms.PROTOCOL, it) }
        put(Sms.STATUS, status)
        put(Sms.LOCKED, if (locked) 1 else 0)
    }
}

object CallLogs {
    const val FILE = "calls.json"

    @Serializable
    data class Call(
        val number: String,
        val date: Long,
        val duration: Long,
        val type: Int,
        val name: String? = null,
        val presentation: Int = Calls.PRESENTATION_ALLOWED,
        val features: Int = 0,
        val countryIso: String? = null,
        val location: String? = null,
    ) {
        /** Two entries with the same key are the same call. */
        val key get() = "$number|$date|$type"
    }

    fun read(ctx: Context): List<Call> {
        val cursor = ctx.contentResolver.query(Calls.CONTENT_URI, null, null, null, "${Calls.DATE} DESC")
            ?: throw IOException("Android didn't open the call log")
        return cursor.use { c ->
            fun text(column: String) = c.getColumnIndex(column).takeIf { it >= 0 }?.let(c::getString)
            fun number(column: String) = c.getColumnIndex(column).takeIf { it >= 0 }?.let(c::getLong) ?: 0
            buildList {
                while (c.moveToNext()) add(
                    Call(
                        number = text(Calls.NUMBER).orEmpty(),
                        date = number(Calls.DATE),
                        duration = number(Calls.DURATION),
                        type = number(Calls.TYPE).toInt(),
                        name = text(Calls.CACHED_NAME),
                        presentation = number(Calls.NUMBER_PRESENTATION).toInt().takeIf { it > 0 } ?: Calls.PRESENTATION_ALLOWED,
                        features = number(Calls.FEATURES).toInt(),
                        countryIso = text(Calls.COUNTRY_ISO),
                        location = text(Calls.GEOCODED_LOCATION),
                    )
                )
            }
        }
    }

    /** The calls in [saved] that aren't in [present]. Voicemails belong to the voicemail app. */
    fun missing(saved: List<Call>, present: List<Call>): List<Call> {
        val known = present.mapTo(HashSet()) { it.key }
        return saved.filter { it.type != Calls.VOICEMAIL_TYPE && known.add(it.key) }
    }

    /** Adds the calls the phone doesn't have, and returns how many it added. */
    fun restore(ctx: Context, saved: List<Call>): Int {
        val add = missing(saved, read(ctx))
        add.chunked(200).forEach { part ->
            ctx.contentResolver.bulkInsert(Calls.CONTENT_URI, part.map { it.values() }.toTypedArray())
        }
        // The call log doesn't say which ones it refused.
        val left = missing(add, read(ctx)).size
        if (left > 0) throw IOException("Added ${add.size - left} calls, but the phone refused $left")
        return add.size
    }

    private fun Call.values() = ContentValues().apply {
        put(Calls.NUMBER, number)
        put(Calls.DATE, date)
        put(Calls.DURATION, duration)
        put(Calls.TYPE, type)
        put(Calls.CACHED_NAME, name)
        put(Calls.NUMBER_PRESENTATION, presentation)
        put(Calls.FEATURES, features)
        put(Calls.COUNTRY_ISO, countryIso)
        put(Calls.GEOCODED_LOCATION, location)
        // Old missed calls must not show up as new ones.
        put(Calls.NEW, 0)
        put(Calls.IS_READ, 1)
    }
}

object WifiNetworks {
    const val FILE = "wifi.json"

    enum class Security(val command: String) { OPEN("open"), OWE("owe"), WPA2("wpa2"), WPA3("wpa3") }

    @Serializable
    data class Network(val ssid: String, val security: Security, val password: String? = null, val hidden: Boolean = false)

    /** [skipped] networks have a kind of sign-in that can't be restored, such as a company account. */
    data class Found(val networks: List<Network>, val skipped: Int)

    /** Android only lets root read saved passwords. */
    fun read(sh: PrivilegedShell): Found {
        if (sh.mode != PrivilegeMode.ROOT) throw IOException("Reading saved Wi-Fi passwords needs root")
        val path = listOf("/data/misc/apexdata/com.android.wifi/WifiConfigStore.xml", "/data/misc/wifi/WifiConfigStore.xml")
            .firstOrNull { sh.exec("[ -s $it ]").ok } ?: throw IOException("Can't find this phone's saved Wi-Fi networks")
        return sh.openRead("cat $path").use(::parse)
    }

    internal fun parse(xml: InputStream): Found {
        val networks = mutableListOf<Network>()
        var skipped = 0
        val p = Xml.newPullParser().apply { setInput(xml, null) }
        var inside = false
        var ssid: String? = null
        var key: String? = null
        var hidden = false
        var enterprise = false
        val types = mutableSetOf<Int>()
        while (p.next() != XmlPullParser.END_DOCUMENT) {
            if (p.eventType == XmlPullParser.END_TAG && p.name == "Network" && inside) {
                inside = false
                val security = when {
                    enterprise || TYPE_EAP in types || TYPE_WEP in types -> null
                    TYPE_PSK in types -> Security.WPA2
                    TYPE_SAE in types -> Security.WPA3
                    TYPE_OPEN in types -> Security.OPEN
                    TYPE_OWE in types -> Security.OWE
                    else -> null
                }
                val name = ssid?.let(::plainName)
                // A key without quotes is a computed one that Android's commands don't take.
                val password = key?.let(::unquote)
                val needsPassword = security == Security.WPA2 || security == Security.WPA3
                if (name == null || security == null || (needsPassword && password == null)) skipped++
                else networks += Network(name, security, password.takeIf { needsPassword }, hidden)
            }
            if (p.eventType != XmlPullParser.START_TAG) continue
            if (p.name == "Network") {
                inside = true; ssid = null; key = null; hidden = false; enterprise = false; types.clear()
                continue
            }
            if (!inside) continue
            if (p.name == "WifiEnterpriseConfiguration") enterprise = true
            when (p.getAttributeValue(null, "name")) {
                "SSID" -> if (p.name == "string" && ssid == null) ssid = p.nextText()
                "PreSharedKey" -> if (p.name == "string" && key == null) key = p.nextText()
                "HiddenSSID" -> hidden = p.getAttributeValue(null, "value") == "true"
                "SecurityType" -> p.getAttributeValue(null, "value")?.toIntOrNull()?.let(types::add)
                "WEPKeys" -> if (p.name == "string-array") types += TYPE_WEP
                "AllowedKeyMgmt" -> if (p.name == "byte-array") types += keyManagement(p.nextText())
            }
        }
        return Found(networks.distinctBy { it.ssid to it.security }, skipped)
    }

    // WifiConfiguration.SECURITY_TYPE_*
    private const val TYPE_OPEN = 0
    private const val TYPE_WEP = 1
    private const val TYPE_PSK = 2
    private const val TYPE_EAP = 3
    private const val TYPE_SAE = 4
    private const val TYPE_OWE = 6

    /** Android 11 and older only save this bit set (WifiConfiguration.KeyMgmt), as hex bytes. */
    private fun keyManagement(hex: String): Set<Int> {
        val bytes = hex.trim().chunked(2).mapNotNull { it.toIntOrNull(16) }
        fun bit(n: Int) = (bytes.getOrElse(n / 8) { 0 } shr (n % 8)) and 1 == 1
        return buildSet {
            if (bit(1) || bit(6)) add(TYPE_PSK)
            if (bit(2) || bit(3)) add(TYPE_EAP)
            if (bit(8)) add(TYPE_SAE)
            if (bit(9)) add(TYPE_OWE)
            // Also set for WEP, which is known by its keys.
            if (bit(0)) add(TYPE_OPEN)
        }
    }

    private fun unquote(s: String) = if (s.length >= 2 && s.startsWith('"') && s.endsWith('"')) s.substring(1, s.length - 1) else null

    /** Names that aren't plain text are saved as hex digits. */
    private fun plainName(s: String): String? = unquote(s) ?: runCatching {
        val bytes = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString()
    }.getOrNull()

    val canUseCommands get() = Build.VERSION.SDK_INT >= 31

    data class Restored(val added: Int, val already: Int, val failed: List<String>)

    /** Works with root and with Shizuku, from Android 12. Networks the phone knows keep their password. */
    fun restore(sh: PrivilegedShell, networks: List<Network>): Restored {
        val known = saved(sh)
        val add = networks.filter { it.ssid !in known }.distinctBy { it.ssid }
        for (n in add) sh.exec(command(n))
        // The command returns before the network is saved, and doesn't always say that it failed.
        var now = saved(sh)
        repeat(5) {
            if (add.all { it.ssid in now }) return@repeat
            Thread.sleep(500)
            now = saved(sh)
        }
        val failed = add.filter { it.ssid !in now }.map { it.ssid }
        return Restored(add.size - failed.size, networks.count { it.ssid in known }, failed)
    }

    internal fun command(n: Network) = buildString {
        append("cmd wifi add-network ${q(n.ssid)} ${n.security.command}")
        n.password?.let { append(" ${q(it)}") }
        if (n.hidden) append(" -h")
    }

    private fun saved(sh: PrivilegedShell): Set<String> {
        val r = sh.exec("cmd wifi list-networks")
        if (!r.ok) throw IOException("Can't read the phone's Wi-Fi networks: $r")
        return parseList(r.out)
    }

    /** Lines of: id, name, kind of security. */
    internal fun parseList(out: String): Set<String> =
        out.lines().mapNotNull { Regex("^\\s*\\d+\\s+(.+?)\\s+\\S+\\s*$").find(it)?.groupValues?.get(1) }.toSet()
}

object Wallpapers {
    const val BOTH = "both.img"
    const val HOME = "home.img"
    const val LOCK = "lock.img"

    /** The pictures by file name. [live] tells that a live wallpaper is on, which isn't a picture. */
    class Found(val pictures: Map<String, ByteArray>, val live: Boolean) {
        val note get() = describe(pictures.keys)
    }

    fun describe(files: Collection<String>) = when {
        BOTH in files || (HOME in files && LOCK in files) -> "Home and lock screen"
        HOME in files -> "Home screen"
        else -> "Lock screen"
    }

    fun read(ctx: Context): Found {
        val wm = WallpaperManager.getInstance(ctx)
        fun picture(which: Int) = wm.getWallpaperFile(which)
            ?.let { fd -> ParcelFileDescriptor.AutoCloseInputStream(fd).use { it.readBytes() } }?.takeIf { it.isNotEmpty() }
        val homeLive = wm.wallpaperInfo != null
        val lockLive = Build.VERSION.SDK_INT >= 34 && wm.getWallpaperInfo(WallpaperManager.FLAG_LOCK) != null
        val home = if (homeLive) null else picture(WallpaperManager.FLAG_SYSTEM)
        val lock = if (lockLive) null else picture(WallpaperManager.FLAG_LOCK)
        return Found(
            buildMap {
                // Without a picture of its own, the lock screen shows the one of the home screen.
                if (home != null) put(if (lock == null && !lockLive) BOTH else HOME, home)
                if (lock != null) put(LOCK, lock)
            },
            homeLive || lockLive,
        )
    }

    fun restore(ctx: Context, name: String, picture: InputStream) {
        val which = when (name) {
            BOTH -> WallpaperManager.FLAG_SYSTEM or WallpaperManager.FLAG_LOCK
            HOME -> WallpaperManager.FLAG_SYSTEM
            LOCK -> WallpaperManager.FLAG_LOCK
            else -> return
        }
        val id = WallpaperManager.getInstance(ctx).setStream(picture, null, true, which)
        if (id == 0) throw IOException("The phone didn't accept the wallpaper")
    }
}
