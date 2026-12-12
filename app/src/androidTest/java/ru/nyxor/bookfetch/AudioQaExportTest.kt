package ru.nyxor.bookfetch

import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertTrue
import org.junit.Test

/** QA-only export of native outputs for host ffprobe/full-decode verification. */
class AudioQaExportTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext

    private fun fixture(name: String, dir: File) = File(dir, name).also { target ->
        instrumentation.context.assets.open(name).use { input ->
            target.outputStream().use { output -> input.copyTo(output) }
        }
    }

    @Test
    fun exportNativeOutputsForFfprobe() = runBlocking {
        assertTrue(BuildConfig.MP3_NATIVE)
        val work = File(context.cacheDir, "audio-qa-export").apply {
            deleteRecursively()
            check(mkdirs())
        }
        val output = requireNotNull(context.getExternalFilesDir("audio-qa-outputs")).apply {
            deleteRecursively()
            check(mkdirs())
        }
        try {
            val first = fixture("first.m4a", work)
            val longer = fixture("longer.m4a", work)
            withContext(Dispatchers.IO) {
                Mp3Transcoder.convert(
                    listOf(first), File(work, "cbr64.mp3"), Mp3Encoding.CBR64,
                    2L * 1024 * 1024, {}, {}
                )
                Mp3Transcoder.convert(
                    listOf(longer), File(work, "vbr4.mp3"), Mp3Encoding.VBR4,
                    8L * 1024 * 1024, {}, {}
                )
            }
            work.listFiles { file -> file.extension == "mp3" }!!.forEach { file ->
                check(file.length() > 0) { "Empty output: ${file.name}" }
                file.copyTo(File(output, file.name), overwrite = true)
            }
            check(output.resolve("cbr64.mp3").isFile)
            check(output.resolve("vbr4.mp3").isFile)
        } finally {
            work.deleteRecursively()
        }
    }
}
