package com.github.damontecres.wholphin.util

import java.io.ByteArrayInputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.time.Instant
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory

/** RFC 5424 message, RFC 5425 octet-counted frame. No arbitrary log messages. */
internal fun syslogFrame(line: String, installation: String = "-"): ByteArray {
    require(installation == "-" || Regex("[a-f0-9]{32}").matches(installation))
    val safe = line.trimEnd('\n').replace('\r', ' ').replace('\n', ' ')
    val timestamp = safe.substringBefore(' ').toLongOrNull() ?: error("Missing event timestamp")
    val severity = if (" TRANSPORT " in safe || " DECODE_ERROR " in safe) 4 else 6
    val message = "<${16 * 8 + severity}>1 ${Instant.ofEpochMilli(timestamp)} $installation Wholphin - HM-DIAG - $safe"
    val bytes = message.toByteArray(Charsets.UTF_8)
    require(bytes.size <= 16_384)
    return "${bytes.size} ".toByteArray(Charsets.US_ASCII) + bytes
}

/**
 * Optional background transport. Only the dedicated CA is trusted; no plaintext
 * fallback. A failed transfer remains queued while the process is alive.
 * The persistent journal is the source for manual recovery after process death.
 */
internal class HomeMediaSyslog(
    private val host: String,
    certificateDer: ByteArray,
    private val enabled: () -> Boolean,
    private val port: Int = 6514,
    private val installation: String = "-",
) {
    private val factory = SSLContext.getInstance("TLS").apply {
        val cert = CertificateFactory.getInstance("X.509")
            .generateCertificate(ByteArrayInputStream(certificateDer))
        val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            setCertificateEntry("home-media-syslog-ca", cert)
        }
        val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {
            init(store)
        }
        init(null, trust.trustManagers, null)
    }.socketFactory

    private val queue = ArrayBlockingQueue<ByteArray>(256)
    private var worker: Thread? = null

    @Synchronized
    fun offer(line: String) {
        if (!enabled()) return
        if (!queue.offer(syslogFrame(line, installation))) return // full local journal still available
        if (worker?.isAlive != true) {
            worker = Thread({ sendLoop() }, "home-media-syslog").apply {
                isDaemon = true
                start()
            }
        }
    }

    private fun sendLoop() {
        var pending: ByteArray? = null
        var delay = 1_000L
        while (!Thread.currentThread().isInterrupted) {
            if (!enabled()) {
                pending = null
                queue.clear()
                Thread.sleep(1_000)
                continue
            }
            if (pending == null) pending = queue.poll(1, TimeUnit.SECONDS) ?: continue
            try {
                Socket().use { raw ->
                    raw.connect(InetSocketAddress(host, port), 4_000)
                    raw.soTimeout = 5_000
                    (factory.createSocket(raw, host, port, true) as SSLSocket).use { tls ->
                        tls.soTimeout = 5_000
                        tls.enabledProtocols = tls.supportedProtocols.filter {
                            it == "TLSv1.2" || it == "TLSv1.3"
                        }.toTypedArray()
                        tls.sslParameters = tls.sslParameters.apply {
                            endpointIdentificationAlgorithm = "HTTPS"
                        }
                        tls.startHandshake()
                        val output = tls.outputStream
                        while (enabled()) {
                            val frame = pending ?: break
                            output.write(frame)
                            output.flush()
                            pending = queue.poll()
                        }
                    }
                }
                delay = 1_000
            } catch (_: Exception) {
                Thread.sleep(delay)
                delay = (delay * 2).coerceAtMost(30_000)
            }
        }
    }
}
