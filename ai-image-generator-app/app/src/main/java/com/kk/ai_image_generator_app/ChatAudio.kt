package com.kk.ai_image_generator_app

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal class ChatRecording @SuppressLint("MissingPermission") constructor() {
    private val sampleRate = 16_000
    private val size = AudioRecord.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
    private val recorder = AudioRecord(
        MediaRecorder.AudioSource.MIC, sampleRate, AudioFormat.CHANNEL_IN_MONO,
        AudioFormat.ENCODING_PCM_16BIT, maxOf(size, 4096)
    )
    private val pcm = ByteArrayOutputStream()
    private val worker: Thread
    @Volatile private var capturing = true

    init {
        try {
            recorder.startRecording()
        } catch (cause: RuntimeException) {
            recorder.release()
            throw cause
        }
        worker = Thread({
            val buffer = ByteArray(4096)
            try {
                while (capturing && pcm.size() < 115 * sampleRate * 2) {
                    val count = recorder.read(buffer, 0, buffer.size)
                    if (count <= 0) break
                    pcm.write(buffer, 0, count)
                }
            } finally {
                recorder.stop()
                recorder.release()
            }
        }, "chat-recording").apply { start() }
    }

    fun stop() {
        capturing = false
    }

    fun write(directory: File): File {
        worker.join()
        val content = pcm.toByteArray()
        if (content.isEmpty()) throw IOException("没有录到声音")
        val wav = File.createTempFile("chat-voice", ".wav", directory)
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".toByteArray()).putInt(36 + content.size)
            .put("WAVEfmt ".toByteArray()).putInt(16).putShort(1).putShort(1)
            .putInt(sampleRate).putInt(sampleRate * 2).putShort(2).putShort(16)
            .put("data".toByteArray()).putInt(content.size)
        try {
            wav.outputStream().use { output ->
                output.write(header.array())
                output.write(content)
            }
            return wav
        } catch (cause: IOException) {
            wav.delete()
            throw cause
        }
    }
}

internal fun playChatAudio(input: InputStream, cancelled: () -> Boolean) {
    val rate = 24_000
    val minimum = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
    val track = AudioTrack.Builder()
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
        .setAudioFormat(AudioFormat.Builder().setSampleRate(rate)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
        .setBufferSizeInBytes(maxOf(minimum, 4096))
        .build()
    try {
        track.play()
        val buffer = ByteArray(4096)
        var trailing = 0
        var frames = 0
        while (!cancelled()) {
            val count = input.read(buffer, trailing, buffer.size - trailing)
            if (count < 0) break
            val length = count + trailing
            val bytes = length - length % 2
            var offset = 0
            while (offset < bytes && !cancelled()) {
                val written = track.write(buffer, offset, bytes - offset, AudioTrack.WRITE_BLOCKING)
                if (written <= 0) throw IOException("无法播放朗读音频")
                offset += written
            }
            frames += offset / 2
            trailing = length - bytes
            if (trailing > 0) buffer[0] = buffer[bytes]
        }
        while (!cancelled() && track.playbackHeadPosition < frames) Thread.sleep(30)
    } finally {
        track.release()
    }
}
