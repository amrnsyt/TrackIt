package com.trackit

import java.util.Locale
import kotlin.math.abs

object TransactionRules {
    fun isValid(transaction: Txn): Boolean =
        transaction.id.isNotBlank() &&
            transaction.amount.isFinite() &&
            transaction.amount > 0.0

    fun hasDuplicateId(existing: Iterable<Txn>, id: String): Boolean =
        id.isNotBlank() && existing.any { it.id == id }

    private val genericMerchantWords = setOf(
        "the", "and", "payment", "purchase", "debit", "card", "visa", "mastercard",
        "mae", "wallet", "online", "terminal", "qr", "pay"
    )

    private fun merchantTokens(value: String): Set<String> =
        Regex("[\\p{L}\\p{N}]+")
            .findAll(value.lowercase(Locale.ROOT))
            .map { it.value }
            .filter { it.length >= 3 && it !in genericMerchantWords }
            .toSet()

    fun merchantsLikelyMatch(first: String, second: String): Boolean {
        val a = merchantTokens(first)
        val b = merchantTokens(second)
        if (a.isEmpty() || b.isEmpty()) return false
        if (a == b || a.containsAll(b) || b.containsAll(a)) return true

        val shared = a intersect b
        if (shared.isEmpty()) return false
        val union = a union b
        val jaccard = shared.size.toDouble() / union.size.toDouble()
        // A distinctive shared brand token accommodates branch suffixes and
        // notification truncation (e.g. "Kapitan Tandoori House" vs "Kapitan-Bkt...").
        val distinctiveSharedToken = shared.any { it.length >= 6 }
        return jaccard >= 0.34 || (distinctiveSharedToken && shared.size == 1 && a.size <= 4 && b.size <= 4)
    }

    fun isWalletMirror(first: Txn, second: Txn, walletPackage: String): Boolean {
        val firstWallet = first.id.startsWith("$walletPackage:")
        val secondWallet = second.id.startsWith("$walletPackage:")
        if (firstWallet == secondWallet) return false
        if (first.income != second.income) return false
        if (abs(first.amount - second.amount) >= 0.005) return false
        if (abs(first.time - second.time) >= 10 * 60 * 1000L) return false
        return merchantsLikelyMatch(first.merchant, second.merchant)
    }

    fun potentialWalletMirrors(transactions: List<Txn>, walletPackage: String): List<Pair<Txn, Txn>> {
        val result = mutableListOf<Pair<Txn, Txn>>()
        for (i in transactions.indices) {
            for (j in i + 1 until transactions.size) {
                val first = transactions[i]
                val second = transactions[j]
                if (isWalletMirror(first, second, walletPackage)) result += first to second
            }
        }
        return result
    }
}
