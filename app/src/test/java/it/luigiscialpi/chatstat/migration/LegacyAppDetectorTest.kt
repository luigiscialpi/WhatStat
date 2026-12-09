package it.luigiscialpi.chatstat.migration

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LegacyAppDetectorTest {
    @Test
    fun falseWhenNoLegacyPackageIsInstalled() {
        assertFalse(isLegacyAppInstalled { false })
    }

    @Test
    fun trueWhenReleasePackageIsInstalled() {
        assertTrue(isLegacyAppInstalled { it == "com.whatstats" })
    }

    @Test
    fun trueWhenDebugPackageIsInstalled() {
        assertTrue(isLegacyAppInstalled { it == "com.whatstats.debug" })
    }

    @Test
    fun checksExactlyTheTwoLegacyPackages() {
        assertEquals(listOf("com.whatstats", "com.whatstats.debug"), LEGACY_PACKAGE_NAMES)
    }

    @Test
    fun releaseFirstViewWithLegacyAppShowsNote() {
        assertTrue(shouldShowMigrationNote(isDebugBuild = false, isFirstView = true, legacyAppInstalled = true))
    }

    @Test
    fun releaseFirstViewWithoutLegacyAppHidesNote() {
        assertFalse(shouldShowMigrationNote(isDebugBuild = false, isFirstView = true, legacyAppInstalled = false))
    }

    @Test
    fun releaseReopenedTutorialHidesNoteEvenWithLegacyApp() {
        assertFalse(shouldShowMigrationNote(isDebugBuild = false, isFirstView = false, legacyAppInstalled = true))
    }

    @Test
    fun debugFirstViewWithoutLegacyAppShowsNote() {
        assertTrue(shouldShowMigrationNote(isDebugBuild = true, isFirstView = true, legacyAppInstalled = false))
    }

    @Test
    fun debugReopenedTutorialWithoutLegacyAppShowsNote() {
        assertTrue(shouldShowMigrationNote(isDebugBuild = true, isFirstView = false, legacyAppInstalled = false))
    }
}
