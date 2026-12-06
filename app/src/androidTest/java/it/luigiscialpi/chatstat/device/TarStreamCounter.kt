package it.luigiscialpi.chatstat.device

import java.io.EOFException
import java.io.InputStream

internal data class TarTotals(
    val files: Int,
    val bytes: Long,
    val otherEntries: Int,
)

/** Reads a whole tar stream and counts the regular files it carries. */
internal object TarStreamCounter {
    private const val BLOCK = 512
    private const val SIZE_OFFSET = 124
    private const val SIZE_LENGTH = 12
    private const val TYPE_OFFSET = 156

    /** Consumes [input] to its end. Throws if the stream is truncated. */
    fun count(input: InputStream): TarTotals {
        val header = ByteArray(BLOCK)
        val buffer = ByteArray(256 * 1024)
        var files = 0
        var bytes = 0L
        var otherEntries = 0

        while (true) {
            var filled = 0
            while (filled < BLOCK) {
                val read = input.read(header, filled, BLOCK - filled)
                if (read < 0) throw EOFException("Tar stream ended without its end marker")
                filled += read
            }
            if (header.all { it == 0.toByte() }) break

            val size = entrySize(header)
            var remaining = (size + BLOCK - 1) / BLOCK * BLOCK
            while (remaining > 0) {
                val read = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                if (read < 0) throw EOFException("Tar stream ended inside an entry")
                remaining -= read
            }

            when (header[TYPE_OFFSET].toInt().toChar()) {
                '0', '\u0000' -> {
                    files++
                    bytes += size
                }
                // Long name and extended header records describe the next entry.
                'L', 'K', 'x', 'g' -> Unit
                else -> otherEntries++
            }
        }

        // Consume the final padding so that tar does not die writing into a closed pipe.
        while (input.read(buffer) >= 0) {
            continue
        }
        return TarTotals(files, bytes, otherEntries)
    }

    private fun entrySize(header: ByteArray): Long {
        // GNU base-256 encoding, used for very large files.
        if (header[SIZE_OFFSET].toInt() and 0x80 != 0) {
            var value = 0L
            for (index in SIZE_OFFSET + 1 until SIZE_OFFSET + SIZE_LENGTH) {
                value = (value shl 8) or (header[index].toLong() and 0xff)
            }
            return value
        }
        val text = String(header, SIZE_OFFSET, SIZE_LENGTH, Charsets.US_ASCII).trim(' ', '\u0000')
        return if (text.isEmpty()) 0L else text.toLong(8)
    }
}
