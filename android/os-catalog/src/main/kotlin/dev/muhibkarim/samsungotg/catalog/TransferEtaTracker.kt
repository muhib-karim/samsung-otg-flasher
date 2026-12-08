package dev.muhibkarim.samsungotg.catalog

import kotlin.math.max
import kotlin.math.roundToLong

data class TransferStats(
    val percent: Int,
    val bytesPerSecond: Double,
    val etaSeconds: Long?,
) {
    fun formatSpeed(): String = when {
        bytesPerSecond >= 1024.0 * 1024.0 -> "${"%.1f".format(bytesPerSecond / (1024.0 * 1024.0))} MB/s"
        bytesPerSecond >= 1024.0 -> "${"%.0f".format(bytesPerSecond / 1024.0)} KB/s"
        bytesPerSecond > 0.0 -> "${bytesPerSecond.roundToLong()} B/s"
        else -> "—"
    }

    fun formatEta(): String {
        val s = etaSeconds ?: return "calculating..."
        if (s <= 0L) return "almost done"
        val m = s / 60L
        val rem = s % 60L
        return if (m > 0L) "${m}m ${rem}s" else "${rem}s"
    }
}

/**
 * Computes real-time transfer percentage, throughput (MB/s), and ETA for
 * HTTP downloads, Loke 0x66 recovery flashes, and USB OTG adb sideload streams.
 */
class TransferEtaTracker(
    private val totalBytes: Long,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    private val startMs = nowMs()
    private var startOffsetBytes = -1L

    fun update(bytesDone: Long, overrideTotalBytes: Long = totalBytes): TransferStats {
        val effectiveTotal = if (overrideTotalBytes > 0L) overrideTotalBytes else totalBytes
        if (startOffsetBytes < 0L) startOffsetBytes = bytesDone
        val clamped = bytesDone.coerceIn(0L, max(1L, effectiveTotal))
        val pct = if (effectiveTotal > 0L) ((clamped * 100L) / effectiveTotal).toInt().coerceIn(0, 100) else 0
        val elapsedSec = (nowMs() - startMs).coerceAtLeast(1L) / 1000.0
        val sessionBytes = (clamped - startOffsetBytes).coerceAtLeast(0L)
        val rate = if (elapsedSec >= 0.25 && sessionBytes > 0L) sessionBytes / elapsedSec else 0.0
        val remaining = (effectiveTotal - clamped).coerceAtLeast(0L)
        val eta = if (rate > 100.0) (remaining / rate).roundToLong() else null
        return TransferStats(percent = pct, bytesPerSecond = rate, etaSeconds = eta)
    }
}
