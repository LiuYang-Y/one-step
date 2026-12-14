package com.qingke.desk.hosting

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShellCommandSecurityTest {

    @Test
    fun shellSingleQuoteEscapesQuotesAndPreservesMetacharacters() {
        assertEquals("''", ShellCommandSecurity.shellSingleQuote(""))
        assertEquals("'simple'", ShellCommandSecurity.shellSingleQuote("simple"))
        assertEquals("'a'\\''b'\\''c'", ShellCommandSecurity.shellSingleQuote("a'b'c"))
        assertEquals("'\$(rm -rf /); `id`'", ShellCommandSecurity.shellSingleQuote("\$(rm -rf /); `id`"))
    }

    @Test
    fun isValidPackageNameAcceptsValidAndRejectsInjection() {
        assertTrue(ShellCommandSecurity.isValidPackageName("com.tencent.mm"))
        assertTrue(ShellCommandSecurity.isValidPackageName("com.qingke.desk_1.onestep"))
        assertFalse(ShellCommandSecurity.isValidPackageName(null))
        assertFalse(ShellCommandSecurity.isValidPackageName(""))
        assertFalse(ShellCommandSecurity.isValidPackageName("singleword"))
        assertFalse(ShellCommandSecurity.isValidPackageName("com.foo;id"))
        assertFalse(ShellCommandSecurity.isValidPackageName("com.foo bar"))
        assertFalse(ShellCommandSecurity.isValidPackageName("com." + "a".repeat(260)))
    }

    @Test
    fun isValidActivityNameAllowsInnerClassAndRejectsTraversalOrInjection() {
        assertTrue(ShellCommandSecurity.isValidActivityName("com.tencent.mm.ui.LauncherUI"))
        assertTrue(ShellCommandSecurity.isValidActivityName(".ui.LauncherUI"))
        assertTrue(ShellCommandSecurity.isValidActivityName("com.example.Main\$Inner"))
        assertFalse(ShellCommandSecurity.isValidActivityName(null))
        assertFalse(ShellCommandSecurity.isValidActivityName(""))
        assertFalse(ShellCommandSecurity.isValidActivityName("com.example..Evil"))
        assertFalse(ShellCommandSecurity.isValidActivityName("com.example.Main;sh"))
        assertFalse(ShellCommandSecurity.isValidActivityName("com.example.Main --es x y"))
    }

    @Test
    fun isSafeIdentifierValidatesTokensAndAuthorities() {
        assertTrue(ShellCommandSecurity.isSafeIdentifier("com.qingke.onestep.embedded_shell"))
        assertTrue(ShellCommandSecurity.isSafeIdentifier("Abc_123-XYZ"))
        assertFalse(ShellCommandSecurity.isSafeIdentifier(null))
        assertFalse(ShellCommandSecurity.isSafeIdentifier(""))
        assertFalse(ShellCommandSecurity.isSafeIdentifier("../etc/passwd"))
        assertFalse(ShellCommandSecurity.isSafeIdentifier("tok'en"))
        assertFalse(ShellCommandSecurity.isSafeIdentifier("tok|id"))
        assertFalse(ShellCommandSecurity.isSafeIdentifier("tok en"))
    }

    @Test
    fun shouldAllowTaskStayOnDefaultDisplayMatchesRideHailingOrderAndPayOnly() {
        assertTrue(shouldAllowTaskStayOnDefaultDisplay("com.sdu.didi.gsui", "com.didi.driver.OrderDispatchActivity"))
        assertTrue(shouldAllowTaskStayOnDefaultDisplay("com.caocao.driver", "com.caocao.grab.GrabOrderDialogActivity"))
        assertTrue(shouldAllowTaskStayOnDefaultDisplay("com.tencent.mm", "com.tencent.mm.plugin.wallet.SafepayCashierUI"))
        assertFalse(shouldAllowTaskStayOnDefaultDisplay("com.tencent.mm", "com.tencent.mm.ui.LauncherUI"))
        assertFalse(shouldAllowTaskStayOnDefaultDisplay("com.sdu.didi.gsui", "com.didi.driver.MainHomeActivity"))
    }
}
