package app.pimaps.next

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TunnelTest : ItalianTexts() {
    private val route = straightRoute(20_000.0, listOf(Cue(15_000.0, "Gira a destra", "→")))

    /** Ticks once per second from [from] to [to] ms after the last fix. */
    private fun ticks(tunnel: Tunnel, from: Long, to: Long, wheel: Double?): Map<Long, Estimate?> =
        (from..to step 1000).associateWith { tunnel.tick(it, wheel) }

    @Test fun withoutCarSpeedTheEstimateStopsAfter250Metres() {
        val tunnel = Tunnel(route)
        tunnel.observe(1000.0, 0L, 5f, 30.0, 15_000.0)
        val estimates = ticks(tunnel, 1000, 20_000, null)
        assertNull(estimates[1000])
        val reached = estimates.values.filterNotNull().maxOf { it.meters }
        assertEquals(1250.0, reached, 0.001)
        assertTrue(estimates.filterKeys { it >= 10_000 }.values.all { it == null })
    }

    @Test fun withoutCarSpeedTheEstimateStopsAfter15Seconds() {
        val tunnel = Tunnel(route)
        tunnel.observe(1000.0, 0L, 5f, 8.0, 15_000.0)
        val estimates = ticks(tunnel, 1000, 30_000, null)
        assertTrue(estimates[15_000] != null)
        assertTrue(estimates.filterKeys { it > 15_000 }.values.all { it == null })
        assertTrue(estimates.values.filterNotNull().maxOf { it.meters } < 1250.0)
    }

    @Test fun carSpeedExtendsTheEstimateToSixKilometres() {
        val tunnel = Tunnel(route)
        tunnel.observe(1000.0, 0L, 5f, 25.0, 15_000.0)
        val estimates = ticks(tunnel, 1000, 200_000, 50.0)
        assertEquals(7000.0, estimates.values.filterNotNull().maxOf { it.meters }, 0.001)
        assertTrue(estimates.filterKeys { it >= 125_000 }.values.all { it == null })
    }

    @Test fun carSpeedEstimateEndsAfter180Seconds() {
        val tunnel = Tunnel(route)
        tunnel.observe(1000.0, 0L, 5f, 25.0, 15_000.0)
        val estimates = ticks(tunnel, 1000, 200_000, 20.0)
        assertTrue(estimates[180_000] != null)
        assertTrue(estimates.filterKeys { it > 180_000 }.values.all { it == null })
        assertTrue(estimates.values.filterNotNull().maxOf { it.meters } - 1000.0 < 6000.0)
    }

    @Test fun estimateStopsBeforeTheNextManoeuvre() {
        val tunnel = Tunnel(route)
        tunnel.observe(14_000.0, 0L, 5f, 25.0, 15_000.0)
        val reached = ticks(tunnel, 1000, 100_000, 30.0).values.filterNotNull().maxOf { it.meters }
        assertEquals(14_985.0, reached, 0.001)
    }

    @Test fun stoppedInAQueueTheEstimateDoesNotMove() {
        val tunnel = Tunnel(route)
        tunnel.observe(1000.0, 0L, 5f, 25.0, 15_000.0)
        val first = ticks(tunnel, 1000, 5000, 20.0).values.filterNotNull().maxOf { it.meters }
        val stopped = ticks(tunnel, 6000, 30_000, 0.0).values.filterNotNull()
        assertTrue(stopped.isNotEmpty())
        assertTrue(stopped.all { it.meters == first })
    }

    @Test fun noEstimateFromAnInaccurateOrStillFix() {
        val tunnel = Tunnel(route)
        tunnel.observe(1000.0, 0L, 40f, 25.0, 15_000.0)
        assertTrue(ticks(tunnel, 1000, 10_000, null).values.all { it == null })
        tunnel.observe(1000.0, 0L, 5f, null, 15_000.0)
        assertTrue(ticks(tunnel, 1000, 10_000, null).values.all { it == null })
    }

    @Test fun reentryNeedsTwoPlausibleFixes() {
        val tunnel = Tunnel(route)
        tunnel.observe(1000.0, 0L, 5f, 20.0, 15_000.0)
        ticks(tunnel, 1000, 8000, 20.0)
        assertTrue(tunnel.recovering)
        assertFalse(tunnel.accept(along(1150.0), 9000L, 8f, 20.0, 20.0))
        assertTrue(tunnel.accept(along(1170.0), 10_000L, 8f, 20.0, 20.0))
        assertFalse(tunnel.recovering)
    }

    @Test fun reentryRejectsAJumpAndAnInaccurateFix() {
        val tunnel = Tunnel(route)
        tunnel.observe(1000.0, 0L, 5f, 20.0, 15_000.0)
        ticks(tunnel, 1000, 8000, 20.0)
        assertFalse(tunnel.accept(along(1150.0), 9000L, 8f, 20.0, 20.0))
        assertFalse(tunnel.accept(along(1900.0), 10_000L, 8f, 20.0, 20.0))
        assertFalse(tunnel.accept(along(1920.0), 11_000L, 60f, 20.0, 20.0))
        assertTrue(tunnel.recovering)
    }

    @Test fun reentryCannotBlockTheGpsForMoreThan12Seconds() {
        val tunnel = Tunnel(route)
        tunnel.observe(1000.0, 0L, 5f, 20.0, 15_000.0)
        ticks(tunnel, 1000, 8000, 20.0)
        assertFalse(tunnel.accept(along(1150.0), 9000L, 60f, 20.0, 20.0))
        assertTrue(tunnel.accept(along(1400.0), 21_500L, 60f, 20.0, 20.0))
    }
}

class ReplanGateTest : ItalianTexts() {
    @Test fun spacesAutomaticReroutes() {
        val gate = ReplanGate()
        val here = along(0.0)
        assertTrue(gate.allow(0L, here))
        assertFalse(gate.allow(5000L, along(500.0)))
        assertFalse(gate.allow(20_000L, along(50.0)))
        assertTrue(gate.allow(20_000L, along(150.0)))
        assertFalse(gate.allow(21_000L, along(800.0)))
        assertTrue(gate.allow(51_000L, along(150.0)))
    }
}
