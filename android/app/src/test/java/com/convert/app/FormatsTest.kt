package com.convert.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class FormatsTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun file(bytes: ByteArray) = tmp.newFile().apply { writeBytes(bytes) }

    private fun zip(vararg entries: Pair<String, String>): File = tmp.newFile().also { f ->
        ZipOutputStream(f.outputStream()).use { z ->
            entries.forEach { (name, body) -> z.putNextEntry(ZipEntry(name)); z.write(body.toByteArray()); z.closeEntry() }
        }
    }

    /**
     * 최소한의 OLE 파일을 만든다. [dirSector] 번째 섹터에 디렉터리를 두어
     * "디렉터리가 파일 뒤쪽에 있는 큰 파일"도 흉내 낸다. 항목은 4개까지.
     */
    private fun ole(vararg names: String, dirSector: Int = 0): File {
        val le = java.nio.ByteOrder.LITTLE_ENDIAN
        val buf = java.nio.ByteBuffer.allocate(512 * (dirSector + 2)).order(le)
        buf.put(byteArrayOf(0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte(), 0xA1.toByte(), 0xB1.toByte(), 0x1A, 0xE1.toByte()))
        buf.putShort(30, 9)                 // 섹터 크기 512
        buf.putInt(48, dirSector)           // 디렉터리 첫 섹터
        buf.putInt(68, -2)                  // DIFAT 사슬 없음
        for (i in 0 until 109) buf.putInt(76 + 4 * i, -1)
        val dir = 512 * (dirSector + 1)
        names.forEachIndexed { i, n ->
            val raw = n.toByteArray(Charsets.UTF_16LE)
            val base = dir + i * 128
            for (j in raw.indices) buf.put(base + j, raw[j])
            buf.putShort(base + 64, (raw.size + 2).toShort())
            buf.put(base + 66, 2)           // 스트림
        }
        return file(buf.array())
    }

    @Test fun pdf() = assertEquals(SrcFormat.PDF, Formats.detect(file("%PDF-1.7\n...".toByteArray())))
    @Test fun rtf() = assertEquals(SrcFormat.RTF, Formats.detect(file("{\\rtf1\\ansi hello}".toByteArray())))
    @Test fun text() = assertEquals(SrcFormat.TXT, Formats.detect(file("안녕하세요 hello\n".toByteArray())))
    @Test fun png() = assertEquals(SrcFormat.IMAGE, Formats.detect(file(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0, 0, 0, 0))))
    @Test fun binaryJunk() = assertNull(Formats.detect(file(byteArrayOf(1, 2, 0, 4, 5, 6))))

    @Test fun docx() = assertEquals(SrcFormat.DOCX, Formats.detect(zip("word/document.xml" to "<w/>")))
    @Test fun pptx() = assertEquals(SrcFormat.PPTX, Formats.detect(zip("ppt/presentation.xml" to "<p/>")))
    @Test fun odt() = assertEquals(SrcFormat.ODT, Formats.detect(zip("mimetype" to "application/vnd.oasis.opendocument.text")))
    @Test fun odp() = assertEquals(SrcFormat.ODP, Formats.detect(zip("mimetype" to "application/vnd.oasis.opendocument.presentation")))

    @Test fun hwp() = assertEquals(SrcFormat.HWP, Formats.detect(ole("FileHeader", "BodyText", "\u0005HwpSummaryInformation")))
    @Test fun hwpWithoutSummary() = assertEquals(SrcFormat.HWP, Formats.detect(ole("Root Entry", "FileHeader", "BodyText")))
    /** 워드는 디렉터리를 파일 끝에 둔다 — 5MB 뒤에 있어도 찾아야 한다 */
    @Test fun bigDoc() = assertEquals(SrcFormat.DOC, Formats.detect(ole("Root Entry", "WordDocument", dirSector = 10_000)))
    @Test fun xlsIsUnsupported() = assertNull(Formats.detect(ole("Root Entry", "Workbook")))
    @Test fun doc() = assertEquals(SrcFormat.DOC, Formats.detect(ole("WordDocument", "1Table")))
    @Test fun ppt() = assertEquals(SrcFormat.PPT, Formats.detect(ole("PowerPoint Document", "Current User")))
    @Test fun encrypted() = assertEquals(SrcFormat.ENCRYPTED_OFFICE, Formats.detect(ole("EncryptionInfo", "EncryptedPackage")))

    @Test fun hwpx() = assertEquals(SrcFormat.HWPX, Formats.detect(zip("mimetype" to "application/hwp+zip", "Contents/section0.xml" to "<s/>")))
    @Test fun hwpxWithoutMimetype() = assertEquals(SrcFormat.HWPX, Formats.detect(zip("Contents/section0.xml" to "<s/>")))
    @Test fun ott() = assertEquals(SrcFormat.OTT, Formats.detect(zip("mimetype" to "application/vnd.oasis.opendocument.text-template")))
    @Test fun odg() = assertEquals(SrcFormat.ODG, Formats.detect(zip("mimetype" to "application/vnd.oasis.opendocument.graphics")))

    @Test fun gif() = assertEquals(SrcFormat.IMAGE, Formats.detect(file("GIF89a\u0001\u0000\u0001\u0000".toByteArray(Charsets.ISO_8859_1))))
    @Test fun webp() = assertEquals(SrcFormat.IMAGE, Formats.detect(file("RIFF\u0010\u0000\u0000\u0000WEBPVP8 ".toByteArray(Charsets.ISO_8859_1))))
    @Test fun bmp() = assertEquals(SrcFormat.IMAGE, Formats.detect(file("BM\u0036\u0010\u0000\u0000\u0000\u0000\u0000\u0000\u0036\u0000".toByteArray(Charsets.ISO_8859_1))))
    @Test fun heic() = assertEquals(SrcFormat.IMAGE, Formats.detect(file("\u0000\u0000\u0000\u0018ftypheic\u0000\u0000\u0000\u0000mif1heic".toByteArray(Charsets.ISO_8859_1))))
    /** MP4 동영상도 ftyp 로 시작하지만 사진이 아니다 */
    @Test fun mp4IsNotImage() = assertNull(Formats.detect(file("\u0000\u0000\u0000\u0018ftypisom\u0000\u0000\u0002\u0000isomiso2".toByteArray(Charsets.ISO_8859_1))))

    @Test fun html() = assertEquals(SrcFormat.HTML, Formats.detect(file("<!DOCTYPE html>\n<html><body>안녕</body></html>".toByteArray())))
    @Test fun htmlFragment() = assertEquals(SrcFormat.HTML, Formats.detect(file("\uFEFF<HTML><HEAD></HEAD><BODY>x</BODY></HTML>".toByteArray())))
    @Test fun svg() = assertEquals(SrcFormat.SVG, Formats.detect(file("<?xml version=\"1.0\"?>\n<svg xmlns=\"http://www.w3.org/2000/svg\"/>".toByteArray())))
    @Test fun fodt() = assertEquals(SrcFormat.FODT, Formats.detect(file(
        "<?xml version=\"1.0\"?><office:document office:mimetype=\"application/vnd.oasis.opendocument.text\">".toByteArray())))
    /** 한국어 윈도우 메모장 파일 (CP949) */
    @Test fun cp949Text() {
        val f = file("안녕하세요. 메모장에서 저장한 글입니다.\r\n".toByteArray(java.nio.charset.Charset.forName("x-windows-949")))
        assertEquals(SrcFormat.TXT, Formats.detect(f))
        assertEquals("x-windows-949", Formats.textCharset(f.readBytes())!!.name())
    }
    @Test fun utf16Text() = assertEquals(SrcFormat.TXT, Formats.detect(file(byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + "한글".toByteArray(Charsets.UTF_16LE))))
    @Test fun xmlIsPlainText() = assertEquals(SrcFormat.TXT, Formats.detect(file("<?xml version=\"1.0\"?><data><x>1</x></data>".toByteArray())))

    @Test fun targets() {
        assertFalse(Target.HWPX in Formats.targetsFor(SrcFormat.HWPX))
        assertTrue(Target.PDF in Formats.targetsFor(SrcFormat.HWPX))
        assertFalse(Target.TXT in Formats.targetsFor(SrcFormat.ODG))
        assertFalse(Target.PDF in Formats.targetsFor(SrcFormat.PDF))
        assertTrue(Target.DOCX in Formats.targetsFor(SrcFormat.HWP))
        assertFalse(Target.TXT in Formats.targetsFor(SrcFormat.PPTX))
        assertFalse(Target.PPTX in Formats.targetsFor(SrcFormat.PPTX))
    }
}
