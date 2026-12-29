package com.frtune.toolkit.net

import android.content.Intent
import android.security.KeyChain
import com.frtune.toolkit.App
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.BasicConstraints
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.asn1.x509.GeneralName
import org.bouncycastle.asn1.x509.GeneralNames
import org.bouncycastle.asn1.x509.KeyPurposeId
import org.bouncycastle.asn1.x509.KeyUsage
import org.bouncycastle.asn1.x509.ExtendedKeyUsage
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509CertificateHolder
import org.bouncycastle.cert.jcajce.JcaX509ExtensionUtils
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.io.File
import java.math.BigInteger
import java.net.InetAddress
import java.net.Socket
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.Principal
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.Date
import javax.net.ssl.ExtendedSSLSession
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509ExtendedKeyManager

/**
 * Autoridad de certificación propia de FrTune y las hojas por dominio que firma al vuelo, para
 * poder descifrar el HTTPS que pase por el proxy MITM. La hoja solo la acepta una app si confía
 * en esta CA (instalada por el usuario; en apps con *pinning* hace falta desanclar).
 */
object MitmCerts {
    private const val PASS = "frtune"
    private val caFile get() = File(App.ctx.filesDir, "mitm-ca.p12")
    private val rnd = SecureRandom()

    @Volatile private var caCert: X509Certificate? = null
    @Volatile private var caKey: PrivateKey? = null
    private val leafKey: KeyPair by lazy { genKey() }
    private val leaves = object : LinkedHashMap<String, Pair<X509Certificate, PrivateKey>>(64, .75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, Pair<X509Certificate, PrivateKey>>) = size > 400
    }

    val caThumbprint: String get() { ensureCa(); return caCert!!.let { java.security.MessageDigest.getInstance("SHA-256").digest(it.encoded).joinToString("") { b -> "%02X".format(b) } } }

    private fun genKey() = KeyPairGenerator.getInstance("RSA").apply { initialize(2048, rnd) }.generateKeyPair()

    @Synchronized private fun ensureCa() {
        if (caCert != null) return
        if (caFile.exists()) runCatching {
            val ks = KeyStore.getInstance("PKCS12"); caFile.inputStream().use { ks.load(it, PASS.toCharArray()) }
            caKey = ks.getKey("ca", PASS.toCharArray()) as PrivateKey
            caCert = ks.getCertificate("ca") as X509Certificate
        }
        if (caCert == null) generateCa()
    }

    private fun generateCa() {
        val kp = genKey()
        val name = X500Name("CN=FrTune Root CA,O=FrTune,OU=Interceptación HTTPS")
        val now = System.currentTimeMillis()
        val ext = JcaX509ExtensionUtils()
        val builder = JcaX509v3CertificateBuilder(name, BigInteger.valueOf(now), Date(now - 86_400_000L), Date(now + 3650L * 86_400_000L), name, kp.public)
            .addExtension(Extension.basicConstraints, true, BasicConstraints(true))
            .addExtension(Extension.keyUsage, true, KeyUsage(KeyUsage.keyCertSign or KeyUsage.cRLSign or KeyUsage.digitalSignature))
            .addExtension(Extension.subjectKeyIdentifier, false, ext.createSubjectKeyIdentifier(kp.public))
        val signer = JcaContentSignerBuilder("SHA256WithRSA").build(kp.private)
        val cert = JcaX509CertificateConverter().getCertificate(builder.build(signer))
        val ks = KeyStore.getInstance("PKCS12"); ks.load(null, null)
        ks.setKeyEntry("ca", kp.private, PASS.toCharArray(), arrayOf(cert))
        caFile.outputStream().use { ks.store(it, PASS.toCharArray()) }
        caCert = cert; caKey = kp.private
    }

    private fun leafFor(host: String): Pair<X509Certificate, PrivateKey> {
        ensureCa()
        synchronized(leaves) { leaves[host]?.let { return it } }
        val now = System.currentTimeMillis()
        val subject = X500Name("CN=$host,O=FrTune")
        val ext = JcaX509ExtensionUtils()
        val isIp = host.matches(Regex("""^(\d{1,3}\.){3}\d{1,3}$""")) || host.contains(':')
        val san = GeneralNames(GeneralName(if (isIp) GeneralName.iPAddress else GeneralName.dNSName, host))
        val builder = JcaX509v3CertificateBuilder(
            JcaX509CertificateHolder(caCert!!).subject, BigInteger.valueOf((now + host.hashCode().toLong()) and 0x7FFFFFFFFFFFFFFL),
            Date(now - 86_400_000L), Date(now + 825L * 86_400_000L), subject, leafKey.public,
        )
            .addExtension(Extension.basicConstraints, false, BasicConstraints(false))
            .addExtension(Extension.keyUsage, true, KeyUsage(KeyUsage.digitalSignature or KeyUsage.keyEncipherment))
            .addExtension(Extension.extendedKeyUsage, false, ExtendedKeyUsage(KeyPurposeId.id_kp_serverAuth))
            .addExtension(Extension.subjectAlternativeName, false, san)
            .addExtension(Extension.subjectKeyIdentifier, false, ext.createSubjectKeyIdentifier(leafKey.public))
            .addExtension(Extension.authorityKeyIdentifier, false, ext.createAuthorityKeyIdentifier(caCert!!.publicKey))
        val signer = JcaContentSignerBuilder("SHA256WithRSA").build(caKey)
        val cert = JcaX509CertificateConverter().getCertificate(builder.build(signer))
        val pair = cert to leafKey.private
        synchronized(leaves) { leaves[host] = pair }
        return pair
    }

    /** Si el ClientHello no trae SNI, el proxy deja aquí el host de destino como respaldo. */
    val fallbackHost = ThreadLocal<String?>()

    private fun hostFromSession(session: Any?): String? = runCatching {
        val names = (session as? ExtendedSSLSession)?.requestedServerNames ?: return null
        names.filterIsInstance<SNIHostName>().firstOrNull()?.asciiName
    }.getOrNull()

    // Nuestra clave es RSA: solo servimos para tipos RSA.
    private fun rsa(keyType: String?) = keyType == null || keyType.uppercase().contains("RSA")

    private val keyManager = object : X509ExtendedKeyManager() {
        private fun pick(session: Any?) = hostFromSession(session) ?: fallbackHost.get() ?: "localhost"
        override fun chooseEngineServerAlias(keyType: String?, issuers: Array<out Principal>?, engine: SSLEngine?) = if (rsa(keyType)) pick(engine?.handshakeSession) else null
        override fun chooseServerAlias(keyType: String?, issuers: Array<out Principal>?, socket: Socket?) = if (rsa(keyType)) pick((socket as? SSLSocket)?.handshakeSession) else null
        override fun getCertificateChain(alias: String?): Array<X509Certificate> { val (leaf, _) = leafFor(alias ?: "localhost"); return arrayOf(leaf, caCert!!) }
        override fun getPrivateKey(alias: String?): PrivateKey = leafFor(alias ?: "localhost").second
        override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?): Array<String> = arrayOf("frtune")
        override fun chooseClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?): String? = null
        override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? = null
    }

    /** Contexto TLS en modo servidor que presenta a la app la hoja del dominio pedido. */
    fun serverContext(): SSLContext = SSLContext.getInstance("TLS").apply { init(arrayOf(keyManager), null, rnd) }

    /** Intent para que el usuario instale la CA como certificado de confianza. */
    fun installIntent(): Intent { ensureCa(); return KeyChain.createInstallIntent().apply { putExtra(KeyChain.EXTRA_CERTIFICATE, caCert!!.encoded); putExtra(KeyChain.EXTRA_NAME, "FrTune Root CA") } }

    /** Certificado de la CA (para instalarla o para confiar en ella en pruebas). */
    fun caX509(): X509Certificate { ensureCa(); return caCert!! }

    /** Exporta la CA en PEM para instalarla a mano o compartirla. */
    fun writePem(file: File) { ensureCa(); file.writeText("-----BEGIN CERTIFICATE-----\n" + android.util.Base64.encodeToString(caCert!!.encoded, android.util.Base64.DEFAULT) + "-----END CERTIFICATE-----\n") }
}
