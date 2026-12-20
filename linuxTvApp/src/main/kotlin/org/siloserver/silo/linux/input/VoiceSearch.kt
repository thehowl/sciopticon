package org.siloserver.silo.linux.input

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.sound.sampled.AudioFileFormat
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioInputStream
import javax.sound.sampled.AudioSystem

private const val SAMPLE_RATE = 16_000

/** Optional local dictation. Only the resulting search text goes to Silo. */
internal class VoiceSearch private constructor(
    private val recorder: String, private val whisper: String, private val model: String,
) {
    companion object {
        const val MAX_SECONDS = 6

        fun configured(): VoiceSearch? {
            val model = System.getenv("SCIOPTICON_VOICE_MODEL")?.let(::File) ?: return null
            if (!model.isAbsolute || !model.isFile || !model.canRead()) return null
            val paths = System.getenv("PATH").orEmpty().split(File.pathSeparator).map(::File).filter { it.isAbsolute }
            fun tool(name: String) = paths.map { it.resolve(name) }.firstOrNull { it.isFile && it.canExecute() }?.path
            return VoiceSearch(tool("pw-record") ?: return null, tool("whisper-cli") ?: return null, model.path)
        }
    }

    // A disconnected microphone may stop producing bytes. Never block waiting
    // for the next chunk: releasing the control must close the device promptly.
    private suspend fun record(held: () -> Boolean): ByteArray = withContext(Dispatchers.IO) {
        if (!held()) return@withContext byteArrayOf()
        val pcm = ByteArray(MAX_SECONDS * SAMPLE_RATE * 2)
        var size = 0
        val process = ProcessBuilder(recorder, "--raw", "--rate=$SAMPLE_RATE", "--channels=1", "--format=s16", "-")
            .redirectError(ProcessBuilder.Redirect.DISCARD).start()
        try {
            val input = process.inputStream
            withTimeoutOrNull(MAX_SECONDS * 1000L) {
                while (held() && size < pcm.size) {
                    if (!process.isAlive) throw IOException("Recorder stopped")
                    val count = minOf(input.available(), pcm.size - size)
                    if (count > 0) size += input.readNBytes(pcm, size, count)
                    delay(20)
                }
            }
        } finally {
            process.destroyForcibly()
        }
        if (size == 0 && held()) throw IOException("No microphone input")
        pcm.copyOf(size - size % 2)
    }

    private suspend fun transcribe(pcm: ByteArray): String? = withContext(Dispatchers.IO) {
        val process = ProcessBuilder(whisper, "-m", model, "-ng", "-t", "2", "-l", "auto",
            "-nt", "-np", "-of", "/dev/null", "-f", "-")
            .redirectError(ProcessBuilder.Redirect.DISCARD).start()
        try {
            // Await pipe I/O separately so cancellation can still terminate a stuck child.
            async {
                process.outputStream.use { pipe ->
                    val format = AudioFormat(SAMPLE_RATE.toFloat(), 16, 1, true, false)
                    val audio = AudioInputStream(pcm.inputStream(), format, pcm.size / 2L)
                    AudioSystem.write(audio, AudioFileFormat.Type.WAVE, pipe)
                }
                val text = process.inputStream.bufferedReader().use { it.readText() }
                text.takeIf { process.waitFor() == 0 }
            }.await()
        } finally {
            process.destroyForcibly()
        }
    }

    // null means the helpers failed; an empty transcript leaves the old query intact.
    suspend fun recognize(held: () -> Boolean, recorded: () -> Unit): String? {
        try {
            val pcm = record(held)
            recorded()
            // Whisper can return words even for near silence. Require a quarter
            // second of input and a peak above -48 dBFS before decoding.
            val samples = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            if (samples.limit() < SAMPLE_RATE / 4 || (0 until samples.limit()).all { samples[it] in -128..128 }) return ""
            val text = withTimeoutOrNull(15_000) { transcribe(pcm) } ?: return null
            val query = text.replace(Regex("""\[[^]]*]"""), "").replace(Regex("""\s+"""), " ")
                .trim().trimEnd('.', '?', '!', '…')
            return if (query.startsWith('(') && query.endsWith(')')) "" else query
        } catch (_: IOException) {
            return null
        }
    }
}
