package com.qingke.desk.hosting

import com.qingke.desk.hosting.adb.buildLaunchEmbeddedShellCommand
import com.qingke.desk.hosting.adb.buildLocalCandidateHosts
import com.qingke.desk.hosting.adb.isRetryableTransportFailure
import com.qingke.desk.hosting.adb.parsePairingInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ConnectException
import java.net.SocketTimeoutException

class LocalAdbPairingHelpersTest {

    @Test
    fun buildLocalCandidateHostsAlwaysPrefersLoopback() {
        assertEquals(listOf("127.0.0.1"), buildLocalCandidateHosts(null))
        assertEquals(listOf("127.0.0.1"), buildLocalCandidateHosts("127.0.0.1"))
        assertEquals(listOf("127.0.0.1", "192.168.1.88"), buildLocalCandidateHosts("192.168.1.88%wlan0"))
    }

    @Test
    fun retryableTransportFailureChecksCauseChain() {
        assertTrue(isRetryableTransportFailure(RuntimeException(ConnectException("refused"))))
        assertTrue(isRetryableTransportFailure(SocketTimeoutException("timeout")))
        assertFalse(isRetryableTransportFailure(UnsatisfiedLinkError("libspake2.so")))
    }

    @Test
    fun parsePairingInputSupportsCodeAndPortFormats() {
        val simple = parsePairingInput("482910", fallbackPort = 37891)
        assertNotNull(simple)
        assertEquals("482910", simple!!.code)
        assertEquals(37891, simple.port)

        val withPort = parsePairingInput("37891 482-910")
        assertNotNull(withPort)
        assertEquals("482910", withPort!!.code)
        assertEquals(37891, withPort.port)

        val withHostPort = parsePairingInput("192.168.1.5:41234 123456")
        assertNotNull(withHostPort)
        assertEquals("192.168.1.5", withHostPort!!.host)
        assertEquals(41234, withHostPort.port)
        assertEquals("123456", withHostPort.code)

        assertNull(parsePairingInput("12345"))
    }

    @Test
    fun buildLaunchCommandAvoidsSelfKillAndSupportsSplitApks() {
        val cmd = buildLaunchEmbeddedShellCommand(
            apkPaths = listOf("/data/app/base.apk", "/data/app/split_arm64.apk"),
            nativeLibDir = "/data/app/lib/arm64",
            mainClass = "com.qingke.desk.hosting.EmbeddedShellMain",
            pkg = "com.qingke.onestep",
            authority = "com.qingke.onestep.embedded_shell",
            token = "tok-1",
            userId = 0,
            logPath = "/data/local/tmp/onestep_shell.log",
        )
        assertFalse(cmd.contains("pkill"))
        assertTrue(cmd.contains("onestep_shell.pid"))
        assertTrue(cmd.contains("export CLASSPATH='/data/app/base.apk:/data/app/split_arm64.apk';"))
        assertTrue(cmd.contains("setsid app_process"))
        assertTrue(cmd.contains("nohup app_process"))
        assertFalse(cmd.contains("setsid CLASSPATH"))
        assertFalse(cmd.contains("nohup CLASSPATH"))
        assertTrue(cmd.contains("'com.qingke.onestep' 'com.qingke.onestep.embedded_shell' 'tok-1' '0'"))
        assertTrue(cmd.contains("[ ! -L '/data/local/tmp/onestep_shell.pid' ]"))
    }

    @Test
    fun buildLocalCandidateHostsRejectsNonNumericOrInjectedHosts() {
        assertEquals(listOf("127.0.0.1"), buildLocalCandidateHosts("evil.example.com"))
        assertEquals(listOf("127.0.0.1"), buildLocalCandidateHosts("192.168.1.5;id"))
        assertEquals(listOf("127.0.0.1"), buildLocalCandidateHosts("localhost"))
        assertEquals(listOf("127.0.0.1", "10.0.0.8"), buildLocalCandidateHosts("10.0.0.8"))
    }
}
