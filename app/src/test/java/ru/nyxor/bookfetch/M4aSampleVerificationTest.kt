package ru.nyxor.bookfetch

import java.io.File
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class M4aSampleVerificationTest {
    @get:Rule val temp = TemporaryFolder()
    private fun ints(vararg v: Int) = ByteBuffer.allocate(v.size*4).apply { v.forEach { putInt(it) } }.array()
    private fun box(name: String, vararg payload: ByteArray): ByteArray {
        val body = ByteArrayOutputStream().apply { payload.forEach { write(it) } }.toByteArray()
        return ints(body.size+8)+name.toByteArray(Charsets.ISO_8859_1)+body
    }
    @Test fun realAacContainerUsesPacketTableVerifier() = runBlocking {
        fun command(vararg args: String): String {
            val process = ProcessBuilder(*args).redirectErrorStream(true).start()
            val output = process.inputStream.bufferedReader().use { it.readText() }
            assertEquals(output,0,process.waitFor())
            return output
        }
        org.junit.Assume.assumeTrue(runCatching {
            command("ffmpeg","-version"); command("ffprobe","-version"); true
        }.getOrDefault(false))
        val file = File(temp.newFolder(),"real.m4a")
        command("ffmpeg","-v","error","-f","lavfi","-i","sine=frequency=440:sample_rate=22050",
            "-frames:a","10","-c:a","aac","-use_editlist","0",file.absolutePath)
        val packetJson = org.json.JSONObject(command("ffprobe","-v","error","-select_streams","a:0",
            "-show_packets","-show_entries","packet=pos,size","-of","json",file.absolutePath))
            .getJSONArray("packets")
        val digest = MessageDigest.getInstance("SHA-256")
        java.io.RandomAccessFile(file,"r").use { input ->
            for (i in 0 until packetJson.length()) {
                val packet = packetJson.getJSONObject(i)
                val size = packet.getInt("size")
                input.seek(packet.getLong("pos"))
                val data = ByteArray(size).also { input.readFully(it) }
                digest.update(ints(size))
                digest.update(data)
            }
        }
        // AAC encoder delay can add one priming packet even with -frames:a 10.
        // ffprobe independently supplies the actual packet count and byte ranges.
        assertTrue("Unexpected AAC packet count: " + packetJson.length(),packetJson.length() in 10..11)
        val expected = digest.digest()
        var rejection = ""
        val verified = M4aSampleVerification.verify(file,22050,packetJson.length().toLong(),
            expected,{_,_->},{},onRejected = { rejection = it })
        assertTrue("Real AAC rejected: " + rejection,verified)
    }

    @Test fun verifiesSampleLayoutPayloadAndTimeline() = runBlocking {
        val first = byteArrayOf(1,2,3)
        val second = byteArrayOf(4,5)
        val digest = MessageDigest.getInstance("SHA-256").digest(ints(3)+first+ints(2)+second)
        fun fixture(delta:Int=1024,offsetAdjustment:Int=0,corrupt:Boolean=false,roll:Boolean=false,invalidRoll:Boolean=false): File {
            val ftyp = box("ftyp","M4A ".toByteArray())
            val mdat = box("mdat",if(corrupt) byteArrayOf(1,2,9) else first,second)
            val stbl = box("stbl",
                box("stsd",ints(0,1),box("mp4a",ByteArray(28))),
                box("stsz",ints(0,0,2,3,2)),
                box("stsc",ints(0,1,1,2,1)),
                box("stco",ints(0,1,ftyp.size+8+offsetAdjustment)),
                box("stts",ints(0,1,2,delta)),
                if (roll) box("sgpd",ints(0x01000000,0x726f6c6c,2,1),byteArrayOf(-1,-1)) else byteArrayOf(),
                if (roll) box("sbgp",ints(0,0x726f6c6c,1,if (invalidRoll) 1 else 2,1)) else byteArrayOf())
            val moov = box("moov",box("trak",box("mdia",
                box("mdhd",ints(0,0,0,22050,2048)),
                box("hdlr",ints(0,0),"soun".toByteArray()),
                box("minf",stbl))))
            return File(temp.newFolder(),"test.m4a").apply { writeBytes(ftyp+mdat+moov) }
        }
        suspend fun valid(file:File) = M4aSampleVerification.verify(file,22050,2,digest,{_,_->},{})
        assertTrue(valid(fixture()))
        assertTrue(valid(fixture(roll=true)))
        assertFalse(valid(fixture(roll=true,invalidRoll=true)))
        assertFalse(valid(fixture(corrupt=true)))
        assertFalse(valid(fixture(delta=1023)))
        assertFalse(valid(fixture(offsetAdjustment=1)))
    }
}
