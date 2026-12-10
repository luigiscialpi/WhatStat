package it.luigiscialpi.chatstat.data.lite

private const val DEFAULT_MAX_DETAIL_LENGTH = 140
private const val ELLIPSIS = "..."

/**
 * One-line description of an import failure, for the on-screen error, the debug log and the telemetry.
 *
 * A plain `Exception(message)` thrown by the import code already carries a localized message, so only
 * that is shown. Any other exception shows its class name too (`SecurityException: ...`), which is what
 * tells a permission problem from a full disk or a damaged ZIP.
 */
internal fun importErrorDetail(
    error: Throwable,
    maxLength: Int = DEFAULT_MAX_DETAIL_LENGTH,
): String {
    val message = error.message.orEmpty().replace(Regex("\\s+"), " ").trim()
    val className = error.javaClass.simpleName
    val detail =
        when {
            message.isEmpty() -> className
            error.javaClass == Exception::class.java -> message
            else -> "$className: $message"
        }
    return if (detail.length <= maxLength) detail else detail.take(maxLength - ELLIPSIS.length) + ELLIPSIS
}
