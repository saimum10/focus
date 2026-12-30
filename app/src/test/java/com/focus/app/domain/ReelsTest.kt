package com.focus.app.domain

import org.junit.Assert.*
import org.junit.Test

class ReelsTest {
    @Test fun strictOnlyGrowsAndIgnoresClockChangesInOneBoot() {
        val first = ReelsState().extend(setOf(ReelsPlatform.YouTube), 60, 0, 0, 1)
        val next = first.extend(setOf(ReelsPlatform.TikTok), 1, 0, 0, 1)
        assertEquals(setOf(ReelsPlatform.YouTube, ReelsPlatform.TikTok), next.platforms)
        assertEquals(3_600_000L, next.remaining(Long.MAX_VALUE / 2, 0, 1))
        assertEquals(0L, next.remaining(3_600_000L, 5, 2))
    }

    @Test fun urlsAndThirdAttempt() {
        assertTrue(isShortVideoUrl("m.youtube.com/shorts/abc"))
        assertTrue(isShortVideoUrl("https://www.tiktok.com"))
        assertFalse(isShortVideoUrl("youtube.com/watch?v=shorts"))
        val limiter = BackLimiter()
        assertFalse(limiter.goHome(0))
        assertFalse(limiter.goHome(1))
        assertTrue(limiter.goHome(2))
    }
}
