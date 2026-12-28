package com.trackit

object TransactionRules {
    fun isValid(transaction: Txn): Boolean =
        transaction.id.isNotBlank() &&
            transaction.amount.isFinite() &&
            transaction.amount > 0.0

    fun hasDuplicateId(existing: Iterable<Txn>, id: String): Boolean =
        id.isNotBlank() && existing.any { it.id == id }
}
