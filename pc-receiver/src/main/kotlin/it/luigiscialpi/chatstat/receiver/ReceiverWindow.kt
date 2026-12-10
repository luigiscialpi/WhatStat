package it.luigiscialpi.chatstat.receiver

import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.Color
import java.awt.Component
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.GridLayout
import java.awt.Insets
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
import javax.swing.JComponent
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

private object ReceiverColors {
    val window = Color(248, 250, 252)
    val surface = Color.WHITE
    val text = Color(15, 23, 42)
    val muted = Color(71, 85, 105)
    val border = Color(226, 232, 240)
    val green = Color(12, 101, 91)
    val greenSoft = Color(237, 247, 244)
    val greenBorder = Color(168, 213, 202)
    val warning = Color(114, 84, 0)
    val warningSoft = Color(255, 247, 226)
    val warningBorder = Color(217, 189, 111)
    val red = Color(165, 44, 36)
    val redSoft = Color(255, 243, 241)
    val redBorder = Color(224, 181, 176)
}

class ReceiverWindow {
    private enum class PhoneStatusTone(
        val background: Color,
        val accent: Color,
        val border: Color,
    ) {
        CHECKING(ReceiverColors.window, ReceiverColors.muted, ReceiverColors.border),
        READY(ReceiverColors.greenSoft, ReceiverColors.green, ReceiverColors.greenBorder),
        WARNING(ReceiverColors.warningSoft, ReceiverColors.warning, ReceiverColors.warningBorder),
        ERROR(ReceiverColors.redSoft, ReceiverColors.red, ReceiverColors.redBorder),
    }

    private val messages = ResourceBundle.getBundle("messages")
    private val appIcon =
        ImageIcon(requireNotNull(ReceiverWindow::class.java.getResource("/chatstat-icon.png")))
    private val frame =
        JFrame(messages.getString("window.title")).apply {
            iconImage = appIcon.image
            background = ReceiverColors.window
        }
    private val folderField =
        JTextField().apply {
            isEditable = false
            background = ReceiverColors.surface
            foreground = ReceiverColors.text
            border =
                BorderFactory.createCompoundBorder(
                    BorderFactory.createLineBorder(ReceiverColors.border),
                    BorderFactory.createEmptyBorder(8, 10, 8, 10),
                )
        }
    private val pairingCodeLabel = pairingLabel("pairing.code.value")
    private val portLabel = pairingLabel("pairing.port.value")
    private val statusLabel =
        JLabel(messages.getString("status.choose.folder")).apply {
            foreground = ReceiverColors.muted
            font = font.deriveFont(13f)
        }
    private val progressBar =
        JProgressBar(0, 100).apply {
            isStringPainted = true
            string = messages.getString("progress.waiting")
            foreground = ReceiverColors.green
            background = ReceiverColors.border
            preferredSize = Dimension(0, 22)
        }
    private val receivedVolumes = DefaultListModel<String>()
    private val receivedVolumesList =
        JList(receivedVolumes).apply {
            background = ReceiverColors.surface
            foreground = ReceiverColors.text
            selectionBackground = ReceiverColors.greenSoft
            selectionForeground = ReceiverColors.text
            fixedCellHeight = 28
        }
    private val receivedListLayout = CardLayout()
    private val receivedListPanel =
        JPanel(receivedListLayout).apply {
            background = ReceiverColors.surface
            border = BorderFactory.createLineBorder(ReceiverColors.border)
            add(
                JLabel(messages.getString("received.empty"), SwingConstants.CENTER).apply {
                    foreground = ReceiverColors.muted
                    font = font.deriveFont(13f)
                },
                EMPTY_RECEIVED_CARD,
            )
            add(
                JScrollPane(receivedVolumesList).apply {
                    border = BorderFactory.createEmptyBorder()
                    viewport.background = ReceiverColors.surface
                },
                RECEIVED_ITEMS_CARD,
            )
            preferredSize = Dimension(480, 120)
        }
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
            border = phoneStatusBorder(PhoneStatusTone.CHECKING)
            add(phoneLabel)
            add(adbHelpButton)
            alignmentX = Component.LEFT_ALIGNMENT
            maximumSize = Dimension(Int.MAX_VALUE, preferredSize.height)
        }
    private val spaceLabel =
        JLabel(" ").apply {
            foreground = ReceiverColors.muted
            font = font.deriveFont(12f)
            isVisible = false
        }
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
        frame.minimumSize = Dimension(640, 620)
        frame.contentPane =
            JScrollPane(buildContent()).apply {
                border = BorderFactory.createEmptyBorder()
                horizontalScrollBarPolicy = JScrollPane.HORIZONTAL_SCROLLBAR_NEVER
                verticalScrollBarPolicy = JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED
                viewport.background = ReceiverColors.window
                preferredSize = Dimension(900, 720)
            }
        frame.pack()
        frame.setLocationRelativeTo(null)
    }

    private fun buildContent(): JPanel {
        val content =
            JPanel().apply {
                layout = BoxLayout(this, BoxLayout.Y_AXIS)
                background = ReceiverColors.window
                border = BorderFactory.createEmptyBorder(22, 26, 18, 26)
            }
        val instructions =
            JTextArea(messages.getString("instructions"), 5, 65).apply {
                isEditable = false
                lineWrap = true
                wrapStyleWord = true
                isOpaque = false
                foreground = ReceiverColors.muted
                font = font.deriveFont(13f)
                border = BorderFactory.createEmptyBorder()
                alignmentX = Component.LEFT_ALIGNMENT
            }

        fun addFullWidth(component: JComponent) {
            component.alignmentX = Component.LEFT_ALIGNMENT
            component.maximumSize = Dimension(Int.MAX_VALUE, component.preferredSize.height)
            content.add(component)
        }

        val heading =
            JLabel(messages.getString("heading")).apply {
                foreground = ReceiverColors.text
                font = font.deriveFont(Font.BOLD, 22f)
            }
        addFullWidth(heading)
        content.add(Box.createVerticalStrut(8))
        addFullWidth(instructions)
        content.add(Box.createVerticalStrut(12))
        addFullWidth(phoneRow)
        content.add(Box.createVerticalStrut(14))

        val folderLabel =
            JLabel(messages.getString("folder.label")).apply {
                labelFor = folderField
                foreground = ReceiverColors.text
                font = font.deriveFont(Font.BOLD, 14f)
                alignmentX = Component.LEFT_ALIGNMENT
            }
        val folderRow =
            JPanel(BorderLayout(10, 0)).apply {
                background = ReceiverColors.surface
                alignmentX = Component.LEFT_ALIGNMENT
                add(folderField, BorderLayout.CENTER)
                add(chooseButton, BorderLayout.EAST)
                preferredSize = Dimension(600, 42)
                maximumSize = Dimension(Int.MAX_VALUE, 42)
            }
        val folderSection =
            JPanel().apply {
                layout = BoxLayout(this, BoxLayout.Y_AXIS)
                background = ReceiverColors.surface
                border = cardBorder()
                add(folderLabel)
                add(Box.createVerticalStrut(8))
                add(folderRow)
                add(Box.createVerticalStrut(6))
                spaceLabel.alignmentX = Component.LEFT_ALIGNMENT
                add(spaceLabel)
            }
        addFullWidth(folderSection)
        content.add(Box.createVerticalStrut(12))

        val connectionPanel =
            JPanel(GridLayout(1, 2, 12, 0)).apply {
                background = ReceiverColors.window
                add(pairingCodeLabel)
                add(portLabel)
            }
        addFullWidth(connectionPanel)
        content.add(Box.createVerticalStrut(12))

        val transferPanel =
            JPanel(BorderLayout(0, 8)).apply {
                background = ReceiverColors.surface
                border = cardBorder()
                add(progressBar, BorderLayout.CENTER)
                add(statusLabel, BorderLayout.SOUTH)
            }
        addFullWidth(transferPanel)
        content.add(Box.createVerticalStrut(14))

        val receivedLabel =
            JLabel(messages.getString("received.label")).apply {
                labelFor = receivedVolumesList
                foreground = ReceiverColors.text
                font = font.deriveFont(Font.BOLD, 14f)
            }
        addFullWidth(receivedLabel)
        content.add(Box.createVerticalStrut(8))
        addFullWidth(receivedListPanel)
        content.add(Box.createVerticalStrut(12))

        styleButton(chooseButton)
        styleButton(startButton, primary = true)
        styleButton(stopButton)
        styleButton(adbHelpButton, compact = true)

        val buttons =
            JPanel(FlowLayout(FlowLayout.TRAILING, 8, 0)).apply {
                isOpaque = false
                add(startButton)
                add(stopButton)
            }
        addFullWidth(buttons)
        content.add(Box.createVerticalStrut(14))

        val warning =
            JTextArea(messages.getString("warning.plaintext"), 2, 50).apply {
                isEditable = false
                lineWrap = true
                wrapStyleWord = true
                background = ReceiverColors.warningSoft
                foreground = ReceiverColors.text
                font = font.deriveFont(12f)
                border =
                    BorderFactory.createCompoundBorder(
                        BorderFactory.createMatteBorder(0, 4, 0, 0, ReceiverColors.warningBorder),
                        BorderFactory.createEmptyBorder(8, 10, 8, 10),
                    )
            }
        addFullWidth(warning)
        content.add(Box.createVerticalStrut(4))
        addFullWidth(
            JLabel(format("version.label", PcTransferReceiver.PROTOCOL_VERSION)).apply {
                foreground = ReceiverColors.muted
                font = font.deriveFont(11f)
            },
        )
        statusLabel.horizontalAlignment = SwingConstants.LEFT
        return content
    }

    private fun pairingLabel(key: String) =
        JLabel(messages.getString(key)).apply {
            isOpaque = true
            background = ReceiverColors.surface
            foreground = ReceiverColors.text
            font = font.deriveFont(Font.BOLD, 13f)
            border = cardBorder()
        }

    private fun cardBorder() =
        BorderFactory.createCompoundBorder(
            BorderFactory.createLineBorder(ReceiverColors.border),
            BorderFactory.createEmptyBorder(10, 12, 10, 12),
        )

    private fun styleButton(
        button: JButton,
        primary: Boolean = false,
        compact: Boolean = false,
    ) {
        button.putClientProperty("JButton.buttonType", "roundRect")
        button.font = button.font.deriveFont(Font.BOLD, if (compact) 12f else 13f)
        button.margin = Insets(if (compact) 6 else 8, if (compact) 10 else 14, if (compact) 6 else 8, if (compact) 10 else 14)
        if (primary) {
            button.background = ReceiverColors.green
            button.foreground = ReceiverColors.surface
        }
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
            spaceLabel.isVisible = spaceLabel.text.isNotBlank()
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
            showReceivedState()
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
            phoneRow.border = phoneStatusBorder(tone)
            adbHelpButton.isVisible = status == PhoneStatus.ADB_UNAVAILABLE
            phoneRow.maximumSize = Dimension(Int.MAX_VALUE, phoneRow.preferredSize.height)
            phoneRow.revalidate()
            phoneRow.repaint()
        }
    }

    private fun phoneStatusBorder(tone: PhoneStatusTone) =
        BorderFactory.createCompoundBorder(
            BorderFactory.createLineBorder(tone.border, 1, true),
            BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 4, 0, 0, tone.accent),
                BorderFactory.createEmptyBorder(8, 10, 8, 10),
            ),
        )

    private fun showReceivedState() {
        receivedListLayout.show(
            receivedListPanel,
            if (receivedVolumes.isEmpty) EMPTY_RECEIVED_CARD else RECEIVED_ITEMS_CARD,
        )
    }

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
        const val EMPTY_RECEIVED_CARD = "empty"
        const val PHONE_REFRESH_SECONDS = 3L
        const val RECEIVED_ITEMS_CARD = "items"
        const val BYTES_PER_GIB = 1024L * 1024L * 1024L
    }
}

internal fun adbHelpMessageKey(osName: String): String =
    when {
        osName.contains("Windows", ignoreCase = true) -> "adb.help.windows"
        osName.contains("Mac", ignoreCase = true) || osName.contains("Darwin", ignoreCase = true) -> "adb.help.macos"
        else -> "adb.help.other"
    }
