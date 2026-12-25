package com.homesyncer.app.recovery

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OutgoingCallReceiverTest {
    @Test
    fun matchesRecoveryCodeWithCommonFormatting() {
        assertTrue(OutgoingCallReceiver.isRecoveryCode("*#*#4357#*#*"))
        assertTrue(OutgoingCallReceiver.isRecoveryCode("*#*# 4357 #*#*"))
        assertTrue(OutgoingCallReceiver.isRecoveryCode("*#*#4357#*#*".replace("", "-").drop(1).dropLast(1)))
    }

    @Test
    fun matchesDialersThatStripThePrefixOrPrependNumbers() {
        assertTrue(OutgoingCallReceiver.isRecoveryCode("4357#*#*"))
        assertTrue(OutgoingCallReceiver.isRecoveryCode("9#4357#*#*"))
    }

    @Test
    fun rejectsOtherNumbersAndEmptyInput() {
        assertFalse(OutgoingCallReceiver.isRecoveryCode(null))
        assertFalse(OutgoingCallReceiver.isRecoveryCode(""))
        assertFalse(OutgoingCallReceiver.isRecoveryCode("*#*#4357#*#"))
        assertFalse(OutgoingCallReceiver.isRecoveryCode("+15551234567"))
        assertFalse(OutgoingCallReceiver.isRecoveryCode("*#*#0000#*#*"))
    }
}
