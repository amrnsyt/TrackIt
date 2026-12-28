package com.trackit

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

class PayListener : NotificationListenerService() {
    private fun notificationText(sbn: StatusBarNotification): Pair<String, String> {
        val extras = sbn.notification.extras
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val parts = linkedSetOf<String>()

        listOf(
            Notification.EXTRA_TEXT,
            Notification.EXTRA_BIG_TEXT,
            Notification.EXTRA_SUB_TEXT,
            Notification.EXTRA_INFO_TEXT
        ).forEach { key ->
            extras.getCharSequence(key)?.toString()
                ?.takeIf { it.isNotBlank() }
                ?.let(parts::add)
        }

        extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
            ?.forEach { line ->
                line?.toString()?.takeIf { it.isNotBlank() }?.let(parts::add)
            }

        sbn.notification.tickerText?.toString()
            ?.takeIf { it.isNotBlank() }
            ?.let(parts::add)

        return title to parts.joinToString("\n")
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName == packageName) return
        Store.init(applicationContext)

        val (title, body) = notificationText(sbn)
        val all = "$title\n$body"
        if (all.isBlank()) return

        Store.noteSeen(sbn.packageName)
        if (!NotificationParser.hasTransactionHint(all)) return

        val why = Store.filterReason(sbn.packageName, all)
        if (why != null) {
            Store.logIgnored(sbn.packageName, why)
            return
        }

        val amount = NotificationParser.extractAmount(all) ?: return
        val wallet = sbn.packageName == "com.google.android.apps.walletnfcrel"
        val merchant = NotificationParser.extractMerchant(title, body, sbn.packageName, wallet)
        val isIncome = NotificationParser.isIncome(all)

        val txn = Store.addTxn(
            Txn(
                "${sbn.packageName}:${sbn.postTime}:$amount",
                amount,
                merchant,
                if (isIncome) "Income" else Store.classifyFor(merchant, all),
                sbn.postTime,
                isIncome
            )
        ) ?: return

        ping(txn)
    }

    private fun ping(t: Txn) {
        val notificationManager = getSystemService(NotificationManager::class.java)
        notificationManager.createNotificationChannel(
            NotificationChannel(
                "rec",
                "Recorded payments",
                NotificationManager.IMPORTANCE_DEFAULT
            )
        )

        val intent = Intent(this, MainActivity::class.java)
            .putExtra("txn", t.id)
            .addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP
            )
        val pendingIntent = PendingIntent.getActivity(
            this,
            1001,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = Notification.Builder(this, "rec")
            .setSmallIcon(R.drawable.ic_stat_trackit)
            .setContentTitle("RM %.2f • %s".format(t.amount, t.merchant))
            .setContentText(
                t.category +
                    if (Store.uncertain(t.merchant)) " · check category"
                    else " — tap to change"
            )
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)

        val options = if (t.income) emptyList<String>() else Store.alts(t.merchant).ifEmpty {
            if (t.category == "Uncategorized") Store.topCats(2) else emptyList<String>()
        }

        options.filter { it != t.category }.take(2).forEach { category ->
            val receiverIntent = Intent(this, CatReceiver::class.java)
                .putExtra("txn", t.id)
                .putExtra("cat", category)
            val receiverPendingIntent = PendingIntent.getBroadcast(
                this,
                (t.id + category).hashCode(),
                receiverIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(
                Notification.Action.Builder(
                    android.graphics.drawable.Icon.createWithResource(
                        this,
                        android.R.drawable.ic_menu_edit
                    ),
                    category,
                    receiverPendingIntent
                ).build()
            )
        }

        Store.lastPing = t.id
        notificationManager.notify(1001, builder.build())
    }
}
