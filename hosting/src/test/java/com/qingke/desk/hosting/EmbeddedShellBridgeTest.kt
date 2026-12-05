package com.qingke.desk.hosting

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
}
