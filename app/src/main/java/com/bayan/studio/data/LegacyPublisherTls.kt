package com.bayan.studio.data

import android.content.Context
import android.os.Build
import com.bayan.studio.R
import java.net.InetAddress
import java.net.Socket
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Locale
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/** Some Android 6 and 7 devices predate the ISRG Root X1 used by the recording CDNs. */
internal object LegacyPublisherTls {
    private val publisherDomains = setOf(
        "quran.com", "quran.foundation", "quranicaudio.com", "qurancdn.com", "mp3quran.net",
        "everyayah.com", "alquran.cloud", "islamic.network", "qud.dev", "way2quran.com",
        "qurancentral.com", "tvquran.com", "surahquran.com", "tilawatalharamain.com",
    )

    internal fun isPublisherHost(host: String): Boolean {
        val name = host.lowercase(Locale.ROOT).removeSuffix(".")
        return publisherDomains.any { name == it || name.endsWith(".$it") }
    }

    fun install(context: Context) {
        if (Build.VERSION.SDK_INT >= 26) return
        val original = HttpsURLConnection.getDefaultSSLSocketFactory()
        if (original is PublisherSocketFactory) return
        HttpsURLConnection.setDefaultSSLSocketFactory(PublisherSocketFactory(original) {
            val roots = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {
                init(null as KeyStore?)
            }.trustManagers.filterIsInstance<X509TrustManager>().single().acceptedIssuers
            val isrg = context.resources.openRawResource(R.raw.isrg_root_x1).use {
                CertificateFactory.getInstance("X.509").generateCertificate(it) as X509Certificate
            }
            if (isrg in roots) original else SSLContext.getInstance("TLS").apply {
                init(null, publisherTrust(roots, isrg).trustManagers, null)
            }.socketFactory
        })
    }

    /** Use the platform's certificate-path validator with its existing anchors plus the official CA. */
    internal fun publisherTrust(roots: Array<X509Certificate>, isrg: X509Certificate): TrustManagerFactory {
        val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            roots.forEachIndexed { index, cert -> setCertificateEntry("system-$index", cert) }
            setCertificateEntry("isrg-root-x1", isrg)
        }
        return TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(store) }
    }

    // HttpsURLConnection, including Media3's DefaultHttpDataSource, asks for a socket by TLS host.
    // Select the factory again for each host/redirect. Android still performs hostname verification.
    private class PublisherSocketFactory(
        private val platform: SSLSocketFactory,
        createPublisherFactory: () -> SSLSocketFactory,
    ) : SSLSocketFactory() {
        private val publisher by lazy(createPublisherFactory)
        private fun forHost(host: String) = if (isPublisherHost(host)) publisher else platform

        override fun createSocket(socket: Socket, host: String, port: Int, autoClose: Boolean): Socket =
            forHost(host).createSocket(socket, host, port, autoClose)
        override fun createSocket(host: String, port: Int): Socket = forHost(host).createSocket(host, port)
        override fun createSocket(host: String, port: Int, local: InetAddress, localPort: Int): Socket =
            forHost(host).createSocket(host, port, local, localPort)
        override fun createSocket(): Socket = platform.createSocket()
        override fun createSocket(address: InetAddress, port: Int): Socket = platform.createSocket(address, port)
        override fun createSocket(address: InetAddress, port: Int, local: InetAddress, localPort: Int): Socket =
            platform.createSocket(address, port, local, localPort)
        override fun getDefaultCipherSuites(): Array<String> = platform.defaultCipherSuites
        override fun getSupportedCipherSuites(): Array<String> = platform.supportedCipherSuites
    }
}
