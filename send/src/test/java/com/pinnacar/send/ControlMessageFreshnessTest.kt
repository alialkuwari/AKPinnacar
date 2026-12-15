package com.pinnacar.send

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * Documents the client rule: after Unblock / Reject, ntfy may still return older
 * blocked/rejected ciphertext in since= history. The wait must ignore those.
 */
class ControlMessageFreshnessTest {

    private data class Hit(val kind: String, val ts: Long)

    private fun newestAfter(notBeforeMs: Long, hits: List<Hit>): String? {
        return hits
            .filter { it.ts >= notBeforeMs }
            .maxByOrNull { it.ts }
            ?.kind
    }

    @Test
    fun staleBlockedIgnoredAfterUnblock() {
        val blockedAt = 1_000L
        val waitStarted = 10_000L
        val notBefore = waitStarted - 1_500L
        val hit = newestAfter(
            notBefore,
            listOf(Hit("blocked", blockedAt), Hit("pair-ok", 12_000L))
        )
        assertEquals("pair-ok", hit)
    }

    @Test
    fun staleRejectedDoesNotPoisonRetry() {
        val rejectedAt = 5_000L
        val retryStarted = 20_000L
        val notBefore = retryStarted - 1_500L
        val hit = newestAfter(
            notBefore,
            listOf(Hit("rejected", rejectedAt))
        )
        assertEquals(null, hit)
    }

    @Test
    fun newerBlockedWinsOverOlderPairOk() {
        val notBefore = 0L
        val hit = newestAfter(
            notBefore,
            listOf(Hit("pair-ok", 1_000L), Hit("blocked", 2_000L))
        )
        assertEquals("blocked", hit)
    }
}
