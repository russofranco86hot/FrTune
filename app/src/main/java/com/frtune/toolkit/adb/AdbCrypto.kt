package com.frtune.toolkit.adb

import com.frtune.toolkit.App
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.BasicConstraints
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.asn1.x509.KeyUsage
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509ExtensionUtils
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.io.File
import java.math.BigInteger
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey
import java.util.Base64
import java.util.Date

/**
 * Clave RSA-2048 propia de FrTune que hace de «adbkey», con su certificado X509 autofirmado para
 * el TLS del emparejamiento (réplica de adb/crypto/x509_generator.cpp) y la clave pública en
 * formato adbkey.pub que se envía al dispositivo. La clave persiste para que el dispositivo siga
 * confiando en FrTune tras emparejar.
 */
object AdbCrypto {
    private const val PASS = "frtune"
    private val rnd = SecureRandom()
    private val file get() = File(App.ctx.filesDir, "adb-key.p12")

    @Volatile private var kp: KeyPair? = null
    @Volatile private var cert: X509Certificate? = null

    @Synchronized private fun ensure() {
        if (kp != null) return
        if (file.exists()) runCatching {
            val ks = KeyStore.getInstance("PKCS12"); file.inputStream().use { ks.load(it, PASS.toCharArray()) }
            val k = ks.getKey("adb", PASS.toCharArray()) as PrivateKey
            val c = ks.getCertificate("adb") as X509Certificate
            kp = KeyPair(c.publicKey, k); cert = c
        }
        if (kp == null) generate()
    }

    private fun generate() {
        val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048, rnd) }.generateKeyPair()
        val name = X500Name("C=US,O=Android,CN=Adb")  // igual que AOSP
        val now = System.currentTimeMillis()
        val builder = JcaX509v3CertificateBuilder(
            name, BigInteger.ONE, Date(now), Date(now + 3650L * 24 * 3600 * 1000), name, pair.public)
            .addExtension(Extension.basicConstraints, true, BasicConstraints(true))
            .addExtension(Extension.keyUsage, true, KeyUsage(KeyUsage.keyCertSign or KeyUsage.cRLSign or KeyUsage.digitalSignature))
            .addExtension(Extension.subjectKeyIdentifier, false, JcaX509ExtensionUtils().createSubjectKeyIdentifier(pair.public))
        val c = JcaX509CertificateConverter().getCertificate(
            builder.build(JcaContentSignerBuilder("SHA256WithRSA").build(pair.private)))
        val ks = KeyStore.getInstance("PKCS12"); ks.load(null, null)
        ks.setKeyEntry("adb", pair.private, PASS.toCharArray(), arrayOf(c))
        file.outputStream().use { ks.store(it, PASS.toCharArray()) }
        kp = pair; cert = c
    }

    fun keyPair(): KeyPair { ensure(); return kp!! }
    fun certificate(): X509Certificate { ensure(); return cert!! }

    /** Clave pública en formato adbkey.pub: base64(androidpubkey) + " nombre". */
    fun publicKeyString(): String {
        ensure()
        val pub = kp!!.public as RSAPublicKey
        val enc = AndroidPubkey.encode(pub.modulus, pub.publicExponent)
        return Base64.getEncoder().encodeToString(enc) + " frtune@android"
    }
}
