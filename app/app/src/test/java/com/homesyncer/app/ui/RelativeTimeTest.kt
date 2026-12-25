package com.homesyncer.app.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class RelativeTimeTest {
    @Test
    fun formatsElapsedTime() {
        val now = 1_000_000_000_000L
        assertEquals("never", relativeTime(null, now))
        assertEquals("just now", relativeTime(now - 5_000, now))
        assertEquals("42 seconds ago", relativeTime(now - 42_000, now))
        assertEquals("1 minute ago", relativeTime(now - 90_000, now))
        assertEquals("5 minutes ago", relativeTime(now - 5 * 60_000, now))
        assertEquals("1 hour ago", relativeTime(now - 90 * 60_000, now))
        assertEquals("3 hours ago", relativeTime(now - 3 * 3_600_000, now))
        assertEquals("2 days ago", relativeTime(now - 2 * 86_400_000, now))
        // Clock skew should not produce negative durations.
        assertEquals("just now", relativeTime(now + 60_000, now))
    }
}
