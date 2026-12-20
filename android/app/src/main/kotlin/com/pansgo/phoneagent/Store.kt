// SPDX-License-Identifier: Apache-2.0
// Token storage adapted from MuseDive (notef-neighbor/musedive-android, Apache-2.0)
// PairingStore: AES-256-GCM key in Android Keystore, ciphertext in SharedPreferences.
package com.pansgo.phoneagent

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class Store(context: Context) {
    private val prefs = context.getSharedPreferences("phone_agent", Context.MODE_PRIVATE)

    var deviceId: String
        get() = prefs.getString("device_id", "phone-1") ?: "phone-1"
        set(v) = prefs.edit().putString("device_id", v.trim()).apply()

    var relayUrl: String
        get() = prefs.getString("relay_url", DEFAULT_RELAY) ?: DEFAULT_RELAY
        set(v) = prefs.edit().putString("relay_url", v.trim()).apply()

    var blacklistText: String
        get() = prefs.getString("blacklist", DEFAULT_BLACKLIST) ?: DEFAULT_BLACKLIST
        set(v) = prefs.edit().putString("blacklist", v).apply()

    fun blacklist(): Set<String> =
        blacklistText.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.toSet()

    fun saveToken(token: String) {
        if (token.isBlank()) return
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val sealed = cipher.iv + cipher.doFinal(token.trim().encodeToByteArray())
        prefs.edit().putString("token_blob", Base64.encodeToString(sealed, Base64.NO_WRAP)).apply()
    }

    fun loadToken(): String? {
        val blob = prefs.getString("token_blob", null) ?: return null
        return runCatching {
            val bytes = Base64.decode(blob, Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, IV_BYTES))
            cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES).decodeToString()
        }.getOrNull()
    }

    fun hasToken(): Boolean = prefs.contains("token_blob")

    fun clearToken() = prefs.edit().remove("token_blob").apply()

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    companion object {
        const val DEFAULT_RELAY = "wss://your-relay.example.com/phone-ws"
        private const val KEY_ALIAS = "phone_agent_token"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV_BYTES = 12

        // Default-deny placeholders: banking / payment / chat / SMS / system surfaces.
        // Editable in the app settings; one package name per line.
        val DEFAULT_BLACKLIST = """
            # 微信 / 支付宝 / 短信
            com.tencent.mm
            com.eg.android.AlipayGphone
            com.android.mms
            com.google.android.apps.messaging
            com.samsung.android.messaging
            # 银行类（占位，按需增删）
            com.icbc
            com.chinamworld.main
            com.android.bankabc
            com.boc.bocsoft
            com.ccb.longjiLife
            com.cmbchina.ccd.pluto.cmbActivity
            com.bankcomm.Bankcomm
            com.psbc.mobilebank
            # 系统与安装器（防绕过）
            com.android.settings
            com.android.packageinstaller
            com.google.android.packageinstaller
            com.android.permissioncontroller
            com.google.android.permissioncontroller
            com.pansgo.phoneagent
        """.trimIndent()
    }
}
