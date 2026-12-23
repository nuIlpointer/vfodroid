package com.bandscope.sdr.desktop

import com.bandscope.sdr.platform.AudioOutput
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.SourceDataLine

/** 既定の再生デバイスへのモノラル PCM16 出力 */
internal class WindowsAudioOutput private constructor(private val line: SourceDataLine) : AudioOutput {
    companion object {
        private const val BUFFER_MS = 120

        fun open(sampleRate: Int): WindowsAudioOutput? = runCatching {
            val format = AudioFormat(sampleRate.toFloat(), 16, 1, true, false)
            val line = AudioSystem.getSourceDataLine(format)
            line.open(format, sampleRate * 2 * BUFFER_MS / 1000)
            WindowsAudioOutput(line)
        }.getOrNull()
    }

    private var bytes = ByteArray(0)

    override fun start() = line.start()

    override fun write(samples: ShortArray, count: Int): Int {
        if (bytes.size != count * 2) bytes = ByteArray(count * 2)
        for (i in 0 until count) {
            val v = samples[i].toInt()
            bytes[2 * i] = v.toByte()
            bytes[2 * i + 1] = (v shr 8).toByte()
        }
        val written = line.write(bytes, 0, bytes.size)
        // デバイスが外れると書き切れずに戻る
        return if (written == bytes.size) count else -1
    }

    override fun pauseAndFlush() {
        runCatching {
            line.stop()
            line.flush()
        }
    }

    override fun release() {
        pauseAndFlush()
        runCatching { line.close() }
    }
}
