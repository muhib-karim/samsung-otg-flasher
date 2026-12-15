package dev.muhibkarim.samsungotg.modeswitcher

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.min

/**
 * AOSP libsparse (0xED26FF3A) encoder, automatic resparse splitter, and decoder.
 *
 * Enables flashing oversized raw partition images (e.g. 1.5–3 GB Project Treble GSI
 * `system.img`) across bootloaders with 256–512 MB `max-download-size` limits while
 * collapsing zero-filled 4096-byte blocks into 16-byte CHUNK_TYPE_FILL records (2x–4x less USB I/O).
 */
object SparseImageCodec {
    const val SPARSE_MAGIC = 0xED26FF3A.toInt()
    const val FILE_HEADER_SIZE = 28
    const val CHUNK_HEADER_SIZE = 12
    const val DEFAULT_BLOCK_SIZE = 4096

    const val CHUNK_TYPE_RAW: Short = 0xCAC1.toShort()
    const val CHUNK_TYPE_FILL: Short = 0xCAC2.toShort()
    const val CHUNK_TYPE_DONT_CARE: Short = 0xCAC3.toShort()
    const val CHUNK_TYPE_CRC32: Short = 0xCAC4.toShort()
    private val ZERO_4 = ByteArray(4)

    fun isSparseImage(bytes: ByteArray): Boolean =
        bytes.size >= FILE_HEADER_SIZE &&
            ByteBuffer.wrap(bytes, 0, 4).order(ByteOrder.LITTLE_ENDIAN).int == SPARSE_MAGIC

    private fun isZeroBlock(raw: ByteArray, offset: Int, len: Int): Boolean {
        var i = offset
        val end = offset + len
        val end4 = end - ((end - i) and 3)
        while (i < end4) {
            if ((raw[i].toInt() or raw[i + 1].toInt() or raw[i + 2].toInt() or raw[i + 3].toInt()) != 0) return false
            i += 4
        }
        while (i < end) {
            if (raw[i] != 0.toByte()) return false
            i++
        }
        return true
    }

    private fun putChunkHeader(out: ByteArrayOutputStream, hdrBuf: ByteArray, type: Short, blocks: Int, payloadBytes: Int) {
        val t = type.toInt()
        val total = CHUNK_HEADER_SIZE + payloadBytes
        hdrBuf[0] = (t and 0xFF).toByte(); hdrBuf[1] = ((t ushr 8) and 0xFF).toByte()
        hdrBuf[2] = 0; hdrBuf[3] = 0
        hdrBuf[4] = (blocks and 0xFF).toByte(); hdrBuf[5] = ((blocks ushr 8) and 0xFF).toByte()
        hdrBuf[6] = ((blocks ushr 16) and 0xFF).toByte(); hdrBuf[7] = ((blocks ushr 24) and 0xFF).toByte()
        hdrBuf[8] = (total and 0xFF).toByte(); hdrBuf[9] = ((total ushr 8) and 0xFF).toByte()
        hdrBuf[10] = ((total ushr 16) and 0xFF).toByte(); hdrBuf[11] = ((total ushr 24) and 0xFF).toByte()
        out.write(hdrBuf, 0, CHUNK_HEADER_SIZE)
    }

    private fun buildSparseFile(totalBlocks: Int, blockSize: Int, chunkCount: Int, body: ByteArray): ByteArray {
        val out = ByteArray(FILE_HEADER_SIZE + body.size)
        ByteBuffer.wrap(out, 0, FILE_HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(SPARSE_MAGIC).putShort(1).putShort(0)
            .putShort(FILE_HEADER_SIZE.toShort()).putShort(CHUNK_HEADER_SIZE.toShort())
            .putInt(blockSize).putInt(totalBlocks).putInt(chunkCount).putInt(0)
        System.arraycopy(body, 0, out, FILE_HEADER_SIZE, body.size)
        return out
    }

    /**
     * Splits a raw byte image into one or more spec-compliant Android Sparse images,
     * each strictly `<= maxChunkBytes`, compressing runs of zero blocks via CHUNK_TYPE_FILL.
     */
    fun splitToSparseChunks(
        raw: ByteArray,
        maxChunkBytes: Long,
        blockSize: Int = DEFAULT_BLOCK_SIZE,
    ): List<ByteArray> {
        require(raw.isNotEmpty()) { "Cannot sparse-encode an empty image" }
        require(blockSize >= 1024 && blockSize % 4 == 0) { "Invalid sparse block size: $blockSize" }
        val minBudget = FILE_HEADER_SIZE + CHUNK_HEADER_SIZE * 3 + blockSize
        require(maxChunkBytes >= minBudget) { "maxChunkBytes ($maxChunkBytes) too small for block size $blockSize" }

        val totalBlocks = ((raw.size.toLong() + blockSize - 1L) / blockSize).toInt()
        // Reserve room for optional trailing DONT_CARE chunk header
        val payloadLimit = (maxChunkBytes - FILE_HEADER_SIZE - CHUNK_HEADER_SIZE).toInt()
        val result = mutableListOf<ByteArray>()
        var blk = 0

        val hdrBuf = ByteArray(CHUNK_HEADER_SIZE)
        while (blk < totalBlocks) {
            val body = ByteArrayOutputStream()
            var chunks = 0
            if (blk > 0) {
                putChunkHeader(body, hdrBuf, CHUNK_TYPE_DONT_CARE, blk, 0)
                chunks++
            }
            val startBlk = blk
            while (blk < totalBlocks) {
                val off = blk * blockSize
                val avail = min(blockSize, raw.size - off)
                if (isZeroBlock(raw, off, avail)) {
                    // Coalesce contiguous zero blocks into a single 16-byte FILL chunk
                    if (body.size() + CHUNK_HEADER_SIZE + 4 > payloadLimit && blk > startBlk) break
                    var run = 1
                    while (blk + run < totalBlocks) {
                        val nOff = (blk + run) * blockSize
                        if (!isZeroBlock(raw, nOff, min(blockSize, raw.size - nOff))) break
                        run++
                    }
                    putChunkHeader(body, hdrBuf, CHUNK_TYPE_FILL, run, 4)
                    body.write(ZERO_4)
                    chunks++
                    blk += run
                } else {
                    val remaining = payloadLimit - body.size() - CHUNK_HEADER_SIZE
                    val maxRawBlocks = remaining / blockSize
                    if (maxRawBlocks <= 0) {
                        if (blk == startBlk) error("Budget too small for single RAW block")
                        break
                    }
                    var run = 1
                    while (run < maxRawBlocks && blk + run < totalBlocks) {
                        val nOff = (blk + run) * blockSize
                        if (isZeroBlock(raw, nOff, min(blockSize, raw.size - nOff))) break
                        run++
                    }
                    putChunkHeader(body, hdrBuf, CHUNK_TYPE_RAW, run, run * blockSize)
                    for (i in 0 until run) {
                        val rOff = (blk + i) * blockSize
                        val rLen = min(blockSize, raw.size - rOff)
                        body.write(raw, rOff, rLen)
                        if (rLen < blockSize) body.write(ByteArray(blockSize - rLen))
                    }
                    chunks++
                    blk += run
                }
            }
            if (blk < totalBlocks) {
                putChunkHeader(body, hdrBuf, CHUNK_TYPE_DONT_CARE, totalBlocks - blk, 0)
                chunks++
            }
            result.add(buildSparseFile(totalBlocks, blockSize, chunks, body.toByteArray()))
        }
        return result
    }

    /** Reconstructs the original padded raw image from one or more Android Sparse chunks (for verification/tests). */
    fun decodeSparseChunks(chunks: List<ByteArray>): ByteArray {
        require(chunks.isNotEmpty()) { "No sparse chunks provided" }
        val firstHdr = ByteBuffer.wrap(chunks.first(), 0, FILE_HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        require(firstHdr.int == SPARSE_MAGIC) { "Invalid sparse magic" }
        firstHdr.short; firstHdr.short
        val fileHdrSz = firstHdr.short.toInt() and 0xFFFF
        val chunkHdrSz = firstHdr.short.toInt() and 0xFFFF
        val blockSize = firstHdr.int
        val totalBlocks = firstHdr.int
        val out = ByteArray(totalBlocks * blockSize)

        for (sparse in chunks) {
            val bb = ByteBuffer.wrap(sparse).order(ByteOrder.LITTLE_ENDIAN)
            require(bb.int == SPARSE_MAGIC) { "Invalid sparse magic in chunk" }
            bb.position(16)
            require(bb.int == totalBlocks) { "Sparse chunk totalBlocks mismatch" }
            val nChunks = bb.int
            var pos = fileHdrSz
            var outBlk = 0
            repeat(nChunks) { idx ->
                require(pos + chunkHdrSz <= sparse.size) { "Truncated sparse chunk header #$idx" }
                bb.position(pos)
                val cType = bb.short
                bb.short // reserved
                val cBlks = bb.int
                val cTotalSz = bb.int
                require(cTotalSz >= chunkHdrSz && pos + cTotalSz <= sparse.size) { "Truncated sparse chunk payload #$idx" }
                require(outBlk + cBlks <= totalBlocks) { "Sparse chunk #$idx exceeds totalBlocks ($totalBlocks)" }
                val dataOff = pos + chunkHdrSz
                when (cType) {
                    CHUNK_TYPE_RAW -> {
                        val len = cBlks * blockSize
                        require(dataOff + len <= pos + cTotalSz) { "RAW chunk #$idx length mismatch" }
                        System.arraycopy(sparse, dataOff, out, outBlk * blockSize, len)
                    }
                    CHUNK_TYPE_FILL -> {
                        require(dataOff + 4 <= pos + cTotalSz) { "FILL chunk #$idx missing 4-byte pattern" }
                        val b0 = sparse[dataOff]; val b1 = sparse[dataOff + 1]
                        val b2 = sparse[dataOff + 2]; val b3 = sparse[dataOff + 3]
                        val start = outBlk * blockSize
                        val end = start + cBlks * blockSize
                        if (b0 != 0.toByte() || b1 != 0.toByte() || b2 != 0.toByte() || b3 != 0.toByte()) {
                            var p = start
                            while (p < end) { out[p] = b0; out[p + 1] = b1; out[p + 2] = b2; out[p + 3] = b3; p += 4 }
                        }
                    }
                    CHUNK_TYPE_DONT_CARE, CHUNK_TYPE_CRC32 -> Unit
                    else -> error("Unsupported sparse chunk type: 0x${(cType.toInt() and 0xFFFF).toString(16)}")
                }
                outBlk += cBlks
                pos += cTotalSz
            }
        }
        return out
    }
}
