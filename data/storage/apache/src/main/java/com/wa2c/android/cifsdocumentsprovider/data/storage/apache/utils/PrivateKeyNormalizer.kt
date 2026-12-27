package com.wa2c.android.cifsdocumentsprovider.data.storage.apache.utils

import com.wa2c.android.cifsdocumentsprovider.common.utils.logW
import org.bouncycastle.asn1.ASN1Encoding
import org.bouncycastle.asn1.ASN1Primitive
import java.util.Base64

private const val PEM_BEGIN = "-----BEGIN ENCRYPTED PRIVATE KEY-----"
private const val PEM_END = "-----END ENCRYPTED PRIVATE KEY-----"
private const val PEM_LINE_LENGTH = 64

/**
 * Re-encode an encrypted PKCS#8 key (PEM) from BER to DER.
 * JSch reads DER only and reports a BER key (e.g. constructed OCTET STRING) as "Incorrect passphrase".
 * The key stays encrypted. Other key formats and unreadable keys are returned as is.
 */
internal fun normalizePrivateKey(key: ByteArray): ByteArray {
    val pem = key.decodeToString()
    if (!pem.contains(PEM_BEGIN) || !pem.contains(PEM_END)) return key
    return try {
        val body = pem.substringAfter(PEM_BEGIN).substringBefore(PEM_END)
        val source = Base64.getMimeDecoder().decode(body)
        val der = ASN1Primitive.fromByteArray(source).getEncoded(ASN1Encoding.DER)
        if (der.contentEquals(source)) return key
        val encoded = Base64.getMimeEncoder(PEM_LINE_LENGTH, "\n".toByteArray()).encodeToString(der)
        "$PEM_BEGIN\n$encoded\n$PEM_END\n".encodeToByteArray()
    } catch (e: Exception) {
        logW(e)
        key
    }
}
