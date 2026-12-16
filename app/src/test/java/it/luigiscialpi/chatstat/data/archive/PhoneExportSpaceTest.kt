package it.luigiscialpi.chatstat.data.archive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneExportSpaceTest {
    @Test
    fun sharedStorageAddsOutputAndTemporaryFiles() {
        val space = resolve(destinationFree = 10 * GIB, internalFree = 10 * GIB, shared = true)

        assertTrue(space.fits)
        assertTrue(space.requiredBytes > MEDIA_BYTES + CORE_BYTES + WORKING_BYTES)
        assertEquals(0L, space.missingBytes)
    }

    @Test
    fun sharedStorageDoesNotFitWhenOnlyTheMediaFit() {
        val space = resolve(destinationFree = MEDIA_BYTES + CORE_BYTES, internalFree = 10 * GIB, shared = true)

        assertFalse(space.fits)
        assertTrue(space.missingBytes > 0L)
    }

    @Test
    fun removableStorageChecksTemporaryFilesOnInternalStorageFirst() {
        val space = resolve(destinationFree = 10 * GIB, internalFree = 0L, shared = false)

        assertFalse(space.fits)
        assertEquals(0L, space.availableBytes)
    }

    @Test
    fun removableStorageDoesNotCountTemporaryFiles() {
        val space = resolve(destinationFree = 2 * GIB, internalFree = 10 * GIB, shared = false)

        assertTrue(space.fits)
        assertTrue(space.requiredBytes < MEDIA_BYTES + CORE_BYTES + WORKING_BYTES)
    }

    @Test
    fun onlyPrimaryAndUnknownProvidersShareInternalStorage() {
        val external = "com.android.externalstorage.documents"

        assertTrue(isInternalStorageTree(external, "primary:ChatStat"))
        assertFalse(isInternalStorageTree(external, "1A2B-3C4D:ChatStat"))
        assertTrue(isInternalStorageTree("com.android.providers.downloads.documents", "msd:12"))
    }

    private fun resolve(
        destinationFree: Long,
        internalFree: Long,
        shared: Boolean,
    ): PhoneExportSpace =
        resolvePhoneExportSpace(
            pendingEntries = listOf(entry(MEDIA_BYTES)),
            coreBytes = CORE_BYTES,
            workingBytes = WORKING_BYTES,
            destinationFreeBytes = destinationFree,
            internalFreeBytes = internalFree,
            sharesInternalStorage = shared,
        )

    private fun entry(sizeBytes: Long) =
        ArchiveMediaPlanEntry(
            entryName = "Media/WhatsApp Images/IMG-1.jpg",
            sourcePath = "IMG-1.jpg",
            sizeBytes = sizeBytes,
            sourceSizeBytes = sizeBytes,
            sourceModifiedAtMs = 0L,
            modifiedAtMs = 0L,
            volumeIndex = 1,
            references = emptyList(),
        )

    private companion object {
        const val GIB = 1024L * 1024L * 1024L
        const val MEDIA_BYTES = GIB
        const val CORE_BYTES = 100L * 1024L * 1024L
        const val WORKING_BYTES = 200L * 1024L * 1024L
    }
}
