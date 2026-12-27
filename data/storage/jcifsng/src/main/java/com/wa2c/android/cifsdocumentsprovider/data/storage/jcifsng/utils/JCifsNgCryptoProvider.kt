package com.wa2c.android.cifsdocumentsprovider.data.storage.jcifsng.utils

import com.wa2c.android.cifsdocumentsprovider.common.utils.logW
import jcifs.util.Crypto
import org.bouncycastle.jce.provider.BouncyCastleProvider
import java.security.Provider
import java.util.Locale
import javax.crypto.Mac

/**
 * Crypto provider of JCIFS-ng, which uses the platform AES-CMAC if available.
 * SMB 3 signs every message with AES-CMAC, and the BouncyCastle one (default of JCIFS-ng) is so slow that it limits the writing speed.
 * The others, e.g. MD4 for NTLM, are not in the platform, so BouncyCastle is used for them.
 */
internal class JCifsNgCryptoProvider : Provider(NAME, 1.0, "BouncyCastle with the platform AES-CMAC") {

    private val delegate = BouncyCastleProvider()

    /** The platform AES-CMAC service, or null if not available. */
    private val platformCmac: Service? by lazy {
        try {
            Mac.getInstance(CMAC).provider.getService(MAC, CMAC)
        } catch (e: Exception) {
            logW("Platform AES-CMAC is not available: $e")
            null
        }
    }

    override fun getService(type: String, algorithm: String): Service? {
        if (type == MAC && algorithm.uppercase(Locale.ROOT) == CMAC) {
            platformCmac?.let { return it }
        }
        return delegate.getService(type, algorithm)
    }

    companion object {
        private const val NAME = "CifsDocumentsProviderJCifsNg"
        private const val MAC = "Mac"
        private const val CMAC = "AESCMAC"

        /**
         * Set this provider to JCIFS-ng. It is set only once before JCIFS-ng uses its provider.
         */
        fun init() {
            try {
                Crypto.initProvider(JCifsNgCryptoProvider())
            } catch (e: Exception) {
                // Already set
                if (Crypto.getProvider().name != NAME) logW(e)
            }
        }
    }
}
