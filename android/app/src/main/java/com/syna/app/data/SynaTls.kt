package com.syna.app.data

import android.util.Log
import java.net.InetAddress
import java.net.Socket
import java.security.Security
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import org.conscrypt.Conscrypt

/**
 * Process-wide TLS provider selection for PQ-08.
 *
 * The platform Conscrypt on the supported API levels offers only classical
 * groups (`x25519`, `secp256r1`, `secp384r1`), so every TLS 1.3 handshake with
 * the relay silently falls back to X25519. The app therefore bundles
 * `org.conscrypt:conscrypt-android`, inserts it as the top JSSE provider before
 * any TLS client exists, and requests the hybrid group
 * `X25519MLKEM768 > X25519 > P-256`.
 *
 * Certificate pinning is not touched: callers still supply their own
 * [javax.net.ssl.X509TrustManager] to OkHttp and keep the same hostname
 * verifier. Only the provider and the requested key-exchange groups change.
 * If the bundled provider cannot be loaded, the app keeps the platform
 * provider and classical fallback; that state is reported, never hidden.
 */
object SynaTls {
    private const val TAG = "SynaTls"

    /** JSSE provider name used by conscrypt-android. */
    const val PROVIDER_NAME: String = "Conscrypt"

    @Volatile
    private var installed = false

    /** True when the bundled Conscrypt is the top JSSE provider. */
    @Volatile
    var bundledProviderActive: Boolean = false
        private set

    /** Bundled Conscrypt version, or null when it is not active. */
    @Volatile
    var bundledProviderVersion: String? = null
        private set

    /**
     * Installs the bundled Conscrypt at JSSE priority 1. Safe to call more than
     * once; must run before the first `SSLContext` is created.
     */
    fun install() {
        if (installed) return
        synchronized(this) {
            if (installed) return
            installed = true
            try {
                Conscrypt.checkAvailability()
                val provider = Conscrypt.newProvider()
                // Replace a provider of the same name rather than silently
                // keeping a stale one. The platform's TLS provider is named
                // "AndroidOpenSSL", so this normally does nothing.
                Security.getProvider(PROVIDER_NAME)?.let { Security.removeProvider(it.name) }
                val position = Security.insertProviderAt(provider, 1)
                bundledProviderActive = position == 1
                bundledProviderVersion = versionString()
                if (bundledProviderActive) {
                    Log.i(
                        TAG,
                        "Bundled Conscrypt $bundledProviderVersion installed as top JSSE provider; " +
                            "key-exchange offer ${PqTlsGroups.ORDER.joinToString(" > ")}",
                    )
                } else {
                    Log.w(
                        TAG,
                        "Bundled Conscrypt could not take JSSE priority 1 (position=$position); " +
                            "platform TLS provider remains active and X25519MLKEM768 is not offered",
                    )
                }
            } catch (failure: Throwable) {
                bundledProviderActive = false
                bundledProviderVersion = null
                Log.w(
                    TAG,
                    "Bundled Conscrypt unavailable; keeping the platform TLS provider. " +
                        "PQ-08 hybrid X25519MLKEM768 is not offered on this device.",
                    failure,
                )
            }
        }
    }

    /**
     * Requests the PQ offer order from a Conscrypt socket factory.
     *
     * Returns true when `X25519MLKEM768` was requested. A non-Conscrypt factory
     * (platform fallback) returns false. If Conscrypt rejects the hybrid name,
     * the classical pair is requested instead and false is returned, so the
     * caller can report the limitation instead of implying hybrid.
     */
    fun configureNamedGroups(factory: SSLSocketFactory): Boolean = try {
        if (!Conscrypt.isConscrypt(factory)) {
            Log.i(TAG, "TLS provider is not bundled Conscrypt; hybrid groups are unavailable")
            false
        } else {
            applyGroupOrder { Conscrypt.setNamedGroups(factory, it) }
        }
    } catch (failure: Throwable) {
        Log.w(TAG, "Conscrypt named-group configuration unavailable for this factory", failure)
        false
    }

    /**
     * Requests the PQ offer order on one already-created Conscrypt socket,
     * before its handshake. Needed by the raw-socket probe; OkHttp sockets
     * inherit the groups configured on the factory.
     */
    fun configureNamedGroups(socket: SSLSocket): Boolean = try {
        if (!Conscrypt.isConscrypt(socket)) {
            false
        } else {
            applyGroupOrder { Conscrypt.setNamedGroups(socket, it) }
        }
    } catch (failure: Throwable) {
        Log.w(TAG, "Conscrypt named-group configuration unavailable for this socket", failure)
        false
    }

    private inline fun applyGroupOrder(set: (Array<String>) -> Unit): Boolean = try {
        set(PqTlsGroups.namedGroups(hybridSupported = true))
        true
    } catch (failure: Throwable) {
        Log.w(
            TAG,
            "Bundled Conscrypt rejected X25519MLKEM768; requesting classical groups only",
            failure,
        )
        try {
            set(PqTlsGroups.namedGroups(hybridSupported = false))
            false
        } catch (fallbackFailure: Throwable) {
            Log.w(TAG, "Conscrypt named-group configuration failed entirely", fallbackFailure)
            false
        }
    }

    /**
     * Negotiated key-exchange group of a completed Conscrypt handshake, for
     * example `X25519MLKEM768`. Returns null when the platform provider is in
     * use or the group is not exposed.
     */
    fun negotiatedGroup(socket: SSLSocket): String? = try {
        if (Conscrypt.isConscrypt(socket)) Conscrypt.getGroupName(socket) else null
    } catch (failure: Throwable) {
        Log.w(TAG, "Could not read the negotiated key-exchange group", failure)
        null
    }

    /** True when this socket's provider is the bundled Conscrypt. */
    fun isConscrypt(socket: SSLSocket): Boolean = try {
        Conscrypt.isConscrypt(socket)
    } catch (failure: Throwable) {
        false
    }

    /**
     * Wraps a Conscrypt socket factory so the most recent socket is available
     * for group reporting. This is observation only; the delegate keeps the
     * requested named groups and the caller's trust manager.
     */
    fun trackingSocketFactory(delegate: SSLSocketFactory): TrackingSocketFactory =
        TrackingSocketFactory(delegate)

    class TrackingSocketFactory internal constructor(
        private val delegate: SSLSocketFactory,
    ) : SSLSocketFactory() {
        @Volatile
        private var lastSocket: SSLSocket? = null

        /** Negotiated group of the most recent handshake, when exposed. */
        val lastNegotiatedGroup: String?
            get() = lastSocket?.let { negotiatedGroup(it) }

        /** True only when the most recent handshake used the hybrid group. */
        val lastNegotiatedGroupIsHybrid: Boolean
            get() = PqTlsGroups.isHybrid(lastNegotiatedGroup)

        private fun record(socket: Socket): Socket {
            (socket as? SSLSocket)?.let { lastSocket = it }
            return socket
        }

        override fun getDefaultCipherSuites(): Array<String> = delegate.defaultCipherSuites

        override fun getSupportedCipherSuites(): Array<String> = delegate.supportedCipherSuites

        override fun createSocket(): Socket = record(delegate.createSocket())

        override fun createSocket(host: String, port: Int): Socket =
            record(delegate.createSocket(host, port))

        override fun createSocket(
            host: String,
            port: Int,
            localHost: InetAddress,
            localPort: Int,
        ): Socket = record(delegate.createSocket(host, port, localHost, localPort))

        override fun createSocket(host: InetAddress, port: Int): Socket =
            record(delegate.createSocket(host, port))

        override fun createSocket(
            address: InetAddress,
            port: Int,
            localAddress: InetAddress,
            localPort: Int,
        ): Socket = record(delegate.createSocket(address, port, localAddress, localPort))

        override fun createSocket(
            socket: Socket,
            host: String,
            port: Int,
            autoClose: Boolean,
        ): Socket = record(delegate.createSocket(socket, host, port, autoClose))
    }

    private fun versionString(): String = try {
        val version = Conscrypt.version()
        "${version.major()}.${version.minor()}.${version.patch()}"
    } catch (failure: Throwable) {
        "unknown"
    }
}
