package com.aiyu.relay.core.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.aiyu.relay.core.NativeCore
import com.aiyu.relay.core.model.Computer
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
enum class ThemeMode { System, Light, Dark }

/** Release stream the app updates from (Settings > Updates). */
@Serializable
enum class UpdateChannel { Stable, Beta, Alpha }

@Serializable
data class Identity(val deviceId: String, val secretKey: String)

@Serializable
data class VaultData(
    val identity: Identity,
    val computers: List<Computer> = emptyList(),
    /** Relay on or off, the Quick Settings tile's state. */
    val enabled: Boolean = true,
    val dynamicColor: Boolean = false,
    val themeMode: ThemeMode = ThemeMode.System,
    val onboarded: Boolean = false,
    /** Package names excluded from desktop notification mirroring (doc 11 §2). Empty = allow all. */
    val blockedNotifApps: Set<String> = emptySet(),
    /** Null: follow the installed build's own channel. */
    val updateChannel: UpdateChannel? = null,
    /** Version the user answered "Later" to; the start prompt stays quiet for it. */
    val skippedUpdate: String? = null,
)

/**
 * Identity key, paired computers and settings, AES-GCM encrypted under a key
 * that never leaves the Android Keystore. Backups are off in the manifest.
 * Loads and saves on [Dispatchers.IO]; [data] is null until the first load.
 */
@Singleton
class Vault @Inject constructor(@ApplicationContext context: Context) {
    private val file = File(context.filesDir, "vault.bin")
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val _data = MutableStateFlow<VaultData?>(null)
    val data: StateFlow<VaultData?> = _data.asStateFlow()

    init {
        io.launch { _data.value = load() }
    }

    suspend fun ready(): VaultData = data.filterNotNull().first()

    /** Applies [f] after the vault has loaded and writes the result. */
    fun update(f: (VaultData) -> VaultData) {
        io.launch {
            val next = f(ready())
            _data.value = next
            save(next)
        }
    }

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return gen.generateKey()
    }

    private fun load(): VaultData {
        val existing = runCatching {
            val bytes = file.readBytes()
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, 12))
            json.decodeFromString<VaultData>(c.doFinal(bytes, 12, bytes.size - 12).decodeToString())
        }.getOrNull()
        return existing ?: fresh().also(::save)
    }

    private fun fresh(): VaultData {
        val kp = NativeCore.keypair()
        return VaultData(Identity(UUID.randomUUID().toString(), B64.encode(kp.copyOfRange(0, 32))))
    }

    private fun save(d: VaultData) {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key())
        val ct = c.doFinal(json.encodeToString(VaultData.serializer(), d).encodeToByteArray())
        val tmp = File(file.parentFile, "vault.tmp")
        tmp.writeBytes(c.iv + ct)
        tmp.renameTo(file)
    }

    private companion object {
        const val ALIAS = "relay.vault"
        val json = Json { ignoreUnknownKeys = true }
    }
}
