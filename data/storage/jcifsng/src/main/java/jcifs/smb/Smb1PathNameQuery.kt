// This is used with the package-private functions of JCIFS-ng.
@file:Suppress("PackageDirectoryMismatch")

package jcifs.smb

import jcifs.Configuration
import jcifs.internal.fscc.FileInformation
import jcifs.internal.smb1.trans2.Trans2QueryPathInformation
import jcifs.internal.smb1.trans2.Trans2QueryPathInformationResponse
import jcifs.internal.util.SMBUtil

/**
 * Query of the path name on SMB1. JCIFS-ng does not support this information level.
 * If the path includes links, the server returns the path of the target.
 */
internal class Smb1PathNameQuery(config: Configuration, path: String) :
    Trans2QueryPathInformation(config, path, FileInformation.FILE_BASIC_INFO.toInt()) {

    init {
        maxDataCount = MAX_DATA_SIZE
    }

    override fun writeParametersWireFormat(dst: ByteArray, dstIndex: Int): Int {
        val size = super.writeParametersWireFormat(dst, dstIndex)
        SMBUtil.writeInt2(SMB_QUERY_FILE_NAME_INFO, dst, dstIndex) // Replace the information level
        return size
    }

    class Response(config: Configuration) : Trans2QueryPathInformationResponse(config, 0) {
        /** Path from the share. Null if the response is invalid. */
        var pathName: String? = null
            private set

        override fun readDataWireFormat(buffer: ByteArray, bufferIndex: Int, len: Int): Int {
            if (dataCount >= LENGTH_SIZE) {
                val length = SMBUtil.readInt4(buffer, bufferIndex)
                if (length in 0..dataCount - LENGTH_SIZE) {
                    pathName = String(buffer, bufferIndex + LENGTH_SIZE, length, Charsets.UTF_16LE)
                }
            }
            return dataCount
        }
    }

    companion object {
        private const val SMB_QUERY_FILE_NAME_INFO = 0x104L
        private const val LENGTH_SIZE = 4
        private const val MAX_DATA_SIZE = 65000
    }
}
