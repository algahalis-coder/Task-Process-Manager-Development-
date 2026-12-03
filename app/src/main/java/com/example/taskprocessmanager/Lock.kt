package com.example.taskprocessmanager

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.CancellationSignal
import android.os.SystemClock
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/** Aksi yang bisa dikunci. SETTINGS = mengubah pengaturan kunci itu sendiri (selalu dikunci bila kunci aktif). */
enum class LockKind { MODE, TREE, SYSTEM, FOLDER, SETTINGS }

/** Penyimpanan PIN aplikasi: hanya hash (PBKDF2 + garam), tidak pernah PIN aslinya. */
class PinStore(context: Context) {

    private val prefs = context.getSharedPreferences("lock", Context.MODE_PRIVATE)

    fun isSet(): Boolean = prefs.getString("hash", null) != null

    fun save(pin: String) {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        prefs.edit()
            .putString("salt", salt.toHex())
            .putString("hash", hash(pin, salt).toHex())
            .putInt("fails", 0)
            .putLong("until", 0L)
            .apply()
    }

    sealed interface Result {
        data object Ok : Result
        data class Wrong(val left: Int) : Result
        data class Wait(val seconds: Int) : Result
    }

    fun verify(pin: String): Result {
        val now = System.currentTimeMillis()
        val until = prefs.getLong("until", 0L)
        if (now < until) return Result.Wait(((until - now) / 1000L).toInt() + 1)

        val salt = prefs.getString("salt", null)?.fromHex() ?: return Result.Ok
        val saved = prefs.getString("hash", null)?.fromHex() ?: return Result.Ok
        if (MessageDigest.isEqual(saved, hash(pin, salt))) {
            prefs.edit().putInt("fails", 0).putLong("until", 0L).apply()
            return Result.Ok
        }
        val fails = prefs.getInt("fails", 0) + 1
        val e = prefs.edit().putInt("fails", fails)
        if (fails % MAX_TRIES == 0) {
            val wait = (30L * (fails / MAX_TRIES)).coerceAtMost(600L)
            e.putLong("until", now + wait * 1000L)
            e.apply()
            return Result.Wait(wait.toInt())
        }
        e.apply()
        return Result.Wrong(MAX_TRIES - fails % MAX_TRIES)
    }

    private fun hash(pin: String, salt: ByteArray): ByteArray =
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(PBEKeySpec(pin.toCharArray(), salt, 60_000, 256)).encoded

    private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }

    private fun String.fromHex() = ByteArray(length / 2) { substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    private companion object {
        const val MAX_TRIES = 5
    }
}

class PinPrompt(val onOk: () -> Unit)

class PinSetup(val onDone: (Boolean) -> Unit)

/**
 * Pengendali Kunci Aplikasi. Jalur 1: kunci layar / sidik jari HP (verifikasi bawaan Android).
 * Jalur 2: PIN milik aplikasi, bila HP tidak punya kunci layar. Kalau kunci yang dipilih tidak
 * tersedia lagi (mis. kunci layar HP dilepas), kunci dianggap tidak aktif, bukan mengunci selamanya.
 */
class AuthController(private val activity: Activity, private val vm: MonitorViewModel) {

    val pinStore = PinStore(activity)

    var pinPrompt by mutableStateOf<PinPrompt?>(null)
    var pinSetup by mutableStateOf<PinSetup?>(null)

    fun phoneSecure(): Boolean = try {
        activity.getSystemService(KeyguardManager::class.java)?.isDeviceSecure == true
    } catch (e: Exception) {
        false
    }

    /** Kunci yang dipilih benar-benar bisa dipakai sekarang. */
    fun available(s: AppSettings): Boolean =
        if (s.lockSource == 0) phoneSecure() else pinStore.isSet()

    /** Kunci hidup dan bisa dipakai. */
    fun isActive(s: AppSettings): Boolean = s.lockEnabled && available(s)

    private fun required(kind: LockKind, s: AppSettings): Boolean = when (kind) {
        LockKind.MODE -> s.lockMode
        LockKind.TREE -> s.lockTree
        LockKind.SYSTEM -> s.lockSystem
        LockKind.FOLDER -> s.lockFolder
        LockKind.SETTINGS -> true
    }

    /** Jalankan [action]; minta verifikasi dulu bila aksi ini dikunci. Tenggang 60 detik setelah verifikasi. */
    fun guard(kind: LockKind, action: () -> Unit) {
        val s = vm.state.value.settings
        if (!isActive(s) || !required(kind, s)) {
            action()
            return
        }
        if (SystemClock.elapsedRealtime() - vm.lastActionAuth < GRACE_MS && vm.lastActionAuth > 0) {
            action()
            return
        }
        authenticate(s) {
            vm.lastActionAuth = SystemClock.elapsedRealtime()
            action()
        }
    }

    /** Buka kunci layar awal aplikasi. */
    fun unlockApp() {
        val s = vm.state.value.settings
        if (!isActive(s)) {
            vm.setLocked(false)
            return
        }
        authenticate(s) { vm.setLocked(false) }
    }

    /** Verifikasi biasa (dipakai saat menghidupkan kunci, untuk membuktikan jalurnya berfungsi). */
    fun verify(source: Int, onOk: () -> Unit) {
        if (source == 0) phoneAuth(onOk) else pinPrompt = PinPrompt(onOk)
    }

    private fun authenticate(s: AppSettings, onOk: () -> Unit) {
        verify(s.lockSource, onOk)
    }

    private fun phoneAuth(onOk: () -> Unit) {
        try {
            val flags = BiometricManager.Authenticators.BIOMETRIC_WEAK or
                BiometricManager.Authenticators.DEVICE_CREDENTIAL
            val prompt = BiometricPrompt.Builder(activity)
                .setTitle(activity.getString(R.string.lock_auth_title))
                .setAllowedAuthenticators(flags)
                .build()
            prompt.authenticate(
                CancellationSignal(),
                activity.mainExecutor,
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                        onOk()
                    }
                },
            )
        } catch (e: Exception) {
            // Verifikasi HP tidak bisa ditampilkan: jangan kunci pengguna di luar.
            onOk()
        }
    }

    fun setupPin(onDone: (Boolean) -> Unit) {
        pinSetup = PinSetup(onDone)
    }

    private companion object {
        const val GRACE_MS = 60_000L
    }
}

@Composable
fun PinDialog(auth: AuthController) {
    val req = auth.pinPrompt ?: return
    var pin by remember(req) { mutableStateOf("") }
    var error by remember(req) { mutableStateOf<String?>(null) }
    val wrongText = stringResource(R.string.lock_pin_wrong)
    val waitText = stringResource(R.string.lock_pin_wait)

    fun submit() {
        when (val r = auth.pinStore.verify(pin)) {
            PinStore.Result.Ok -> {
                auth.pinPrompt = null
                req.onOk()
            }
            is PinStore.Result.Wrong -> {
                error = wrongText.format(r.left)
                pin = ""
            }
            is PinStore.Result.Wait -> {
                error = waitText.format(r.seconds)
                pin = ""
            }
        }
    }

    AlertDialog(
        onDismissRequest = { auth.pinPrompt = null },
        title = { Text(stringResource(R.string.lock_pin_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = pin,
                    onValueChange = { v -> if (v.length <= 8 && v.all { it.isDigit() }) pin = v },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    label = { Text(stringResource(R.string.lock_pin_field)) },
                )
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            TextButton(onClick = { submit() }, enabled = pin.length >= 4) { Text(stringResource(R.string.lock_ok)) }
        },
        dismissButton = {
            TextButton(onClick = { auth.pinPrompt = null }) { Text(stringResource(R.string.menu_cancel)) }
        },
    )
}

@Composable
fun PinSetupDialog(auth: AuthController) {
    val req = auth.pinSetup ?: return
    var pin by remember(req) { mutableStateOf("") }
    var again by remember(req) { mutableStateOf("") }
    val mismatch = again.isNotEmpty() && again != pin

    fun close(ok: Boolean) {
        auth.pinSetup = null
        req.onDone(ok)
    }

    AlertDialog(
        onDismissRequest = { close(false) },
        title = { Text(stringResource(R.string.lock_setup_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.lock_setup_note), style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(
                    value = pin,
                    onValueChange = { v -> if (v.length <= 8 && v.all { it.isDigit() }) pin = v },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    label = { Text(stringResource(R.string.lock_setup_new)) },
                )
                OutlinedTextField(
                    value = again,
                    onValueChange = { v -> if (v.length <= 8 && v.all { it.isDigit() }) again = v },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    label = { Text(stringResource(R.string.lock_setup_again)) },
                    isError = mismatch,
                )
                if (mismatch) {
                    Text(
                        stringResource(R.string.lock_setup_mismatch),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    auth.pinStore.save(pin)
                    close(true)
                },
                enabled = pin.length >= 4 && pin == again,
            ) { Text(stringResource(R.string.save)) }
        },
        dismissButton = { TextButton(onClick = { close(false) }) { Text(stringResource(R.string.menu_cancel)) } },
    )
}

/** Layar penutup saat aplikasi terkunci. */
@Composable
fun LockScreen(auth: AuthController) {
    LaunchedEffect(Unit) { auth.unlockApp() }
    Surface(
        // Menelan semua sentuhan supaya layar di bawahnya tidak bisa disentuh selama terkunci.
        Modifier.fillMaxSize().pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    awaitPointerEvent().changes.forEach { it.consume() }
                }
            }
        },
        color = MaterialTheme.colorScheme.background,
    ) {
        Column(
            Modifier.fillMaxSize().padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleLarge)
            Text(
                stringResource(R.string.lock_screen_note),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(vertical = 16.dp),
            )
            Button(onClick = { auth.unlockApp() }, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.lock_unlock))
            }
        }
    }
}
