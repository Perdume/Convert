package com.convert.app

import android.content.Context
import android.util.Log
import com.chaquo.python.PyException
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import com.convert.lokit.LoEngine
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * 변환 경로 (서버 app/convert.py 와 같은 규칙, 엔진만 기기 안에 있음)
 *
 *   HWP → PDF/DOCX/TXT        : pyhwp(HWP→ODT) → LibreOffice
 *   문서·슬라이드 → PDF        : LibreOffice
 *   문서 → DOCX/TXT, 슬라이드 → PPTX : LibreOffice (편집 가능한 결과)
 *   그 밖의 → PPTX/DOCX/HWPX   : PDF로 만든 뒤 페이지를 이미지로 배치 (Python)
 *   → 이미지 묶음              : PDF 페이지를 PNG로 그려 ZIP
 *   PDF 암호                  : PdfBox-Android, 오피스 암호 : LibreOffice
 *
 * 이 클래스는 엔진 프로세스(:engine)의 [EngineService] 안에서만 쓴다.
 */
class Converter(private val context: Context) {

    class NeedPassword(val wrongPassword: Boolean) : Exception()
    class UserError(message: String) : Exception(message)

    private val py: Python by lazy {
        if (!Python.isStarted()) Python.start(AndroidPlatform(context))
        Python.getInstance()
    }
    private val mod by lazy { py.getModule("convert_py") }

    fun engineBundled() = LoEngine.isBundled(context)

    /** 엔진을 미리 띄워 첫 변환을 빠르게 */
    fun warmUp() {
        runCatching { if (engineBundled()) LoEngine.init(context) }
        runCatching { mod }
    }

    /**
     * @param work 이 작업 전용 임시 폴더 (호출한 쪽이 지운다)
     * @return 결과 파일 (work 안에 있음)
     */
    /** 지금 작업의 비밀번호 — 구형 DOC/PPT·ODF처럼 열 때 LibreOffice가 묻는 경우에 넘긴다 */
    private var password: String? = null

    fun convert(input: File, target: Target, password: String?, work: File, progress: (String) -> Unit): File {
        this.password = password
        try {
            return convertInner(input, target, password, work, progress)
        } finally {
            this.password = null
        }
    }

    private fun convertInner(input: File, target: Target, password: String?, work: File, progress: (String) -> Unit): File {
        work.mkdirs()
        var src = input
        var fmt = Formats.detect(src) ?: throw UserError("지원하지 않는 파일 형식입니다.")

        // 1) 암호 풀기
        if (fmt == SrcFormat.PDF && PdfTools.isEncrypted(src)) {
            progress("암호 푸는 중…")
            val plain = File(work, "unlocked.pdf")
            try {
                PdfTools.decrypt(context, src, password, plain)
            } catch (e: PdfTools.PdfPasswordRequired) {
                throw NeedPassword(e.wrongPassword)
            }
            src = plain
        }
        if (fmt == SrcFormat.ENCRYPTED_OFFICE) {
            progress("암호 푸는 중…")
            src = unlockOffice(src, password, work)
            fmt = Formats.detect(src) ?: throw UserError("암호를 풀었지만 문서 형식을 알 수 없습니다.")
        }

        val out = File(work, "result.${target.ext}")
        when (target) {
            Target.PDF -> return toPdf(src, fmt, work, progress)

            Target.DOCX -> when {
                fmt == SrcFormat.HWP -> lo(hwpToOdt(src, work, progress), out, "docx", progress)
                fmt.isText -> lo(src, out, "docx", progress)
                else -> pagesTo("pages_to_docx", toPdf(src, fmt, work, progress), out, work, progress)
            }

            Target.PPTX -> when {
                fmt.isSlides -> lo(src, out, "pptx", progress)
                else -> pagesTo("pages_to_pptx", toPdf(src, fmt, work, progress), out, work, progress)
            }

            Target.HWPX -> pagesTo("pages_to_hwpx", toPdf(src, fmt, work, progress), out, work, progress)

            Target.IMAGES -> {
                val pages = render(toPdf(src, fmt, work, progress), work, progress)
                ZipOutputStream(out.outputStream()).use { z ->
                    pages.forEachIndexed { i, p ->
                        z.putNextEntry(ZipEntry("page_%03d.png".format(i + 1)))
                        p.png.inputStream().use { it.copyTo(z) }
                        z.closeEntry()
                    }
                }
            }

            Target.TXT -> when {
                fmt == SrcFormat.PDF -> {
                    progress("글자 뽑는 중…")
                    PdfTools.extractText(context, src, out)
                }
                fmt == SrcFormat.HWP -> lo(hwpToOdt(src, work, progress), out, "txt", progress)
                fmt.isText -> lo(src, out, "txt", progress)
                else -> throw UserError("이 형식은 텍스트로 바꿀 수 없습니다.")
            }
        }
        return out
    }

    private fun toPdf(src: File, fmt: SrcFormat, work: File, progress: (String) -> Unit): File {
        val out = File(work, "result.pdf")
        return when {
            fmt == SrcFormat.PDF -> src
            fmt == SrcFormat.IMAGE -> {
                progress("PDF 만드는 중…")
                PdfTools.imageToPdf(src, out); out
            }
            fmt == SrcFormat.HWP -> lo(hwpToOdt(src, work, progress), out, "pdf", progress)
            fmt.isText || fmt.isSlides -> lo(src, out, "pdf", progress)
            else -> throw UserError("지원하지 않는 입력 형식입니다.")
        }
    }

    private fun hwpToOdt(src: File, work: File, progress: (String) -> Unit): File {
        progress("한글 문서 읽는 중…")
        val odt = File(work, "hwp.odt")
        try {
            mod.callAttr("hwp_to_odt", src.path, odt.path)
        } catch (e: PyException) {
            Log.w(TAG, "hwp_to_odt failed", e)
            throw UserError("한글(HWP) 파일을 읽지 못했습니다. 암호가 걸렸거나(배포용 문서 포함) 지원하지 않는 버전일 수 있습니다." + detail(e))
        }
        if (!odt.exists() || odt.length() == 0L) throw UserError("한글(HWP) 파일을 읽지 못했습니다.")
        return odt
    }

    private fun lo(src: File, out: File, format: String, progress: (String) -> Unit): File {
        progress(if (format == "pdf") "PDF 만드는 중…" else "변환하는 중…")
        try {
            LoEngine.convert(context, withExtension(src, out.parentFile!!), out, format, password)
        } catch (e: LoEngine.EngineUnavailable) {
            throw UserError((e.message ?: "문서 엔진을 쓸 수 없습니다.") + (e.cause?.let { detail(it) } ?: ""))
        } catch (e: LoEngine.PasswordRequired) {
            throw NeedPassword(e.wrongPassword)
        } catch (e: LoEngine.ConversionFailed) {
            throw UserError(e.message ?: "변환하지 못했습니다.")
        }
        return out
    }

    /**
     * 고른 파일은 확장자 없이("src") 복사해 두는데, LibreOffice는 텍스트·RTF 같은 형식을
     * 확장자로 알아본다. 내용으로 판별한 형식의 확장자를 붙인 이름으로 넘긴다.
     */
    private fun withExtension(src: File, work: File): File {
        if (src.extension.isNotEmpty()) return src
        val fmt = Formats.detect(src) ?: return src
        if (fmt == SrcFormat.ENCRYPTED_OFFICE || fmt == SrcFormat.IMAGE) return src
        val named = File(work, "input.${fmt.ext}")
        if (!named.exists()) src.copyTo(named)
        return named
    }

    /** 암호 걸린 오피스 문서를 비밀번호로 열어 같은 계열의 평문 파일로 저장 */
    private fun unlockOffice(src: File, password: String?, work: File): File {
        if (password == null) throw NeedPassword(wrongPassword = false)
        for (ext in listOf("docx", "pptx")) {
            val out = File(work, "unlocked.$ext")
            try {
                LoEngine.convert(context, src, out, ext, password)
                return out
            } catch (e: LoEngine.PasswordRequired) {
                throw NeedPassword(e.wrongPassword)
            } catch (e: LoEngine.EngineUnavailable) {
                throw UserError(e.message ?: "문서 엔진을 쓸 수 없습니다.")
            } catch (_: LoEngine.ConversionFailed) {
                // 워드가 아니면 파워포인트로 다시 시도
            }
        }
        throw UserError("암호는 맞지만 문서를 열지 못했습니다.")
    }

    private fun render(pdf: File, work: File, progress: (String) -> Unit): List<PdfTools.Page> =
        PdfTools.renderPages(pdf, File(work, "pages")) { i, n -> progress("페이지 그리는 중… ($i/$n)") }

    private fun pagesTo(fn: String, pdf: File, out: File, work: File, progress: (String) -> Unit) {
        val pages = render(pdf, work, progress)
        progress("문서 만드는 중…")
        val arg = pages.map { arrayOf(it.png.path, it.widthPt.toString(), it.heightPt.toString()) }.toTypedArray()
        try {
            mod.callAttr(fn, arg, out.path)
        } catch (e: PyException) {
            Log.w(TAG, "$fn failed", e)
            throw UserError("결과 문서를 만들지 못했습니다." + detail(e))
        }
    }

    /** 원인을 찾을 수 있게 실제 오류의 마지막 줄을 안내 문구 뒤에 붙인다 (휴대폰만으로는 로그를 볼 수 없어서). */
    private fun detail(e: Throwable): String {
        val line = e.message?.trim()?.lineSequence()?.lastOrNull { it.isNotBlank() }?.take(300)
        return if (line.isNullOrEmpty()) "" else "\n[자세히] $line"
    }

    companion object {
        private const val TAG = "Converter"
    }
}
