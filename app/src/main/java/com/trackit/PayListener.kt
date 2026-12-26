package com.trackit

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

class PayListener : NotificationListenerService() {
    private val amt = Regex(
        "(?:RM|MYR)\\s*([0-9]{1,3}(?:,[0-9]{3})*(?:\\.[0-9]{1,2})?|[0-9]+(?:\\.[0-9]{1,2})?)",
        RegexOption.IGNORE_CASE
    )
    private val who = Regex(
        "\\b(?:to|at|from)\\s+([^.\\n]+?)(?=\\.\\s|\\.$|\\s+(?:REF|reference|on\\s|with\\s|using\\s|via\\s|card\\s|account\\s|balance\\b)|$)",
        RegexOption.IGNORE_CASE
    )
    private val incoming = Regex(
        "\\b(received|credited|diterima|refund|cash ?in)\\b",
        RegexOption.IGNORE_CASE
    )
    private val hint = listOf(
        "paid", "payment", "purchase", "spent", "debit", "transaction", "txn",
        "charged", "paywave", "duitnow", "qr", "transfer", "received",
        "credited", "diterima", "refund", "pembayaran"
    )
    private val balanceWords = Regex(
        "\\b(balance|available|remaining|current|ledger|outstanding|statement|limit|baki)\\b",
        RegexOption.IGNORE_CASE
    )
    private val transactionWords = Regex(
        "\\b(paid|payment|purchase|spent|debit|transaction|txn|charged|transfer|transferred|sent|received|credited|diterima|refund|cash ?in|pembayaran|amount)\\b",
        RegexOption.IGNORE_CASE
    )

    private data class AmountCandidate(val value: Double, val score: Int, val index: Int)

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

    private fun extractAmount(text: String): Double? {
        val candidates = amt.findAll(text).mapNotNull { match ->
            val value = match.groupValues[1].replace(",", "").toDoubleOrNull()
                ?: return@mapNotNull null
            if (!value.isFinite() || value <= 0.0) return@mapNotNull null

            // Compare the most recent transaction/balance wording before this amount.
            // A later "available balance" must not invalidate an earlier payment amount.
            val prefix = text.substring(0, match.range.first)
            val lastTransactionWord = transactionWords.findAll(prefix).lastOrNull()
                ?.range?.last
            val lastBalanceWord = balanceWords.findAll(prefix).lastOrNull()
                ?.range?.last

            if (lastBalanceWord != null &&
                (lastTransactionWord == null || lastBalanceWord > lastTransactionWord)
            ) {
                return@mapNotNull null
            }

            // Score transaction wording near this amount. Use a bounded context so
            // unrelated wording far earlier in a long notification has less influence.
            val contextStart = (match.range.first - 100).coerceAtLeast(0)
            val contextEnd = (match.range.last + 41).coerceAtMost(text.length)
            val context = text.substring(contextStart, contextEnd)
            val score = transactionWords.findAll(context).count() * 2

            AmountCandidate(value, score, match.range.first)
        }.toList()

        // Require transaction-related evidence; on ties, choose the first amount.
        return candidates
            .filter { it.score > 0 }
            .maxWithOrNull(
                compareBy<AmountCandidate> { it.score }
                    .thenBy { -it.index }
            )
            ?.value
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName == packageName) return
        Store.init(applicationContext)

        val (title, body) = notificationText(sbn)
        val all = "$title\n$body"
        if (all.isBlank()) return

        Store.noteSeen(sbn.packageName)
        if (hint.none { all.contains(it, ignoreCase = true) }) return

        val why = Store.filterReason(sbn.packageName, all)
        if (why != null) {
            Store.logIgnored(sbn.packageName, why)
            return
        }

        val amount = extractAmount(all) ?: return
        val wallet = sbn.packageName == "com.google.android.apps.walletnfcrel"
        val extractedParty = if (wallet) null else who.find(body)?.groupValues?.get(1)
        val merchant = extractedParty
            ?.replace(Regex("\\s+(?:REF|reference)\\b.*$", RegexOption.IGNORE_CASE), "")
            ?.trim()
            ?.trim(',', ';', ':', '-', ' ')
            .takeUnless { it.isNullOrBlank() }
            ?.take(40)
            ?: title.ifBlank { sbn.packageName }.take(40)
        val isIncome = incoming.containsMatchIn(all)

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
