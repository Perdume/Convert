package com.convert.lokit

import android.content.Context
import android.util.Log
import org.libreoffice.kit.Document
import org.libreoffice.kit.LibreOfficeKit
import org.libreoffice.kit.Office
import java.io.File

/**
 * 기기 안의 LibreOffice(LibreOfficeKit)로 문서를 변환한다.
 * 엔진 자체는 앱에 들어 있지 않고, 내려받은 엔진 팩([EnginePack])에서 불러온다.
 *
 * - LibreOffice는 프로세스당 하나만 띄울 수 있고 동시에 한 문서씩만 다룰 수 있다.
 *   그래서 모든 호출을 이 객체의 lock 으로 순서대로 처리한다.
 * - 무거운 문서에서 엔진이 죽어도 화면이 같이 죽지 않도록, 이 클래스는
 *   별도 프로세스(:engine)에서 도는 서비스 안에서만 쓴다.
 */
object LoEngine {
    private const val TAG = "LoEngine"

    // LibreOfficeKitEnums.h
    private const val LOK_FEATURE_DOCUMENT_PASSWORD = 1L shl 0
    private const val LOK_CALLBACK_DOCUMENT_PASSWORD = 20
    private const val LOK_CALLBACK_DOCUMENT_PASSWORD_TO_MODIFY = 21

    class EngineUnavailable(message: String, cause: Throwable? = null) : Exception(message, cause)
    class PasswordRequired(val wrongPassword: Boolean) : Exception(
        if (wrongPassword) "비밀번호가 맞지 않습니다." else "암호가 걸린 문서입니다. 비밀번호를 입력해 주세요."
    )
    class ConversionFailed(message: String) : Exception(message)

    private val lock = Any()
    private var office: Office? = null
    private var initError: Throwable? = null

    // 문서를 여는 동안 비밀번호 요청 콜백이 참고하는 값
    @Volatile private var pendingPassword: String? = null
    @Volatile private var passwordAsked = 0

    /** 검증된 엔진 팩이 설치되어 있는지 */
    fun isInstalled(context: Context): Boolean = EnginePack.isInstalled(context)

    fun init(context: Context) {
        synchronized(lock) {
            if (office != null) return
            initError?.let { throw EngineUnavailable("문서 엔진을 시작하지 못했습니다.", it) }
            // 엔진이 아직 없을 때는 오류를 기억해 두지 않는다 — 내려받은 뒤 다시 시도할 수 있어야 한다
            if (!EnginePack.isInstalled(context)) {
                throw EngineUnavailable("문서 엔진이 아직 없습니다. 첫 화면에서 '엔진 다운로드'를 눌러 주세요.")
            }
            try {
                val t0 = System.currentTimeMillis()
                val assets = EnginePack.assets(context)
                unpackAssets(context, assets)
                val pack = EnginePack.packFile(context).path
                try {
                    LibreOfficeKit.init(context.applicationContext, pack, assets, EnginePack.libPrefixInPack(context))
                } catch (e: UnsatisfiedLinkError) {
                    // 팩 안의 .so 를 바로 불러오지 못하는 기기: 풀어 놓고 다시
                    Log.w(TAG, "loading libraries from inside the pack failed, extracting", e)
                    LibreOfficeKit.init(context.applicationContext, pack, assets, EnginePack.extractLibs(context))
                }
                if (!LibreOfficeKit.isInitialized()) throw IllegalStateException("LibreOfficeKit init failed")
                val o = Office(LibreOfficeKit.getLibreOfficeKitHandle())
                o.setOptionalFeatures(LOK_FEATURE_DOCUMENT_PASSWORD)
                o.setMessageCallback { type, payload -> onOfficeMessage(o, type, payload) }
                office = o
                Log.i(TAG, "LibreOfficeKit ready in ${System.currentTimeMillis() - t0} ms")
            } catch (t: Throwable) {
                initError = t
                Log.e(TAG, "LibreOfficeKit init failed", t)
                throw EngineUnavailable("문서 엔진을 시작하지 못했습니다.", t)
            }
        }
    }

    /**
     * 엔진 팩의 assets/unpack 안의 파일(sofficerc, 형식 정보 rdb, 글꼴, fonts.conf)을 앱 데이터 폴더로 푼다.
     * 엔진은 이 파일들을 팩 안이 아니라 실제 파일로 읽는다 (LibreOffice 뷰어 앱이 하던 일).
     * 엔진 버전이 바뀌었을 때만 다시 푼다.
     */
    private fun unpackAssets(context: Context, assets: android.content.res.AssetManager) {
        val dataDir = File(context.applicationInfo.dataDir)
        val stamp = File(dataDir, "program/.unpacked")
        val version = EnginePack.CURRENT.apkSha256
        if (stamp.exists() && stamp.readText() == version) return
        stamp.delete()
        copyAssetDir(assets, "unpack", dataDir)
        stamp.parentFile?.mkdirs()
        stamp.writeText(version)
    }

    private fun copyAssetDir(assets: android.content.res.AssetManager, assetPath: String, target: File) {
        val children = assets.list(assetPath).orEmpty()
        if (children.isEmpty()) {   // 파일
            target.parentFile?.mkdirs()
            assets.open(assetPath).use { input -> target.outputStream().use { input.copyTo(it) } }
        } else {
            children.forEach { copyAssetDir(assets, "$assetPath/$it", File(target, it)) }
        }
    }

    private fun onOfficeMessage(o: Office, type: Int, payload: String?) {
        when (type) {
            LOK_CALLBACK_DOCUMENT_PASSWORD -> {
                passwordAsked++
                // 같은 문서에서 두 번째로 묻는다 = 앞서 준 비밀번호가 틀림 → 중단(null)
                val pwd = if (passwordAsked == 1) pendingPassword else null
                o.setDocumentPassword(payload, pwd)
            }
            // "수정용 비밀번호"만 걸린 문서는 읽기 전용으로 열면 되므로 비밀번호 없이 진행
            LOK_CALLBACK_DOCUMENT_PASSWORD_TO_MODIFY -> o.setDocumentPassword(payload, null)
        }
    }

    /**
     * [input] 을 열어 [format] 으로 [output] 에 저장한다.
     *
     * @param format LibreOfficeKit 형식 이름: "pdf", "docx", "pptx", "odt", "txt" 등
     * @param password 암호 걸린 문서의 비밀번호 (없으면 null)
     */
    fun convert(context: Context, input: File, output: File, format: String, password: String? = null) {
        init(context)
        synchronized(lock) {
            val o = office ?: throw EngineUnavailable("문서 엔진이 준비되지 않았습니다.")
            output.delete()
            pendingPassword = password
            passwordAsked = 0
            val doc: Document? = try {
                o.documentLoad(input.toURI().toString().replace("file:/", "file:///"))
            } finally {
                pendingPassword = null
            }
            if (doc == null) {
                if (passwordAsked > 0) throw PasswordRequired(wrongPassword = password != null)
                val err = runCatching { o.error }.getOrNull().orEmpty()
                Log.w(TAG, "documentLoad failed: $err")
                throw ConversionFailed("문서를 열지 못했습니다. 파일이 손상되었거나 지원하지 않는 형식일 수 있습니다." + detail(err))
            }
            try {
                val ok = doc.saveAs(output.toURI().toString().replace("file:/", "file:///"), format, filterOptions(format))
                if (ok == 0 || !output.exists() || output.length() == 0L) {
                    val err = runCatching { o.error }.getOrNull().orEmpty()
                    Log.w(TAG, "saveAs($format) failed: $err")
                    throw ConversionFailed("변환 결과를 저장하지 못했습니다." + detail(err))
                }
            } finally {
                doc.destroy()
            }
        }
    }

    private fun detail(err: String): String = if (err.isBlank()) "" else "\n[자세히] ${err.trim().take(300)}"

    /** 형식별 저장 옵션. 비워 두면 LibreOffice 기본값(데스크톱 --convert-to 와 같음). */
    @Suppress("UNUSED_PARAMETER")
    private fun filterOptions(format: String): String = ""
}
