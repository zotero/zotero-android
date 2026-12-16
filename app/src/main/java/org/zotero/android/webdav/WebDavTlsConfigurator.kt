package org.zotero.android.webdav

import okhttp3.Interceptor
import okhttp3.OkHttpClient
import org.conscrypt.Conscrypt
import timber.log.Timber
import java.security.KeyStore
import javax.inject.Inject
import javax.inject.Singleton
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * Makes WebDAV connections offer the hybrid post-quantum key exchange group X25519MLKEM768.
 *
 * The TLS stack that ships with Android doesn't offer this group, and on Android 9 and older
 * it doesn't support TLS 1.3 at all, so a WebDAV server that requires X25519MLKEM768 rejects
 * the handshake. WebDAV connections therefore use the Conscrypt version bundled with the app.
 * It is used only for the sockets created here and is not installed as a security provider,
 * so the rest of the app keeps using the platform's TLS stack.
 *
 * Certificates are still checked by the platform's trust manager, which means that the app's
 * network security config and user-installed certificate authorities continue to apply.
 *
 * Must be a singleton: the SSL context holds the TLS session cache, and WebDavController
 * creates a new OkHttpClient for every request.
 */
@Singleton
class WebDavTlsConfigurator @Inject constructor() {

    private class TlsConfig(
        val socketFactory: SSLSocketFactory,
        val trustManager: X509TrustManager,
    )

    private val tlsConfig: TlsConfig? by lazy { createTlsConfig() }

    private val keyExchangeLoggingInterceptor = Interceptor { chain ->
        val socket = chain.connection()?.socket()
        if (socket is SSLSocket && Conscrypt.isConscrypt(socket)) {
            Timber.d("WebDavTlsConfigurator: key exchange group ${Conscrypt.getGroupName(socket)}")
        }
        chain.proceed(chain.request())
    }

    /**
     * Falls back to the platform's TLS stack if the bundled Conscrypt can't be used on this
     * device, so that WebDAV keeps working the way it did before.
     */
    fun configure(builder: OkHttpClient.Builder): OkHttpClient.Builder {
        val config = tlsConfig ?: return builder
        return builder
            .sslSocketFactory(config.socketFactory, config.trustManager)
            .addNetworkInterceptor(keyExchangeLoggingInterceptor)
    }

    private fun createTlsConfig(): TlsConfig? {
        return try {
            if (!Conscrypt.isAvailable()) {
                Timber.w("WebDavTlsConfigurator: bundled Conscrypt is not available, using platform TLS")
                return null
            }
            val trustManager = platformTrustManager()
            val sslContext = SSLContext.getInstance("TLS", Conscrypt.newProvider())
            sslContext.init(null, arrayOf(trustManager), null)
            //OkHttp recognizes Conscrypt sockets by their class, so the factory must not be wrapped.
            val socketFactory = sslContext.socketFactory
            Conscrypt.setNamedGroups(socketFactory, namedGroups)
            TlsConfig(socketFactory = socketFactory, trustManager = trustManager)
        } catch (e: Exception) {
            Timber.e(e, "WebDavTlsConfigurator: unable to set up bundled Conscrypt, using platform TLS")
            null
        } catch (e: LinkageError) {
            Timber.e(e, "WebDavTlsConfigurator: unable to load bundled Conscrypt, using platform TLS")
            null
        }
    }

    private fun platformTrustManager(): X509TrustManager {
        val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        factory.init(null as KeyStore?)
        return factory.trustManagers.filterIsInstance<X509TrustManager>().single()
    }

    companion object {
        //In order of preference. The classical groups are the ones the platform offers, so
        //servers without post-quantum support negotiate the same group as before.
        //Conscrypt silently ignores names it doesn't know.
        private val namedGroups = arrayOf("X25519MLKEM768", "X25519", "P-256", "P-384")
    }
}
