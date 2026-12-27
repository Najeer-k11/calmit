package com.ndev.calmit

import android.content.ContentValues
import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.RingtoneManager
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import java.io.FileDescriptor
import java.io.IOException
import java.nio.ByteOrder
import kotlin.math.abs

enum class ToneType(val ringtoneType: Int, val folder: String, val column: String) {
    RINGTONE(RingtoneManager.TYPE_RINGTONE, Environment.DIRECTORY_RINGTONES, MediaStore.Audio.Media.IS_RINGTONE),
    ALARM(RingtoneManager.TYPE_ALARM, Environment.DIRECTORY_ALARMS, MediaStore.Audio.Media.IS_ALARM),
    NOTIFICATION(
        RingtoneManager.TYPE_NOTIFICATION, Environment.DIRECTORY_NOTIFICATIONS,
        MediaStore.Audio.Media.IS_NOTIFICATION
    )
}

/** Reads songs, and cuts a part of one into a new sound file. Call from a background thread. */
object RingtoneMaker {
    private const val TIMEOUT_US = 10_000L
    private const val FADE_MS = 600

    private class Pcm(val samples: ShortArray, val size: Int, val rate: Int, val channels: Int)

    /** Fills [peaks] (0..1) for the whole song, a bit at a time so it can be shown while reading. */
    fun readPeaks(context: Context, song: Song, peaks: FloatArray, isActive: () -> Boolean) {
        val totalUs = maxOf(1L, song.durationMs * 1000)
        decode(context, song.uri, 0, Long.MAX_VALUE, isActive) { data, size, rate, channels, timeUs ->
            for (i in 0 until size step channels) {
                val at = timeUs + (i / channels) * 1_000_000L / rate
                val bucket = (at * peaks.size / totalUs).toInt().coerceIn(0, peaks.size - 1)
                val value = abs(data[i].toInt()) / 32768f
                if (value > peaks[bucket]) peaks[bucket] = value
            }
        }
    }

    /** Saves the chosen part as an AAC file that the phone lists among its own sounds. */
    fun save(context: Context, song: Song, startMs: Long, endMs: Long, fade: Boolean, type: ToneType): Uri {
        val pcm = readClip(context, song, startMs, endMs)
        if (fade) fade(pcm)

        val resolver = context.contentResolver
        val name = song.title.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), " ").trim().take(60).ifEmpty { "Song" }
        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, "$name - Calmit.m4a")
            put(MediaStore.Audio.Media.TITLE, "$name - Calmit")
            put(MediaStore.Audio.Media.MIME_TYPE, "audio/mp4")
            put(MediaStore.Audio.Media.RELATIVE_PATH, "${type.folder}/Calmit")
            put(type.column, 1)
            put(MediaStore.Audio.Media.IS_MUSIC, 0)
            put(MediaStore.Audio.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
            ?: throw IOException("Could not create the file")
        try {
            val file = resolver.openFileDescriptor(uri, "rw") ?: throw IOException("Could not open the file")
            file.use { encode(pcm, it.fileDescriptor) }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }, null, null)
            return uri
        } catch (e: Exception) {
            resolver.delete(uri, null, null) // don't leave half a file behind
            throw e
        }
    }

    private fun readClip(context: Context, song: Song, startMs: Long, endMs: Long): Pcm {
        var out = ShortArray(0)
        var size = 0
        var outRate = 0
        var outChannels = 0
        decode(context, song.uri, startMs * 1000, endMs * 1000, { true }) { data, count, rate, channels, _ ->
            // AAC takes at most 48 kHz here, so halve (or quarter) very high rates.
            val divide = (rate + 47_999) / 48_000
            if (outRate == 0) {
                outRate = rate / divide
                outChannels = minOf(channels, 2)
                out = ShortArray(((endMs - startMs + 500) * outRate / 1000 * outChannels).toInt())
            }
            var frame = 0
            while ((frame + divide) * channels <= count) {
                for (c in 0 until outChannels) {
                    var sum = 0
                    for (d in 0 until divide) sum += data[(frame + d) * channels + c]
                    if (size < out.size) out[size++] = (sum / divide).toShort()
                }
                frame += divide
            }
        }
        if (size == 0) throw IOException("No sound in this part")
        return Pcm(out, size, outRate, outChannels)
    }

    private fun fade(pcm: Pcm) {
        val frames = pcm.size / pcm.channels
        val length = minOf(FADE_MS * pcm.rate / 1000, frames / 2)
        for (f in 0 until length) {
            val gain = f / length.toFloat()
            for (c in 0 until pcm.channels) {
                val head = f * pcm.channels + c
                val tail = (frames - 1 - f) * pcm.channels + c
                pcm.samples[head] = (pcm.samples[head] * gain).toInt().toShort()
                pcm.samples[tail] = (pcm.samples[tail] * gain).toInt().toShort()
            }
        }
    }

    private fun decode(
        context: Context, uri: Uri, startUs: Long, endUs: Long, isActive: () -> Boolean,
        onPcm: (data: ShortArray, size: Int, rate: Int, channels: Int, timeUs: Long) -> Unit
    ) {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(context, uri, null)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: throw IOException("No audio track")
            extractor.selectTrack(track)
            val input = extractor.getTrackFormat(track)
            codec = MediaCodec.createDecoderByType(input.getString(MediaFormat.KEY_MIME)!!)
            codec.configure(input, null, null, 0)
            codec.start()
            if (startUs > 0) extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)

            var format = codec.outputFormat
            var data = ShortArray(0)
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            while (isActive()) {
                if (!inputDone) {
                    val index = codec.dequeueInputBuffer(TIMEOUT_US)
                    if (index >= 0) {
                        val size = extractor.readSampleData(codec.getInputBuffer(index)!!, 0)
                        if (size < 0 || extractor.sampleTime > endUs) {
                            codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(index, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val index = codec.dequeueOutputBuffer(info, TIMEOUT_US)
                if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) format = codec.outputFormat
                if (index < 0) continue

                val rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                val isFloat = format.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                    format.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                val buffer = codec.getOutputBuffer(index)!!.order(ByteOrder.nativeOrder())
                buffer.position(info.offset).limit(info.offset + info.size)
                val count = info.size / if (isFloat) 4 else 2
                if (data.size < count) data = ShortArray(count)
                if (isFloat) {
                    val floats = buffer.asFloatBuffer()
                    for (i in 0 until count) data[i] = (floats.get(i).coerceIn(-1f, 1f) * 32767).toInt().toShort()
                } else {
                    buffer.asShortBuffer().get(data, 0, count)
                }
                val last = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                val timeUs = info.presentationTimeUs
                codec.releaseOutputBuffer(index, false)

                // Compressed audio comes in blocks, so trim the first and last block exactly.
                val frames = count / channels
                val skip = ((startUs - timeUs) * rate / 1_000_000).coerceIn(0, frames.toLong()).toInt()
                val keep = if (endUs == Long.MAX_VALUE) frames
                else ((endUs - timeUs) * rate / 1_000_000).coerceIn(0, frames.toLong()).toInt()
                if (keep > skip) {
                    if (skip > 0) data.copyInto(data, 0, skip * channels, keep * channels)
                    onPcm(data, (keep - skip) * channels, rate, channels, timeUs + skip * 1_000_000L / rate)
                }
                if (last) break
            }
        } finally {
            codec?.release()
            extractor.release()
        }
    }

    private fun encode(pcm: Pcm, file: FileDescriptor) {
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, pcm.rate, pcm.channels).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 96_000 * pcm.channels)
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        val muxer = MediaMuxer(file, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            val info = MediaCodec.BufferInfo()
            var track = -1
            var pos = 0
            var inputDone = false
            while (true) {
                if (!inputDone) {
                    val index = codec.dequeueInputBuffer(TIMEOUT_US)
                    if (index >= 0) {
                        val buffer = codec.getInputBuffer(index)!!.order(ByteOrder.nativeOrder())
                        val room = buffer.remaining() / 2 / pcm.channels * pcm.channels
                        val count = minOf(room, pcm.size - pos)
                        val timeUs = pos / pcm.channels * 1_000_000L / pcm.rate
                        buffer.asShortBuffer().put(pcm.samples, pos, count)
                        pos += count
                        inputDone = pos >= pcm.size
                        codec.queueInputBuffer(
                            index, 0, count * 2, timeUs, if (inputDone) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0
                        )
                    }
                }
                val index = codec.dequeueOutputBuffer(info, TIMEOUT_US)
                if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    track = muxer.addTrack(codec.outputFormat)
                    muxer.start()
                }
                if (index < 0) continue
                val config = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                if (info.size > 0 && !config) muxer.writeSampleData(track, codec.getOutputBuffer(index)!!, info)
                codec.releaseOutputBuffer(index, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
            muxer.stop()
        } finally {
            codec.release()
            muxer.release()
        }
    }
}
