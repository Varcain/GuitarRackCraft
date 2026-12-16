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

package com.varcain.guitarrackcraft.engine

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Decodes audio in any format Android's media codecs read (MP3, AAC/M4A,
 * FLAC, Ogg Vorbis, Opus, AMR, WAV of any bit depth...) to the WAV the
 * engine's reader loads: 32-bit integer PCM at the file's own rate, which
 * the engine resamples on load. Stereo stays stereo, so a backing track
 * keeps its image; more channels than two are mixed to mono.
 */
object AudioDecoder {
    private const val TIMEOUT_US = 10_000L
    private const val WAV_HEADER_BYTES = 44

    /** The engine's WAV reader refuses more samples than this (kMaxWavSamples). */
    private const val MAX_SAMPLES = 100_000_000L

    @Throws(IOException::class)
    fun decodeToWav(context: Context, uri: Uri, out: File) {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            try {
                extractor.setDataSource(context, uri, null)
            } catch (e: IOException) {
                throw IOException("unsupported file format", e)
            }
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: throw IOException("no audio in this file")
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            val mime = format.getString(MediaFormat.KEY_MIME)!!

            val decoder = try {
                MediaCodec.createDecoderByType(mime)
            } catch (e: Exception) {
                throw IOException("no decoder for $mime on this device", e)
            }
            codec = decoder
            // No float output requested: for WAV and FLAC the extractor hands
            // over PCM and the raw decoder passes it through unconverted, yet
            // reports whatever encoding was asked for. Each output buffer's
            // format says what it holds.
            decoder.configure(format, null, null, 0)
            decoder.start()

            var sampleRate = 0
            var channels = 0  // of the WAV: 1 or 2
            var frames = 0L
            BufferedOutputStream(FileOutputStream(out)).use { stream ->
                stream.write(ByteArray(WAV_HEADER_BYTES))  // written at the end
                val info = MediaCodec.BufferInfo()
                var inputDone = false
                while (true) {
                    if (!inputDone) {
                        val inIndex = decoder.dequeueInputBuffer(TIMEOUT_US)
                        if (inIndex >= 0) {
                            val size = extractor.readSampleData(decoder.getInputBuffer(inIndex)!!, 0)
                            if (size < 0) {
                                decoder.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                decoder.queueInputBuffer(inIndex, 0, size, extractor.sampleTime, 0)
                                extractor.advance()
                            }
                        }
                    }
                    val outIndex = decoder.dequeueOutputBuffer(info, TIMEOUT_US)
                    if (outIndex < 0) continue
                    val outFormat = decoder.getOutputFormat(outIndex)
                    if (sampleRate == 0) sampleRate = outFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    if (channels == 0) {
                        channels = if (outFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT) == 2) 2 else 1
                    }
                    val buffer = decoder.getOutputBuffer(outIndex)!!.order(ByteOrder.LITTLE_ENDIAN)
                    frames += writeFrames(buffer, outFormat, channels, stream)
                    decoder.releaseOutputBuffer(outIndex, false)
                    if (frames * channels > MAX_SAMPLES) throw IOException("too long to load")
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
            }
            if (frames == 0L) throw IOException("no audio in this file")
            RandomAccessFile(out, "rw").use { it.write(wavHeader(sampleRate, channels, frames)) }
        } finally {
            runCatching { codec?.stop() }
            codec?.release()
            extractor.release()
        }
    }

    /**
     * Writes one output buffer as 32-bit samples in [outChannels] channels:
     * mono gets every channel mixed, stereo the first two (or the one, twice).
     * Returns the frames written.
     */
    private fun writeFrames(
        buffer: ByteBuffer,
        format: MediaFormat,
        outChannels: Int,
        stream: BufferedOutputStream
    ): Int {
        val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        val encoding = if (format.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
            format.getInteger(MediaFormat.KEY_PCM_ENCODING)
        } else {
            AudioFormat.ENCODING_PCM_16BIT
        }
        val bytesPerSample = when (encoding) {
            AudioFormat.ENCODING_PCM_8BIT -> 1
            AudioFormat.ENCODING_PCM_24BIT_PACKED -> 3
            AudioFormat.ENCODING_PCM_FLOAT, AudioFormat.ENCODING_PCM_32BIT -> 4
            else -> 2
        }
        val frameCount = buffer.remaining() / (bytesPerSample * channels)
        val pcm = ByteBuffer.allocate(frameCount * outChannels * 4).order(ByteOrder.LITTLE_ENDIAN)
        val frame = FloatArray(channels)
        repeat(frameCount) {
            for (c in 0 until channels) frame[c] = readSample(buffer, encoding)
            if (outChannels == 1) {
                pcm.putInt(toInt32(frame.sum() / channels))
            } else {
                pcm.putInt(toInt32(frame[0]))
                pcm.putInt(toInt32(frame[if (channels > 1) 1 else 0]))
            }
        }
        stream.write(pcm.array())
        return frameCount
    }

    private fun toInt32(sample: Float): Int = (sample.coerceIn(-1f, 1f) * Int.MAX_VALUE).toInt()

    private fun readSample(buffer: ByteBuffer, encoding: Int): Float = when (encoding) {
        AudioFormat.ENCODING_PCM_FLOAT -> buffer.float
        AudioFormat.ENCODING_PCM_32BIT -> buffer.int / 2147483648f
        AudioFormat.ENCODING_PCM_24BIT_PACKED -> {
            val low = buffer.get().toInt() and 0xFF
            val mid = buffer.get().toInt() and 0xFF
            val high = buffer.get().toInt()  // sign-extends
            ((high shl 16) or (mid shl 8) or low) / 8388608f
        }
        AudioFormat.ENCODING_PCM_8BIT -> ((buffer.get().toInt() and 0xFF) - 128) / 128f
        else -> buffer.short / 32768f
    }

    private fun wavHeader(sampleRate: Int, channels: Int, frames: Long): ByteArray {
        val blockAlign = 4 * channels
        val dataBytes = (frames * blockAlign).toInt()
        return ByteBuffer.allocate(WAV_HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(36 + dataBytes); put("WAVE".toByteArray())
            put("fmt ".toByteArray()); putInt(16)
            putShort(1)                       // PCM
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(sampleRate * blockAlign)   // byte rate
            putShort(blockAlign.toShort())
            putShort(32)                      // bits per sample
            put("data".toByteArray()); putInt(dataBytes)
        }.array()
    }
}
