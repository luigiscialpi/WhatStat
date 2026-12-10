package it.luigiscialpi.chatstat.receiver

import java.awt.BorderLayout
import java.awt.Color
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.text.MessageFormat
import java.util.ResourceBundle
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.swing.BorderFactory
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.DefaultListModel
import javax.swing.ImageIcon
import javax.swing.JButton
import javax.swing.JFileChooser
import javax.swing.JFrame
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.JProgressBar
import javax.swing.JScrollPane
import javax.swing.JTextArea
import javax.swing.JTextField
import javax.swing.SwingConstants
import javax.swing.SwingUtilities
import javax.swing.WindowConstants

class ReceiverWindow {
    private enum class PhoneStatusTone(
        val background: Color,
        val accent: Color,
    ) {
        CHECKING(Color(247, 248, 248), Color(95, 99, 104)),
        READY(Color(237, 247, 244), Color(12, 101, 91)),
        WARNING(Color(255, 247, 226), Color(114, 84, 0)),
        ERROR(Color(255, 243, 241), Color(165, 44, 36)),
    }

    private val messages = ResourceBundle.getBundle("messages")
    private val appIcon =
        ImageIcon(requireNotNull(ReceiverWindow::class.java.getResource("/chatstat-icon.png")))
    private val frame =
        JFrame(messages.getString("window.title")).apply {
            iconImage = appIcon.image
        }
    private val folderField = JTextField().apply { isEditable = false }
    private val pairingCodeLabel = JLabel(messages.getString("pairing.code.value"))
    private val portLabel = JLabel(messages.getString("pairing.port.value"))
    private val statusLabel = JLabel(messages.getString("status.choose.folder"))
    private val progressBar =
        JProgressBar(0, 100).apply {
            isStringPainted = true
            string = messages.getString("progress.waiting")
        }
    private val receivedVolumes = DefaultListModel<String>()
    private val receivedVolumesList = JList(receivedVolumes)
    private val chooseButton = JButton(messages.getString("button.choose.folder"))
    private val startButton = JButton(messages.getString("button.start"))
    private val stopButton = JButton(messages.getString("button.stop"))
    private val phoneLabel =
        JLabel(messages.getString("phone.checking")).apply {
            font = font.deriveFont(Font.BOLD)
            foreground = PhoneStatusTone.CHECKING.accent
        }
    private val adbHelpButton =
        JButton(messages.getString("button.adb.help")).apply {
            isVisible = false
            addActionListener { showAdbHelp() }
        }
    private val phoneRow =
        JPanel(FlowLayout(FlowLayout.LEADING, 8, 4)).apply {
            isOpaque = true
            background = PhoneStatusTone.CHECKING.background
            border = phoneStatusBorder(PhoneStatusTone.CHECKING.accent)
            add(phoneLabel)
            add(adbHelpButton)
            alignmentX = JLabel.LEFT_ALIGNMENT
            maximumSize = Dimension(Int.MAX_VALUE, preferredSize.height)
        }
    private val spaceLabel = JLabel(" ")
    private val worker = Executors.newSingleThreadExecutor()
    private val phoneMonitor =
        Executors.newSingleThreadScheduledExecutor { task ->
            Thread(task, "adb-phone-monitor").apply { isDaemon = true }
        }

    private var destination: Path? = null
    private var receiver: PcTransferReceiver? = null
    private var activePort: Int? = null
    private var isBusy = false

    init {
        buildWindow()
        chooseButton.addActionListener { chooseDestination() }
        startButton.addActionListener { startReceiver() }
        stopButton.addActionListener { stopReceiver(closeAfterStop = false) }
        frame.addWindowListener(
            object : WindowAdapter() {
                override fun windowClosing(event: WindowEvent) {
                    closeWindow()
                }
            },
        )
        updateButtons()
        phoneMonitor.scheduleWithFixedDelay({ refreshPhoneStatus() }, 0L, PHONE_REFRESH_SECONDS, TimeUnit.SECONDS)
    }

    fun show() {
        frame.isVisible = true
    }

    private fun buildWindow() {
        frame.defaultCloseOperation = WindowConstants.DO_NOTHING_ON_CLOSE
        frame.minimumSize = Dimension(560, 600)
        frame.contentPane = buildContent()
        frame.pack()
        frame.setLocationRelativeTo(null)
    }

    private fun buildContent(): JPanel {
        val content =
            JPanel().apply {
                layout = BoxLayout(this, BoxLayout.Y_AXIS)
                border = BorderFactory.createEmptyBorder(18, 18, 18, 18)
            }
        val instructions =
            JTextArea(messages.getString("instructions"), 6, 50).apply {
                isEditable = false
                lineWrap = true
                wrapStyleWord = true
                isOpaque = false
                alignmentX = JLabel.LEFT_ALIGNMENT
            }

        content.add(JLabel(messages.getString("heading")))
        content.add(Box.createVerticalStrut(8))
        content.add(instructions)
        content.add(Box.createVerticalStrut(8))
        content.add(phoneRow)
        content.add(Box.createVerticalStrut(12))
        content.add(JLabel(messages.getString("folder.label")))
        content.add(Box.createVerticalStrut(6))

        val folderRow =
            JPanel(BorderLayout(8, 0)).apply {
                add(folderField, BorderLayout.CENTER)
                add(chooseButton, BorderLayout.EAST)
            }
        content.add(folderRow)
        content.add(Box.createVerticalStrut(4))
        content.add(spaceLabel)
        content.add(Box.createVerticalStrut(12))
        content.add(pairingCodeLabel)
        content.add(Box.createVerticalStrut(4))
        content.add(portLabel)
        content.add(Box.createVerticalStrut(10))
        content.add(progressBar)
        content.add(Box.createVerticalStrut(8))
        content.add(statusLabel)
        content.add(Box.createVerticalStrut(12))
        content.add(JLabel(messages.getString("received.label")))
        content.add(Box.createVerticalStrut(4))
        content.add(JScrollPane(receivedVolumesList).apply { preferredSize = Dimension(480, 120) })
        content.add(Box.createVerticalStrut(12))

        val buttons =
            JPanel(FlowLayout(FlowLayout.TRAILING, 8, 0)).apply {
                add(startButton)
                add(stopButton)
            }
        content.add(buttons)
        content.add(Box.createVerticalStrut(12))
        content.add(
            JTextArea(messages.getString("warning.plaintext"), 2, 50).apply {
                isEditable = false
                lineWrap = true
                wrapStyleWord = true
                isOpaque = false
                alignmentX = JLabel.LEFT_ALIGNMENT
            },
        )
        content.add(Box.createVerticalStrut(4))
        content.add(JLabel(format("version.label", PcTransferReceiver.PROTOCOL_VERSION)))
        statusLabel.horizontalAlignment = SwingConstants.LEFT
        return content
    }

    private fun chooseDestination() {
        if (isBusy || activePort != null) return

        val chooser =
            JFileChooser().apply {
                fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
                dialogTitle = messages.getString("dialog.choose.destination")
            }
        if (chooser.showOpenDialog(frame) == JFileChooser.APPROVE_OPTION) {
            val selected = chooser.selectedFile.toPath()
            destination = selected
            folderField.text = selected.toAbsolutePath().toString()
            spaceLabel.text = freeSpaceText(selected)
            statusLabel.text = messages.getString("status.ready")
            updateButtons()
        }
    }

    private fun startReceiver() {
        val selectedDestination = destination ?: return
        if (isBusy || activePort != null) return

        isBusy = true
        statusLabel.text = messages.getString("status.starting")
        updateButtons()

        worker.submit {
            var startedReceiver: PcTransferReceiver? = null
            var mappedPort: Int? = null
            try {
                val code = PcTransferReceiver.generatePairingCode()
                val createdReceiver =
                    PcTransferReceiver(
                        destination = selectedDestination,
                        pairingCode = code,
                        onProgress = { progress -> publishProgress(progress) },
                        onCompleted = { volume -> publishCompleted(volume) },
                        onFailure = { error -> publishFailure(error) },
                    )
                startedReceiver = createdReceiver
                createdReceiver.start()
                val port = createdReceiver.port
                mappedPort = port
                AdbReverse.add(port)

                SwingUtilities.invokeLater {
                    receiver = createdReceiver
                    activePort = port
                    pairingCodeLabel.text = format("pairing.code", code)
                    portLabel.text = format("pairing.port", port)
                    statusLabel.text = messages.getString("status.waiting")
                    progressBar.value = 0
                    progressBar.string = messages.getString("progress.waiting")
                    isBusy = false
                    updateButtons()
                }
            } catch (e: IOException) {
                startedReceiver?.close()
                mappedPort?.let { port ->
                    try {
                        AdbReverse.remove(port)
                    } catch (cleanupError: IOException) {
                        e.addSuppressed(cleanupError)
                    }
                }
                SwingUtilities.invokeLater {
                    statusLabel.text = format("status.error", e.message ?: "")
                    isBusy = false
                    updateButtons()
                }
            }
        }
    }

    private fun stopReceiver(closeAfterStop: Boolean) {
        if (isBusy) return

        val port = activePort
        if (port == null) {
            if (closeAfterStop) disposeWindow()
            return
        }

        receiver?.close()
        receiver = null
        isBusy = true
        statusLabel.text = messages.getString("status.stopping")
        updateButtons()

        worker.submit {
            var failure: IOException? = null
            try {
                AdbReverse.remove(port)
            } catch (e: IOException) {
                failure = e
            }
            SwingUtilities.invokeLater {
                isBusy = false
                if (failure == null) {
                    activePort = null
                    pairingCodeLabel.text = messages.getString("pairing.code.value")
                    portLabel.text = messages.getString("pairing.port.value")
                    statusLabel.text = messages.getString("status.stopped")
                    updateButtons()
                    if (closeAfterStop) disposeWindow()
                } else {
                    statusLabel.text = format("status.error", failure?.message ?: "")
                    updateButtons()
                    if (closeAfterStop) {
                        JOptionPane.showMessageDialog(
                            frame,
                            format("status.close.warning", port, failure?.message ?: ""),
                            messages.getString("window.title"),
                            JOptionPane.WARNING_MESSAGE,
                        )
                        disposeWindow()
                    }
                }
            }
        }
    }

    private fun closeWindow() {
        if (isBusy) {
            statusLabel.text = messages.getString("status.wait.before.close")
            return
        }
        if (activePort == null) {
            disposeWindow()
        } else {
            stopReceiver(closeAfterStop = true)
        }
    }

    private fun disposeWindow() {
        phoneMonitor.shutdownNow()
        worker.shutdown()
        frame.dispose()
    }

    private fun publishProgress(progress: TransferProgress) {
        SwingUtilities.invokeLater {
            val totalBytes = progress.totalBytes
            if (totalBytes == null) {
                progressBar.isIndeterminate = true
                progressBar.string = format("progress.receiving.unknown", progress.fileName)
            } else {
                val percent =
                    ((progress.bytesReceived.toDouble() / totalBytes.toDouble()) * 100)
                        .toInt()
                        .coerceIn(0, 100)
                progressBar.isIndeterminate = false
                progressBar.value = percent
                progressBar.string = format("progress.receiving", progress.fileName, percent)
            }
            statusLabel.text = messages.getString("status.receiving")
        }
    }

    private fun publishCompleted(volume: ReceivedVolume) {
        SwingUtilities.invokeLater {
            val suffix =
                if (volume.duplicate) {
                    messages.getString("received.duplicate")
                } else {
                    messages.getString("received.saved")
                }
            receivedVolumes.addElement(format("received.item", volume.fileName, volume.bytes, suffix))
            progressBar.isIndeterminate = false
            progressBar.value = 100
            progressBar.string = messages.getString("progress.complete")
            statusLabel.text = messages.getString("status.received")
        }
    }

    private fun publishFailure(error: IOException) {
        SwingUtilities.invokeLater {
            progressBar.isIndeterminate = false
            statusLabel.text = format("status.transfer.error", error.message ?: "")
        }
    }

    private fun refreshPhoneStatus() {
        val status =
            try {
                AdbDevices.classify(AdbDevices.query())
            } catch (e: IOException) {
                AdbDevices.classifyError(e)
            }
        val key =
            when (status) {
                PhoneStatus.ADB_UNAVAILABLE -> "phone.adb.unavailable"
                PhoneStatus.ADB_ERROR -> "phone.adb.error"
                PhoneStatus.NONE -> "phone.none"
                PhoneStatus.UNAUTHORIZED -> "phone.unauthorized"
                PhoneStatus.MULTIPLE -> "phone.multiple"
                PhoneStatus.READY -> "phone.ready"
            }
        val tone =
            when (status) {
                PhoneStatus.ADB_UNAVAILABLE, PhoneStatus.ADB_ERROR -> PhoneStatusTone.ERROR
                PhoneStatus.NONE, PhoneStatus.UNAUTHORIZED, PhoneStatus.MULTIPLE -> PhoneStatusTone.WARNING
                PhoneStatus.READY -> PhoneStatusTone.READY
            }
        SwingUtilities.invokeLater {
            phoneLabel.text = messages.getString(key)
            phoneLabel.foreground = tone.accent
            phoneRow.background = tone.background
            phoneRow.border = phoneStatusBorder(tone.accent)
            adbHelpButton.isVisible = status == PhoneStatus.ADB_UNAVAILABLE
            phoneRow.maximumSize = Dimension(Int.MAX_VALUE, phoneRow.preferredSize.height)
        }
    }

    private fun phoneStatusBorder(accent: Color) =
        BorderFactory.createCompoundBorder(
            BorderFactory.createMatteBorder(1, 4, 1, 1, accent),
            BorderFactory.createEmptyBorder(3, 8, 3, 8),
        )

    private fun showAdbHelp() {
        val instructions =
            JTextArea(messages.getString(adbHelpMessageKey(System.getProperty("os.name").orEmpty()))).apply {
                isEditable = false
                lineWrap = true
                wrapStyleWord = true
                isOpaque = false
                columns = 58
                rows = 12
            }
        JOptionPane.showMessageDialog(
            frame,
            instructions,
            messages.getString("dialog.adb.help.title"),
            JOptionPane.INFORMATION_MESSAGE,
        )
    }

    private fun freeSpaceText(folder: Path): String =
        try {
            format("folder.free", Files.getFileStore(folder).usableSpace / BYTES_PER_GIB)
        } catch (e: IOException) {
            " "
        }

    private fun updateButtons() {
        chooseButton.isEnabled = !isBusy && activePort == null
        startButton.isEnabled = !isBusy && activePort == null && destination != null
        stopButton.isEnabled = !isBusy && activePort != null
    }

    private fun format(
        key: String,
        vararg arguments: Any,
    ): String = MessageFormat.format(messages.getString(key), *arguments)

    private companion object {
        const val PHONE_REFRESH_SECONDS = 3L
        const val BYTES_PER_GIB = 1024L * 1024L * 1024L
    }
}

internal fun adbHelpMessageKey(osName: String): String =
    when {
        osName.contains("Windows", ignoreCase = true) -> "adb.help.windows"
        osName.contains("Mac", ignoreCase = true) || osName.contains("Darwin", ignoreCase = true) -> "adb.help.macos"
        else -> "adb.help.other"
    }
