package dev.iptiv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RetryPolicyTest {
    private val policy = RetryPolicy(fastDelaysMs = listOf(100, 200, 400), slowDelayMs = 9_000)

    @Test fun `fast retries back off, then settle on the slow delay`() {
        assertEquals(listOf(100L, 200L, 400L, 9_000L, 9_000L), (0..4).map(policy::delayMs))
    }

    @Test fun `only the first failures count as fast`() {
        assertTrue(policy.isFast(0))
        assertTrue(policy.isFast(2))
        assertFalse(policy.isFast(3))
        assertFalse(policy.isFast(50))
    }

    @Test fun `default policy shows the error within six seconds`() {
        val defaults = RetryPolicy()
        val fastTotal = generateSequence(0) { it + 1 }.takeWhile(defaults::isFast).sumOf(defaults::delayMs)
        assertTrue("fast retries take $fastTotal ms", fastTotal <= 6_000)
    }
}
