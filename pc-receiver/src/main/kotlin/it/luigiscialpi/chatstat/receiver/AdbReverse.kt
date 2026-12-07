package it.luigiscialpi.chatstat.receiver

object AdbReverse {
    fun add(port: Int) {
        validatePort(port)
        AdbCommand.run("reverse", "tcp:$port", "tcp:$port")
    }

    fun remove(port: Int) {
        validatePort(port)
        AdbCommand.run("reverse", "--remove", "tcp:$port")
    }

    private fun validatePort(port: Int) {
        require(port in 1..MAX_PORT) { "Port must be between 1 and $MAX_PORT" }
    }

    private const val MAX_PORT = 65535
}
