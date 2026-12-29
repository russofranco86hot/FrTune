package com.frtune.toolkit

import com.frtune.toolkit.net.Conn
import com.frtune.toolkit.net.MitmCerts
import com.frtune.toolkit.net.MitmProxy
import com.frtune.toolkit.net.PROTO_TCP
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.math.BigInteger
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.Date
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory

/** Comprueba el descifrado completo: cliente ↔ proxy MITM ↔ servidor TLS real, con el texto en claro. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MitmTest {

    private val BODY = "hola-descifrado"

    @Test fun decryptsHttpsBothWays() {
        // 1) Servidor TLS "real" de prueba, con su propio certificado autofirmado.
        val (upCtx, upCert) = selfSigned("localhost")
        val upstream = upCtx.serverSocketFactory.createServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")) as SSLServerSocket
        val upPort = upstream.localPort
        val srvErr = StringBuilder()
        val server = Thread {
            try {
                val s = upstream.accept() as SSLSocket
                val req = s.inputStream.readRequest(); srvErr.append("req=[$req] ")
                val resp = "HTTP/1.1 200 OK\r\nContent-Length: ${BODY.length}\r\n\r\n$BODY"
                s.outputStream.write(resp.toByteArray()); s.outputStream.flush()
                Thread.sleep(200); s.close()
            } catch (e: Exception) { srvErr.append("ERR=${e}") }
        }.apply { isDaemon = true; start() }

        // 2) El proxy confía en el servidor de prueba (en producción usa la confianza del sistema).
        val proxy = MitmProxy(protect = { true }, upstreamFactory = trusting(upCert).socketFactory as javax.net.ssl.SSLSocketFactory)
        val proxyPort = proxy.start()

        // 3) El cliente (la "app") confía en la CA de FrTune e inicia TLS a través del proxy.
        val conn = Conn(1, PROTO_TCP, "10.0.0.2", 44321, "127.0.0.1", upPort, 1000, System.currentTimeMillis())
        val plain = Socket("127.0.0.1", proxyPort)
        proxy.register(plain.localPort, "localhost", "127.0.0.1", upPort, conn)

        val clientCtx = trusting(MitmCerts.caX509())
        val tls = clientCtx.socketFactory.createSocket(plain, "localhost", upPort, true) as SSLSocket
        tls.sslParameters = tls.sslParameters.apply { serverNames = listOf(SNIHostName("localhost")) }
        try { tls.startHandshake() } catch (e: Exception) { Thread.sleep(200); throw AssertionError("handshake app↔proxy falló. conn.info=${conn.info}", e) }
        tls.outputStream.write("GET /secreto HTTP/1.1\r\nHost: localhost\r\n\r\n".toByteArray()); tls.outputStream.flush()
        val response = tls.inputStream.readResponse()
        tls.close()

        // El cliente recibe el cuerpo real: el proxy habló con el servidor de verdad.
        Thread.sleep(200)
        assertTrue("respuesta=[$response] conn.info=${conn.info} srv=$srvErr", response.contains(BODY))
        // Y FrTune guardó el texto en claro en ambos sentidos para mostrarlo.
        Thread.sleep(300)
        val sent = String(conn.stream(true)); val recv = String(conn.stream(false))
        assertTrue("enviado: $sent", sent.contains("GET /secreto") && sent.contains("Host: localhost"))
        assertTrue("recibido: $recv", recv.contains("200 OK") && recv.contains(BODY))
        proxy.stop(); upstream.close()
    }

    private fun java.io.InputStream.readRequest(): String {
        val b = ByteArray(4096); val n = read(b); return if (n < 0) "" else String(b, 0, n)
    }
    private fun java.io.InputStream.readResponse(): String {
        val out = StringBuilder(); val b = ByteArray(4096)
        while (true) { val n = read(b); if (n < 0) break; out.append(String(b, 0, n)); if (out.contains(BODY)) break }
        return out.toString()
    }

    private fun selfSigned(cn: String): Pair<SSLContext, X509Certificate> {
        val kp = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val name = org.bouncycastle.asn1.x500.X500Name("CN=$cn")
        val now = System.currentTimeMillis()
        val san = org.bouncycastle.asn1.x509.GeneralNames(org.bouncycastle.asn1.x509.GeneralName(org.bouncycastle.asn1.x509.GeneralName.dNSName, cn))
        val b = JcaX509v3CertificateBuilder(name, BigInteger.ONE, Date(now - 86_400_000L), Date(now + 86_400_000L), name, kp.public)
            .addExtension(org.bouncycastle.asn1.x509.Extension.subjectAlternativeName, false, san)
        val cert = JcaX509CertificateConverter().getCertificate(b.build(JcaContentSignerBuilder("SHA256WithRSA").build(kp.private)))
        val ks = KeyStore.getInstance("PKCS12"); ks.load(null, null); ks.setKeyEntry("k", kp.private, "x".toCharArray(), arrayOf(cert))
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()); kmf.init(ks, "x".toCharArray())
        return SSLContext.getInstance("TLS").apply { init(kmf.keyManagers, null, SecureRandom()) } to cert
    }

    private fun trusting(cert: X509Certificate): SSLContext {
        val ks = KeyStore.getInstance("PKCS12"); ks.load(null, null); ks.setCertificateEntry("ca", cert)
        val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()); tmf.init(ks)
        return SSLContext.getInstance("TLS").apply { init(null, tmf.trustManagers, SecureRandom()) }
    }
}
