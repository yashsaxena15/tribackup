package com.tribackup.app.telestore

import android.content.Context
import android.os.Build
import com.tribackup.app.BuildConfig
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.drinkless.tdlib.Client
import org.drinkless.tdlib.TdApi
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Where signing in to Telegram on this phone is. */
sealed interface TgState {
    /** TDLib isn't on this phone (not a 64-bit ARM phone). */
    data object Unavailable : TgState
    /** Not started yet: TeleStore hasn't been signed in to. */
    data object Idle : TgState
    data object Starting : TgState
    data object SignedOut : TgState
    data class WaitCode(val phone: String, val via: String) : TgState
    data class WaitPassword(val hint: String) : TgState
    /** Signing in by QR code: [link] shown as a QR code and scanned in Telegram on another phone. */
    data class WaitQr(val link: String) : TgState
    data class Ready(val name: String) : TgState
    /** A step this app can't do (a new Telegram account, an email check): finish it in Telegram first. */
    data class Unsupported(val what: String) : TgState
}

class TgException(val code: Int, message: String) : java.io.IOException(message)

/**
 * The person's own Telegram account on this phone, through TDLib (Telegram's official library).
 * Backups are sent with it straight to their TeleStore storage channel. Its session stays in the
 * app's private storage; the TeleStore server never sees it. (From TeleStore's Android app.)
 */
class TelegramAccount(private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow<TgState>(TgState.Idle)
    val state: StateFlow<TgState> = _state.asStateFlow()
    private val updates = MutableSharedFlow<TdApi.Object>(extraBufferCapacity = 512)
    @Volatile private var client: Client? = null
    @Volatile private var config: TsDirectConfig? = null
    private var phone = ""

    val available: Boolean by lazy { runCatching { System.loadLibrary("tdjni"); true }.getOrDefault(false) }

    /** Starts TDLib with TeleStore's Telegram app ID; a saved session signs in by itself. */
    @Synchronized
    fun start(config: TsDirectConfig) {
        if (!available) {
            _state.value = TgState.Unavailable
            return
        }
        this.config = config
        if (client != null) return
        _state.value = TgState.Starting
        runCatching { Client.execute(TdApi.SetLogVerbosityLevel(1)) }
        client = Client.create({ onUpdate(it) }, null, null)
    }

    /** Waits (up to [timeoutMs]) until Telegram has said whether it's signed in. */
    suspend fun settled(timeoutMs: Long = 30_000): TgState =
        withTimeoutOrNull(timeoutMs) { state.first { it !is TgState.Starting && it !is TgState.Idle } } ?: state.value

    private fun onUpdate(update: TdApi.Object) {
        when (update) {
            is TdApi.UpdateAuthorizationState -> onAuthorization(update.authorizationState)
            is TdApi.UpdateMessageSendSucceeded -> sent(update.oldMessageId, Result.success(update.message))
            is TdApi.UpdateMessageSendFailed -> sent(update.oldMessageId, Result.failure(TgException(update.error.code, friendly(update.error.message))))
            else -> updates.tryEmit(update)
        }
    }

    // ── Sending: Telegram first answers with a temporary message, then reports when it's really sent ──
    private val waiting = ConcurrentHashMap<Long, CompletableDeferred<TdApi.Message>>()
    private val early = ConcurrentHashMap<Long, Result<TdApi.Message>>()

    private fun sent(oldId: Long, result: Result<TdApi.Message>) {
        val wait = waiting.remove(oldId)
        if (wait == null) early[oldId] = result else result.fold({ wait.complete(it) }, { wait.completeExceptionally(it) })
    }

    /**
     * Sends [file] to [chatId] as a document with [caption] and returns its message id as the
     * TeleStore server knows it. [onProgress] gets the bytes sent so far. Stopped halfway, the
     * half-sent message is taken back.
     */
    suspend fun sendDocument(chatId: Long, file: File, caption: String, onProgress: (Long) -> Unit): Long = withContext(Dispatchers.IO) {
        ensureChat(chatId)
        val content = TdApi.InputMessageDocument(
            TdApi.InputDocument(TdApi.InputFileLocal(file.path), null, true),
            TdApi.FormattedText(caption, arrayOf()),
        )
        val pending = send(TdApi.SendMessage(chatId, null, null, null, null, content))
        val fileId = (pending.content as? TdApi.MessageDocument)?.document?.document?.id
        val done = try {
            awaitSent(pending, fileId, onProgress)
        } catch (e: kotlinx.coroutines.CancellationException) {
            withContext(NonCancellable) { runCatching { send(TdApi.DeleteMessages(chatId, longArrayOf(pending.id), true)) } }
            throw e
        }
        done.id shr 20 // TDLib numbers messages as the server's id × 2^20
    }

    /** Deletes messages (ids as the TeleStore server knows them) from [chatId] for everyone. */
    suspend fun deleteMessages(chatId: Long, ids: Collection<Long>) {
        send(TdApi.DeleteMessages(chatId, ids.map { it shl 20 }.toLongArray(), true))
    }

    private suspend fun awaitSent(pending: TdApi.Message, fileId: Int?, onProgress: (Long) -> Unit): TdApi.Message = coroutineScope {
        val progress = launch {
            if (fileId != null) updates.collect { u -> if (u is TdApi.UpdateFile && u.file.id == fileId) onProgress(u.file.remote.uploadedSize) }
        }
        try {
            early.remove(pending.id)?.let { return@coroutineScope it.getOrThrow() }
            val wait = CompletableDeferred<TdApi.Message>()
            waiting[pending.id] = wait
            early.remove(pending.id)?.let { waiting.remove(pending.id); return@coroutineScope it.getOrThrow() }
            wait.await()
        } finally {
            waiting.remove(pending.id)
            progress.cancel()
        }
    }

    // ── The storage channel ──
    private val knownChats = ConcurrentHashMap.newKeySet<Long>()

    /** Makes sure Telegram on this phone knows the storage channel (a fresh sign-in knows no chats). */
    suspend fun ensureChat(chatId: Long) {
        if (chatId in knownChats) return
        if (runCatching { send(TdApi.GetChat(chatId)) }.isFailure && !openChannelDirectly(chatId)) {
            var found = false
            for (round in 0 until 50) {
                val more = runCatching { send(TdApi.LoadChats(TdApi.ChatListMain(), 100)) }
                found = runCatching { send(TdApi.GetChat(chatId)) }.isSuccess
                if (found || more.isFailure) break
            }
            if (!found) throw TgException(404, "This Telegram account isn't in your TeleStore storage channel. " +
                "Sign in with the account that owns the channel.")
        }
        knownChats += chatId
    }

    /** A channel is opened by its id straight away (no going through every chat) when this account is in it. */
    private suspend fun openChannelDirectly(chatId: Long): Boolean {
        val supergroupId = -chatId - 1_000_000_000_000L
        if (supergroupId <= 0) return false
        return runCatching {
            send(TdApi.CreateSupergroupChat(supergroupId, false))
            val group = send(TdApi.GetSupergroup(supergroupId))
            group.status !is TdApi.ChatMemberStatusLeft && group.status !is TdApi.ChatMemberStatusBanned
        }.getOrDefault(false)
    }

    // ── Reading back (restore) ──

    /**
     * Fetches one message's whole file into Telegram's cache on this phone and returns it.
     * [onProgress] gets the bytes fetched so far. Delete it with [dropFile] once read.
     */
    suspend fun fetch(chatId: Long, messageId: Long, size: Long, onProgress: (Long) -> Unit): Pair<Int, File> {
        ensureChat(chatId)
        val msg = send(TdApi.GetMessage(chatId, messageId shl 20))
        val file = when (val c = msg.content) {
            is TdApi.MessageDocument -> c.document.document
            is TdApi.MessageVideo -> c.video.video
            is TdApi.MessageAudio -> c.audio.audio
            else -> null
        } ?: throw TgException(404, "That Telegram message has no file.")
        send(TdApi.DownloadFile(file.id, 16, 0, 0, false))
        var lastHave = -1L
        var lastMove = System.nanoTime()
        while (true) {
            val f = send(TdApi.GetFile(file.id))
            val have = f.local.downloadedSize
            if (f.local.isDownloadingCompleted && f.local.path.isNotEmpty()) return file.id to File(f.local.path)
            onProgress(have)
            val now = System.nanoTime()
            if (have != lastHave) {
                lastHave = have
                lastMove = now
            } else if (now - lastMove > STALL_NS) {
                if (!f.local.isDownloadingActive) send(TdApi.DownloadFile(file.id, 16, 0, 0, false))
                if (now - lastMove > 4 * STALL_NS) throw TgException(0, "Telegram stopped sending this backup. Try again.")
            }
            delay(250)
        }
    }

    /** Deletes Telegram's copy of a fetched file on this phone. */
    suspend fun dropFile(fileId: Int) {
        runCatching { send(TdApi.CancelDownloadFile(fileId, false)) }
        runCatching { send(TdApi.DeleteFile(fileId)) }
    }

    // ── Signing in ──
    private fun onAuthorization(auth: TdApi.AuthorizationState) {
        when (auth) {
            is TdApi.AuthorizationStateWaitTdlibParameters -> scope.launch {
                runCatching { send(parameters()) }.onFailure { _state.value = TgState.Unsupported(it.message ?: "Telegram couldn't start") }
            }
            is TdApi.AuthorizationStateWaitPhoneNumber -> _state.value = TgState.SignedOut
            is TdApi.AuthorizationStateWaitCode -> _state.value = TgState.WaitCode(phone, via(auth.codeInfo?.type))
            is TdApi.AuthorizationStateWaitPassword -> _state.value = TgState.WaitPassword(auth.passwordHint.orEmpty())
            is TdApi.AuthorizationStateWaitOtherDeviceConfirmation -> _state.value = TgState.WaitQr(auth.link)
            is TdApi.AuthorizationStateReady -> scope.launch {
                val me = runCatching { send(TdApi.GetMe()) }.getOrNull()
                val name = listOfNotNull(me?.firstName, me?.lastName).joinToString(" ").ifBlank { "your Telegram account" }
                _state.value = TgState.Ready(name)
            }
            is TdApi.AuthorizationStateLoggingOut, is TdApi.AuthorizationStateClosing -> _state.value = TgState.Starting
            is TdApi.AuthorizationStateClosed -> {
                // After signing out TDLib closes; a new client waits for the next sign-in
                synchronized(this) { client = null }
                knownChats.clear()
                config?.let { start(it) }
            }
            else -> _state.value = TgState.Unsupported(
                "Telegram needs a step TriBackup can't do. Finish signing in in the Telegram app, then try again.",
            )
        }
    }

    private fun parameters() = TdApi.SetTdlibParameters().apply {
        val c = config!!
        useTestDc = false
        databaseDirectory = File(context.noBackupFilesDir, "tdlib").path
        filesDirectory = File(context.cacheDir, "tdlib-files").path
        databaseEncryptionKey = ByteArray(0)
        useFileDatabase = true
        useChatInfoDatabase = true
        useMessageDatabase = false
        useSecretChats = false
        apiId = c.apiId
        apiHash = c.apiHash
        systemLanguageCode = "en"
        deviceModel = "TriBackup for Android (${Build.MANUFACTURER} ${Build.MODEL})".take(64)
        systemVersion = "Android ${Build.VERSION.RELEASE}"
        applicationVersion = BuildConfig.VERSION_NAME
    }

    private fun via(type: TdApi.AuthenticationCodeType?): String = when (type) {
        is TdApi.AuthenticationCodeTypeTelegramMessage -> "in your Telegram app"
        is TdApi.AuthenticationCodeTypeSms -> "by SMS"
        is TdApi.AuthenticationCodeTypeCall, is TdApi.AuthenticationCodeTypeFlashCall, is TdApi.AuthenticationCodeTypeMissedCall -> "by a phone call"
        else -> "to your phone"
    }

    /** Sends one request to TDLib and waits for its answer (a TDLib error becomes a [TgException]). */
    @Suppress("UNCHECKED_CAST")
    suspend fun <T : TdApi.Object> send(function: TdApi.Function<T>): T {
        val c = client ?: throw TgException(0, "Telegram isn't started. Sign in to TeleStore in Settings first.")
        return suspendCancellableCoroutine { cont ->
            c.send(function, { result ->
                if (result is TdApi.Error) cont.resumeWithException(TgException(result.code, friendly(result.message)))
                else cont.resume(result as T)
            }, { e -> cont.resumeWithException(e) })
        }
    }

    suspend fun sendPhone(number: String) {
        phone = number.filter { it.isDigit() || it == '+' }
        send(TdApi.SetAuthenticationPhoneNumber(phone, TdApi.PhoneNumberAuthenticationSettings().apply { authenticationTokens = arrayOf() }))
    }

    suspend fun startQr() {
        send(TdApi.RequestQrCodeAuthentication(longArrayOf()))
    }

    suspend fun sendCode(code: String) {
        send(TdApi.CheckAuthenticationCode(code.trim()))
    }

    suspend fun sendPassword(password: String) {
        send(TdApi.CheckAuthenticationPassword(password))
    }

    /** Leaves a half-done sign-in (a QR code showing) and starts again. */
    suspend fun restartSignIn() {
        if (client != null && _state.value !is TgState.Ready) runCatching { send(TdApi.LogOut()) }
    }

    /** Signs this phone out of Telegram (the session is ended on Telegram's side too). */
    suspend fun signOut() {
        if (client != null && _state.value is TgState.Ready) send(TdApi.LogOut())
    }

    companion object {
        private const val STALL_NS = 15_000_000_000L

        fun friendly(message: String): String = when {
            message.contains("PHONE_NUMBER_INVALID") -> "That phone number isn't valid. Use the international format, like +91 98765 43210."
            message.contains("PHONE_CODE_INVALID") -> "That code isn't right. Check the code Telegram sent and try again."
            message.contains("PHONE_CODE_EXPIRED") -> "That code has expired. Ask for a new one."
            message.contains("PASSWORD_HASH_INVALID") -> "That two-step verification password isn't right."
            message.contains("PHONE_NUMBER_BANNED") -> "Telegram has blocked this phone number."
            message.startsWith("Too Many Requests") || message.contains("FLOOD_WAIT") -> "Telegram asks to wait before trying again."
            else -> message
        }
    }
}
