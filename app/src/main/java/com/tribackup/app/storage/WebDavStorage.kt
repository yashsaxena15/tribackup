package com.tribackup.app.storage

import android.content.Context
import android.util.Xml
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.URLDecoder
import java.util.concurrent.TimeUnit

/**
 * Minimal WebDAV client (PROPFIND, MKCOL, PUT, GET, DELETE). Tested shapes: Nextcloud,
 * ownCloud, Apache mod_dav, rclone serve webdav. Files are staged in the cache dir and
 * uploaded with a known length, which every server accepts.
 */
class WebDavStorage(
    private val context: Context,
    baseUrl: String,
    user: String,
    password: String,
) : BackupStorage {

    private val base: HttpUrl = baseUrl.trim().let { if (it.endsWith("/")) it else "$it/" }.toHttpUrl()
    override val displayName = "WebDAV: ${base.host}${base.encodedPath}"

    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.MINUTES)
        .writeTimeout(5, TimeUnit.MINUTES)
        .followRedirects(true)
        .apply {
            if (user.isNotEmpty()) addInterceptor { chain ->
                chain.proceed(
                    chain.request().newBuilder().header("Authorization", Credentials.basic(user, password)).build()
                )
            }
        }
        .build()

    private val knownDirs = mutableSetOf<String>()

    private fun url(path: String, dir: Boolean = false): HttpUrl {
        val b = base.newBuilder()
        // base ends with "/", which leaves an empty trailing segment to replace.
        val segs = base.pathSegments
        if (segs.isNotEmpty() && segs.last().isEmpty()) b.removePathSegment(segs.size - 1)
        splitPath(path).forEach { b.addPathSegment(it) }
        if (dir) b.addPathSegment("")
        return b.build()
    }

    private fun call(req: Request): Response = client.newCall(req).execute()

    private fun Response.ensure(what: String, vararg okCodes: Int): Response {
        if (isSuccessful || code in okCodes) return this
        val msg = "$what failed: HTTP $code ${message}".trim()
        close()
        if (code == 401) throw IOException("WebDAV login rejected (401). Check user and password.")
        if (code == 404) throw FileNotFoundException(msg)
        throw IOException(msg)
    }

    private fun mkcols(path: String) {
        val segs = splitPath(path)
        for (i in 1..segs.size) {
            val p = segs.take(i).joinToString("/")
            if (p in knownDirs) continue
            call(Request.Builder().url(url(p, dir = true)).method("MKCOL", null).build())
                .ensure("MKCOL $p", 405).close() // 405 = already exists
            knownDirs += p
        }
    }

    override suspend fun listDirs(path: String): List<String> = withContext(Dispatchers.IO) {
        val body = """<?xml version="1.0"?><d:propfind xmlns:d="DAV:"><d:prop><d:resourcetype/></d:prop></d:propfind>"""
        val req = Request.Builder().url(url(path, dir = true))
            .header("Depth", "1")
            .method("PROPFIND", body.toRequestBody("application/xml".toMediaType()))
            .build()
        val resp = call(req)
        if (resp.code == 404) {
            resp.close(); return@withContext emptyList()
        }
        resp.ensure("PROPFIND $path").use { r ->
            val selfPath = URLDecoder.decode(url(path, dir = true).encodedPath, "UTF-8").trimEnd('/')
            parseMultistatus(r.body!!.byteStream())
                .filter { it.second }
                .map { (href, _) ->
                    // Servers return either "/dav/x/" or "https://host/dav/x/".
                    val p = if (href.startsWith("http")) href.toHttpUrl().encodedPath else href
                    URLDecoder.decode(p, "UTF-8").trimEnd('/')
                }
                .filter { it != selfPath }
                .map { it.substringAfterLast('/') }
                .filter { it.isNotEmpty() }
        }
    }

    /** Returns (href, isCollection) pairs. */
    private fun parseMultistatus(input: InputStream): List<Pair<String, Boolean>> {
        val out = mutableListOf<Pair<String, Boolean>>()
        val p = Xml.newPullParser()
        p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
        p.setInput(input, null)
        var href: String? = null
        var collection = false
        var inHref = false
        while (p.next() != XmlPullParser.END_DOCUMENT) {
            when (p.eventType) {
                XmlPullParser.START_TAG -> when (p.name) {
                    "response" -> { href = null; collection = false }
                    "href" -> inHref = true
                    "collection" -> collection = true
                }
                XmlPullParser.TEXT -> if (inHref) href = (href ?: "") + p.text.trim()
                XmlPullParser.END_TAG -> when (p.name) {
                    "href" -> inHref = false
                    "response" -> href?.let { out += it to collection }
                }
            }
        }
        return out
    }

    override suspend fun exists(path: String): Boolean = withContext(Dispatchers.IO) {
        val req = Request.Builder().url(url(path)).header("Depth", "0").method("PROPFIND", null).build()
        call(req).use { it.code == 207 || it.isSuccessful }
    }

    override suspend fun writeFile(path: String, block: suspend (OutputStream) -> Unit) =
        withContext(Dispatchers.IO) {
            val segs = splitPath(path)
            val staging = File(context.cacheDir, "webdav-upload").apply { mkdirs() }
            val tmp = File.createTempFile("up", ".part", staging)
            try {
                tmp.outputStream().buffered().use { block(it) }
                mkcols(segs.dropLast(1).joinToString("/"))
                val req = Request.Builder().url(url(path))
                    .put(tmp.asRequestBody("application/octet-stream".toMediaType()))
                    .build()
                call(req).ensure("Upload $path").close()
            } finally {
                tmp.delete()
            }
        }

    override suspend fun <T> readFile(path: String, block: suspend (InputStream) -> T): T =
        withContext(Dispatchers.IO) {
            call(Request.Builder().url(url(path)).get().build()).ensure("Download $path").use { r ->
                r.body!!.byteStream().use { block(it) }
            }
        }

    override suspend fun deleteRecursive(path: String) {
        withContext(Dispatchers.IO) {
            call(Request.Builder().url(url(path, dir = true)).delete().build()).ensure("Delete $path", 404).close()
            knownDirs.removeAll { it == path || it.startsWith("$path/") }
        }
    }

    override suspend fun test() {
        withContext(Dispatchers.IO) {
            val probe = "TriBackup/.write-test"
            writeFile(probe) { it.write("ok".toByteArray()) }
            call(Request.Builder().url(url(probe)).delete().build()).ensure("Delete test file", 404).close()
        }
    }
}
