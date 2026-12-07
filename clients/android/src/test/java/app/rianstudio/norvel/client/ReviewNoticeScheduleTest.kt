package app.rianstudio.norvel.client

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReviewNoticeScheduleTest {
    @Test fun periodicFlexPreventsImmediateStartRaceAndInitialDelaysPastAppSwitch() {
        assertEquals(15 * 60_000L, REVIEW_PERIODIC_INTERVAL_MS)
        assertTrue(REVIEW_PERIODIC_FLEX_MS in (5 * 60_000L) until REVIEW_PERIODIC_INTERVAL_MS)
        assertTrue(REVIEW_INITIAL_ENABLE_DELAY_MS >= 5_000L)
        assertEquals(1_000L, REVIEW_INITIAL_STOP_DELAY_MS)
        assertTrue(REVIEW_INITIAL_DEADLINE_WINDOW_MS > 0L)
        assertTrue(REVIEW_RETRY_BACKOFF_MS >= 10_000L)
    }
}
