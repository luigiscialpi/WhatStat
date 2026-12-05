package it.luigiscialpi.chatstat.receiver

import java.awt.GraphicsEnvironment
import javax.swing.SwingUtilities

fun main() {
    check(!GraphicsEnvironment.isHeadless()) { "A desktop environment is required to run the receiver" }
    SwingUtilities.invokeLater {
        ReceiverWindow().show()
    }
}
