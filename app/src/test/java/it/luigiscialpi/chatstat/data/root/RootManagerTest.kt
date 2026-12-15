package it.luigiscialpi.chatstat.data.root

import com.topjohnwu.superuser.Shell
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

class RootManagerTest {
    @Test
    fun retriesWithNewShellAfterRootWasUnavailable() {
        val cached = TestShell(Shell.NON_ROOT_SHELL)
        val root = TestShell(Shell.ROOT_SHELL)

        val result =
            checkRootShell(cached) {
                assertTrue(cached.closed)
                root
            }

        assertEquals(RootStatus.GRANTED, result)
    }

    @Test
    fun keepsCachedRootShellAndReportsDeniedOrDeadShell() {
        val root = TestShell(Shell.ROOT_SHELL)
        assertEquals(RootStatus.GRANTED, checkRootShell(root) { root })
        assertFalse(root.closed)

        assertEquals(RootStatus.NOT_GRANTED, checkRootShell(null) { TestShell(Shell.NON_ROOT_SHELL) })
        assertEquals(RootStatus.NOT_AVAILABLE, checkRootShell(null) { TestShell(Shell.NON_ROOT_SHELL, alive = false) })
    }

    @Test
    fun propagatesUnexpectedShellFailure() {
        val failure = IllegalStateException("shell failed")
        val caught = runCatching { checkRootShell(null) { throw failure } }.exceptionOrNull()
        assertSame(failure, caught)
    }

    private class TestShell(
        private val shellStatus: Int,
        private val alive: Boolean = true,
    ) : Shell() {
        var closed = false

        override fun isAlive(): Boolean = alive

        override fun getStatus(): Int = shellStatus

        override fun close() {
            closed = true
        }

        override fun execTask(task: Task) = error("Not used")

        override fun newJob(): Job = error("Not used")

        override fun waitAndClose(
            timeout: Long,
            unit: TimeUnit,
        ): Boolean = error("Not used")
    }
}
