package it.luigiscialpi.chatstat.service

import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class ArchiveImportServiceTest {
    @Test
    fun createsNotificationChannelOnFirstStart() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val notificationManager = context.getSystemService(NotificationManager::class.java)
        assumeTrue(
            "Requires an installation without the setup notification channel",
            notificationManager.getNotificationChannel(SetupService.CHANNEL_ID) == null,
        )

        val connected = CountDownLatch(1)
        val connection =
            object : ServiceConnection {
                override fun onServiceConnected(
                    name: ComponentName,
                    service: IBinder,
                ) {
                    connected.countDown()
                }

                override fun onServiceDisconnected(name: ComponentName) = Unit

                override fun onNullBinding(name: ComponentName) {
                    connected.countDown()
                }
            }

        assertTrue(
            context.bindService(
                Intent(context, ArchiveImportService::class.java),
                connection,
                Context.BIND_AUTO_CREATE,
            ),
        )
        try {
            assertTrue("Service did not start", connected.await(10, TimeUnit.SECONDS))
            assertNotNull(notificationManager.getNotificationChannel(SetupService.CHANNEL_ID))
        } finally {
            context.unbindService(connection)
        }
    }
}
