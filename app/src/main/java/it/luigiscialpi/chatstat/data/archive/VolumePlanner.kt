package it.luigiscialpi.chatstat.data.archive

data class PlannedFile(
    val entryName: String,
    val sizeBytes: Long,
)

object VolumePlanner {
    const val DEFAULT_MAX_ENTRIES = 50_000

    fun plan(
        files: List<PlannedFile>,
        maxBytes: Long,
        maxEntries: Int = DEFAULT_MAX_ENTRIES,
    ): List<List<Int>> {
        require(maxBytes > 0) { "Maximum volume size must be positive" }
        require(maxEntries > 0) { "Maximum volume entry count must be positive" }
        files.forEach {
            require(it.entryName.isNotBlank()) { "Archive entry name must not be blank" }
            require(it.sizeBytes >= 0) { "Planned file size must not be negative" }
        }

        val volumes = mutableListOf<List<Int>>()
        var currentVolume = mutableListOf<Int>()
        var currentBytes = 0L

        files.forEachIndexed { index, file ->
            val exceedsByteLimit = currentBytes > maxBytes || file.sizeBytes > maxBytes - currentBytes
            if (currentVolume.isNotEmpty() && (currentVolume.size >= maxEntries || exceedsByteLimit)) {
                volumes += currentVolume
                currentVolume = mutableListOf()
                currentBytes = 0L
            }

            currentVolume += index
            currentBytes += file.sizeBytes
        }

        if (currentVolume.isNotEmpty()) {
            volumes += currentVolume
        }

        return volumes
    }
}
