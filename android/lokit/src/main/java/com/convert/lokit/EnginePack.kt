package com.convert.lokit

import android.content.Context
import android.content.res.AssetManager
import android.os.StatFs
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import java.util.zip.ZipFile

/**
 * 엔진 팩 — LibreOffice 엔진(.so)과 데이터(assets)를 담은, 코드 없는 APK 형식의 파일.
 * 소스와 빌드 방법: https://github.com/Perdume/Converter-Core
 *
 * 앱에는 엔진이 들어 있지 않다. 처음 한 번 엔진 팩을 내려받아 앱 전용 저장소에 두고 불러 쓴다.
 * 내려받은 파일은 아래 [Spec] 에 적힌 SHA-256 과 같을 때만 엔진으로 쓴다 —
 * 이 앱 빌드가 알고 있는 바로 그 엔진만 실행된다.
 */
object EnginePack {

    data class Spec(
        val version: Int,
        val url: String,
        /** 내려받는 파일(.apk.gz) */
        val downloadSize: Long,
        val downloadSha256: String,
        /** 압축을 푼 엔진 팩(.apk) */
        val apkSize: Long,
        val apkSha256: String,
    )

    /** 이 앱 빌드가 쓰는 엔진. 값은 Converter-Core 의 engine-v<N>.json 과 같아야 한다. */
    val CURRENT = Spec(
        version = 1,
        url = "https://github.com/Perdume/Converter-Core/raw/packs/converter-core-arm64-v1.apk.gz",
        downloadSize = 62_407_598L,
        downloadSha256 = "44601ebd608a2260d72d8958cc749ef4305fe0df4c41f69a0d4d9355dd5deb42",
        apkSize = 173_543_150L,
        apkSha256 = "b142f3e26dee2044160f9fe209353842c74b79bed266b9dcfbb17384f448b9ea",
    )

    const val ABI = "arm64-v8a"

    class InstallError(message: String, cause: Throwable? = null) : Exception(message, cause)

    private fun root(context: Context) = File(context.filesDir, "engine")
    private fun dir(context: Context, spec: Spec) = File(root(context), "v${spec.version}")
    fun packFile(context: Context, spec: Spec = CURRENT) = File(dir(context, spec), "engine.apk")
    private fun marker(context: Context, spec: Spec) = File(dir(context, spec), "verified")

    /** 검증을 마친 엔진 팩이 있는지. (173MB 를 매번 다시 해시하지 않도록 표식 파일과 크기로 확인) */
    fun isInstalled(context: Context, spec: Spec = CURRENT): Boolean {
        val pack = packFile(context, spec)
        val mark = marker(context, spec)
        return pack.isFile && pack.length() == spec.apkSize &&
            mark.isFile && runCatching { mark.readText() }.getOrNull() == spec.apkSha256
    }

    /** 이 기기에서 엔진을 쓸 수 있는지 (64비트 ARM 전용) */
    fun deviceSupported(): Boolean = android.os.Build.SUPPORTED_ABIS.contains(ABI)

    /**
     * 엔진 팩을 내려받아 설치한다. 오래 걸리므로 백그라운드 스레드에서 부른다.
     * @param progress (받은 바이트, 전체 바이트)
     */
    fun download(context: Context, spec: Spec = CURRENT, progress: (Long, Long) -> Unit) {
        val conn = (URL(spec.url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 30_000
            instanceFollowRedirects = true
        }
        try {
            val code = try {
                conn.responseCode
            } catch (e: java.io.IOException) {
                throw InstallError("인터넷에 연결할 수 없습니다. 연결을 확인하고 다시 시도해 주세요.", e)
            }
            if (code != 200) throw InstallError("엔진을 내려받지 못했습니다. (서버 응답 $code)")
            conn.inputStream.use { install(context, it, spec, progress) }
        } finally {
            conn.disconnect()
        }
    }

    /**
     * .apk.gz 스트림을 읽어 압축을 풀면서 저장하고, 받은 파일과 풀린 파일의 SHA-256 을 모두 확인한다.
     * 하나라도 다르면 지우고 실패한다.
     */
    fun install(context: Context, gz: InputStream, spec: Spec = CURRENT, progress: (Long, Long) -> Unit) {
        if (!deviceSupported()) throw InstallError("이 기기는 지원하지 않습니다. (64비트 ARM 기기 전용)")
        val target = dir(context, spec)
        target.mkdirs()
        val free = StatFs(context.filesDir.path).availableBytes
        if (free < spec.apkSize + 20L * 1024 * 1024) {
            throw InstallError("저장 공간이 부족합니다. 약 ${(spec.apkSize + 20L * 1024 * 1024) / 1_000_000}MB가 필요합니다.")
        }
        val part = File(target, "engine.apk.part")
        val pack = packFile(context, spec)
        marker(context, spec).delete()
        pack.delete()

        try {
            val ok = gunzipVerified(gz, part, spec, progress)
            if (!ok) throw InstallError("받은 엔진 파일이 손상되었거나 예상과 다릅니다. 다시 시도해 주세요.")
            if (!part.renameTo(pack)) throw InstallError("엔진 파일을 저장하지 못했습니다.")
            pack.setReadOnly()
            marker(context, spec).writeText(spec.apkSha256)
            progress(spec.downloadSize, spec.downloadSize)
            cleanOldVersions(context, spec)
        } catch (e: InstallError) {
            part.delete()
            throw e
        } catch (e: java.io.IOException) {
            part.delete()
            throw InstallError("내려받는 중 연결이 끊겼습니다. 다시 시도해 주세요.", e)
        }
    }

    /**
     * [gz] 를 풀어 [part] 에 쓰면서 받은 파일·풀린 파일의 크기와 SHA-256 을 [spec] 과 비교한다.
     * (안드로이드 API를 쓰지 않아 PC에서 단위 테스트할 수 있다)
     */
    internal fun gunzipVerified(gz: InputStream, part: File, spec: Spec, progress: (Long, Long) -> Unit): Boolean {
        val gzDigest = MessageDigest.getInstance("SHA-256")
        val apkDigest = MessageDigest.getInstance("SHA-256")
        var received = 0L
        val counting = object : java.io.FilterInputStream(DigestInputStream(gz, gzDigest)) {
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                val n = super.read(b, off, len)
                if (n > 0) received += n
                return n
            }
            override fun read(): Int = super.read().also { if (it >= 0) received++ }
        }
        var written = 0L
        var lastReport = 0L
        part.outputStream().use { out ->
            GZIPInputStream(counting, 1 shl 16).use { input ->
                val buf = ByteArray(1 shl 16)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    written += n
                    if (written > spec.apkSize) return false
                    apkDigest.update(buf, 0, n)
                    out.write(buf, 0, n)
                    if (received - lastReport >= 512 * 1024) {
                        lastReport = received
                        progress(received, spec.downloadSize)
                    }
                }
                // gzip 끝 뒤에 남은 바이트까지 읽어 받은 파일 전체의 해시를 맞춘다
                while (counting.read(buf) >= 0) Unit
            }
        }
        return written == spec.apkSize &&
            received == spec.downloadSize &&
            hex(gzDigest.digest()) == spec.downloadSha256 &&
            hex(apkDigest.digest()) == spec.apkSha256
    }

    private fun cleanOldVersions(context: Context, keep: Spec) {
        root(context).listFiles()?.forEach { if (it.name != "v${keep.version}") it.deleteRecursively() }
    }

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

    /**
     * 엔진 팩의 assets 를 읽는 AssetManager.
     * 설치하지 않은 APK 파일의 리소스를 여는 공개 API(getPackageArchiveInfo + getResourcesForApplication)를 쓴다.
     */
    fun assets(context: Context, spec: Spec = CURRENT): AssetManager {
        val path = packFile(context, spec).path
        val pm = context.packageManager
        val info = pm.getPackageArchiveInfo(path, 0)
            ?: throw IllegalStateException("엔진 팩을 읽을 수 없습니다 (APK 해석 실패)")
        val app = info.applicationInfo ?: throw IllegalStateException("엔진 팩에 application 정보가 없습니다")
        app.sourceDir = path
        app.publicSourceDir = path
        return pm.getResourcesForApplication(app).assets
    }

    /** .so 를 팩 안에서 바로 불러올 때의 경로 앞부분 (압축 없이 페이지 정렬되어 들어 있다) */
    fun libPrefixInPack(context: Context, spec: Spec = CURRENT) =
        "${packFile(context, spec).path}!/lib/$ABI/"

    /** 팩 안에서 바로 불러오지 못하는 기기를 위해 .so 를 풀어 두고 그 폴더를 돌려준다. */
    fun extractLibs(context: Context, spec: Spec = CURRENT): String {
        val out = File(dir(context, spec), "lib")
        out.mkdirs()
        ZipFile(packFile(context, spec)).use { zip ->
            zip.entries().asSequence()
                .filter { it.name.startsWith("lib/$ABI/") && it.name.endsWith(".so") }
                .forEach { e ->
                    val f = File(out, e.name.substringAfterLast('/'))
                    if (!f.exists() || f.length() != e.size) {
                        zip.getInputStream(e).use { input -> f.outputStream().use { input.copyTo(it) } }
                        f.setReadOnly()
                    }
                }
        }
        return out.path + "/"
    }
}
