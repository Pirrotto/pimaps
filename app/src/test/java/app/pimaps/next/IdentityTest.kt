package app.pimaps.next

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class IdentityTest {
    @Test fun replacesTheOldPiMaps() {
        // Same package as the old PiMaps (CoMaps webBeta build), so the APK installs as an update.
        assertEquals("app.pimaps.dev", BuildConfig.APPLICATION_ID)
        assertEquals("0.16.0", BuildConfig.VERSION_NAME)
    }

    @Test fun versionCodeIsAboveTheOldScheme() {
        // The old builds used yyMMddCC (26 121 2xx in December 2026); the new ones start at 30 000 000.
        assertEquals(30_000_000 + BuildConfig.BUILD_NUMBER, BuildConfig.VERSION_CODE)
        assertEquals(18, BuildConfig.BUILD_NUMBER)
        assertTrue(BuildConfig.VERSION_CODE >= 30_000_000)
        assertTrue(BuildConfig.VERSION_CODE > 26_123_199)
    }
}
