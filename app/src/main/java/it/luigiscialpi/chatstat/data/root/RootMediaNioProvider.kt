package it.luigiscialpi.chatstat.data.root

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import com.topjohnwu.superuser.ipc.RootService
import com.topjohnwu.superuser.nio.FileSystemManager
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class RootMediaNioProvider
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
    ) {
        private val connectionLock = Any()

        @Volatile
        private var remoteFileSystem: FileSystemManager? = null

        @Volatile
        private var connection: ServiceConnection? = null

        @Volatile
        private var unavailable = false

        fun isAvailable(): Boolean = !unavailable && ensureConnected() != null

        fun open(path: String): InputStream? {
            if (unavailable) return null
            try {
                return ensureConnected()?.getFile(path)?.newInputStream()
            } catch (e: IOException) {
                return null
            }
        }

        private fun ensureConnected(): FileSystemManager? =
            synchronized(connectionLock) {
                remoteFileSystem?.let { return@synchronized it }

                val connected = CountDownLatch(1)
                var bindFailed = false
                val serviceConnection =
                    object : ServiceConnection {
                        override fun onServiceConnected(
                            name: ComponentName?,
                            binder: IBinder?,
                        ) {
                            if (binder == null) {
                                bindFailed = true
                            } else {
                                remoteFileSystem = FileSystemManager.getRemote(binder)
                            }
                            connected.countDown()
                        }

                        override fun onServiceDisconnected(name: ComponentName?) {
                            remoteFileSystem = null
                        }

                        override fun onBindingDied(name: ComponentName?) {
                            remoteFileSystem = null
                        }

                        override fun onNullBinding(name: ComponentName?) {
                            bindFailed = true
                            connected.countDown()
                        }
                    }
                connection = serviceConnection
                Handler(Looper.getMainLooper()).post {
                    RootService.bind(
                        Intent(context, RootFileSystemRootService::class.java),
                        serviceConnection,
                    )
                }

                if (!connected.await(BIND_TIMEOUT_SECONDS, TimeUnit.SECONDS) || bindFailed) {
                    unavailable = true
                    Handler(Looper.getMainLooper()).post {
                        RootService.unbind(serviceConnection)
                    }
                    connection = null
                    remoteFileSystem = null
                    null
                } else {
                    remoteFileSystem
                }
            }

        private companion object {
            const val BIND_TIMEOUT_SECONDS = 25L
        }
    }
