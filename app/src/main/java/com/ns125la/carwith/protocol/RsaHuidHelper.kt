package com.ns125la.carwith.protocol

import java.nio.charset.StandardCharsets
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.util.Base64
import javax.crypto.Cipher

/**
 * Generates a 1024-bit RSA keypair and signs/encrypts the dashboard HUID with the private key
 * using RSA/ECB/PKCS1Padding, matching net.easyconn.carman.utils.RSAUtil.
 */
object RsaHuidHelper {
    private val keyPair: KeyPair by lazy {
        KeyPairGenerator.getInstance("RSA").apply {
            initialize(1024)
        }.generateKeyPair()
    }

    val publicKeyBase64: String by lazy {
        Base64.getEncoder().encodeToString(keyPair.public.encoded)
    }

    fun encryptHuid(huid: String): String {
        if (huid.isEmpty()) return ""
        val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")
        cipher.init(Cipher.ENCRYPT_MODE, keyPair.private)
        val encrypted = cipher.doFinal(huid.toByteArray(StandardCharsets.UTF_8))
        return Base64.getEncoder().encodeToString(encrypted)
    }
}
