package com.example.engine

import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Pure-Kotlin streaming ISO BMFF (`+faststart`) stitcher for chunked [com.renderrust.RenderRust]
 * H.264 MP4 segments.
 *
 * Why chunk + stitch?
 * `RenderRust.encodeYuv420p` expects a single contiguous `ByteArray` per call. Encoding a full
 * 1080p60 clip in one array would exceed Android heap limits (e.g. 6s = 1.1 GB YUV420p).
 * Encoding closed-GOP chunks (~24 MB each) with `Engine.RUST_SW` and streaming their raw AVCC
 * sample payloads into a single faststart MP4 (`moov` before `mdat`) keeps peak RAM tiny while
 * preserving exact dimensions (SPS `frame_cropping_flag`), exact CFR timing, and BT.709 color tags.
 */
object RenderRustMp4Stitcher {

    private data class BoxRef(val type: String, val start: Long, val payloadStart: Long, val end: Long)

    private data class ChunkInfo(
        val avcC: ByteArray,
        val sampleSizes: IntArray,
        val syncSampleIndices1Based: IntArray,
        val chunkOffsets: LongArray
    )

    private fun readBoxes(raf: RandomAccessFile, start: Long, end: Long): List<BoxRef> {
        val boxes = mutableListOf<BoxRef>()
        var pos = start
        val hdr = ByteArray(8)
        val ext = ByteArray(8)
        while (pos + 8L <= end) {
            raf.seek(pos)
            if (raf.read(hdr) != 8) break
            val bb = ByteBuffer.wrap(hdr).order(ByteOrder.BIG_ENDIAN)
            val size32 = bb.int.toLong() and 0xFFFFFFFFL
            val type = String(hdr, 4, 4, Charsets.ISO_8859_1)
            var headerSize = 8L
            val boxSize = when (size32) {
                0L -> end - pos
                1L -> {
                    if (pos + 16L > end || raf.read(ext) != 8) break
                    headerSize = 16L
                    ByteBuffer.wrap(ext).order(ByteOrder.BIG_ENDIAN).long
                }
                else -> size32
            }
            if (boxSize < headerSize || pos + boxSize > end) break
            boxes.add(BoxRef(type, pos, pos + headerSize, pos + boxSize))
            pos += boxSize
        }
        return boxes
    }

    private fun readBytes(raf: RandomAccessFile, offset: Long, len: Int): ByteArray {
        val out = ByteArray(len)
        raf.seek(offset)
        raf.readFully(out)
        return out
    }

    private fun parseChunk(file: File): ChunkInfo {
        RandomAccessFile(file, "r").use { raf ->
            val top = readBoxes(raf, 0L, raf.length())
            val moov = top.firstOrNull { it.type == "moov" }
                ?: throw IllegalStateException("RenderRust chunk missing moov box: ${file.name}")
            val trak = readBoxes(raf, moov.payloadStart, moov.end).firstOrNull { it.type == "trak" }
                ?: throw IllegalStateException("RenderRust chunk missing trak box")
            val mdia = readBoxes(raf, trak.payloadStart, trak.end).firstOrNull { it.type == "mdia" }
                ?: throw IllegalStateException("RenderRust chunk missing mdia box")
            val minf = readBoxes(raf, mdia.payloadStart, mdia.end).firstOrNull { it.type == "minf" }
                ?: throw IllegalStateException("RenderRust chunk missing minf box")
            val stbl = readBoxes(raf, minf.payloadStart, minf.end).firstOrNull { it.type == "stbl" }
                ?: throw IllegalStateException("RenderRust chunk missing stbl box")
            val stblChildren = readBoxes(raf, stbl.payloadStart, stbl.end)

            // Parse avcC inside stsd -> avc1 -> avcC
            val stsd = stblChildren.firstOrNull { it.type == "stsd" }
                ?: throw IllegalStateException("RenderRust chunk missing stsd box")
            val avc1 = readBoxes(raf, stsd.payloadStart + 8L, stsd.end).firstOrNull { it.type == "avc1" }
                ?: throw IllegalStateException("RenderRust chunk missing avc1 box")
            val avcCBox = readBoxes(raf, avc1.payloadStart + 78L, avc1.end).firstOrNull { it.type == "avcC" }
                ?: throw IllegalStateException("RenderRust chunk missing avcC box")
            val avcCBytes = readBytes(raf, avcCBox.payloadStart, (avcCBox.end - avcCBox.payloadStart).toInt())

            // Parse stsz (variable sample sizes)
            val stsz = stblChildren.firstOrNull { it.type == "stsz" }
                ?: throw IllegalStateException("RenderRust chunk missing stsz box")
            val stszBuf = ByteBuffer.wrap(readBytes(raf, stsz.payloadStart, (stsz.end - stsz.payloadStart).toInt()))
                .order(ByteOrder.BIG_ENDIAN)
            stszBuf.int // version+flags
            val defaultSampleSize = stszBuf.int
            val sampleCount = stszBuf.int
            val sampleSizes = IntArray(sampleCount) {
                if (defaultSampleSize != 0) defaultSampleSize else stszBuf.int
            }

            // Parse stss (sync sample 1-based indices)
            val stss = stblChildren.firstOrNull { it.type == "stss" }
            val syncIndices = if (stss != null) {
                val buf = ByteBuffer.wrap(readBytes(raf, stss.payloadStart, (stss.end - stss.payloadStart).toInt()))
                    .order(ByteOrder.BIG_ENDIAN)
                buf.int // version+flags
                val count = buf.int
                IntArray(count) { buf.int }
            } else {
                if (sampleCount > 0) intArrayOf(1) else IntArray(0)
            }

            // Parse stco (RenderRust writes 1 sample per chunk)
            val stco = stblChildren.firstOrNull { it.type == "stco" }
                ?: throw IllegalStateException("RenderRust chunk missing stco box")
            val stcoBuf = ByteBuffer.wrap(readBytes(raf, stco.payloadStart, (stco.end - stco.payloadStart).toInt()))
                .order(ByteOrder.BIG_ENDIAN)
            stcoBuf.int // version+flags
            val chunkCount = stcoBuf.int
            val chunkOffsets = LongArray(chunkCount) { stcoBuf.int.toLong() and 0xFFFFFFFFL }

            return ChunkInfo(avcCBytes, sampleSizes, syncIndices, chunkOffsets)
        }
    }

    /**
     * Losslessly appends one chunk's AVCC sample bytes into a streaming accumulator.
     */
    class StreamBuilder(
        private val mdatPayloadFile: File,
        private val width: Int,
        private val height: Int,
        private val fps: Int
    ) : AutoCloseable {
        private var mdatOut: BufferedOutputStream = BufferedOutputStream(FileOutputStream(mdatPayloadFile), 65536)
        private var closed = false
        private var avcC: ByteArray? = null
        private val sampleSizes = ArrayList<Int>(512)
        private val syncIndices = ArrayList<Int>(64)
        private var mdatBytesWritten = 0L

        fun appendChunk(chunkMp4: File) {
            val info = parseChunk(chunkMp4)
            if (info.sampleSizes.isEmpty()) return
            if (avcC == null) avcC = info.avcC

            val baseSampleIndex = sampleSizes.size
            for (s in info.syncSampleIndices1Based) {
                syncIndices.add(baseSampleIndex + s)
            }

            RandomAccessFile(chunkMp4, "r").use { raf ->
                val copyBuf = ByteArray(65536)
                if (info.chunkOffsets.size == info.sampleSizes.size) {
                    for (i in info.sampleSizes.indices) {
                        val size = info.sampleSizes[i]
                        raf.seek(info.chunkOffsets[i])
                        copyExact(raf, mdatOut, size.toLong(), copyBuf)
                        sampleSizes.add(size)
                        mdatBytesWritten += size.toLong()
                    }
                } else {
                    // Contiguous fallback inside mdat if chunking ever changes
                    val top = readBoxes(raf, 0L, raf.length())
                    val mdat = top.firstOrNull { it.type == "mdat" }
                        ?: throw IllegalStateException("RenderRust chunk missing mdat box")
                    raf.seek(mdat.payloadStart)
                    for (size in info.sampleSizes) {
                        copyExact(raf, mdatOut, size.toLong(), copyBuf)
                        sampleSizes.add(size)
                        mdatBytesWritten += size.toLong()
                    }
                }
            }
        }

        private fun copyExact(raf: RandomAccessFile, out: BufferedOutputStream, bytes: Long, buf: ByteArray) {
            var remaining = bytes
            while (remaining > 0L) {
                val want = minOf(remaining, buf.size.toLong()).toInt()
                val read = raf.read(buf, 0, want)
                if (read <= 0) throw IllegalStateException("Unexpected EOF copying RenderRust sample payload")
                out.write(buf, 0, read)
                remaining -= read.toLong()
            }
        }

        fun totalSamples(): Int = sampleSizes.size

        fun finalizeFaststart(outFile: File) {
            close()
            val avcCBytes = avcC ?: throw IllegalStateException("No video samples produced by RenderRust")
            val totalSamples = sampleSizes.size
            if (totalSamples == 0) throw IllegalStateException("RenderRust produced 0 encoded frames")

            // Exact CFR timing matching RenderRust: timescale = fps * 1000, delta = 1000
            val safeFps = fps.coerceAtLeast(1)
            val timescale = safeFps * 1000
            val sampleDelta = 1000
            val totalDuration = sampleDelta.toLong() * totalSamples.toLong()

            val ftyp = buildFtyp()
            // Build moov once with dummy offsets to measure exact size, then patch stco/co64
            val sampleDataBaseProbe = ftyp.size.toLong() + 8L // placeholder
            var useCo64 = (sampleDataBaseProbe + mdatBytesWritten) > 0xE000_0000L
            var moovDraft = buildMoov(width, height, timescale, sampleDelta, totalDuration, avcCBytes, sampleSizes, syncIndices, 0L, useCo64)
            var mdatHeaderSize = if (8L + mdatBytesWritten > 0xFFFFFFFFL) 16L else 8L
            var dataStartOffset = ftyp.size.toLong() + moovDraft.size.toLong() + mdatHeaderSize
            if (!useCo64 && dataStartOffset + mdatBytesWritten > 0xFFFFFFFFL) {
                useCo64 = true
                moovDraft = buildMoov(width, height, timescale, sampleDelta, totalDuration, avcCBytes, sampleSizes, syncIndices, 0L, true)
                dataStartOffset = ftyp.size.toLong() + moovDraft.size.toLong() + mdatHeaderSize
            }
            val moovFinal = buildMoov(
                width = width,
                height = height,
                timescale = timescale,
                sampleDelta = sampleDelta,
                totalDuration = totalDuration,
                avcCBytes = avcCBytes,
                sampleSizes = sampleSizes,
                syncIndices = syncIndices,
                mdatDataStart = dataStartOffset,
                useCo64 = useCo64
            )
            check(moovFinal.size == moovDraft.size) { "MP4 moov size mismatch during faststart finalization" }

            outFile.parentFile?.mkdirs()
            BufferedOutputStream(FileOutputStream(outFile), 65536).use { out ->
                out.write(ftyp)
                out.write(moovFinal)
                // Write mdat header (8-byte standard or 16-byte largesize)
                val hdrOut = ByteArrayOutputStream(16)
                DataOutputStream(hdrOut).use { d ->
                    val totalMdat = mdatHeaderSize + mdatBytesWritten
                    if (mdatHeaderSize == 8L) {
                        d.writeInt(totalMdat.toInt())
                        d.writeBytes("mdat")
                    } else {
                        d.writeInt(1)
                        d.writeBytes("mdat")
                        d.writeLong(totalMdat)
                    }
                }
                out.write(hdrOut.toByteArray())
                // Stream mdat payload from temp file
                FileInputStream(mdatPayloadFile).use { inp ->
                    val buf = ByteArray(65536)
                    while (true) {
                        val n = inp.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                    }
                }
                out.flush()
            }
        }

        override fun close() {
            if (!closed) {
                closed = true
                runCatching { mdatOut.flush(); mdatOut.close() }
            }
        }
    }

    private fun box(type: String, writer: (DataOutputStream) -> Unit): ByteArray {
        val inner = ByteArrayOutputStream()
        DataOutputStream(inner).use(writer)
        val payload = inner.toByteArray()
        val out = ByteArrayOutputStream(payload.size + 8)
        DataOutputStream(out).use { d ->
            d.writeInt(payload.size + 8)
            d.write(type.toByteArray(Charsets.ISO_8859_1), 0, 4)
            d.write(payload)
        }
        return out.toByteArray()
    }

    private fun buildFtyp(): ByteArray = box("ftyp") { d ->
        d.writeBytes("isom")
        d.writeInt(0x00000200)
        d.writeBytes("isom")
        d.writeBytes("iso2")
        d.writeBytes("avc1")
        d.writeBytes("mp41")
    }

    private fun buildMoov(
        width: Int,
        height: Int,
        timescale: Int,
        sampleDelta: Int,
        totalDuration: Long,
        avcCBytes: ByteArray,
        sampleSizes: List<Int>,
        syncIndices: List<Int>,
        mdatDataStart: Long,
        useCo64: Boolean
    ): ByteArray {
        val unityMatrix = intArrayOf(0x00010000, 0, 0, 0, 0x00010000, 0, 0, 0, 0x40000000)
        val dur32 = totalDuration.coerceAtMost(0xFFFFFFFFL).toInt()
        val syncFinal = if (syncIndices.isNotEmpty()) syncIndices else listOf(1)

        val mvhd = box("mvhd") { d ->
            d.writeInt(0) // version + flags
            d.writeInt(0); d.writeInt(0) // creation, modification
            d.writeInt(timescale)
            d.writeInt(dur32)
            d.writeInt(0x00010000) // rate 1.0
            d.writeShort(0x0100)   // volume 1.0
            d.write(ByteArray(10))
            unityMatrix.forEach { d.writeInt(it) }
            d.write(ByteArray(24))
            d.writeInt(2) // next_track_id
        }

        val tkhd = box("tkhd") { d ->
            d.writeInt(0x00000003) // enabled + in_movie
            d.writeInt(0); d.writeInt(0)
            d.writeInt(1) // track_id
            d.writeInt(0)
            d.writeInt(dur32)
            d.writeLong(0L)
            d.writeShort(0); d.writeShort(0); d.writeShort(0); d.writeShort(0)
            unityMatrix.forEach { d.writeInt(it) }
            d.writeInt(width shl 16)
            d.writeInt(height shl 16)
        }

        val mdhd = box("mdhd") { d ->
            d.writeInt(0)
            d.writeInt(0); d.writeInt(0)
            d.writeInt(timescale)
            d.writeInt(dur32)
            d.writeShort(0x55C4) // und
            d.writeShort(0)
        }

        val hdlr = box("hdlr") { d ->
            d.writeInt(0)
            d.writeInt(0)
            d.writeBytes("vide")
            d.write(ByteArray(12))
            d.writeBytes("VideoHandler")
            d.writeByte(0)
        }

        val vmhd = box("vmhd") { d ->
            d.writeInt(0x00000001)
            d.write(ByteArray(8))
        }

        val url = box("url ") { d -> d.writeInt(0x00000001) }
        val dref = box("dref") { d ->
            d.writeInt(0)
            d.writeInt(1)
            d.write(url)
        }
        val dinf = box("dinf") { d -> d.write(dref) }

        val avcC = box("avcC") { d -> d.write(avcCBytes) }
        val colr = box("colr") { d ->
            d.writeBytes("nclx")
            d.writeShort(1) // BT.709 primaries
            d.writeShort(1) // BT.709 transfer
            d.writeShort(1) // BT.709 matrix
            d.writeByte(0)  // limited range
        }
        val avc1 = box("avc1") { d ->
            d.write(ByteArray(6))
            d.writeShort(1) // data_reference_index
            d.write(ByteArray(16))
            d.writeShort(width)
            d.writeShort(height)
            d.writeInt(0x00480000) // 72 dpi horiz
            d.writeInt(0x00480000) // 72 dpi vert
            d.writeInt(0)
            d.writeShort(1) // frame_count
            d.write(ByteArray(32)) // compressorname
            d.writeShort(0x0018) // depth 24
            d.writeShort(0xFFFF) // pre_defined -1
            d.write(avcC)
            d.write(colr)
        }
        val stsd = box("stsd") { d ->
            d.writeInt(0)
            d.writeInt(1)
            d.write(avc1)
        }

        val stts = box("stts") { d ->
            d.writeInt(0)
            d.writeInt(1)
            d.writeInt(sampleSizes.size)
            d.writeInt(sampleDelta)
        }

        val stss = box("stss") { d ->
            d.writeInt(0)
            d.writeInt(syncFinal.size)
            for (idx in syncFinal) d.writeInt(idx)
        }

        val stsc = box("stsc") { d ->
            d.writeInt(0)
            d.writeInt(1)
            d.writeInt(1) // first_chunk
            d.writeInt(1) // samples_per_chunk
            d.writeInt(1) // sample_desc_index
        }

        val stsz = box("stsz") { d ->
            d.writeInt(0)
            d.writeInt(0)
            d.writeInt(sampleSizes.size)
            for (sz in sampleSizes) d.writeInt(sz)
        }

        val chunkOffsetBox = if (useCo64) {
            box("co64") { d ->
                d.writeInt(0)
                d.writeInt(sampleSizes.size)
                var cursor = mdatDataStart
                for (sz in sampleSizes) {
                    d.writeLong(cursor)
                    cursor += sz.toLong()
                }
            }
        } else {
            box("stco") { d ->
                d.writeInt(0)
                d.writeInt(sampleSizes.size)
                var cursor = mdatDataStart
                for (sz in sampleSizes) {
                    d.writeInt(cursor.toInt())
                    cursor += sz.toLong()
                }
            }
        }

        val stbl = box("stbl") { d ->
            d.write(stsd)
            d.write(stts)
            d.write(stss)
            d.write(stsc)
            d.write(stsz)
            d.write(chunkOffsetBox)
        }

        val minf = box("minf") { d ->
            d.write(vmhd)
            d.write(dinf)
            d.write(stbl)
        }

        val mdia = box("mdia") { d ->
            d.write(mdhd)
            d.write(hdlr)
            d.write(minf)
        }

        val trak = box("trak") { d ->
            d.write(tkhd)
            d.write(mdia)
        }

        return box("moov") { d ->
            d.write(mvhd)
            d.write(trak)
        }
    }
}
