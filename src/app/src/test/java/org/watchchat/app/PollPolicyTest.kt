package org.watchchat.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PollPolicyTest {
    @Test fun idleAndPanelsReduceRequestsWhileRepliesStayResponsive() {
        assertEquals(1_200L, PollPolicy.delayMillis(true, false, 0))
        assertEquals(1_200L, PollPolicy.delayMillis(true, true, 0))
        assertEquals(5_000L, PollPolicy.delayMillis(false, false, 0))
        assertEquals(10_000L, PollPolicy.delayMillis(false, true, 0))
    }

    @Test fun repeatedFailuresBackOffEvenDuringAnOldBusyStateAndAreCapped() {
        val delays=(1..10).map { PollPolicy.delayMillis(true, false, it) }
        assertEquals(listOf(2_000L,4_000L,8_000L,16_000L,30_000L),delays.take(5))
        assertTrue(delays.drop(5).all { it==30_000L })
        assertEquals(1_200L,PollPolicy.delayMillis(true,false,0))
    }

    @Test fun backgroundPollingSlowsDownUnlessRealtimeIsEnabled() {
        assertEquals(15_000L, PollPolicy.speechDelayMillis(false, false, 0))
        assertEquals(5_000L, PollPolicy.speechDelayMillis(true, false, 0))
        assertEquals(1_200L, PollPolicy.speechDelayMillis(true, true, 0))
        assertEquals(15_000L, PollPolicy.taskDelayMillis(false, false, 0))
        assertEquals(8_000L, PollPolicy.taskDelayMillis(true, false, 0))
        assertEquals(2_500L, PollPolicy.taskDelayMillis(true, true, 0))
        assertEquals(60_000L, PollPolicy.taskDelayMillis(true, false, 5))
        assertEquals(30_000L, PollPolicy.taskDelayMillis(true, true, 5))
    }
}
