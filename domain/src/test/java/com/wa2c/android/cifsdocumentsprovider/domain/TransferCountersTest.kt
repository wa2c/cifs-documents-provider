package com.wa2c.android.cifsdocumentsprovider.domain

import com.wa2c.android.cifsdocumentsprovider.domain.model.TransferSpeed
import com.wa2c.android.cifsdocumentsprovider.domain.repository.TransferCounters
import com.wa2c.android.cifsdocumentsprovider.domain.repository.TransferCounters.Amount
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class TransferCountersTest {

    @Test
    fun countByApp() {
        val counters = TransferCounters()
        assertSame(counters.get("a"), counters.get("a"))
        counters.get("a").addRead(100)
        counters.get("a").addWritten(20)
        counters.get(null).addRead(5)
        counters.get(null).addRead(-1) // EOF or error
        assertEquals(
            mapOf("a" to Amount(100, 20), null to Amount(5, 0)),
            counters.snapshot(),
        )
    }

    @Test
    fun calculateSpeeds() {
        val previous = mapOf<String?, Amount>("a" to Amount(1_000, 0), "b" to Amount(500, 500))
        val current = mapOf("a" to Amount(5_000, 2_000), "b" to Amount(500, 500), null to Amount(2_000, 0))
        assertEquals(
            mapOf(
                "a" to TransferSpeed(2_000, 1_000),
                "b" to TransferSpeed.ZERO, // stopped
                null to TransferSpeed(1_000, 0), // new app
            ),
            TransferCounters.calculateSpeeds(previous, current, 2_000),
        )
    }

    @Test
    fun calculateSpeeds_noElapsedTime() {
        val speeds = TransferCounters.calculateSpeeds(emptyMap(), mapOf<String?, Amount>("a" to Amount(10, 0)), 0)
        assertEquals(TransferSpeed(10_000, 0), speeds["a"])
    }
}
