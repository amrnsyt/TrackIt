package com.trackit

object NotificationParser {
    private val amountPattern = Regex(
        "(?:RM|MYR)\\s*([0-9]{1,3}(?:,[0-9]{3})*(?:\\.[0-9]{1,2})?|[0-9]+(?:\\.[0-9]{1,2})?)",
        RegexOption.IGNORE_CASE
    )
    private val partyPattern = Regex(
        "\\b(?:to|at|from)\\s+([^.\\n]+?)(?=\\.\\s|\\.$|\\s+(?:REF|reference|on\\s|with\\s|using\\s|via\\s|card\\s|account\\s|balance\\b)|$)",
        RegexOption.IGNORE_CASE
    )
    private val incomingPattern = Regex(
        "\\b(received|credited|diterima|refund|cash ?in)\\b",
        RegexOption.IGNORE_CASE
    )
    private val hints = listOf(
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

    fun hasTransactionHint(text: String): Boolean =
        hints.any { text.contains(it, ignoreCase = true) }

    fun isIncome(text: String): Boolean = incomingPattern.containsMatchIn(text)

    fun extractAmount(text: String): Double? {
        val candidates = amountPattern.findAll(text).mapNotNull { match ->
            val value = match.groupValues[1].replace(",", "").toDoubleOrNull()
                ?: return@mapNotNull null
            if (!value.isFinite() || value <= 0.0) return@mapNotNull null

            val prefix = text.substring(0, match.range.first)
            val lastTransactionWord = transactionWords.findAll(prefix).lastOrNull()?.range?.last
            val lastBalanceWord = balanceWords.findAll(prefix).lastOrNull()?.range?.last
            if (lastBalanceWord != null &&
                (lastTransactionWord == null || lastBalanceWord > lastTransactionWord)
            ) return@mapNotNull null

            val contextStart = (match.range.first - 100).coerceAtLeast(0)
            val contextEnd = (match.range.last + 41).coerceAtMost(text.length)
            val context = text.substring(contextStart, contextEnd)
            val score = transactionWords.findAll(context).count() * 2
            AmountCandidate(value, score, match.range.first)
        }.toList()

        return candidates
            .filter { it.score > 0 }
            .maxWithOrNull(compareBy<AmountCandidate> { it.score }.thenBy { -it.index })
            ?.value
    }

    fun extractMerchant(
        title: String,
        body: String,
        packageName: String,
        walletNotification: Boolean = false
    ): String {
        val party = if (walletNotification) null else partyPattern.find(body)?.groupValues?.get(1)
        val cleaned = party
            ?.replace(Regex("\\s+(?:REF|reference)\\b.*$", RegexOption.IGNORE_CASE), "")
            ?.trim()
            ?.trim(',', ';', ':', '-', ' ')
            .takeUnless { it.isNullOrBlank() }
        return (cleaned ?: title.ifBlank { packageName }).take(40)
    }
}
