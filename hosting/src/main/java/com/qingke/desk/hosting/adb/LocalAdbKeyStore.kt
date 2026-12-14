package com.qingke.desk.hosting.adb

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.system.Os
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.math.BigInteger
import java.nio.charset.StandardCharsets
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 在应用私有 `noBackupFilesDir` 中生成并持久化本机 ADB TLS 认证所需的 RSA-2048 密钥对与自签名 X.509 证书。
 *
 * - Android 设备上优先通过 Android Keystore（AES-256-GCM）对 PKCS#8 私钥信封加密落盘，
 *   并自动将历史明文 `.pk8` 迁移至加密文件 `.pk8.enc` 后清零删除；
 * - 所有写入均采用 0600 临时文件原子替换，加载时强制验证证书有效期与 RSA 公私钥配对。
 */
internal class LocalAdbKeyStore(storageDir: File) {

    constructor(context: Context) : this(context.noBackupFilesDir)

    private val encryptedKeyFile = File(storageDir, "onestep_adb.pk8.enc")
    private val legacyPlainKeyFile = File(storageDir, "onestep_adb.pk8")
    private val certFile = File(storageDir, "onestep_adb.crt")

    data class AdbIdentity(
        val privateKey: PrivateKey,
        val certificate: Certificate,
    )

    @Synchronized
    fun getOrCreate(): AdbIdentity {
        loadExisting()?.let { return it }
        val generated = generateIdentity()
        persistIdentity(generated)
        return generated
    }

    private fun persistIdentity(identity: AdbIdentity) {
        certFile.parentFile?.mkdirs()
        val pk8Bytes = identity.privateKey.encoded
        val certBytes = identity.certificate.encoded
        try {
            val wrapped = wrapWithAndroidKeystore(pk8Bytes)
            if (wrapped != null) {
                writeAtomicallyRestricted(encryptedKeyFile, wrapped)
                secureDeleteFile(legacyPlainKeyFile)
            } else {
                writeAtomicallyRestricted(legacyPlainKeyFile, pk8Bytes)
            }
            writeAtomicallyRestricted(certFile, certBytes)
        } finally {
            pk8Bytes.fill(0)
        }
    }

    private fun loadExisting(): AdbIdentity? {
        if (!certFile.exists()) return null
        val certBytes = runCatching { certFile.readBytes() }.getOrNull() ?: return null
        val cert = runCatching {
            CertificateFactory.getInstance("X.509")
                .generateCertificate(ByteArrayInputStream(certBytes))
        }.getOrNull() ?: return null
        if (!isCertificateValid(cert)) return null

        // 1. 优先加载 Android Keystore 信封加密私钥
        if (encryptedKeyFile.exists()) {
            val encBytes = runCatching { encryptedKeyFile.readBytes() }.getOrNull()
            val plainKeyBytes = encBytes?.let { unwrapWithAndroidKeystore(it) }
            if (plainKeyBytes != null) {
                try {
                    val identity = decodeAndVerifyPair(plainKeyBytes, cert)
                    if (identity != null) {
                        if (legacyPlainKeyFile.exists()) {
                            secureDeleteFile(legacyPlainKeyFile)
                        }
                        return identity
                    }
                } finally {
                    plainKeyBytes.fill(0)
                }
            }
        }

        // 2. 兼容历史明文 .pk8（Android 环境下自动迁移至 Keystore 加密存储）
        if (legacyPlainKeyFile.exists()) {
            val plainKeyBytes = runCatching { legacyPlainKeyFile.readBytes() }.getOrNull() ?: return null
            try {
                val identity = decodeAndVerifyPair(plainKeyBytes, cert) ?: return null
                val wrapped = wrapWithAndroidKeystore(plainKeyBytes)
                if (wrapped != null) {
                    runCatching {
                        writeAtomicallyRestricted(encryptedKeyFile, wrapped)
                        secureDeleteFile(legacyPlainKeyFile)
                    }
                }
                return identity
            } finally {
                plainKeyBytes.fill(0)
            }
        }

        return null
    }

    private fun decodeAndVerifyPair(keyBytes: ByteArray, cert: Certificate): AdbIdentity? {
        return runCatching {
            val keySpec = PKCS8EncodedKeySpec(keyBytes)
            val privateKey = KeyFactory.getInstance("RSA").generatePrivate(keySpec)
            if (!verifyKeyMatchesCert(privateKey, cert)) return null
            AdbIdentity(privateKey = privateKey, certificate = cert)
        }.getOrNull()
    }

    private fun isCertificateValid(cert: Certificate): Boolean {
        val x509 = cert as? X509Certificate ?: return false
        return runCatching {
            x509.checkValidity()
            true
        }.getOrDefault(false)
    }

    private fun verifyKeyMatchesCert(privateKey: PrivateKey, cert: Certificate): Boolean {
        return runCatching {
            val challenge = ByteArray(16)
            SecureRandom().nextBytes(challenge)
            val signer = Signature.getInstance("SHA256withRSA")
            signer.initSign(privateKey)
            signer.update(challenge)
            val sig = signer.sign()
            val verifier = Signature.getInstance("SHA256withRSA")
            verifier.initVerify(cert.publicKey)
            verifier.update(challenge)
            verifier.verify(sig)
        }.getOrDefault(false)
    }

    private fun writeAtomicallyRestricted(target: File, data: ByteArray) {
        val parent = target.parentFile ?: error("Missing parent directory for ${target.name}")
        parent.mkdirs()
        val tmp = File(parent, ".${target.name}.${System.nanoTime()}.tmp")
        try {
            tmp.outputStream().use { out ->
                out.write(data)
                out.flush()
                runCatching { out.fd.sync() }
            }
            restrictOwnerOnly(tmp)
            if (!tmp.renameTo(target)) {
                // Windows / 跨文件系统回退
                target.delete()
                if (!tmp.renameTo(target)) {
                    target.writeBytes(data)
                    restrictOwnerOnly(target)
                }
            }
        } finally {
            if (tmp.exists()) {
                runCatching { tmp.delete() }
            }
        }
    }

    private fun restrictOwnerOnly(file: File) {
        runCatching { Os.chmod(file.absolutePath, 0x180) } // 0600
        file.setReadable(false, false)
        file.setReadable(true, true)
        file.setWritable(false, false)
        file.setWritable(true, true)
    }

    private fun secureDeleteFile(file: File) {
        if (!file.exists()) return
        runCatching {
            val len = file.length().coerceIn(0L, 65_536L).toInt()
            if (len > 0) {
                file.writeBytes(ByteArray(len))
            }
            file.delete()
        }
    }

    private fun getOrCreateKeystoreSecretKey(): SecretKey? {
        return runCatching {
            val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            val existing = ks.getKey(KEYSTORE_ALIAS, null) as? SecretKey
            if (existing != null) return@runCatching existing
            val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
            val spec = KeyGenParameterSpec.Builder(
                KEYSTORE_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
            keyGenerator.init(spec)
            keyGenerator.generateKey()
        }.getOrNull()
    }

    private fun wrapWithAndroidKeystore(plainBytes: ByteArray): ByteArray? {
        val secretKey = getOrCreateKeystoreSecretKey() ?: return null
        return runCatching {
            val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, secretKey)
            val iv = cipher.iv
            val ciphertext = cipher.doFinal(plainBytes)
            ByteArrayOutputStream(ENVELOPE_MAGIC.size + 1 + iv.size + ciphertext.size).apply {
                write(ENVELOPE_MAGIC)
                write(iv.size)
                write(iv)
                write(ciphertext)
            }.toByteArray()
        }.getOrNull()
    }

    private fun unwrapWithAndroidKeystore(envelope: ByteArray): ByteArray? {
        if (envelope.size <= ENVELOPE_MAGIC.size + 2) return null
        for (i in ENVELOPE_MAGIC.indices) {
            if (envelope[i] != ENVELOPE_MAGIC[i]) return null
        }
        val ivLen = envelope[ENVELOPE_MAGIC.size].toInt() and 0xFF
        val cipherOffset = ENVELOPE_MAGIC.size + 1 + ivLen
        if (ivLen < 12 || cipherOffset >= envelope.size) return null
        val secretKey = getOrCreateKeystoreSecretKey() ?: return null
        return runCatching {
            val iv = envelope.copyOfRange(ENVELOPE_MAGIC.size + 1, cipherOffset)
            val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(128, iv))
            cipher.doFinal(envelope, cipherOffset, envelope.size - cipherOffset)
        }.getOrNull()
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEYSTORE_ALIAS = "onestep_local_adb_wrap_v1"
        private const val AES_GCM_TRANSFORMATION = "AES/GCM/NoPadding"
        private val ENVELOPE_MAGIC = byteArrayOf('O'.code.toByte(), 'S'.code.toByte(), 'K'.code.toByte(), '1'.code.toByte())
        private const val VALIDITY_MS = 10L * 365 * 24 * 60 * 60 * 1000L
        private const val CLOCK_SKEW_GRACE_MS = 24L * 60 * 60 * 1000L

        internal fun generateIdentity(): AdbIdentity {
            val kpg = KeyPairGenerator.getInstance("RSA")
            kpg.initialize(2048, SecureRandom())
            val keyPair = kpg.generateKeyPair()

            val now = Date()
            val notBefore = Date(now.time - CLOCK_SKEW_GRACE_MS)
            val notAfter = Date(now.time + VALIDITY_MS)
            val serial = BigInteger(64, SecureRandom()).abs().max(BigInteger.ONE)

            val dn = derSequence(
                derSet(
                    derSequence(
                        derOid(intArrayOf(2, 5, 4, 3)), // CN
                        derUtf8String("OneStep"),
                    ),
                ),
            )
            // sha256WithRSAEncryption: 1.2.840.113549.1.1.11
            val sigAlgId = derSequence(
                derOid(intArrayOf(1, 2, 840, 113549, 1, 1, 11)),
                byteArrayOf(0x05, 0x00), // NULL
            )
            val validity = derSequence(
                derTime(notBefore),
                derTime(notAfter),
            )
            val tbsCertificate = derSequence(
                derExplicitTag(0, derInteger(BigInteger.valueOf(2))), // v3
                derInteger(serial),
                sigAlgId,
                dn, // issuer
                validity,
                dn, // subject
                keyPair.public.encoded, // SubjectPublicKeyInfo (already DER)
            )

            val signer = Signature.getInstance("SHA256withRSA")
            signer.initSign(keyPair.private)
            signer.update(tbsCertificate)
            val sigBytes = signer.sign()

            val certDer = derSequence(
                tbsCertificate,
                sigAlgId,
                derBitString(sigBytes),
            )
            val cert = CertificateFactory.getInstance("X.509")
                .generateCertificate(ByteArrayInputStream(certDer))
            return AdbIdentity(privateKey = keyPair.private, certificate = cert)
        }

        private fun derSequence(vararg items: ByteArray): ByteArray = derTag(0x30, concat(*items))
        private fun derSet(vararg items: ByteArray): ByteArray = derTag(0x31, concat(*items))
        private fun derExplicitTag(tagNumber: Int, content: ByteArray): ByteArray =
            derTag(0xA0 or tagNumber, content)

        private fun derInteger(value: BigInteger): ByteArray = derTag(0x02, value.toByteArray())

        private fun derBitString(bytes: ByteArray): ByteArray {
            val content = ByteArray(bytes.size + 1)
            content[0] = 0x00
            System.arraycopy(bytes, 0, content, 1, bytes.size)
            return derTag(0x03, content)
        }

        private fun derUtf8String(text: String): ByteArray =
            derTag(0x0C, text.toByteArray(StandardCharsets.UTF_8))

        private fun derTime(date: Date): ByteArray {
            val cal = java.util.Calendar.getInstance(TimeZone.getTimeZone("UTC"), Locale.US).apply {
                time = date
            }
            return if (cal.get(java.util.Calendar.YEAR) >= 2050) {
                val fmt = SimpleDateFormat("yyyyMMddHHmmss'Z'", Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("UTC")
                }
                derTag(0x18, fmt.format(date).toByteArray(StandardCharsets.US_ASCII))
            } else {
                val fmt = SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("UTC")
                }
                derTag(0x17, fmt.format(date).toByteArray(StandardCharsets.US_ASCII))
            }
        }

        private fun derOid(arcs: IntArray): ByteArray {
            val out = ByteArrayOutputStream()
            out.write(arcs[0] * 40 + arcs[1])
            for (i in 2 until arcs.size) {
                var v = arcs[i]
                if (v == 0) {
                    out.write(0)
                    continue
                }
                val stack = IntArray(5)
                var len = 0
                while (v > 0) {
                    stack[len++] = v and 0x7F
                    v = v ushr 7
                }
                for (j in len - 1 downTo 0) {
                    val b = if (j > 0) stack[j] or 0x80 else stack[j]
                    out.write(b)
                }
            }
            return derTag(0x06, out.toByteArray())
        }

        private fun derTag(tag: Int, content: ByteArray): ByteArray {
            val out = ByteArrayOutputStream()
            out.write(tag)
            val len = content.size
            when {
                len < 128 -> out.write(len)
                len <= 0xFF -> {
                    out.write(0x81)
                    out.write(len)
                }
                len <= 0xFFFF -> {
                    out.write(0x82)
                    out.write((len ushr 8) and 0xFF)
                    out.write(len and 0xFF)
                }
                else -> {
                    out.write(0x83)
                    out.write((len ushr 16) and 0xFF)
                    out.write((len ushr 8) and 0xFF)
                    out.write(len and 0xFF)
                }
            }
            out.write(content)
            return out.toByteArray()
        }

        private fun concat(vararg arrays: ByteArray): ByteArray {
            val out = ByteArrayOutputStream()
            for (a in arrays) out.write(a)
            return out.toByteArray()
        }
    }
}
