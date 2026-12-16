/*
 * Copyright (C) 2026 Kamil Lulko <kamil.lulko@gmail.com>
 *
 * This file is part of Guitar RackCraft.
 *
 * Guitar RackCraft is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * Guitar RackCraft is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with Guitar RackCraft. If not, see <https://www.gnu.org/licenses/>.
 */

package com.varcain.guitarrackcraft.playback

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaFormat
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.min
import kotlin.math.roundToInt

/** File formats a mix exports to: 16-bit stereo. */
enum class ExportFormat(val label: String, val extension: String, val mime: String, val description: String) {
    WAV("WAV", "wav", "audio/x-wav", "Uncompressed"),
    FLAC("FLAC", "flac", "audio/flac", "Lossless, about half the size");

    internal fun writer(out: OutputStream, rate: Int, totalFrames: Long): MixWriter = when (this) {
        WAV -> WavWriter(out, rate, totalFrames)
        FLAC -> FlacWriter(out, rate, totalFrames)
    }

    companion object {
        /** The formats this device can write. */
        fun available(): List<ExportFormat> = values().filter { it != FLAC || FlacWriter.isAvailable() }
    }
}

/** Writes exactly the frames it is told of, 16-bit interleaved stereo. */
internal interface MixWriter : Closeable {
    fun write(samples: ShortArray, frames: Int)
    /** Writes what is left; the file is complete after. */
    fun finish()
}

/** Float to 16-bit with triangular dither, so quiet parts fade out smoothly. */
internal class Pcm16Converter {
    private var seed = 0x2545F491

    private fun random(): Float {
        seed = seed xor (seed shl 13)
        seed = seed xor (seed ushr 17)
        seed = seed xor (seed shl 5)
        return (seed and 0xFFFF) / 65536f
    }

    fun convert(src: FloatArray, frames: Int, dst: ShortArray) {
        for (i in 0 until frames * 2) {
            val v = (src[i] * 32767f + random() - random()).roundToInt()
            dst[i] = v.coerceIn(-32768, 32767).toShort()
        }
    }
}

private class WavWriter(private val out: OutputStream, rate: Int, totalFrames: Long) : MixWriter {
    private var bytes = ByteArray(0)

    init {
        val dataSize = totalFrames * 4
        if (dataSize > 0xFFFFFFFFL - 36) throw IOException("Too long for a WAV file")
        val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        h.put("RIFF".toByteArray()).putInt((36 + dataSize).toInt()).put("WAVE".toByteArray())
        h.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(2).putInt(rate).putInt(rate * 4)
            .putShort(4).putShort(16)
        h.put("data".toByteArray()).putInt(dataSize.toInt())
        out.write(h.array())
    }

    override fun write(samples: ShortArray, frames: Int) {
        val n = frames * 2
        if (bytes.size < n * 2) bytes = ByteArray(n * 2)
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(samples, 0, n)
        out.write(bytes, 0, n * 2)
    }

    override fun finish() = out.flush()
    override fun close() {}
}

/**
 * FLAC by the platform's encoder. Its first output is the stream header,
 * written as is but for the length, known here and not to the encoder.
 */
private class FlacWriter(private val out: OutputStream, private val rate: Int, private val totalFrames: Long) : MixWriter {
    private val codec: MediaCodec
    private val info = MediaCodec.BufferInfo()
    private var headerWritten = false
    private var formatHeader: ByteArray? = null
    private var framesQueued = 0L
    private var released = false

    init {
        val name = MediaCodecList(MediaCodecList.REGULAR_CODECS).findEncoderForFormat(format(rate))
            ?: throw IOException("This device has no FLAC encoder")
        codec = MediaCodec.createByCodecName(name)
        try {
            codec.configure(format(rate), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
        } catch (e: Exception) {
            codec.release()
            throw e
        }
    }

    override fun write(samples: ShortArray, frames: Int) {
        val total = frames * 2
        var offset = 0
        while (offset < total) {
            val index = codec.dequeueInputBuffer(TIMEOUT_US)
            if (index >= 0) {
                val buf = codec.getInputBuffer(index) ?: throw IOException("FLAC encoder input")
                buf.clear()
                val n = min(buf.capacity() / 4 * 2, total - offset)
                buf.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(samples, offset, n)
                codec.queueInputBuffer(index, 0, n * 2, timeUs(), 0)
                framesQueued += n / 2
                offset += n
            }
            drain(untilEnd = false)
        }
    }

    override fun finish() {
        var queued = false
        var tries = 0
        while (!queued) {
            val index = codec.dequeueInputBuffer(TIMEOUT_US)
            if (index >= 0) {
                codec.queueInputBuffer(index, 0, 0, timeUs(), MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                queued = true
            } else if (++tries > MAX_WAITS) {
                throw IOException("FLAC encoder stopped taking input")
            }
            drain(untilEnd = false)
        }
        drain(untilEnd = true)
        out.flush()
    }

    override fun close() {
        if (released) return
        released = true
        runCatching { codec.stop() }
        codec.release()
    }

    private fun timeUs() = framesQueued * 1_000_000L / rate

    private fun drain(untilEnd: Boolean) {
        var waits = 0
        while (true) {
            val index = codec.dequeueOutputBuffer(info, if (untilEnd) TIMEOUT_US else 0)
            when {
                index == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (!untilEnd) return
                    if (++waits > MAX_WAITS) throw IOException("FLAC encoder stopped")
                }
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    codec.outputFormat.getByteBuffer("csd-0")?.let { b ->
                        formatHeader = ByteArray(b.remaining()).also { b.duplicate().get(it) }
                    }
                }
                index >= 0 -> {
                    val buf = codec.getOutputBuffer(index) ?: throw IOException("FLAC encoder output")
                    val bytes = ByteArray(info.size)
                    buf.position(info.offset)
                    buf.get(bytes)
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
                        writeHeader(bytes)
                    } else if (bytes.isNotEmpty()) {
                        if (!headerWritten) writeHeader(formatHeader ?: throw IOException("FLAC encoder gave no header"))
                        out.write(bytes)
                    }
                    codec.releaseOutputBuffer(index, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                }
            }
        }
    }

    private fun writeHeader(raw: ByteArray) {
        if (headerWritten) return
        val header = if (raw.size >= 4 && String(raw, 0, 4, Charsets.US_ASCII) == "fLaC") raw.copyOf()
        else "fLaC".toByteArray(Charsets.US_ASCII) + raw
        // The first block is STREAMINFO (type 0, 34 bytes from byte 8): its
        // total samples are 36 bits from the low nibble of byte 21
        if (header.size >= 42 && header[4].toInt() and 0x7F == 0) {
            header[21] = ((header[21].toInt() and 0xF0) or ((totalFrames ushr 32).toInt() and 0x0F)).toByte()
            header[22] = (totalFrames ushr 24).toByte()
            header[23] = (totalFrames ushr 16).toByte()
            header[24] = (totalFrames ushr 8).toByte()
            header[25] = totalFrames.toByte()
        }
        out.write(header)
        headerWritten = true
    }

    companion object {
        private const val TIMEOUT_US = 10_000L
        private const val MAX_WAITS = 500

        fun format(rate: Int): MediaFormat =
            MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_FLAC, rate, 2).apply {
                setInteger(MediaFormat.KEY_FLAC_COMPRESSION_LEVEL, 5)
                setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 64 * 1024)
            }

        fun isAvailable(): Boolean = runCatching {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).findEncoderForFormat(format(48000)) != null
        }.getOrDefault(false)
    }
}

/** Reads a 16-bit stereo WAV: the mix the engine recorded. */
internal class WavPcmReader(file: File) : Closeable {
    private val raf = RandomAccessFile(file, "r")
    private val dataOffset: Long
    /** Frames in the file. */
    val frames: Long
    private var bytes = ByteArray(0)

    init {
        val head = ByteArray(12)
        raf.readFully(head)
        if (String(head, 0, 4, Charsets.US_ASCII) != "RIFF" || String(head, 8, 4, Charsets.US_ASCII) != "WAVE") {
            throw IOException("Not a WAV file")
        }
        var offset = 12L
        var data = -1L
        var size = 0L
        var format: ByteBuffer? = null
        val chunk = ByteArray(8)
        while (offset + 8 <= raf.length()) {
            raf.seek(offset)
            raf.readFully(chunk)
            val id = String(chunk, 0, 4, Charsets.US_ASCII)
            val length = ByteBuffer.wrap(chunk, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFFFFFFL
            if (id == "fmt ") {
                val f = ByteArray(16)
                raf.readFully(f)
                format = ByteBuffer.wrap(f).order(ByteOrder.LITTLE_ENDIAN)
            } else if (id == "data") {
                data = offset + 8
                size = min(length, raf.length() - data)
                break
            }
            offset += 8 + length + (length and 1)
        }
        if (format == null || data < 0) throw IOException("Broken WAV file")
        if (format.getShort(0).toInt() != 1 || format.getShort(2).toInt() != 2 || format.getShort(14).toInt() != 16) {
            throw IOException("Not 16-bit stereo")
        }
        dataOffset = data
        frames = size / 4
    }

    /** Reads [count] frames from [start] into [dst]; silence outside the file. */
    fun read(start: Long, count: Int, dst: ShortArray) {
        dst.fill(0, 0, count * 2)
        val from = maxOf(start, 0L)
        val to = minOf(start + count, frames)
        if (to <= from) return
        val n = (to - from).toInt()
        if (bytes.size < n * 4) bytes = ByteArray(n * 4)
        raf.seek(dataOffset + from * 4)
        raf.readFully(bytes, 0, n * 4)
        ByteBuffer.wrap(bytes, 0, n * 4).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            .get(dst, ((from - start) * 2).toInt(), n * 2)
    }

    override fun close() = raf.close()
}
