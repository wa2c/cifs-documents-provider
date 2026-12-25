package com.wa2c.android.cifsdocumentsprovider.domain.repository

import com.wa2c.android.cifsdocumentsprovider.data.storage.manager.TransferCounter
import com.wa2c.android.cifsdocumentsprovider.domain.model.TransferSpeed
import java.util.concurrent.ConcurrentHashMap

/**
 * Transfer counters of the calling apps.
 * The counters are never removed, so that the totals only increase. (The number of the apps is small)
 */
internal class TransferCounters {

    /** Total transferred bytes */
    data class Amount(
        val readBytes: Long,
        val writtenBytes: Long,
    )

    /** Counters (key: package name, or KEY_UNKNOWN) */
    private val counters = ConcurrentHashMap<String, TransferCounter>()

    /**
     * Get the counter of the app.
     * @param packageName Package name. Null if unknown.
     */
    fun get(packageName: String?): TransferCounter {
        return counters.getOrPut(packageName ?: KEY_UNKNOWN) { TransferCounter() }
    }

    /**
     * Get the current totals. (key: package name. Null if unknown.)
     */
    fun snapshot(): Map<String?, Amount> {
        return counters.entries.associate { (key, counter) ->
            key.takeIf { it != KEY_UNKNOWN } to Amount(counter.readBytes, counter.writtenBytes)
        }
    }

    companion object {
        /** Key of unknown apps (package names are never empty) */
        private const val KEY_UNKNOWN = ""

        /**
         * Calculate the speeds from the totals.
         * @param elapsedMillis Time between the totals (ms)
         */
        fun calculateSpeeds(
            previous: Map<String?, Amount>,
            current: Map<String?, Amount>,
            elapsedMillis: Long,
        ): Map<String?, TransferSpeed> {
            val elapsed = elapsedMillis.coerceAtLeast(1)
            return current.mapValues { (key, amount) ->
                val prev = previous[key]
                TransferSpeed(
                    readBytesPerSecond = (amount.readBytes - (prev?.readBytes ?: 0)).coerceAtLeast(0) * 1000 / elapsed,
                    writtenBytesPerSecond = (amount.writtenBytes - (prev?.writtenBytes ?: 0)).coerceAtLeast(0) * 1000 / elapsed,
                )
            }
        }
    }
}
