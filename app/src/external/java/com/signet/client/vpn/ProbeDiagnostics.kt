package com.signet.client.vpn

import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.Closeable
import java.security.cert.CertificateException
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLPeerUnverifiedException

internal object ProbeFailure {
    fun nativeTls(line: String): String? {
        val lower = line.lowercase(java.util.Locale.ROOT)
        if ("reality: processed invalid connection" in lower ||
            "reality: received real certificate" in lower) return "CARRIER_REALITY"
        // Classify only an outbound dial failure, not arbitrary EOFs or HTTPS traffic.
        if ("failed to process outbound traffic" !in lower ||
            listOf("failed to dial", "failed to find an available destination").none(lower::contains)) return null
        return "CARRIER_TLS".takeIf {
            listOf("tls:", "tls handshake", "x509:", "certificate verify failed").any(lower::contains)
        }
    }

    fun request(error: Throwable, tlsStarted: Boolean, tlsVerified: Boolean, carrier: String?): String {
        val causes = generateSequence(error) { it.cause }.take(12).toList()
        if (tlsStarted && !tlsVerified && causes.any { it is SSLPeerUnverifiedException || it is CertificateException }) {
            return "TARGET_CERTIFICATE"
        }
        if (!tlsVerified && carrier != null) return carrier
        val category = ConnectionHealth.category(error)
        return if (tlsStarted && !tlsVerified && category in setOf("TLS", "IO", "CONNECT")) "TLS_UNCONFIRMED" else category
    }
}

/** Volatile diagnostics only. Xray writes into a pipe, never a file or logcat. */
internal class ProbeNativeTrace(scope: CoroutineScope) : Closeable {
    private val pipe = ParcelFileDescriptor.createPipe()
    private val readEnd = pipe[0]
    private val writeEnd = pipe[1]
    private val signal = AtomicReference<String?>(null)
    private val reader = scope.launch(Dispatchers.IO) {
        val line = ByteArray(4096)
        val buffer = ByteArray(4096)
        var count = 0
        var overflow = false
        runCatching {
            val poll = StructPollfd().apply {
                fd = readEnd.fileDescriptor
                events = OsConstants.POLLIN.toShort()
            }
            while (isActive) {
                if (Os.poll(arrayOf(poll), 100) == 0) continue
                val length = Os.read(readEnd.fileDescriptor, buffer, 0, buffer.size)
                if (length <= 0) break
                for (i in 0 until length) {
                    if (buffer[i] == 10.toByte()) {
                        if (!overflow) ProbeFailure.nativeTls(String(line, 0, count, Charsets.UTF_8))?.let {
                            signal.compareAndSet(null, it)
                        }
                        count = 0
                        overflow = false
                    } else if (count < line.size) line[count++] = buffer[i]
                    else overflow = true
                }
            }
        }
    }

    fun configure(config: JSONObject) {
        config.put("log", JSONObject().put("access", "none").put("loglevel", "info")
            .put("error", "/proc/self/fd/${writeEnd.fd}"))
    }

    fun carrierFailure(): String? = signal.get()

    override fun close() {
        reader.cancel()
        pipe.forEach { runCatching { it.close() } }
    }
}
