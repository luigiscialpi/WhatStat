package it.luigiscialpi.chatstat.data.archive

/**
 * In-memory, one-shot holder for archive passphrases so they never touch disk or Binder IPC.
 */
object ArchivePassphraseHolder {
    private val exportPassphrases = mutableMapOf<String, CharArray>()
    private val importPassphrases = mutableMapOf<String, CharArray>()

    @Synchronized
    fun putExport(
        archiveId: String,
        passphrase: CharArray,
    ) {
        exportPassphrases.remove(archiveId)?.fill('\u0000')
        exportPassphrases[archiveId] = passphrase.copyOf()
    }

    @Synchronized
    fun takeExport(archiveId: String): CharArray? = exportPassphrases.remove(archiveId)

    @Synchronized
    fun putImport(
        archiveId: String,
        passphrase: CharArray,
    ) {
        importPassphrases.remove(archiveId)?.fill('\u0000')
        importPassphrases[archiveId] = passphrase.copyOf()
    }

    @Synchronized
    fun takeImport(archiveId: String): CharArray? = importPassphrases.remove(archiveId)

    @Synchronized
    fun clear() {
        exportPassphrases.values.forEach { it.fill('\u0000') }
        exportPassphrases.clear()
        importPassphrases.values.forEach { it.fill('\u0000') }
        importPassphrases.clear()
    }
}
