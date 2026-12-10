package it.luigiscialpi.chatstat.receiver

import com.formdev.flatlaf.FlatLightLaf
import java.awt.Color
import java.awt.GraphicsEnvironment
import java.io.IOException
import java.nio.file.Path
import javax.swing.SwingUtilities
import javax.swing.UIManager

private const val HEADLESS_FLAG = "--headless"
private const val MAX_ADB_REVERSE_ATTEMPTS = 5
private const val ADB_PORT_IN_USE = "Address already in use"

fun main(args: Array<String>) {
    if (args.firstOrNull() == HEADLESS_FLAG) {
        require(args.size == 2) { "Usage: pc-receiver $HEADLESS_FLAG <existing destination folder>" }
        runHeadless(Path.of(args[1]))
        return
    }
    check(!GraphicsEnvironment.isHeadless()) { "A desktop environment is required to run the receiver" }
    FlatLightLaf.setup()
    UIManager.put("Button.arc", 8)
    UIManager.put("Component.arc", 8)
    UIManager.put("Component.focusColor", Color(18, 140, 126))
    UIManager.put("TextComponent.arc", 6)
    SwingUtilities.invokeLater {
        ReceiverWindow().show()
    }
}

/** Same receiver as the window, driven from a terminal for scripted device tests. */
private fun runHeadless(destination: Path) {
    val code = PcTransferReceiver.generatePairingCode()
    val receiver =
        startHeadlessReceiver(
            destination = destination,
            pairingCode = code,
            onCompleted = {
                report("RECEIVED file=${it.fileName} bytes=${it.bytes} sha256=${it.sha256} duplicate=${it.duplicate}")
            },
            onFailure = { report("ERROR ${it.message}") },
        )
    report("PORT=${receiver.port}")
    report("CODE=$code")
    Runtime.getRuntime().addShutdownHook(
        Thread {
            runCatching { AdbReverse.remove(receiver.port) }
            receiver.close()
        },
    )
    Thread.currentThread().join()
}

private fun startHeadlessReceiver(
    destination: Path,
    pairingCode: String,
    onCompleted: (ReceivedVolume) -> Unit,
    onFailure: (IOException) -> Unit,
): PcTransferReceiver {
    var lastPortConflict: IOException? = null
    for (attempt in 0 until MAX_ADB_REVERSE_ATTEMPTS) {
        val receiver =
            PcTransferReceiver(
                destination = destination,
                pairingCode = pairingCode,
                onCompleted = onCompleted,
                onFailure = onFailure,
            )
        receiver.start()
        try {
            AdbReverse.add(receiver.port)
            return receiver
        } catch (e: IOException) {
            receiver.close()
            if (e.message?.contains(ADB_PORT_IN_USE) != true) throw e
            lastPortConflict = e
        }
    }
    throw IOException("Unable to configure ADB reverse after $MAX_ADB_REVERSE_ATTEMPTS attempts", lastPortConflict)
}

private fun report(line: String) {
    println(line)
    System.out.flush()
}
