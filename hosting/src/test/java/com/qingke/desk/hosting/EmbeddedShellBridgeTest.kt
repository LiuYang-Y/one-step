package com.qingke.desk.hosting

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EmbeddedShellBridgeTest {

    @Test
    fun rejectsMismatchedTokenAndNullBinder() {
        EmbeddedShellBridge.clear()
        val token = EmbeddedShellBridge.prepareLaunchToken()

        assertFalse(EmbeddedShellBridge.onBinderDelivered("wrong-token", null))
        assertFalse(EmbeddedShellBridge.onBinderDelivered(token, null))
        assertFalse(EmbeddedShellBridge.isAlive())
        assertNull(EmbeddedShellBridge.getShell())

        EmbeddedShellBridge.clear()
        assertFalse(EmbeddedShellBridge.onBinderDelivered(token, null))
    }

    @Test
    fun prepareLaunchTokenProducesHighEntropyAndInvalidateClearsOnlyMatching() {
        EmbeddedShellBridge.clear()
        val token1 = EmbeddedShellBridge.prepareLaunchToken()
        val token2 = EmbeddedShellBridge.prepareLaunchToken()
        assertTrue(token1.length >= 24)
        assertNotEquals(token1, token2)
        assertTrue(ShellCommandSecurity.isSafeIdentifier(token2))

        // 不匹配的令牌不应清除当前待握手令牌；匹配令牌则清除
        EmbeddedShellBridge.invalidatePendingToken(token1)
        EmbeddedShellBridge.invalidatePendingToken(token2)
        assertFalse(EmbeddedShellBridge.onBinderDelivered(token2, null))
    }
}
