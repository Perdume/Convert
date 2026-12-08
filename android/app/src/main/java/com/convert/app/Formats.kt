package com.convert.app

import java.io.File
import java.io.RandomAccessFile
import java.util.zip.ZipFile

/** 입력 형식 — 확장자가 아니라 파일 내용(매직 바이트)으로 판별한다. */
enum class SrcFormat(val label: String, val ext: String) {
    HWP("한글(HWP)", "hwp"),
    DOC("워드(DOC)", "doc"),
    DOCX("워드(DOCX)", "docx"),
    ODT("문서(ODT)", "odt"),
    RTF("서식 문서(RTF)", "rtf"),
    TXT("텍스트", "txt"),
    PPT("파워포인트(PPT)", "ppt"),
    PPTX("파워포인트(PPTX)", "pptx"),
    ODP("프레젠테이션(ODP)", "odp"),
    PDF("PDF", "pdf"),
    IMAGE("이미지", "img"),
    /** 암호 걸린 MS 오피스 파일: 열어 보기 전에는 워드인지 파워포인트인지 모른다 */
    ENCRYPTED_OFFICE("암호 걸린 오피스 문서", "office");

    val isText get() = this in setOf(DOC, DOCX, ODT, RTF, TXT)
    val isSlides get() = this in setOf(PPT, PPTX, ODP)
}

/** 결과 형식 */
enum class Target(val label: String, val ext: String, val mime: String) {
    PDF("PDF", "pdf", "application/pdf"),
    DOCX("워드(DOCX)", "docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
    PPTX("파워포인트(PPTX)", "pptx", "application/vnd.openxmlformats-officedocument.presentationml.presentation"),
    HWPX("한글(HWPX)", "hwpx", "application/hwp+zip"),
    IMAGES("이미지 묶음(ZIP)", "zip", "application/zip"),
    TXT("텍스트(TXT)", "txt", "text/plain");

    companion object {
        fun of(name: String) = entries.first { it.name == name }
    }
}

object Formats {

    /** 이 입력으로 만들 수 있는 결과 형식 (같은 형식으로의 변환은 뺀다) */
    fun targetsFor(src: SrcFormat): List<Target> = Target.entries.filter { t ->
        when (t) {
            Target.PDF -> src != SrcFormat.PDF
            Target.DOCX -> src != SrcFormat.DOCX
            Target.PPTX -> src != SrcFormat.PPTX
            Target.HWPX -> true
            Target.IMAGES -> true
            Target.TXT -> src != SrcFormat.TXT && src != SrcFormat.IMAGE && !src.isSlides
        }
    }

    fun detect(file: File): SrcFormat? {
        val head = ByteArray(8)
        val n = RandomAccessFile(file, "r").use { it.read(head) }
        if (n < 4) return null
        fun starts(vararg b: Int) = b.indices.all { i -> i < n && (head[i].toInt() and 0xFF) == b[i] }

        return when {
            starts(0x25, 0x50, 0x44, 0x46) -> SrcFormat.PDF                         // %PDF
            starts(0xD0, 0xCF, 0x11, 0xE0, 0xA1, 0xB1, 0x1A, 0xE1) -> detectOle(file) // OLE (HWP/DOC/PPT)
            starts(0x50, 0x4B, 0x03, 0x04) -> detectZip(file)                        // ZIP (DOCX/PPTX/ODF)
            starts(0x7B, 0x5C, 0x72, 0x74, 0x66) -> SrcFormat.RTF                    // {\rtf
            starts(0x89, 0x50, 0x4E, 0x47) || starts(0xFF, 0xD8, 0xFF) -> SrcFormat.IMAGE
            looksLikeText(file) -> SrcFormat.TXT
            else -> null
        }
    }

    /** OLE 복합 문서(HWP·DOC·PPT): 안에 든 스트림 이름으로 종류를 가른다. */
    private fun detectOle(file: File): SrcFormat? {
        val names = runCatching { oleEntryNames(file) }.getOrNull() ?: return null
        fun has(name: String) = name in names
        return when {
            has("\u0005HwpSummaryInformation") || has("FileHeader") && has("BodyText") -> SrcFormat.HWP
            has("EncryptionInfo") || has("EncryptedPackage") -> SrcFormat.ENCRYPTED_OFFICE
            has("WordDocument") -> SrcFormat.DOC
            has("PowerPoint Document") -> SrcFormat.PPT
            else -> null
        }
    }

    /**
     * OLE 파일의 디렉터리(스트림 목록)를 읽는다. 디렉터리는 파일 어디에나 있을 수 있어서
     * (워드는 보통 파일 끝에 둔다) 머리말이 가리키는 위치를 FAT 사슬을 따라가며 읽는다.
     */
    private fun oleEntryNames(file: File): Set<String>? = RandomAccessFile(file, "r").use { raf ->
        val le = java.nio.ByteOrder.LITTLE_ENDIAN
        val head = ByteArray(512)
        raf.readFully(head)
        val h = java.nio.ByteBuffer.wrap(head).order(le)
        val shift = h.getShort(30).toInt()
        if (shift != 9 && shift != 12) return null
        val ss = 1 shl shift
        val per = ss / 4
        val length = raf.length()

        fun sector(n: Int): java.nio.ByteBuffer? {
            val off = (n.toLong() + 1) * ss
            if (n < 0 || off + ss > length) return null
            val b = ByteArray(ss)
            raf.seek(off)
            raf.readFully(b)
            return java.nio.ByteBuffer.wrap(b).order(le)
        }

        // FAT 섹터 위치 목록: 머리말의 109개 + 이어지는 DIFAT 섹터
        val fatSectors = ArrayList<Int>()
        for (i in 0 until 109) h.getInt(76 + 4 * i).let { if (it >= 0) fatSectors += it }
        var difat = h.getInt(68)
        var guard = 0
        while (difat >= 0 && guard++ < 4096) {
            val d = sector(difat) ?: break
            for (i in 0 until per - 1) d.getInt(4 * i).let { if (it >= 0) fatSectors += it }
            difat = d.getInt(4 * (per - 1))
        }
        val fatCache = HashMap<Int, java.nio.ByteBuffer?>()
        fun next(s: Int): Int {
            val idx = s / per
            if (idx >= fatSectors.size) return -2
            val f = fatCache.getOrPut(idx) { sector(fatSectors[idx]) } ?: return -2
            return f.getInt(4 * (s % per))
        }

        val names = HashSet<String>()
        var s = h.getInt(48)
        guard = 0
        while (s >= 0 && guard++ < 8192) {
            val d = sector(s) ?: break
            for (e in 0 until ss / 128) {
                val base = e * 128
                val len = d.getShort(base + 64).toInt()      // 이름 길이(바이트, 끝의 0 포함)
                val type = d.get(base + 66).toInt()          // 0 = 빈 항목
                if (type != 0 && len in 2..64) names += String(d.array(), base, len - 2, Charsets.UTF_16LE)
            }
            s = next(s)
        }
        names
    }

    private fun detectZip(file: File): SrcFormat? = runCatching {
        ZipFile(file).use { z ->
            val mime = z.getEntry("mimetype")?.let { e -> z.getInputStream(e).use { it.readBytes().decodeToString().trim() } }
            when {
                mime == "application/vnd.oasis.opendocument.text" -> SrcFormat.ODT
                mime == "application/vnd.oasis.opendocument.presentation" -> SrcFormat.ODP
                z.getEntry("word/document.xml") != null -> SrcFormat.DOCX
                z.getEntry("ppt/presentation.xml") != null -> SrcFormat.PPTX
                else -> null
            }
        }
    }.getOrNull()

    private fun looksLikeText(file: File): Boolean {
        val buf = file.inputStream().use { it.readNBytesCompat(4096) }
        if (buf.isEmpty()) return false
        if (buf.any { it.toInt() == 0 }) return false
        return runCatching { Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(trimPartialUtf8(buf))); true }
            .getOrDefault(false)
    }

    private fun java.io.InputStream.readNBytesCompat(n: Int): ByteArray {
        val buf = ByteArray(n)
        var off = 0
        while (off < n) {
            val r = read(buf, off, n - off)
            if (r <= 0) break
            off += r
        }
        return buf.copyOf(off)
    }

    /** 4KB에서 잘린 UTF-8 글자 조각은 무시 */
    private fun trimPartialUtf8(b: ByteArray): ByteArray {
        var end = b.size
        var i = b.size - 1
        var back = 0
        while (i >= 0 && back < 3 && (b[i].toInt() and 0xC0) == 0x80) { i--; back++ }
        if (i >= 0 && (b[i].toInt() and 0xC0) == 0xC0) end = i
        return b.copyOf(end)
    }
}
