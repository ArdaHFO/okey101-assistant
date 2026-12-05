package com.okey101.assistant.ai

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal object SecureApiKey {
    private const val KEYSTORE = "AndroidKeyStore"
    private const val ALIAS = "okey101_ai_api_key_v1"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private var cached: Pair<String, String>? = null

    @Synchronized
    fun encrypt(value: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key(create = true))
        val iv = Base64.encodeToString(cipher.iv, Base64.NO_WRAP)
        val bytes = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        val encrypted = "$iv.${Base64.encodeToString(bytes, Base64.NO_WRAP)}"
        cached = encrypted to value
        return encrypted
    }

    @Synchronized
    fun decrypt(encrypted: String): String {
        cached?.takeIf { it.first == encrypted }?.let { return it.second }
        val (iv, bytes) = encrypted.split('.', limit = 2)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(
            Cipher.DECRYPT_MODE,
            key(create = false),
            GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)),
        )
        return cipher.doFinal(Base64.decode(bytes, Base64.NO_WRAP)).toString(Charsets.UTF_8).also {
            cached = encrypted to it
        }
    }

    @Synchronized
    fun clearCache() {
        cached = null
    }

    private fun key(create: Boolean): SecretKey {
        val store = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        check(create) { "AI anahtarının şifreleme anahtarı bulunamadı." }
        val spec = KeyGenParameterSpec.Builder(
            ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).apply { init(spec) }.generateKey()
    }
}
