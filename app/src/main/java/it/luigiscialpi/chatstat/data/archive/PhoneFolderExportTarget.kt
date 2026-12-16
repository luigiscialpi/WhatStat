package it.luigiscialpi.chatstat.data.archive

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.system.ErrnoException
import android.system.Os
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.FilterOutputStream
import java.io.IOException
import java.io.OutputStream
import java.security.DigestOutputStream
import java.security.MessageDigest

class ArchiveExportFolderException(
    cause: Throwable? = null,
) : IOException("Unable to write to the export folder", cause)

/**
 * Writes the volumes into a folder picked through the Storage Access Framework.
 * The files are byte-identical to the ones saved by the desktop receiver.
 */
class PhoneFolderExportTarget(
    context: Context,
    private val treeUri: Uri,
) : ArchiveExportTarget {
    private val resolver = context.contentResolver

    override val onPhone: Boolean = true

    override val sharesInternalStorage: Boolean
        get() = isInternalStorageTree(treeUri.authority, DocumentsContract.getTreeDocumentId(treeUri))

    suspend fun displayName(): String =
        withContext(Dispatchers.IO) {
            folderOperation {
                resolver
                    .query(folderUri(), arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)
                    ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
                    ?: throw ArchiveExportFolderException()
            }
        }

    /** Asks the file system of the folder through a temporary empty file. */
    override suspend fun availableBytes(): Long =
        withContext(Dispatchers.IO) {
            folderOperation {
                val probe = createDocument(SPACE_PROBE_NAME)
                try {
                    openForWrite(probe).use { descriptor ->
                        val stats = Os.fstatvfs(descriptor.fileDescriptor)
                        stats.f_bavail * stats.f_frsize
                    }
                } finally {
                    DocumentsContract.deleteDocument(resolver, probe)
                }
            }
        }

    override suspend fun hasVolume(
        fileName: String,
        bytes: Long,
    ): Boolean =
        withContext(Dispatchers.IO) {
            folderOperation { findChild(fileName)?.sizeBytes == bytes }
        }

    override suspend fun deleteVolume(fileName: String) {
        withContext(Dispatchers.IO) {
            runCatching { deleteChild(fileName) }
            runCatching { deleteChild("$fileName$PART_SUFFIX") }
        }
    }

    override suspend fun sendVolume(
        header: ArchiveHeader,
        onProgress: (Long) -> Unit,
        writeVolume: suspend (OutputStream) -> Unit,
    ): PcArchiveTransferResult =
        withContext(Dispatchers.IO) {
            folderOperation {
                val fileName = archiveVolumeFileName(header.archiveId, header.role, header.volumeIndex)
                val partName = "$fileName$PART_SUFFIX"
                deleteChild(fileName)
                deleteChild(partName)

                // Il nome definitivo compare solo a volume completo.
                val part = createDocument(partName)
                var completed = false
                try {
                    val digest = MessageDigest.getInstance("SHA-256")
                    val bytesWritten =
                        ParcelFileDescriptor.AutoCloseOutputStream(openForWrite(part)).use { file ->
                            val output = CountingOutputStream(file, onProgress)
                            writeVolume(DigestOutputStream(output, digest))
                            output.flush()
                            file.fd.sync()
                            onProgress(output.bytesWritten)
                            output.bytesWritten
                        }
                    DocumentsContract.renameDocument(resolver, part, fileName) ?: throw ArchiveExportFolderException()
                    completed = true

                    PcArchiveTransferResult(
                        archiveId = header.archiveId,
                        role = header.role,
                        volumeIndex = header.volumeIndex,
                        bytesSent = bytesWritten,
                        sha256 = digest.digest().joinToString("") { "%02x".format(it) },
                        duplicate = false,
                    )
                } finally {
                    if (!completed) runCatching { DocumentsContract.deleteDocument(resolver, part) }
                }
            }
        }

    private inline fun <T> folderOperation(block: () -> T): T =
        try {
            block()
        } catch (e: ArchiveExportFolderException) {
            throw e
        } catch (e: ArchiveDecryptionException) {
            throw e
        } catch (e: IOException) {
            throw ArchiveExportFolderException(e)
        } catch (e: ErrnoException) {
            throw ArchiveExportFolderException(e)
        } catch (e: SecurityException) {
            throw ArchiveExportFolderException(e)
        } catch (e: IllegalArgumentException) {
            throw ArchiveExportFolderException(e)
        }

    private fun folderUri(): Uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, DocumentsContract.getTreeDocumentId(treeUri))

    private fun createDocument(name: String): Uri =
        DocumentsContract.createDocument(resolver, folderUri(), VOLUME_MIME_TYPE, name)
            ?: throw ArchiveExportFolderException()

    private fun openForWrite(uri: Uri): ParcelFileDescriptor = resolver.openFileDescriptor(uri, "w") ?: throw ArchiveExportFolderException()

    private fun deleteChild(name: String) {
        findChild(name)?.let { DocumentsContract.deleteDocument(resolver, it.uri) }
    }

    private fun findChild(name: String): Child? {
        val childrenUri =
            DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, DocumentsContract.getTreeDocumentId(treeUri))
        val columns =
            arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_SIZE,
            )
        return resolver.query(childrenUri, columns, null, null, null)?.use { cursor ->
            while (cursor.moveToNext()) {
                if (cursor.getString(1) == name) {
                    val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, cursor.getString(0))
                    return@use Child(uri, cursor.getLong(2))
                }
            }
            null
        }
    }

    private data class Child(
        val uri: Uri,
        val sizeBytes: Long,
    )

    private class CountingOutputStream(
        output: OutputStream,
        private val onProgress: (Long) -> Unit,
    ) : FilterOutputStream(output) {
        var bytesWritten = 0L
            private set

        private var lastProgressNanos = System.nanoTime()

        override fun write(value: Int) {
            out.write(value)
            report(1)
        }

        override fun write(
            buffer: ByteArray,
            offset: Int,
            length: Int,
        ) {
            out.write(buffer, offset, length)
            report(length)
        }

        // Lo ZIP chiude il suo output: il file resta aperto fino al sync.
        override fun close() {
            flush()
        }

        private fun report(count: Int) {
            bytesWritten += count
            val now = System.nanoTime()
            if (now - lastProgressNanos >= PROGRESS_INTERVAL_NANOS) {
                onProgress(bytesWritten)
                lastProgressNanos = now
            }
        }
    }

    private companion object {
        const val VOLUME_MIME_TYPE = "application/octet-stream"
        const val SPACE_PROBE_NAME = "chatstat-space-check.tmp"
        const val PART_SUFFIX = ".part"
        const val PROGRESS_INTERVAL_NANOS = 250_000_000L
    }
}

/** Unknown providers count as internal: the stricter space check is the safe one. */
internal fun isInternalStorageTree(
    authority: String?,
    documentId: String,
): Boolean =
    authority != "com.android.externalstorage.documents" ||
        documentId.startsWith("primary:") ||
        documentId.startsWith("home:")
