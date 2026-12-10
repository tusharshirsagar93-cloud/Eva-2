package com.albert.eva.service

import android.app.Notification
import android.app.RemoteInput
import android.content.Intent
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.albert.eva.security.EvaSecurityGuard
import java.util.concurrent.CopyOnWriteArrayList

data class CapturedNotification(
    val key: String,
    val packageName: String,
    val appLabel: String,
    val title: String,
    val text: String,
    val timestamp: Long,
    val replyAction: Notification.Action? = null,
    val remoteInput: RemoteInput? = null
)

class EvaNotificationService : NotificationListenerService() {

    companion object {
        @Volatile
        var instance: EvaNotificationService? = null
            private set

        private val recentNotifications = CopyOnWriteArrayList<CapturedNotification>()

        fun getRecentNotifications(limit: Int = 10): List<CapturedNotification> {
            return recentNotifications.takeLast(limit).reversed()
        }

        fun getLatestWhatsappNotification(): CapturedNotification? {
            return recentNotifications.lastOrNull {
                it.packageName == "com.whatsapp" && it.replyAction != null && it.remoteInput != null
            }
        }

        fun clearCaptured() {
            recentNotifications.clear()
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        instance = this
    }

    override fun onListenerDisconnected() {
        instance = null
        super.onListenerDisconnected()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val item = sbn ?: return
        val pkg = item.packageName ?: return
        if (pkg == packageName || pkg in EvaSecurityGuard.BLOCKED_PACKAGES) return

        val extras = item.notification?.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        if (title.isEmpty() && text.isEmpty()) return

        // Never store OTP-like messages
        val combinedLower = "$title $text".lowercase()
        if (combinedLower.contains("otp") || combinedLower.contains("verification code")) return

        val appLabel = runCatching {
            val ai = packageManager.getApplicationInfo(pkg, 0)
            packageManager.getApplicationLabel(ai).toString()
        }.getOrDefault(pkg.substringAfterLast('.'))

        var foundAction: Notification.Action? = null
        var foundRemoteInput: RemoteInput? = null
        item.notification.actions?.forEach { action ->
            val ri = action.remoteInputs?.firstOrNull()
            if (ri != null && foundAction == null) {
                foundAction = action
                foundRemoteInput = ri
            }
        }

        recentNotifications.removeAll { it.key == item.key }
        recentNotifications.add(
            CapturedNotification(
                key = item.key,
                packageName = pkg,
                appLabel = appLabel,
                title = title,
                text = text,
                timestamp = item.postTime,
                replyAction = foundAction,
                remoteInput = foundRemoteInput
            )
        )
        while (recentNotifications.size > 25) {
            recentNotifications.removeAt(0)
        }
    }

    fun sendNotificationReply(target: CapturedNotification, replyText: String): Boolean {
        val action = target.replyAction ?: return false
        val remoteInput = target.remoteInput ?: return false
        return try {
            val intent = Intent()
            val bundle = Bundle()
            bundle.putCharSequence(remoteInput.resultKey, replyText)
            RemoteInput.addResultsToIntent(arrayOf(remoteInput), intent, bundle)
            action.actionIntent.send(this, 0, intent)
            true
        } catch (_: Exception) {
            false
        }
    }
}
