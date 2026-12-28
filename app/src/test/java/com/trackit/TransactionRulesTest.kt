package com.trackit

import org.junit.Assert.*
import org.junit.Test

class TransactionRulesTest {
    private fun txn(id: String, amount: Double) =
        Txn(id, amount, "Test merchant", "Food", 1L)

    @Test fun acceptsValidPositiveFiniteTransactions() {
        assertTrue(TransactionRules.isValid(txn("bank:1", 0.01)))
        assertTrue(TransactionRules.isValid(txn("bank:2", 100.0)))
    }

    @Test fun rejectsBlankIdsAndInvalidAmounts() {
        assertFalse(TransactionRules.isValid(txn("", 10.0)))
        assertFalse(TransactionRules.isValid(txn("bank:3", 0.0)))
        assertFalse(TransactionRules.isValid(txn("bank:4", -1.0)))
        assertFalse(TransactionRules.isValid(txn("bank:5", Double.NaN)))
        assertFalse(TransactionRules.isValid(txn("bank:6", Double.POSITIVE_INFINITY)))
    }

    @Test fun detectsDuplicateIdsOnlyWhenNonblank() {
        val existing = listOf(txn("bank:1", 10.0), txn("bank:2", 20.0))
        assertTrue(TransactionRules.hasDuplicateId(existing, "bank:1"))
        assertFalse(TransactionRules.hasDuplicateId(existing, "bank:3"))
        assertFalse(TransactionRules.hasDuplicateId(existing, ""))
    }
}
