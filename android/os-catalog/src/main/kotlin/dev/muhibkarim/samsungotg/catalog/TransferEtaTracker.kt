package dev.muhibkarim.samsungotg.catalog

import kotlin.math.max
import kotlin.math.roundToLong

data class TransferStats(val percent: Int, val bytesPerSecond: Double, val etaSeconds: Long?) {
    fun formatSpeed(): String = when {
        bytesPerSecond >= 1_048_576.0 -> "${"%.1f".format(bytesPerSecond / 1_048_576.0)} MB/s"
        bytesPerSecond >= 1024.0 -> "${"%.0f".format(bytesPerSecond / 1024.0)} KB/s"
        bytesPerSecond > 0.0 -> "${bytesPerSecond.roundToLong()} B/s"
        else -> "—"
    }

    fun formatEta(): String = when {
        etaSeconds == null -> "calculating..."
        etaSeconds <= 0L -> "almost done"
        etaSeconds >= 60L -> "${etaSeconds / 60L}m ${etaSeconds % 60L}s"
        else -> "${etaSeconds}s"
    }
}

class TransferEtaTracker(private val totalBytes: Long, private val nowMs: () -> Long = System::currentTimeMillis) {
    private val startMs = nowMs()
    private var startOffset = -1L

    fun update(bytesDone: Long, overrideTotalBytes: Long = totalBytes): TransferStats {
        val total = if (overrideTotalBytes > 0L) overrideTotalBytes else totalBytes
        if (startOffset < 0L) startOffset = bytesDone
        val clamped = bytesDone.coerceIn(0L, max(1L, total))
        val pct = if (total > 0L) ((clamped * 100L) / total).toInt().coerceIn(0, 100) else 0
        val sec = (nowMs() - startMs).coerceAtLeast(1L) / 1000.0
        val sessionBytes = (clamped - startOffset).coerceAtLeast(0L)
        val rate = if (sec >= 0.25 && sessionBytes > 0L) sessionBytes / sec else 0.0
        val eta = if (rate > 100.0) ((total - clamped).coerceAtLeast(0L) / rate).roundToLong() else null
        return TransferStats(pct, rate, eta)
    }
}
