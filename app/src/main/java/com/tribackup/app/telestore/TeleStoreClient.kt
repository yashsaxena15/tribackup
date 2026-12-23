package com.tribackup.app.telestore

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit

/** The TeleStore server refused a request ([status] 0: no answer that could be read). */
class TeleStoreException(val status: Int, message: String) : IOException(message)

@Serializable
data class TsLogin(@SerialName("auth_token") val token: String, val username: String? = null)

@Serializable
data class TsDirectConfig(
    @SerialName("api_id") val apiId: Int,
    @SerialName("api_hash") val apiHash: String,
    @SerialName("part_size") val partSize: Long = 1950L * 1024 * 1024,
)

/** One message a file becomes: the whole file, or one 1.95 GB part of a big one. */
@Serializable
data class TsPart(
    @SerialName("part_index") val index: Int,
    val start: Long,
    val length: Long,
    @SerialName("file_name") val fileName: String,
    val caption: String,
)

/** Where a new file goes (the storage channel) and how it is cut. */
@Serializable
data class TsPlan(
    @SerialName("chat_id") val chatId: Long,
    val path: String,
    @SerialName("file_name") val fileName: String,
    val parts: List<TsPart>,
)

@Serializable
data class TsSaved(val file: SavedFile? = null) {
    @Serializable
    data class SavedFile(val id: String)
}

/** One message of the storage channel holding (part of) a file. */
@Serializable
data class TsPlace(
    @SerialName("chat_id") val chatId: Long,
    @SerialName("message_id") val messageId: Long,
    val size: Long,
    val start: Long = 0,
)

@Serializable
data class TsLocation(val id: String, val name: String, val size: Long, val parts: List<TsPlace>)

/** A file or folder in TeleStore. */
@Serializable
data class TsItem(
    val id: String,
    @SerialName("file_name") val name: String,
    @SerialName("file_type") val type: String? = null,
    @SerialName("file_size") val size: Long? = null,
    @SerialName("file_path") val path: String = "/",
) {
    val isFolder get() = type == "folder"
}

@Serializable
private data class TsPage(val files: List<TsItem> = emptyList(), val pagination: Pagination? = null) {
    @Serializable
    data class Pagination(@SerialName("has_next") val hasNext: Boolean = false)
}

@Serializable
data class TsProfile(@SerialName("telegram_user_id") val telegramId: Long? = null, val username: String? = null)

@Serializable
private data class TsIndexChat(@SerialName("index_chat_id") val chatId: Long? = null)

/**
 * The few calls TriBackup makes to a TeleStore server: signing in, folders, and the "straight to
 * Telegram" upload steps (the same ones TeleStore's own apps use). File bytes go between this phone
 * and the person's Telegram storage channel; the server only records where they are.
 */
class TeleStoreClient(server: String, private val token: String?) {
    val baseUrl: HttpUrl = normalize(server)

    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.MINUTES)
        .addInterceptor { chain ->
            val r = chain.request()
            chain.proceed(if (token != null) r.newBuilder().header("X-Auth-Token", token).build() else r)
        }
        .build()

    suspend fun login(username: String, password: String): TsLogin = post("auth/login", buildJsonObject {
        put("username", username.trim())
        put("password", password)
        put("device", "android")
    })

    suspend fun logout() {
        runCatching { withContext(Dispatchers.IO) { execute(Request.Builder().url(url("auth/logout")).post("{}".toRequestBody(JSON)).build()).close() } }
    }

    suspend fun profile(): TsProfile = get(url("user/profile"))

    /** The person's Telegram storage channel, or null when it isn't set up yet. */
    suspend fun storageChat(): Long? = get<TsIndexChat>(url("user/index-chat")).chatId

    suspend fun directConfig(): TsDirectConfig = get(url("direct/config"))

    suspend fun prepare(folder: String, name: String, size: Long): TsPlan = post("direct/prepare", buildJsonObject {
        put("path", folder)
        put("filename", name)
        put("filesize", size)
    })

    /** Saves a file whose parts ([messages]: part index to message id) are in the storage channel. */
    suspend fun complete(folder: String, name: String, size: Long, messages: Map<Int, Long>): TsSaved = post("direct/complete", buildJsonObject {
        put("path", folder)
        put("filename", name)
        put("filesize", size)
        put("parts", buildJsonArray {
            messages.toSortedMap().forEach { (index, id) ->
                add(buildJsonObject { put("part_index", index); put("message_id", id) })
            }
        })
    })

    suspend fun locate(fileId: String): TsLocation = get(url("direct/locate").newBuilder().addPathSegment(fileId).build())

    /** Makes every folder along [fullPath] ("/Home/TriBackup/apps/…"); fine if they exist. */
    suspend fun createFolderPath(fullPath: String) {
        post<JsonObject>("folders/create-path", buildJsonObject { put("fullPath", fullPath) })
    }

    /** Everything directly inside [folder] (all pages). */
    suspend fun list(folder: String): List<TsItem> {
        val out = mutableListOf<TsItem>()
        var page = 1
        while (true) {
            val reply = get<TsPage>(
                url("files").newBuilder()
                    .addQueryParameter("path", folder)
                    .addQueryParameter("page", page.toString())
                    .addQueryParameter("page_size", "500")
                    .addQueryParameter("sort_by", "name")
                    .addQueryParameter("sort_order", "asc")
                    .build()
            )
            out += reply.files
            if (reply.pagination?.hasNext != true || reply.files.isEmpty()) break
            page++
        }
        return out
    }

    /** Deletes a file, or a folder with everything in it, for good (its Telegram messages too). */
    suspend fun delete(id: String) {
        post<JsonObject>("files/delete", buildJsonObject { put("file_id", id) })
    }

    /** The file's bytes through the server (for small files, and phones without Telegram). */
    suspend fun <T> download(item: TsItem, block: suspend (InputStream) -> T): T = withContext(Dispatchers.IO) {
        val u = baseUrl.newBuilder().addPathSegment("dl").addPathSegment(item.name).addQueryParameter("file_id", item.id).build()
        execute(Request.Builder().url(u).get().build()).use { r -> r.body!!.byteStream().use { block(it) } }
    }

    // ── Plumbing ──
    private fun url(path: String): HttpUrl = baseUrl.newBuilder().addPathSegments(path).build()

    private suspend inline fun <reified T> get(url: HttpUrl): T = call(Request.Builder().url(url).get().build())

    private suspend inline fun <reified T> post(path: String, body: JsonObject): T =
        call(Request.Builder().url(url(path)).post(body.toString().toRequestBody(JSON)).build())

    private suspend inline fun <reified T> call(request: Request): T = withContext(Dispatchers.IO) {
        val text = execute(request).use { it.body?.string().orEmpty() }
        try {
            json.decodeFromString<T>(text)
        } catch (e: SerializationException) {
            throw TeleStoreException(0, "TeleStore sent a reply TriBackup couldn't read. Update TeleStore or TriBackup.")
        }
    }

    private fun execute(request: Request): Response {
        val response = try {
            http.newCall(request).execute()
        } catch (e: IOException) {
            throw TeleStoreException(0, "Couldn't reach ${baseUrl.host}. Check your connection.")
        }
        if (response.isSuccessful) return response
        val message = response.use { errorMessage(it) }
        throw when (response.code) {
            401 -> TeleStoreException(401, message ?: "TeleStore signed TriBackup out. Sign in again in Settings.")
            else -> TeleStoreException(response.code, message ?: "TeleStore answered with an error (${response.code}).")
        }
    }

    companion object {
        private val JSON = "application/json".toMediaType()
        val json = Json { ignoreUnknownKeys = true; explicitNulls = false; coerceInputValues = true }

        /** "telestore.example.com" or a full address, as an http(s) URL ending in "/". */
        fun normalize(server: String): HttpUrl {
            var s = server.trim()
            if (s.startsWith("http://", ignoreCase = true)) {
                throw TeleStoreException(0, "Android blocks http:// addresses because they aren't encrypted. Use your server's https:// address.")
            }
            if (!s.startsWith("https://", ignoreCase = true)) s = "https://$s"
            if (!s.endsWith("/")) s += "/"
            return s.toHttpUrl()
        }

        /** FastAPI's {"detail": "..."} as one readable line. */
        private fun errorMessage(response: Response): String? {
            val text = runCatching { response.body?.string() }.getOrNull()?.takeIf { it.isNotBlank() } ?: return null
            val detail = runCatching { json.parseToJsonElement(text).jsonObject["detail"] }.getOrNull() ?: return null
            return when (detail) {
                is JsonPrimitive -> detail.contentOrNull
                is JsonArray -> detail.mapNotNull { (it as? JsonObject)?.get("msg")?.jsonPrimitive?.contentOrNull }.joinToString("; ").ifBlank { null }
                else -> null
            }
        }
    }
}
