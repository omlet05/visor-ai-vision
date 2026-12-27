package com.visorapps.aivision.domain

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.content.edit
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Hardware-backed Android Keystore (AES-256-GCM) store for optional API keys
 * (External VLM and Gemini Live). Plaintext secrets are never written to disk and never logged.
 */
class SecretStore(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    @Volatile
    private var cachedKey: SecretKey? = null

    @Synchronized
    fun saveApiKey(rawKey: String?) = saveEncrypted(KEY_EXTERNAL_VLM_API_KEY, rawKey)

    @Synchronized
    fun loadApiKey(): String? = loadEncrypted(KEY_EXTERNAL_VLM_API_KEY)

    @Synchronized
    fun hasApiKey(): Boolean = !prefs.getString(KEY_EXTERNAL_VLM_API_KEY, null).isNullOrBlank()

    @Synchronized
    fun clearApiKey() {
        prefs.edit { remove(KEY_EXTERNAL_VLM_API_KEY) }
    }

    @Synchronized
    fun setGeminiLiveApiKey(rawKey: String?) = saveEncrypted(KEY_GEMINI_LIVE_API_KEY, rawKey)

    @Synchronized
    fun getGeminiLiveApiKey(): String? = loadEncrypted(KEY_GEMINI_LIVE_API_KEY)

    @Synchronized
    fun hasGeminiLiveApiKey(): Boolean = !prefs.getString(KEY_GEMINI_LIVE_API_KEY, null).isNullOrBlank()

    @Synchronized
    fun clearGeminiLiveApiKey() {
        prefs.edit { remove(KEY_GEMINI_LIVE_API_KEY) }
    }

    private fun saveEncrypted(prefKey: String, rawValue: String?) {
        val trimmed = rawValue?.trim().orEmpty()
        if (trimmed.isEmpty()) {
            prefs.edit { remove(prefKey) }
            return
        }
        val payload = try {
            encryptWithKey(getOrCreateKey(), trimmed)
        } catch (_: GeneralSecurityException) {
            cachedKey = null
            encryptWithKey(getOrCreateKey(), trimmed)
        }
        val encoded = Base64.encodeToString(payload, Base64.NO_WRAP)
        prefs.edit { putString(prefKey, encoded) }
    }

    private fun encryptWithKey(secretKey: SecretKey, plaintext: String): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey)
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plaintext.toByteArray(StandardCharsets.UTF_8))

        val payload = ByteArray(1 + iv.size + ciphertext.size)
        payload[0] = iv.size.toByte()
        System.arraycopy(iv, 0, payload, 1, iv.size)
        System.arraycopy(ciphertext, 0, payload, 1 + iv.size, ciphertext.size)
        return payload
    }

    private fun loadEncrypted(prefKey: String): String? {
        val encoded = prefs.getString(prefKey, null) ?: return null
        return try {
            val payload = Base64.decode(encoded, Base64.NO_WRAP)
            if (payload.size < 2) {
                prefs.edit { remove(prefKey) }
                return null
            }
            val ivLength = payload[0].toInt() and 0xFF
            if (ivLength <= 0 || payload.size <= 1 + ivLength) {
                prefs.edit { remove(prefKey) }
                return null
            }
            val iv = payload.copyOfRange(1, 1 + ivLength)
            val ciphertext = payload.copyOfRange(1 + ivLength, payload.size)

            try {
                decryptWithKey(getOrCreateKey(), iv, ciphertext)
            } catch (_: GeneralSecurityException) {
                cachedKey = null
                decryptWithKey(getOrCreateKey(), iv, ciphertext)
            }
        } catch (_: Exception) {
            prefs.edit { remove(prefKey) }
            null
        }
    }

    private fun decryptWithKey(secretKey: SecretKey, iv: ByteArray, ciphertext: ByteArray): String? {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
        val plaintext = cipher.doFinal(ciphertext)
        return String(plaintext, StandardCharsets.UTF_8).takeIf { it.isNotBlank() }
    }

    private fun getOrCreateKey(): SecretKey {
        cachedKey?.let { return it }
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) {
            cachedKey = existing
            return existing
        }

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey().also { cachedKey = it }
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "visor_aivision_external_vlm_key_v1"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val GCM_TAG_BITS = 128
        const val PREFS_NAME = "visor_aivision_secrets"
        const val KEY_EXTERNAL_VLM_API_KEY = "external_vlm_api_key_enc"
        const val KEY_GEMINI_LIVE_API_KEY = "gemini_live_api_key_enc"
    }
}
