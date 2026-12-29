package com.frtune.toolkit.pdf

import com.frtune.toolkit.App
import com.tom_roush.pdfbox.pdmodel.interactive.digitalsignature.PDSignature
import com.tom_roush.pdfbox.pdmodel.interactive.digitalsignature.SignatureInterface
import org.bouncycastle.asn1.x500.X500NameBuilder
import org.bouncycastle.asn1.x500.style.BCStyle
import org.bouncycastle.cert.jcajce.JcaCertStore
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.cms.CMSProcessableByteArray
import org.bouncycastle.cms.CMSSignedDataGenerator
import org.bouncycastle.cms.jcajce.JcaSignerInfoGeneratorBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import org.bouncycastle.operator.jcajce.JcaDigestCalculatorProviderBuilder
import java.io.File
import java.io.InputStream
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.Calendar
import java.util.Date

/** Firma digital criptográfica (PKCS#7 separada), verificable en cualquier lector de PDF. */
object Signer {
    class Identity(val key: PrivateKey, val chain: List<X509Certificate>) { val name: String get() = chain[0].subjectX500Principal.name.substringAfter("CN=").substringBefore(',') }

    fun fromP12(s: InputStream, pwd: String): Identity {
        val ks = KeyStore.getInstance("PKCS12")
        try { s.use { ks.load(it, pwd.toCharArray()) } } catch (e: Exception) { throw IllegalArgumentException("Certificado o contraseña incorrectos") }
        val a = ks.aliases().asSequence().firstOrNull { ks.isKeyEntry(it) } ?: throw IllegalArgumentException("El archivo no contiene una clave privada")
        return Identity(ks.getKey(a, pwd.toCharArray()) as PrivateKey, ks.getCertificateChain(a).map { it as X509Certificate })
    }

    fun create(name: String): Identity {
        val kp = KeyPairGenerator.getInstance("RSA").apply { initialize(3072) }.generateKeyPair()
        val dn = X500NameBuilder(BCStyle.INSTANCE).addRDN(BCStyle.CN, name).build()
        val now = System.currentTimeMillis()
        val b = JcaX509v3CertificateBuilder(dn, BigInteger(96, SecureRandom()), Date(now - 86_400_000), Date(now + 10L * 365 * 86_400_000), dn, kp.public)
        val cert = JcaX509CertificateConverter().getCertificate(b.build(JcaContentSignerBuilder("SHA256withRSA").build(kp.private)))
        return Identity(kp.private, listOf(cert))
    }

    // Identidad propia, guardada en el almacenamiento privado de la app
    private val file get() = File(App.ctx.filesDir, "identity.p12")
    private val pwd: CharArray get() = (App.prefs.getString("sign.k", null) ?: BigInteger(160, SecureRandom()).toString(36).also { App.prefs.edit().putString("sign.k", it).commit() }).toCharArray()
    fun saved(): Identity? = if (file.exists()) runCatching { fromP12(file.inputStream(), String(pwd)) }.getOrNull() else null
    fun save(i: Identity) { val ks = KeyStore.getInstance("PKCS12"); ks.load(null, null); val p = pwd; ks.setKeyEntry("frtune", i.key, p, i.chain.toTypedArray()); file.outputStream().use { ks.store(it, p) } }

    fun sign(src: File, dst: File, id: Identity, reason: String) {
        PdfOps.load(src).use { d ->
            val sig = PDSignature().apply {
                setFilter(PDSignature.FILTER_ADOBE_PPKLITE); setSubFilter(PDSignature.SUBFILTER_ADBE_PKCS7_DETACHED)
                name = id.name; if (reason.isNotBlank()) this.reason = reason; signDate = Calendar.getInstance()
            }
            d.addSignature(sig, SignatureInterface { content -> cms(content.readBytes(), id) })
            dst.outputStream().use { d.saveIncremental(it) }
        }
    }

    private fun cms(data: ByteArray, id: Identity): ByteArray {
        val alg = if (id.key.algorithm == "EC") "SHA256withECDSA" else "SHA256withRSA"
        val g = CMSSignedDataGenerator()
        g.addSignerInfoGenerator(JcaSignerInfoGeneratorBuilder(JcaDigestCalculatorProviderBuilder().build()).build(JcaContentSignerBuilder(alg).build(id.key), id.chain[0]))
        g.addCertificates(JcaCertStore(id.chain))
        return g.generate(CMSProcessableByteArray(data), false).encoded
    }
}
