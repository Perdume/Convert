package com.convert.lokit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.zip.GZIPOutputStream

class EnginePackTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    private val payload = ByteArray(3_000_000) { (it * 31 % 251).toByte() }
    private val gz = ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(payload) } }.toByteArray()
    private val spec = EnginePack.Spec(9, "https://example.invalid/x", gz.size.toLong(), sha(gz), payload.size.toLong(), sha(payload))

    @Test fun acceptsMatchingPack() {
        val out = tmp.newFile()
        assertTrue(EnginePack.gunzipVerified(gz.inputStream(), out, spec) { _, _ -> })
        assertEquals(sha(payload), sha(out.readBytes()))
    }

    @Test fun rejectsTamperedDownload() {
        val bad = gz.copyOf().also { it[it.size / 2] = (it[it.size / 2] + 1).toByte() }
        val ok = runCatching { EnginePack.gunzipVerified(bad.inputStream(), tmp.newFile(), spec) { _, _ -> } }.getOrDefault(false)
        assertFalse(ok)
    }

    @Test fun rejectsDifferentContentWithValidGzip() {
        val other = ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(ByteArray(3_000_000)) } }.toByteArray()
        assertFalse(EnginePack.gunzipVerified(other.inputStream(), tmp.newFile(), spec) { _, _ -> })
    }

    @Test fun rejectsTrailingGarbage() {
        val ok = runCatching {
            EnginePack.gunzipVerified((gz + byteArrayOf(1, 2, 3)).inputStream(), tmp.newFile(), spec) { _, _ -> }
        }.getOrDefault(false)
        assertFalse(ok)
    }

    @Test fun rejectsOversizedPayload() {
        val big = ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(payload + payload) } }.toByteArray()
        assertFalse(EnginePack.gunzipVerified(big.inputStream(), tmp.newFile(), spec) { _, _ -> })
    }
}
