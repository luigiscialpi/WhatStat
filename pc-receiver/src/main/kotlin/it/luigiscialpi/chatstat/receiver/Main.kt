package it.luigiscialpi.chatstat.receiver

import java.awt.GraphicsEnvironment
import java.io.IOException
import java.nio.file.Path
import javax.swing.SwingUtilities

private const val HEADLESS_FLAG = "--headless"

fun main(args: Array<String>) {
    if (args.firstOrNull() == HEADLESS_FLAG) {
        require(args.size == 2) { "Usage: pc-receiver $HEADLESS_FLAG <existing destination folder>" }
        runHeadless(Path.of(args[1]))
        return
    }
    check(!GraphicsEnvironment.isHeadless()) { "A desktop environment is required to run the receiver" }
    SwingUtilities.invokeLater {
        ReceiverWindow().show()
    }
}

/** Same receiver as the window, driven from a terminal for scripted device tests. */
private fun runHeadless(destination: Path) {
    val code = PcTransferReceiver.generatePairingCode()
    val receiver =
        PcTransferReceiver(
            destination = destination,
            pairingCode = code,
            onCompleted = {
                report("RECEIVED file=${it.fileName} bytes=${it.bytes} sha256=${it.sha256} duplicate=${it.duplicate}")
            },
            onFailure = { report("ERROR ${it.message}") },
        )
    receiver.start()
    try {
        AdbReverse.add(receiver.port)
    } catch (e: IOException) {
        receiver.close()
        throw e
    }
    Runtime.getRuntime().addShutdownHook(
        Thread {
            runCatching { AdbReverse.remove(receiver.port) }
            receiver.close()
        },
    )
    report("PORT=${receiver.port}")
    report("CODE=$code")
    Thread.currentThread().join()
}

private fun report(line: String) {
    println(line)
    System.out.flush()
}
