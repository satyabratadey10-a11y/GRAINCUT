package com.example.engine

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Pure-Kotlin MP4 `+faststart` relocator.
 * Moves the `moov` atom before `mdat` and shifts every `stco` (32-bit) and `co64` (64-bit)
 * chunk offset so ffprobe/browsers/players stream immediately from byte 0.
 */
object Mp4FastStartWriter {

    private data class Mp4Box(
        val type: String,
        val offset: Long,
        val size: Long,
        val headerSize: Int
    )

    fun relocateMoovToFront(inputFile: File, outputFile: File): Boolean {
        return runCatching {
            val boxes = parseTopLevelBoxes(inputFile)
            val moov = boxes.firstOrNull { it.type == "moov" } ?: return false
            val mdat = boxes.firstOrNull { it.type == "mdat" } ?: return false

            // Already faststart!
            if (moov.offset < mdat.offset) {
                if (inputFile.canonicalPath != outputFile.canonicalPath) {
                    inputFile.copyTo(outputFile, overwrite = true)
                }
                return true
            }

            val moovBytes = ByteArray(moov.size.toInt())
            RandomAccessFile(inputFile, "r").use { raf ->
                raf.seek(moov.offset)
                raf.readFully(moovBytes)
            }

            // Shift all chunk offsets inside moov by +moov.size
            val patched = patchChunkOffsets(moovBytes, moov.size)
            if (!patched) return false

            val ftyp = boxes.firstOrNull { it.type == "ftyp" }
            outputFile.parentFile?.mkdirs()
            RandomAccessFile(inputFile, "r").use { src ->
                outputFile.outputStream().buffered(64 * 1024).use { dst ->
                    if (ftyp != null) copyRange(src, ftyp.offset, ftyp.size, dst)
                    dst.write(moovBytes)
                    for (b in boxes) {
                        if (b.type == "ftyp" || b.type == "moov") continue
                        copyRange(src, b.offset, b.size, dst)
                    }
                    dst.flush()
                }
            }
            true
        }.getOrDefault(false)
    }

    private fun parseTopLevelBoxes(file: File): List<Mp4Box> {
        val list = mutableListOf<Mp4Box>()
        val len = file.length()
        RandomAccessFile(file, "r").use { raf ->
            var pos = 0L
            val hdr = ByteArray(8)
            val ext = ByteArray(8)
            while (pos + 8L <= len) {
                raf.seek(pos)
                raf.readFully(hdr)
                val buf = ByteBuffer.wrap(hdr).order(ByteOrder.BIG_ENDIAN)
                val rawSize = buf.int.toLong() and 0xFFFFFFFFL
                val type = String(hdr, 4, 4, Charsets.US_ASCII)
                val boxSize: Long
                val headerSize: Int
                when (rawSize) {
                    1L -> {
                        if (pos + 16L > len) break
                        raf.readFully(ext)
                        boxSize = ByteBuffer.wrap(ext).order(ByteOrder.BIG_ENDIAN).long
                        headerSize = 16
                    }
                    0L -> {
                        boxSize = len - pos
                        headerSize = 8
                    }
                    else -> {
                        boxSize = rawSize
                        headerSize = 8
                    }
                }
                if (boxSize < headerSize || pos + boxSize > len) break
                list.add(Mp4Box(type, pos, boxSize, headerSize))
                pos += boxSize
            }
        }
        return list
    }

    private fun patchChunkOffsets(moovBytes: ByteArray, delta: Long): Boolean {
        val buf = ByteBuffer.wrap(moovBytes).order(ByteOrder.BIG_ENDIAN)
        fun walk(start: Int, end: Int): Boolean {
            var pos = start
            while (pos + 8 <= end) {
                val rawSize = buf.getInt(pos).toLong() and 0xFFFFFFFFL
                val type = String(moovBytes, pos + 4, 4, Charsets.US_ASCII)
                val headerSize = if (rawSize == 1L) 16 else 8
                val boxSize = when (rawSize) {
                    0L -> (end - pos).toLong()
                    1L -> {
                        if (pos + 16 > end) return false
                        buf.getLong(pos + 8)
                    }
                    else -> rawSize
                }
                if (boxSize < headerSize || pos + boxSize > end) return false
                val bodyStart = pos + headerSize
                val bodyEnd = (pos + boxSize).toInt()
                when (type) {
                    "moov", "trak", "mdia", "minf", "stbl", "edts", "dinf" -> {
                        if (!walk(bodyStart, bodyEnd)) return false
                    }
                    "stco" -> {
                        if (bodyStart + 8 > bodyEnd) return false
                        val count = buf.getInt(bodyStart + 4)
                        var p = bodyStart + 8
                        repeat(count) {
                            if (p + 4 > bodyEnd) return false
                            val oldOff = buf.getInt(p).toLong() and 0xFFFFFFFFL
                            val newOff = oldOff + delta
                            if (newOff > 0xFFFFFFFFL) return false
                            buf.putInt(p, newOff.toInt())
                            p += 4
                        }
                    }
                    "co64" -> {
                        if (bodyStart + 8 > bodyEnd) return false
                        val count = buf.getInt(bodyStart + 4)
                        var p = bodyStart + 8
                        repeat(count) {
                            if (p + 8 > bodyEnd) return false
                            val oldOff = buf.getLong(p)
                            buf.putLong(p, oldOff + delta)
                            p += 8
                        }
                    }
                }
                pos = bodyEnd
            }
            return true
        }
        return walk(8, moovBytes.size)
    }

    private fun copyRange(src: RandomAccessFile, offset: Long, length: Long, dst: java.io.OutputStream) {
        src.seek(offset)
        val buffer = ByteArray(64 * 1024)
        var remaining = length
        while (remaining > 0L) {
            val toRead = minOf(remaining, buffer.size.toLong()).toInt()
            val read = src.read(buffer, 0, toRead)
            if (read <= 0) break
            dst.write(buffer, 0, read)
            remaining -= read
        }
    }
}
