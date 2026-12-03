package com.qingke.desk.hosting

import com.qingke.desk.hosting.adb.LocalAdbKeyStore
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import java.nio.file.Files
import java.security.cert.X509Certificate

class LocalAdbKeyStoreTest {

    @Test
    fun generateAndReloadIdentityProducesValidX509Certificate() {
        val tempDir = Files.createTempDirectory("adb_keystore_test").toFile()
        try {
            val store = LocalAdbKeyStore(tempDir)
            val first = store.getOrCreate()
            assertNotNull(first.privateKey)
            assertNotNull(first.certificate)

            val x509 = first.certificate as X509Certificate
            x509.checkValidity()
            assertEquals("CN=OneStep", x509.subjectX500Principal.name)

            // 二次读取应复用同一份持久化密钥与证书
            val second = LocalAdbKeyStore(tempDir).getOrCreate()
            assertArrayEquals(first.privateKey.encoded, second.privateKey.encoded)
            assertArrayEquals(first.certificate.encoded, second.certificate.encoded)
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
