package app.pimaps.next

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AlternativesTest : ItalianTexts() {
    private val main = straightRoute(5000.0, summary = "A53")
    private val twin = straightRoute(5000.0 * 1.002, east = 6.0, summary = "A53 bis")
    private val other = straightRoute(5200.0, east = 400.0, summary = "Seestrasse")

    @Test fun samePathIgnoresSmallDifferences() {
        assertTrue(main.samePath(twin))
        assertFalse(main.samePath(other))
        assertFalse(main.samePath(straightRoute(5100.0, summary = "Più lunga")))
    }

    @Test fun samePathKeepsDistinctStops() {
        val withStop = straightRoute(5000.0, via = along(2500.0))
        assertFalse(main.samePath(withStop))
    }

    @Test fun compareRemovesDuplicatesAndKeepsTheFastest() {
        val fast = straightRoute(5000.0, speed = 25.0, summary = "Veloce")
        val result = RoadReviewEngine().compare(listOf(main, fast, other), 0L)
        assertEquals(listOf("Veloce", "Seestrasse"), result.map { it.summary })
        assertEquals("Senza traffico live", result.first().road.label)
    }

    @Test fun compareDropsAClosedRouteAndAddsDelays() {
        val now = 1_000_000L
        val source = RoadSource { r ->
            when (r) {
                main -> listOf(RoadReport("test", "chiusura", now - 1000, now + 60_000, closed = true))
                other -> listOf(RoadReport("test", "coda", now - 1000, now + 60_000, delaySeconds = 120))
                else -> emptyList()
            }
        }
        val result = RoadReviewEngine(listOf(source)).compare(listOf(main, other), now)
        assertEquals(listOf("Seestrasse"), result.map { it.summary })
        assertEquals(5200.0 / 20.0 + 120, result.single().seconds, 0.01)
        assertEquals("Ritardo stimato +2 min", result.single().road.label)
    }

    @Test fun expiredOrOldReportsAreIgnored() {
        val now = 1_000_000L
        val source = RoadSource {
            listOf(RoadReport("test", "vecchia", now - 700_000, now + 60_000, closed = true),
                RoadReport("test", "scaduta", now - 1000, now - 1, closed = true))
        }
        assertEquals(0, RoadReviewEngine(listOf(source)).review(main, now).reports.size)
    }

    @Test fun closestAlternativeFollowsTheRoadAlreadyChosen() {
        assertEquals(1, closestAlternative(main, 1000.0, listOf(other, twin)))
        assertEquals(0, closestAlternative(main, 1000.0, listOf(twin, other)))
        assertEquals(0, closestAlternative(main, 1000.0, listOf(other)))
    }
}

class RetryTest {
    @Test fun waitsFiveFifteenThirtySecondsThenStops() {
        val retry = Retry()
        assertEquals(listOf(5_000L, 15_000L, 30_000L, null), List(4) { retry.next() })
        retry.reset()
        assertEquals(5_000L, retry.next())
    }

    @Test fun retriesOnlyTemporaryFailures() {
        assertTrue(retryable(java.net.SocketTimeoutException()))
        assertTrue(retryable(java.net.UnknownHostException()))
        assertTrue(retryable(HttpStatus(502)))
        assertTrue(retryable(HttpStatus(503)))
        assertFalse(retryable(HttpStatus(404)))
        assertFalse(retryable(IllegalStateException("Servizio occupato")))
    }
}
