package com.tribackup.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import com.tribackup.app.backup.BackupRepository
import com.tribackup.app.shell.ShellManager
import com.tribackup.app.telestore.TelegramAccount

class App : Application() {
    lateinit var repo: BackupRepository
        private set

    /** This phone's Telegram account, for backups straight to TeleStore's Telegram storage. */
    val telegram by lazy { TelegramAccount(this) }

    override fun onCreate() {
        super.onCreate()
        repo = BackupRepository(this)
        ShellManager.attach(this) { repo.settings.current().mode }
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_PROGRESS, "Backup progress", NotificationManager.IMPORTANCE_LOW)
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_RESULT, "Backup results", NotificationManager.IMPORTANCE_DEFAULT)
        )
    }

    companion object {
        const val CHANNEL_PROGRESS = "progress"
        const val CHANNEL_RESULT = "result"
        fun repo(context: Context) = (context.applicationContext as App).repo
        fun telegram(context: Context) = (context.applicationContext as App).telegram
    }
}
