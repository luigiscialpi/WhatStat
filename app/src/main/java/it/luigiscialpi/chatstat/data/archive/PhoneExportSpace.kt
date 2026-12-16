package it.luigiscialpi.chatstat.data.archive

/** The tightest space constraint of an export to the phone. */
data class PhoneExportSpace(
    val requiredBytes: Long,
    val availableBytes: Long,
) {
    val fits: Boolean
        get() = availableBytes >= requiredBytes

    val missingBytes: Long
        get() = (requiredBytes - availableBytes).coerceAtLeast(0L)
}

private const val RESERVE_BYTES = 32L * 1024L * 1024L
private const val ZIP_ENTRY_OVERHEAD_BYTES = 128L
private const val PAYLOAD_MARGIN_DIVISOR = 4096L

/**
 * @param pendingEntries media not yet written to the destination
 * @param coreBytes upper bound of the core volume still to be written
 * @param workingBytes temporary space the database conversion needs in app storage
 * @param sharesInternalStorage true when the destination folder and app storage are the same disk,
 * so output and temporary files compete for the same free space
 */
fun resolvePhoneExportSpace(
    pendingEntries: List<ArchiveMediaPlanEntry>,
    coreBytes: Long,
    workingBytes: Long,
    destinationFreeBytes: Long,
    internalFreeBytes: Long,
    sharesInternalStorage: Boolean,
): PhoneExportSpace {
    val mediaBytes = pendingEntries.sumOf { it.sizeBytes }
    val zipBytes =
        pendingEntries.sumOf { ZIP_ENTRY_OVERHEAD_BYTES + 2L * it.entryName.toByteArray(Charsets.UTF_8).size }
    val outputBytes = mediaBytes + mediaBytes / PAYLOAD_MARGIN_DIVISOR + zipBytes + coreBytes

    if (sharesInternalStorage) {
        return PhoneExportSpace(
            requiredBytes = outputBytes + workingBytes + RESERVE_BYTES,
            availableBytes = minOf(destinationFreeBytes, internalFreeBytes),
        )
    }
    val internal = PhoneExportSpace(workingBytes + RESERVE_BYTES, internalFreeBytes)
    return if (internal.fits) {
        PhoneExportSpace(outputBytes + RESERVE_BYTES, destinationFreeBytes)
    } else {
        internal
    }
}
