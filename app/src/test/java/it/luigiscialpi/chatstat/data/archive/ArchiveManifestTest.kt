package it.luigiscialpi.chatstat.data.archive

import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Test

class ArchiveManifestTest {
    @Test
    fun manifestRoundTripsAsJson() {
        val manifest = testManifest()

        val json = archiveManifestJson.encodeToString(manifest)
        val restored = archiveManifestJson.decodeFromString<ArchiveManifest>(json)

        assertEquals(manifest, restored)
    }

    @Test
    fun ignoresUnknownManifestFields() {
        val json = archiveManifestJson.encodeToString(testManifest())
        val jsonWithUnknownField = json.dropLast(1) + ",\"futureField\":true}"

        val restored = archiveManifestJson.decodeFromString<ArchiveManifest>(jsonWithUnknownField)

        assertEquals(testManifest(), restored)
    }

    private fun testManifest() =
        ArchiveManifest(
            formatVersion = 1,
            archiveId = "123e4567-e89b-12d3-a456-426614174000",
            createdAtMs = 1_767_000_000_000,
            appVersionName = "2.0.0",
            appVersionCode = 42,
            source = ArchiveSource.ROOT,
            liteSchemaVersion = 1,
            counts = ArchiveCounts(chats = 2, messages = 1234, mediaFiles = 56),
            volumes =
                listOf(
                    ArchiveVolumeInfo(
                        role = ArchiveVolumeRole.CORE,
                        index = 0,
                        fileName = "chatstat-core.chatstat",
                        bytes = 1000,
                    ),
                    ArchiveVolumeInfo(
                        role = ArchiveVolumeRole.MEDIA,
                        index = 1,
                        fileName = "chatstat-media-001.chatstat",
                        bytes = 2000,
                        entries = 56,
                    ),
                ),
            warnings = listOf("sample warning"),
        )
}
