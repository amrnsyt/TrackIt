package com.trackit

import org.junit.Assert.*
import org.junit.Test

class NotificationParserTest {
    @Test fun parsesMaeMerchantAndAmount() {
        val body = "You've just spent RM 10.10 at GKS*Nasi Kandar Arr Khann"
        assertEquals(10.10, NotificationParser.extractAmount(body)!!, 0.0001)
        assertEquals("GKS*Nasi Kandar Arr Khann",
            NotificationParser.extractMerchant("", body, "com.maybank2u.life"))
        assertFalse(NotificationParser.isIncome(body))
    }

    @Test fun acceptsCurrencyWithoutWhitespace() {
        assertEquals(10.10, NotificationParser.extractAmount("Payment RM10.10 at Cafe")!!, 0.0001)
        assertEquals(1250.50, NotificationParser.extractAmount("Paid MYR 1,250.50 to Store")!!, 0.0001)
    }

    @Test fun doesNotTreatBalanceAsTransactionAmount() {
        assertNull(NotificationParser.extractAmount("Your available balance is RM 1,000.00"))
        assertEquals(10.10,
            NotificationParser.extractAmount("Payment RM 10.10 at Cafe. Available balance RM 1,000.00")!!,
            0.0001)
    }

    @Test fun identifiesIncomingAndRefunds() {
        assertTrue(NotificationParser.isIncome("You received RM 25.00 from Ali"))
        assertTrue(NotificationParser.isIncome("Refund RM 12.00 credited to your account"))
        assertFalse(NotificationParser.isIncome("You spent RM 12.00 at Cafe"))
    }

    @Test fun usesTitleOrPackageWhenMerchantCannotBeExtracted() {
        assertEquals("MAE", NotificationParser.extractMerchant("MAE", "Payment RM 5.00", "com.bank"))
        assertEquals("com.bank", NotificationParser.extractMerchant("", "Payment RM 5.00", "com.bank"))
    }

    @Test fun stripsReferenceTailFromMerchant() {
        val body = "Paid RM 8.00 to Kedai Maju REF 123456"
        assertEquals("Kedai Maju", NotificationParser.extractMerchant("", body, "com.bank"))
    }
}
