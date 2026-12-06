package it.luigiscialpi.chatstat.device

import android.content.Intent
import android.os.IBinder
import com.topjohnwu.superuser.ipc.RootService
import com.topjohnwu.superuser.nio.FileSystemManager

class RootFileSystemRootService : RootService() {
    override fun onBind(intent: Intent): IBinder = FileSystemManager.getService()
}
