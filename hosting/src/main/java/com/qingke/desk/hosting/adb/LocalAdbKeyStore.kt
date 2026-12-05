package com.qingke.desk.hosting.adb

import android.content.Context
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.math.BigInteger
import java.nio.charset.StandardCharsets
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import java.security.spec.PKCS8EncodedKeySpec
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * 在应用私有 `noBackupFilesDir` 中生成并持久化本机 ADB TLS 认证所需的 RSA-2048 密钥对与自签名 X.509 证书。
 *
 * 使用纯 JDK API + 轻量 ASN.1 DER 编码器生成 X.509 v3 证书，不额外引入 BouncyCastle。
 */
internal class LocalAdbKeyStore(storageDir: File) {

    constructor(context: Context) : this(context.noBackupFilesDir)

    private val keyFile = File(storageDir, "onestep_adb.pk8")
    private val certFile = File(storageDir, "onestep_adb.crt")

    data class AdbIdentity(
        val privateKey: PrivateKey,
        val certificate: Certificate,
    )

    @Synchronized
    fun getOrCreate(): AdbIdentity {
        loadExisting()?.let { return it }
        val generated = generateIdentity()
        keyFile.parentFile?.mkdirs()
        keyFile.writeBytes(generated.privateKey.encoded)
        keyFile.setReadable(false, false)
        keyFile.setReadable(true, true)
        keyFile.setWritable(false, false)
        keyFile.setWritable(true, true)
        certFile.writeBytes(generated.certificate.encoded)
        return generated
    }

    private fun loadExisting(): AdbIdentity? {
        if (!keyFile.exists() || !certFile.exists()) return null
        return runCatching {
            val keyBytes = keyFile.readBytes()
            val certBytes = certFile.readBytes()
            val keySpec = PKCS8EncodedKeySpec(keyBytes)
            val privateKey = KeyFactory.getInstance("RSA").generatePrivate(keySpec)
            val cert = CertificateFactory.getInstance("X.509")
                .generateCertificate(ByteArrayInputStream(certBytes))
            AdbIdentity(privateKey = privateKey, certificate = cert)
        }.getOrNull()
    }

    companion object {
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
