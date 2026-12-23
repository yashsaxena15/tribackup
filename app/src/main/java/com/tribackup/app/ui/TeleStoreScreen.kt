package com.tribackup.app.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.tribackup.app.telestore.TgState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * Settings › TeleStore account: signing in to TeleStore (server, user, password), then to Telegram
 * on this phone with the account that owns the TeleStore storage channel. Backups then go straight
 * to that channel, and show in TeleStore under Home › TriBackup.
 */
@Composable
fun TeleStoreScreen(vm: MainViewModel, onClose: () -> Unit) {
    val s by vm.settings.collectAsStateWithLifecycle()
    val tg by vm.telegram.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var missing by remember { mutableStateOf<String?>(null) }
    var tested by remember { mutableStateOf<String?>(null) }
    var field by remember { mutableStateOf("") }
    val signedIn = s.telestoreTokenSealed != null

    fun step(work: suspend () -> Unit) {
        busy = true
        error = null
        scope.launch {
            try {
                work()
                field = ""
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: "That didn't work. Try again."
            } finally {
                busy = false
            }
        }
    }

    LaunchedEffect(signedIn) {
        if (signedIn) {
            runCatching { vm.startTelegram() }.onFailure { error = it.message }
            missing = runCatching { vm.teleStoreMissing() }.getOrNull()
        }
    }

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("TeleStore account", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                        TextButton(onClick = onClose) { Text("Done") }
                    }
                }
                item {
                    Text(
                        "Backups go straight from this phone to your own Telegram storage channel, with your Telegram account. " +
                            "TeleStore shows them in Files under Home › TriBackup.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                error?.let { item { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) } }

                item {
                    Panel("1. TeleStore") {
                        if (!signedIn) TeleStoreSignIn(s.telestoreUrl, s.telestoreUser, busy) { server, user, pw ->
                            step { vm.signInTeleStore(server, user, pw) }
                        } else {
                            Text("Signed in as ${s.telestoreUser} on ${s.telestoreUrl}", style = MaterialTheme.typography.bodyMedium)
                            missing?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
                            OutlinedButton(onClick = { vm.signOutTeleStore() }, enabled = !busy) { Text("Sign out of TeleStore") }
                        }
                    }
                }

                if (signedIn) item {
                    Panel("2. Telegram on this phone") {
                        when (val t = tg) {
                            TgState.Idle, TgState.Starting -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                CircularProgressIndicator(Modifier.size(24.dp))
                                Text("Starting Telegram…")
                            }
                            TgState.Unavailable -> Text(
                                "This phone can't run Telegram's library (it needs a 64-bit ARM processor), so backups can't go to Telegram from it.",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            is TgState.Unsupported -> Text(t.what, style = MaterialTheme.typography.bodyMedium)
                            TgState.SignedOut -> Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text("Sign in with the Telegram account that owns your TeleStore storage channel.", style = MaterialTheme.typography.bodyMedium)
                                Button(onClick = { step { vm.telegram.startQr() } }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                                    Text("Sign in with a QR code")
                                }
                                HorizontalDivider(Modifier.padding(vertical = 4.dp))
                                Text("Or your Telegram phone number, with the country code:", style = MaterialTheme.typography.bodyMedium)
                                OutlinedTextField(field, { field = it }, label = { Text("Phone number") }, placeholder = { Text("+91 98765 43210") },
                                    singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone), modifier = Modifier.fillMaxWidth())
                                Button(onClick = { step { vm.telegram.sendPhone(field) } }, enabled = !busy && field.isNotBlank()) { Text("Send code") }
                            }
                            is TgState.WaitQr -> Column(
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                QrCode(t.link)
                                Text(
                                    "On another phone, open Telegram › Settings › Devices › Link Desktop Device, and scan this code. It renews itself; this screen follows.",
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                                TextButton(onClick = { step { vm.telegram.restartSignIn() } }, enabled = !busy) { Text("Use my phone number instead") }
                            }
                            is TgState.WaitCode -> Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text("Telegram sent a code ${t.via}. Enter it here.", style = MaterialTheme.typography.bodyMedium)
                                OutlinedTextField(field, { field = it }, label = { Text("Code") }, singleLine = true,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
                                Button(onClick = { step { vm.telegram.sendCode(field) } }, enabled = !busy && field.isNotBlank()) { Text("Sign in") }
                            }
                            is TgState.WaitPassword -> Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text("This account has two-step verification." + if (t.hint.isNotBlank()) " Hint: ${t.hint}" else "",
                                    style = MaterialTheme.typography.bodyMedium)
                                OutlinedTextField(field, { field = it }, label = { Text("Two-step password") }, singleLine = true,
                                    visualTransformation = PasswordVisualTransformation(),
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth())
                                Button(onClick = { step { vm.telegram.sendPassword(field) } }, enabled = !busy && field.isNotBlank()) { Text("Sign in") }
                            }
                            is TgState.Ready -> Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text("Signed in as ${t.name}", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.primary)
                                Button(onClick = { tested = null; step { tested = vm.testStorageNow() } }, enabled = !busy) {
                                    Text(if (busy) "Testing…" else "Test: send a file to Telegram")
                                }
                                tested?.let { Text(it, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodyMedium) }
                                OutlinedButton(onClick = { step { vm.telegram.signOut() } }, enabled = !busy) { Text("Sign out of Telegram on this phone") }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TeleStoreSignIn(server0: String, user0: String, busy: Boolean, onSignIn: (String, String, String) -> Unit) {
    var server by remember { mutableStateOf(server0) }
    var user by remember { mutableStateOf(user0) }
    var pw by remember { mutableStateOf("") }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(server, { server = it }, label = { Text("TeleStore address") }, singleLine = true,
            placeholder = { Text("https://telestore.example.com") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), modifier = Modifier.fillMaxWidth())
        OutlinedTextField(user, { user = it }, label = { Text("Username") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(pw, { pw = it }, label = { Text("Password") }, singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth())
        Button(onClick = { onSignIn(server, user, pw) }, enabled = !busy && server.isNotBlank() && user.isNotBlank() && pw.isNotEmpty()) {
            Text("Sign in")
        }
    }
}

@Composable
private fun Panel(title: String, content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}

/** [text] as a QR code, black on white whatever the theme (cameras read it best that way). */
@Composable
private fun QrCode(text: String) {
    val bitmap = remember(text) { qrBitmap(text) }
    Image(
        bitmap = bitmap.asImageBitmap(),
        contentDescription = "QR code to sign in to Telegram",
        filterQuality = FilterQuality.None,
        modifier = Modifier.clip(RoundedCornerShape(12.dp)).background(Color.White).padding(12.dp).size(240.dp),
    )
}

private fun qrBitmap(text: String): Bitmap {
    val hints = mapOf(EncodeHintType.MARGIN to 0, EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M)
    val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, hints)
    val w = matrix.width
    val h = matrix.height
    val pixels = IntArray(w * h) { i -> if (matrix.get(i % w, i / w)) 0xFF000000.toInt() else 0xFFFFFFFF.toInt() }
    return Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
}
