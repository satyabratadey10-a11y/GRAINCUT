package com.example

import com.example.engine.RenderRustMp4Stitcher
import com.example.engine.VideoExportEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class RenderRustExportTest {

    @Test
    fun chunkSizesStayBoundedAndAvoidSingletonTrailingChunk() {
        assertEquals(listOf(1), VideoExportEngine.computeChunkSizes(1, 3_110_400))
        assertEquals(listOf(2), VideoExportEngine.computeChunkSizes(2, 3_110_400))
        val fhd60 = VideoExportEngine.computeChunkSizes(360, 1920 * 1080 * 3 / 2)
        assertEquals(360, fhd60.sum())
        assertTrue(fhd60.all { it >= 2 })

        // Force exact maxPerChunk + 1 boundary (frameYuvBytes = 3_110_400 -> maxPerChunk = 8 -> 9 frames)
        val boundary = VideoExportEngine.computeChunkSizes(9, 1920 * 1080 * 3 / 2)
        assertEquals(9, boundary.sum())
        assertTrue("No chunk should have 1 frame when total >= 2: $boundary", boundary.all { it >= 2 })
    }

    @Test
    fun stitcherWritesValidFaststartMp4WithCombinedSamples() {
        val dir = java.nio.file.Files.createTempDirectory("rr_test_").toFile()
        try {
            val c1 = writeSyntheticChunk(File(dir, "c1.mp4"), listOf(byteArrayOf(0, 0, 0, 2, 0x65, 1), byteArrayOf(0, 0, 0, 2, 0x41, 2)))
            val c2 = writeSyntheticChunk(File(dir, "c2.mp4"), listOf(byteArrayOf(0, 0, 0, 2, 0x65, 3), byteArrayOf(0, 0, 0, 2, 0x41, 4), byteArrayOf(0, 0, 0, 2, 0x41, 5)))
            val mdatTmp = File(dir, "mdat.bin")
            val outMp4 = File(dir, "out.mp4")

            RenderRustMp4Stitcher.StreamBuilder(mdatTmp, 1920, 1080, 60).use { builder ->
                builder.appendChunk(c1)
                builder.appendChunk(c2)
                assertEquals(5, builder.totalSamples())
                builder.finalizeFaststart(outMp4)
            }

            val bytes = outMp4.readBytes()
            val topBoxes = mutableListOf<Pair<String, Int>>()
            var pos = 0
            while (pos + 8 <= bytes.size) {
                val sz = ByteBuffer.wrap(bytes, pos, 4).order(ByteOrder.BIG_ENDIAN).int
                val type = String(bytes, pos + 4, 4, Charsets.ISO_8859_1)
                topBoxes.add(type to sz)
                pos += sz
            }
            assertEquals(listOf("ftyp", "moov", "mdat"), topBoxes.map { it.first })
            assertEquals(bytes.size, pos)

            val mdatStart = topBoxes[0].second + topBoxes[1].second + 8
            val mdatPayloadLen = topBoxes[2].second - 8
            assertEquals(30, mdatPayloadLen)
            assertEquals(0x65.toByte(), bytes[mdatStart + 4])
            assertEquals(1.toByte(), bytes[mdatStart + 5])
            assertEquals(5.toByte(), bytes[mdatStart + 29])
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun box(type: String, writer: (DataOutputStream) -> Unit): ByteArray {
        val inner = ByteArrayOutputStream()
        DataOutputStream(inner).use(writer)
        val p = inner.toByteArray()
        val out = ByteArrayOutputStream(p.size + 8)
        DataOutputStream(out).use { d ->
            d.writeInt(p.size + 8)
            d.write(type.toByteArray(Charsets.ISO_8859_1))
            d.write(p)
        }
        return out.toByteArray()
    }

    private fun writeSyntheticChunk(file: File, samples: List<ByteArray>): File {
        val ftyp = box("ftyp") { d -> d.writeBytes("isom"); d.writeInt(512); d.writeBytes("isomavc1") }
        val avcC = box("avcC") { d ->
            d.write(byteArrayOf(1, 66, 0xC0.toByte(), 42, 0xFF.toByte(), 0xE1.toByte(), 0, 4, 0x67, 66, 0xC0.toByte(), 42, 1, 0, 2, 0x68, 1))
        }
        val avc1 = box("avc1") { d ->
            d.write(ByteArray(6))
            d.writeShort(1)
            d.write(ByteArray(16))
            d.writeShort(1920); d.writeShort(1080)
            d.writeInt(0x00480000); d.writeInt(0x00480000); d.writeInt(0)
            d.writeShort(1)
            d.write(ByteArray(32))
            d.writeShort(0x0018); d.writeShort(0xFFFF)
            d.write(avcC)
        }
        val stsd = box("stsd") { d -> d.writeInt(0); d.writeInt(1); d.write(avc1) }
        val stsz = box("stsz") { d ->
            d.writeInt(0); d.writeInt(0); d.writeInt(samples.size)
            samples.forEach { d.writeInt(it.size) }
        }
        val stss = box("stss") { d -> d.writeInt(0); d.writeInt(1); d.writeInt(1) }
        val dummyStco = box("stco") { d -> d.writeInt(0); d.writeInt(samples.size); repeat(samples.size) { d.writeInt(0) } }
        val stblDummy = box("stbl") { d -> d.write(stsd); d.write(stsz); d.write(stss); d.write(dummyStco) }
        val moovSize = box("moov") { d -> d.write(box("trak") { t -> t.write(box("mdia") { m -> m.write(box("minf") { mf -> mf.write(stblDummy) }) }) }) }.size
        val mdatStart = ftyp.size + moovSize + 8
        val stco = box("stco") { d ->
            d.writeInt(0); d.writeInt(samples.size)
            var cur = mdatStart
            samples.forEach { d.writeInt(cur); cur += it.size }
        }
        val stbl = box("stbl") { d -> d.write(stsd); d.write(stsz); d.write(stss); d.write(stco) }
        val moov = box("moov") { d -> d.write(box("trak") { t -> t.write(box("mdia") { m -> m.write(box("minf") { mf -> mf.write(stbl) }) }) }) }
        val mdat = box("mdat") { d -> samples.forEach { d.write(it) } }
        file.writeBytes(ftyp + moov + mdat)
        return file
    }
}
