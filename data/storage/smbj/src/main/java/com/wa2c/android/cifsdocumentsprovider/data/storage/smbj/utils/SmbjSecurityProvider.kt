package com.wa2c.android.cifsdocumentsprovider.data.storage.smbj.utils

import com.hierynomus.security.AEADBlockCipher
import com.hierynomus.security.Mac
import com.hierynomus.security.SecurityProvider
import com.hierynomus.security.bc.BCSecurityProvider
import com.hierynomus.security.jce.JceMac
import com.hierynomus.security.jce.JceSecurityProvider
import com.wa2c.android.cifsdocumentsprovider.common.utils.logW
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher

/**
 * Security provider of SMBJ, which uses the platform MACs and ciphers if available.
 * SMB 3 signs or encrypts every message, and the BouncyCastle ones (default of SMBJ) are so slow that they limit the transfer speed.
 * (1 MB takes about 600 ms for AES-CMAC and 900 ms for AES-GCM with BouncyCastle, and less than 10 ms with the platform ones on Pixel 6a.)
 * The others, e.g. MD4 for NTLM, are not in the platform, so BouncyCastle is used for them.
 * AES-CCM (encryption before SMB 3.1.1) is not fast in the platform, so it is made of the platform AES. (See [AesCcmCipher])
 */
internal class SmbjSecurityProvider(
    private val delegate: SecurityProvider = BCSecurityProvider(),
) : SecurityProvider by delegate {

    override fun getMac(name: String): Mac {
        val jceName = JCE_MAC_NAMES[name.uppercase(Locale.ROOT)]
        if (jceName != null && isAvailable(jceName)) {
            return JceMac(jceName, null, null)
        }
        return delegate.getMac(name)
    }

    override fun getAEADBlockCipher(name: String): AEADBlockCipher {
        if (name.uppercase(Locale.ROOT) in JCE_CIPHER_NAMES && isAvailable(name) { Cipher.getInstance(name) }) {
            return jceProvider.getAEADBlockCipher(name)
        }
        if (name.uppercase(Locale.ROOT) == CCM_NAME && AesCcmCipher.isAvailable) {
            return AesCcmCipher()
        }
        return delegate.getAEADBlockCipher(name)
    }

    companion object {
        /** SMBJ MAC names (upper case) to platform MAC names */
        private val JCE_MAC_NAMES = mapOf(
            "AESCMAC" to "AESCMAC", // SMB 3 signing
            "HMACSHA256" to "HmacSHA256", // SMB 2 signing
        )

        /** Platform cipher names (upper case) */
        private val JCE_CIPHER_NAMES = setOf(
            "AES/GCM/NOPADDING", // SMB 3.1.1 encryption
        )

        /** AES-CCM name (upper case) (SMB 3.0 and 3.0.2 encryption) */
        private const val CCM_NAME = "AES/CCM/NOPADDING"

        private val jceProvider = JceSecurityProvider()

        /** Platform algorithm availabilities */
        private val availabilities = ConcurrentHashMap<String, Boolean>()

        private fun isAvailable(jceName: String, getInstance: (String) -> Any = { javax.crypto.Mac.getInstance(it) }): Boolean {
            return availabilities.getOrPut(jceName) {
                try {
                    getInstance(jceName)
                    true
                } catch (e: Exception) {
                    logW("Platform algorithm is not available: $jceName")
                    false
                }
            }
        }
    }
}
