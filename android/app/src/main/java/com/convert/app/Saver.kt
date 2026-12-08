package com.convert.app

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import java.io.File

/** 변환 결과를 '다운로드/문서변환기' 폴더에 저장한다. */
object Saver {
    const val FOLDER = "문서변환기"

    /** 안드로이드 9 이하에서만 저장 권한이 필요하다 */
    val needsLegacyPermission get() = Build.VERSION.SDK_INT < 29

    /** @return 다른 앱에서 열거나 공유할 수 있는 주소 */
    fun save(context: Context, result: File, fileName: String, mime: String): Uri =
        if (Build.VERSION.SDK_INT >= 29) saveMediaStore(context, result, fileName, mime)
        else saveLegacy(context, result, fileName)

    private fun saveMediaStore(context: Context, result: File, fileName: String, mime: String): Uri {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$FOLDER")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("다운로드 폴더에 저장할 수 없습니다.")
        try {
            resolver.openOutputStream(uri)!!.use { out -> result.inputStream().use { it.copyTo(out) } }
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (t: Throwable) {
            resolver.delete(uri, null, null)
            throw t
        }
        return uri
    }

    @Suppress("DEPRECATION")
    private fun saveLegacy(context: Context, result: File, fileName: String): Uri {
        val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), FOLDER)
        dir.mkdirs()
        val dest = uniqueFile(dir, fileName)
        result.copyTo(dest)
        return FileProvider.getUriForFile(context, "${context.packageName}.files", dest)
    }

    private fun uniqueFile(dir: File, name: String): File {
        var f = File(dir, name)
        if (!f.exists()) return f
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var i = 1
        while (f.exists()) f = File(dir, "$base ($i)$ext").also { i++ }
        return f
    }
}
