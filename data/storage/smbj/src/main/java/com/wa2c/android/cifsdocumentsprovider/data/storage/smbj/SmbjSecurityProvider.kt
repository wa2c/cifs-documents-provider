package com.wa2c.android.cifsdocumentsprovider.data.storage.smbj

import com.hierynomus.security.Mac
import com.hierynomus.security.SecurityProvider
import com.hierynomus.security.bc.BCSecurityProvider
import com.hierynomus.security.jce.JceMac
import com.wa2c.android.cifsdocumentsprovider.common.utils.logW
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Security provider of SMBJ, which uses the platform MACs if available.
 * SMB 3 signs every message with AES-CMAC, and the BouncyCastle one (default of SMBJ) is so slow that it limits the transfer speed.
 * (1 MB takes about 600 ms with BouncyCastle, and about 7 ms with the platform one on Pixel 6a.)
 * The others, e.g. MD4 for NTLM, are not in the platform, so BouncyCastle is used for them.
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

    companion object {
        /** SMBJ MAC names (upper case) to platform MAC names */
        private val JCE_MAC_NAMES = mapOf(
            "AESCMAC" to "AESCMAC", // SMB 3 signing
            "HMACSHA256" to "HmacSHA256", // SMB 2 signing
        )

        /** Platform MAC availabilities */
        private val availabilities = ConcurrentHashMap<String, Boolean>()

        private fun isAvailable(jceName: String): Boolean {
            return availabilities.getOrPut(jceName) {
                try {
                    javax.crypto.Mac.getInstance(jceName)
                    true
                } catch (e: Exception) {
                    logW("Platform MAC is not available: $jceName")
                    false
                }
            }
        }
    }
}
