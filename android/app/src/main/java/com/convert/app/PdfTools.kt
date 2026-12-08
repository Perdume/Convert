package com.convert.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.ParcelFileDescriptor
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.text.PDFTextStripper
import java.io.File
import java.io.FileOutputStream

/** PDF 다루기: 페이지 그리기(안드로이드 내장), 암호 해제·글자 추출(PdfBox-Android) */
object PdfTools {
    const val RENDER_DPI = 150
    const val MAX_PAGES = 300

    data class Page(val png: File, val widthPt: Float, val heightPt: Float)

    class PdfPasswordRequired(val wrongPassword: Boolean) : Exception(
        if (wrongPassword) "비밀번호가 맞지 않습니다." else "암호가 걸린 PDF입니다. 비밀번호를 입력해 주세요."
    )

    private var pdfboxReady = false
    private fun pdfbox(context: Context) {
        if (!pdfboxReady) {
            PDFBoxResourceLoader.init(context.applicationContext)
            pdfboxReady = true
        }
    }

    /** 열기 암호가 걸린 PDF인지 (안드로이드 PdfRenderer는 암호 PDF를 못 연다) */
    fun isEncrypted(pdf: File): Boolean = try {
        ParcelFileDescriptor.open(pdf, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
            PdfRenderer(fd).close()
        }
        false
    } catch (_: SecurityException) {
        true
    }

    /** 사용자가 입력한 비밀번호로 암호를 풀어 [out] 에 평문 PDF로 저장한다. */
    fun decrypt(context: Context, pdf: File, password: String?, out: File) {
        pdfbox(context)
        if (password == null) throw PdfPasswordRequired(wrongPassword = false)
        val doc = try {
            PDDocument.load(pdf, password)
        } catch (_: InvalidPasswordException) {
            throw PdfPasswordRequired(wrongPassword = true)
        }
        doc.use {
            it.isAllSecurityToBeRemoved = true
            it.save(out)
        }
    }

    fun extractText(context: Context, pdf: File, out: File) {
        pdfbox(context)
        PDDocument.load(pdf).use { doc ->
            out.writeText(PDFTextStripper().getText(doc), Charsets.UTF_8)
        }
    }

    /** 각 페이지를 PNG로 그린다 (흰 배경, [RENDER_DPI] 해상도). */
    fun renderPages(pdf: File, dir: File, onProgress: (Int, Int) -> Unit = { _, _ -> }): List<Page> {
        dir.mkdirs()
        ParcelFileDescriptor.open(pdf, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
            PdfRenderer(fd).use { renderer ->
                val count = renderer.pageCount
                if (count == 0) throw IllegalArgumentException("페이지가 없는 PDF입니다.")
                if (count > MAX_PAGES) throw IllegalArgumentException("페이지 수가 너무 많습니다. (최대 ${MAX_PAGES}페이지)")
                return (0 until count).map { i ->
                    onProgress(i + 1, count)
                    renderer.openPage(i).use { page ->
                        // page.width/height 는 포인트(1/72인치) 단위
                        val scale = RENDER_DPI / 72f
                        val w = (page.width * scale).toInt().coerceAtLeast(1)
                        val h = (page.height * scale).toInt().coerceAtLeast(1)
                        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                        bmp.eraseColor(Color.WHITE)
                        page.render(bmp, null, Matrix().apply { setScale(scale, scale) }, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                        val f = File(dir, "page_%03d.png".format(i + 1))
                        FileOutputStream(f).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                        bmp.recycle()
                        Page(f, page.width.toFloat(), page.height.toFloat())
                    }
                }
            }
        }
    }

    /** 사진 한 장을 A4 한 페이지 PDF로 (사진 방향에 맞춰 세로/가로, 여백 없이 가운데 맞춤). */
    fun imageToPdf(image: File, out: File) {
        val bmp = decodeImage(image) ?: throw IllegalArgumentException("이미지를 열 수 없습니다.")
        val landscape = bmp.width > bmp.height
        val pw = if (landscape) 842 else 595
        val ph = if (landscape) 595 else 842
        val pdf = PdfDocument()
        try {
            val page = pdf.startPage(PdfDocument.PageInfo.Builder(pw, ph, 1).create())
            val s = minOf(pw / bmp.width.toFloat(), ph / bmp.height.toFloat())
            val dw = bmp.width * s
            val dh = bmp.height * s
            val dst = RectF((pw - dw) / 2, (ph - dh) / 2, (pw + dw) / 2, (ph + dh) / 2)
            page.canvas.drawColor(Color.WHITE)
            page.canvas.drawBitmap(bmp, null, dst, null)
            pdf.finishPage(page)
            FileOutputStream(out).use { pdf.writeTo(it) }
        } finally {
            pdf.close()
            bmp.recycle()
        }
    }

    private fun decodeImage(f: File): Bitmap? =
        if (Build.VERSION.SDK_INT >= 28) {
            // ImageDecoder 는 사진의 회전 정보(EXIF)를 반영해 준다
            runCatching {
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(f)) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    val longest = maxOf(info.size.width, info.size.height)
                    if (longest > 4000) decoder.setTargetSampleSize((longest + 3999) / 4000)
                }
            }.getOrNull()
        } else {
            BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = 1 })
        }
}
