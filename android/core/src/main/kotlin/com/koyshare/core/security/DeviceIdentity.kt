package com.koyshare.core.security

import com.koyshare.core.protocol.KspConstants
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Persistent ECDSA P-256 identity with a pure-Kotlin ASN.1 DER self-signed X.509 v3 cert builder.
 * Zero dependency on sun.security.* (unavailable on Android ART) or BouncyCastle.
 */
class DeviceIdentity(
    val privateKey: PrivateKey,
    val certificate: X509Certificate,
    val certDer: ByteArray,
    val fingerprint: String,
) {
    val shortFingerprint: String get() = fingerprint.take(16)
    val certDerBase64: String get() = Base64.getEncoder().encodeToString(certDer)

    fun signClientAuth(serverCertDer: ByteArray, clientNonce: ByteArray): String {
        val digest = computeAuthDigest(serverCertDer, clientNonce)
        val sig = Signature.getInstance("SHA256withECDSA").apply {
            initSign(privateKey)
            update(digest)
        }.sign()
        return Base64.getEncoder().encodeToString(sig)
    }

    companion object {
        fun computeFingerprint(certDer: ByteArray): String {
            val md = MessageDigest.getInstance("SHA-256").digest(certDer)
            return md.joinToString("") { "%02x".format(it) }
        }

        fun computeAuthDigest(serverCertDer: ByteArray, clientNonce: ByteArray): ByteArray {
            val md = MessageDigest.getInstance("SHA-256")
            md.update(serverCertDer)
            md.update(clientNonce)
            md.update(KspConstants.AUTH_CONTEXT_LABEL.toByteArray(Charsets.UTF_8))
            return md.digest()
        }

        fun generateNonce(length: Int = 32): ByteArray =
            ByteArray(length).also { SecureRandom().nextBytes(it) }

        fun verifyClientAuth(
            serverCertDer: ByteArray,
            clientCertDerB64: String,
            clientNonceHex: String,
            authSignatureB64: String,
            claimedFingerprint: String,
        ): String {
            val clientCertDer = Base64.getDecoder().decode(clientCertDerB64)
            val clientNonce = hexToBytes(clientNonceHex)
            val sigBytes = Base64.getDecoder().decode(authSignatureB64)
            if (clientNonce.size < 16) {
                throw SecurityException("Client auth nonce too short")
            }
            val actualFp = computeFingerprint(clientCertDer)
            if (actualFp != claimedFingerprint.lowercase()) {
                throw SecurityException("Client fingerprint mismatch")
            }
            val cf = CertificateFactory.getInstance("X.509")
            val cert = cf.generateCertificate(ByteArrayInputStream(clientCertDer)) as X509Certificate
            if (cert.publicKey !is ECPublicKey) {
                throw SecurityException("Client certificate must use ECDSA P-256")
            }
            val digest = computeAuthDigest(serverCertDer, clientNonce)
            val valid = Signature.getInstance("SHA256withECDSA").apply {
                initVerify(cert.publicKey)
                update(digest)
            }.verify(sigBytes)
            if (!valid) {
                throw SecurityException("Invalid client mutual-auth signature")
            }
            return actualFp
        }

        fun loadOrCreate(identityDir: File, deviceId: String): DeviceIdentity {
            identityDir.mkdirs()
            val keyFile = File(identityDir, "device_key.der")
            val certFile = File(identityDir, "device_cert.der")
            if (keyFile.exists() && certFile.exists()) {
                try {
                    val keyBytes = keyFile.readBytes()
                    val certBytes = certFile.readBytes()
                    val kf = KeyFactory.getInstance("EC")
                    val priv = kf.generatePrivate(PKCS8EncodedKeySpec(keyBytes))
                    val cf = CertificateFactory.getInstance("X.509")
                    val cert = cf.generateCertificate(ByteArrayInputStream(certBytes)) as X509Certificate
                    return DeviceIdentity(priv, cert, certBytes, computeFingerprint(certBytes))
                } catch (_: Exception) {
                    // Regenerate if corrupt
                }
            }
            val identity = generate(deviceId)
            keyFile.writeBytes(identity.privateKey.encoded)
            certFile.writeBytes(identity.certDer)
            return identity
        }

        fun generate(deviceId: String): DeviceIdentity {
            val kpg = KeyPairGenerator.getInstance("EC")
            kpg.initialize(ECGenParameterSpec("secp256r1"), SecureRandom())
            val kp = kpg.generateKeyPair()
            val cn = "KOY-${deviceId.take(16)}"
            val certDer = SelfSignedX509Builder.build(kp, cn, "KOY SHARE", validityDays = 3650)
            val cf = CertificateFactory.getInstance("X.509")
            val cert = cf.generateCertificate(ByteArrayInputStream(certDer)) as X509Certificate
            return DeviceIdentity(kp.private, cert, certDer, computeFingerprint(certDer))
        }

        fun hexToBytes(hex: String): ByteArray {
            val clean = hex.trim()
            require(clean.length % 2 == 0) { "Odd hex length" }
            return ByteArray(clean.length / 2) { i ->
                clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
            }
        }
    }
}

/**
 * Minimal RFC 5280 ASN.1 DER encoder for self-signed X.509 v3 certificates using SHA256withECDSA.
 */
internal object SelfSignedX509Builder {
    // OIDs in raw DER content bytes
    private val OID_ECDSA_WITH_SHA256 = intArrayOf(1, 2, 840, 10045, 4, 3, 2)
    private val OID_ORG_NAME = intArrayOf(2, 5, 4, 10)
    private val OID_COMMON_NAME = intArrayOf(2, 5, 4, 3)
    private val OID_BASIC_CONSTRAINTS = intArrayOf(2, 5, 29, 19)
    private val OID_KEY_USAGE = intArrayOf(2, 5, 29, 15)

    fun build(kp: KeyPair, commonName: String, orgName: String, validityDays: Int): ByteArray {
        val serial = BigInteger(128, SecureRandom()).abs().let {
            if (it == BigInteger.ZERO) BigInteger.ONE else it
        }
        val nowMs = System.currentTimeMillis()
        val notBefore = Date(nowMs - 86_400_000L)
        val notAfter = Date(nowMs + validityDays.toLong() * 86_400_000L)

        val sigAlg = derSequence(derOid(OID_ECDSA_WITH_SHA256))
        val name = derSequence(
            derSet(derSequence(derOid(OID_ORG_NAME), derUtf8String(orgName))),
            derSet(derSequence(derOid(OID_COMMON_NAME), derUtf8String(commonName))),
        )
        val validity = derSequence(derTime(notBefore), derTime(notAfter))
        val spki = kp.public.encoded // Already DER SubjectPublicKeyInfo

        val basicConstraintsExt = derSequence(
            derOid(OID_BASIC_CONSTRAINTS),
            derBoolean(true),
            derOctetString(derSequence()), // CA=FALSE default
        )
        // KeyUsage: digitalSignature (bit 0) + keyAgreement (bit 4) => 0b10001000 = 0x88, unused=3
        val keyUsageExt = derSequence(
            derOid(OID_KEY_USAGE),
            derBoolean(true),
            derOctetString(derBitString(byteArrayOf(0x88.toByte()), unusedBits = 3)),
        )
        val extensions = derExplicit(3, derSequence(basicConstraintsExt, keyUsageExt))

        val tbs = derSequence(
            derExplicit(0, derInteger(BigInteger.valueOf(2))), // v3 = 2
            derInteger(serial),
            sigAlg,
            name,
            validity,
            name,
            spki,
            extensions,
        )

        val signature = Signature.getInstance("SHA256withECDSA").apply {
            initSign(kp.private)
            update(tbs)
        }.sign()

        return derSequence(
            tbs,
            sigAlg,
            derBitString(signature, unusedBits = 0),
        )
    }

    private fun tlv(tag: Int, content: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(tag)
        writeLength(out, content.size)
        out.write(content)
        return out.toByteArray()
    }

    private fun writeLength(out: ByteArrayOutputStream, len: Int) {
        if (len < 0x80) {
            out.write(len)
        } else {
            val bytes = BigInteger.valueOf(len.toLong()).toByteArray().let {
                if (it.size > 1 && it[0] == 0.toByte()) it.copyOfRange(1, it.size) else it
            }
            out.write(0x80 or bytes.size)
            out.write(bytes)
        }
    }

    private fun concat(parts: Array<out ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        parts.forEach { out.write(it) }
        return out.toByteArray()
    }

    private fun derSequence(vararg parts: ByteArray) = tlv(0x30, concat(parts))
    private fun derSet(vararg parts: ByteArray) = tlv(0x31, concat(parts))
    private fun derExplicit(tagNum: Int, content: ByteArray) = tlv(0xA0 or tagNum, content)
    private fun derInteger(value: BigInteger) = tlv(0x02, value.toByteArray())
    private fun derBoolean(value: Boolean) = tlv(0x01, byteArrayOf(if (value) 0xFF.toByte() else 0x00))
    private fun derOctetString(bytes: ByteArray) = tlv(0x04, bytes)
    private fun derUtf8String(text: String) = tlv(0x0C, text.toByteArray(Charsets.UTF_8))

    private fun derBitString(bytes: ByteArray, unusedBits: Int): ByteArray {
        val out = ByteArray(bytes.size + 1)
        out[0] = unusedBits.toByte()
        System.arraycopy(bytes, 0, out, 1, bytes.size)
        return tlv(0x03, out)
    }

    private fun derOid(arcs: IntArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(arcs[0] * 40 + arcs[1])
        for (i in 2 until arcs.size) {
            var v = arcs[i]
            val stack = ByteArrayOutputStream()
            val bytes = mutableListOf<Int>()
            bytes.add(v and 0x7F)
            v = v ushr 7
            while (v > 0) {
                bytes.add((v and 0x7F) or 0x80)
                v = v ushr 7
            }
            for (b in bytes.reversed()) out.write(b)
        }
        return tlv(0x06, out.toByteArray())
    }

    private fun derTime(date: Date): ByteArray {
        val fmt = SimpleDateFormat("yyyyMMddHHmmss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        return tlv(0x18, fmt.format(date).toByteArray(Charsets.US_ASCII)) // GeneralizedTime
    }
}
