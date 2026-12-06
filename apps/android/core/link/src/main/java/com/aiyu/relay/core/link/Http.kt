package com.aiyu.relay.core.link

import android.annotation.SuppressLint
import okhttp3.OkHttpClient
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

/**
 * The desktop's TLS certificate is self-signed and made fresh at every start,
 * so there is nothing to check it against. TLS only hides the plaintext hello
 * from network observers; the end-to-end handshake with pinned keys
 * authenticates the computer (doc 06). Never use this client for anything else.
 */
@SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager")
private val acceptAnyCertificate = object : X509TrustManager {
    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {}
    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {}
    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}

@get:SuppressLint("BadHostnameVerifier")
internal val relayHttp: OkHttpClient by lazy {
    OkHttpClient.Builder()
        .sslSocketFactory(
            SSLContext.getInstance("TLS").apply { init(null, arrayOf(acceptAnyCertificate), SecureRandom()) }.socketFactory,
            acceptAnyCertificate,
        )
        .hostnameVerifier { _, _ -> true }
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.SECONDS)
        // The desktop drops a phone after 75 s of silence.
        .pingInterval(50, TimeUnit.SECONDS)
        .build()
}

internal fun hostPort(addr: String, port: Int): String {
    val h = if (':' in addr) "[$addr]" else addr
    return "$h:$port"
}
