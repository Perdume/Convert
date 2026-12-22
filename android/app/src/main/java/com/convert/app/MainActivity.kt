package com.convert.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.convert.lokit.EnginePack
import java.io.File
import java.util.UUID

/**
 * 파일 고르기 → 결과 형식 고르기 → 변환하기.
 * 변환은 엔진 프로세스에서 하고, 결과는 '다운로드/문서변환기'에 저장한 뒤 열기·공유 버튼을 보여 준다.
 * 카카오톡·메일 등에서 "공유 → 문서 변환기"로 넘어온 파일도 받는다.
 */
class MainActivity : AppCompatActivity() {

    private data class Picked(val file: File, val displayName: String, val format: SrcFormat?)

    private lateinit var client: EngineClient
    private lateinit var filesView: TextView
    private lateinit var targetsView: RadioGroup
    private lateinit var targetTitle: TextView
    private lateinit var convertBtn: Button
    private lateinit var pickBtn: Button
    private lateinit var progress: ProgressBar
    private lateinit var status: TextView
    private lateinit var results: LinearLayout

    private val picked = mutableListOf<Picked>()
    private var busy = false
    private var downloadingEngine = false

    private val prefs by lazy { getSharedPreferences("convert", MODE_PRIVATE) }

    private val pickFiles = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) accept(uris)
    }

    private val askStorage = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) startConversion()
        else toast("저장 권한이 없어 결과를 다운로드 폴더에 저장할 수 없습니다.")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        filesView = findViewById(R.id.files)
        targetsView = findViewById(R.id.targets)
        targetTitle = findViewById(R.id.targetTitle)
        convertBtn = findViewById(R.id.convert)
        pickBtn = findViewById(R.id.pick)
        progress = findViewById(R.id.progress)
        status = findViewById(R.id.status)
        results = findViewById(R.id.results)

        // 지난번에 남은 임시 파일 정리 (처음 켤 때만 — 화면 복원 때는 건드리지 않는다)
        if (savedInstanceState == null) {
            File(cacheDir, "in").deleteRecursively()
            File(cacheDir, "work").deleteRecursively()
        }

        client = EngineClient(applicationContext)
        client.onStatus = { installed -> showEngineCard(!installed) }
        findViewById<Button>(R.id.engineDownload).setOnClickListener { downloadEngine() }
        client.bind()

        pickBtn.setOnClickListener { pickFiles.launch(arrayOf("*/*")) }
        convertBtn.setOnClickListener {
            if (Saver.needsLegacyPermission &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
            ) askStorage.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            else startConversion()
        }
        targetsView.setOnCheckedChangeListener { _, id ->
            if (id > 0) prefs.edit().putString(KEY_LAST_TARGET, Target.entries[id - 1].name).apply()
        }

        handleIncoming(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncoming(intent)
    }

    override fun onDestroy() {
        client.unbind()
        super.onDestroy()
    }

    // ------------------------------------------------------------------ 엔진 내려받기

    private fun showEngineCard(show: Boolean) {
        val card = findViewById<View>(R.id.engineCard)
        if (downloadingEngine) return           // 내려받는 중에는 진행 표시를 그대로 둔다
        card.visibility = if (show) View.VISIBLE else View.GONE
        if (!show) return
        val text = findViewById<TextView>(R.id.engineText)
        val button = findViewById<Button>(R.id.engineDownload)
        if (EnginePack.deviceSupported()) {
            text.text = getString(R.string.engine_needed, (EnginePack.CURRENT.downloadSize / 1_000_000).toInt())
            button.visibility = View.VISIBLE
        } else {
            text.text = getString(R.string.engine_unsupported)
            button.visibility = View.GONE
        }
    }

    private fun downloadEngine() {
        if (downloadingEngine) return
        downloadingEngine = true
        val text = findViewById<TextView>(R.id.engineText)
        val button = findViewById<Button>(R.id.engineDownload)
        val bar = findViewById<ProgressBar>(R.id.engineProgress)
        button.isEnabled = false
        bar.visibility = View.VISIBLE
        bar.progress = 0
        val app = applicationContext
        Thread {
            val result = runCatching {
                EnginePack.download(app) { done, total ->
                    runOnUiThread {
                        bar.progress = (done * 1000 / total).toInt()
                        text.text = getString(R.string.engine_downloading,
                            (done * 100 / total).toInt(), (done / 1_000_000).toInt(), (total / 1_000_000).toInt())
                    }
                }
            }
            runOnUiThread {
                downloadingEngine = false
                button.isEnabled = true
                bar.visibility = View.GONE
                result.onSuccess {
                    toast(getString(R.string.engine_ready))
                    showEngineCard(false)
                    client.requestStatus()
                }.onFailure { e ->
                    showEngineCard(true)
                    toast(if (e is EnginePack.InstallError) e.message ?: "엔진을 설치하지 못했습니다."
                          else "엔진을 설치하지 못했습니다. (${e.javaClass.simpleName})")
                }
            }
        }.start()
    }

    // ------------------------------------------------------------------ 파일 받기

    private fun handleIncoming(intent: Intent?) {
        intent ?: return
        val uris = mutableListOf<Uri>()
        when (intent.action) {
            Intent.ACTION_SEND -> intent.streamExtra()?.let { uris += it }
            Intent.ACTION_SEND_MULTIPLE -> uris += intent.streamListExtra()
            Intent.ACTION_VIEW -> intent.data?.let { uris += it }
        }
        if (uris.isNotEmpty()) accept(uris)
    }

    @Suppress("DEPRECATION")
    private fun Intent.streamExtra(): Uri? =
        if (Build.VERSION.SDK_INT >= 33) getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        else getParcelableExtra(Intent.EXTRA_STREAM)

    @Suppress("DEPRECATION")
    private fun Intent.streamListExtra(): List<Uri> =
        (if (Build.VERSION.SDK_INT >= 33) getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
        else getParcelableArrayListExtra(Intent.EXTRA_STREAM)) ?: emptyList()

    /** 고른 파일을 앱 임시 폴더로 복사하고 내용으로 형식을 판별한다. */
    private fun accept(uris: List<Uri>) {
        if (busy) { toast("변환이 끝난 뒤에 다시 골라 주세요."); return }
        picked.forEach { it.file.parentFile?.deleteRecursively() }
        picked.clear()
        results.removeAllViews()
        status.text = ""
        Thread {
            val list = uris.mapNotNull { uri ->
                runCatching {
                    val name = displayName(uri)
                    val dir = File(cacheDir, "in/${UUID.randomUUID()}").apply { mkdirs() }
                    val f = File(dir, "src")
                    contentResolver.openInputStream(uri)!!.use { input -> f.outputStream().use { input.copyTo(it) } }
                    Picked(f, name, Formats.detect(f))
                }.getOrNull()
            }
            runOnUiThread { showPicked(list) }
        }.start()
    }

    private fun displayName(uri: Uri): String {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0)?.let { return it }
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "문서"
    }

    private fun showPicked(list: List<Picked>) {
        picked += list
        filesView.text = list.joinToString("\n") { p ->
            "• ${p.displayName}  —  ${p.format?.label ?: "지원하지 않는 형식"}"
        }
        buildTargets()
    }

    private fun buildTargets() {
        targetsView.removeAllViews()
        val usable = picked.filter { it.format != null }
        if (usable.isEmpty()) {
            targetTitle.visibility = View.GONE
            convertBtn.isEnabled = false
            return
        }
        // 고른 파일 중 하나라도 바꿀 수 있는 형식은 모두 보여 준다 (안 되는 파일은 건너뜀)
        val possible = Target.entries.filter { t -> usable.any { t in Formats.targetsFor(it.format!!) } }
        val last = prefs.getString(KEY_LAST_TARGET, null)
        possible.forEach { t ->
            targetsView.addView(RadioButton(this).apply {
                id = t.ordinal + 1  // 0 은 쓰지 않는 id
                text = t.label
                textSize = 18f
                minHeight = (48 * resources.displayMetrics.density).toInt()
            }, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val initial = possible.firstOrNull { it.name == last } ?: possible.first()
        targetsView.check(initial.ordinal + 1)
        targetTitle.visibility = View.VISIBLE
        convertBtn.isEnabled = true
    }

    // ------------------------------------------------------------------ 변환

    private fun selectedTarget(): Target? =
        targetsView.checkedRadioButtonId.takeIf { it > 0 }?.let { Target.entries[it - 1] }

    private fun startConversion() {
        val target = selectedTarget() ?: return
        val queue = picked.filter { it.format != null && target in Formats.targetsFor(it.format) }
        val skipped = picked.size - queue.size
        if (queue.isEmpty()) { toast("고른 파일은 ${target.label}(으)로 바꿀 수 없습니다."); return }
        setBusy(true)
        results.removeAllViews()
        if (skipped > 0) addResultNote("${skipped}개 파일은 ${target.label}(으)로 바꿀 수 없어 건너뜁니다.")
        runQueue(ArrayDeque(queue), target, done = 0, total = queue.size)
    }

    private fun runQueue(queue: ArrayDeque<Picked>, target: Target, done: Int, total: Int, password: String? = null) {
        val item = queue.firstOrNull()
        if (item == null) {
            setBusy(false)
            status.text = "끝났습니다. 결과는 '다운로드/${Saver.FOLDER}' 폴더에 있습니다."
            return
        }
        val prefix = if (total > 1) "(${done + 1}/$total) " else ""
        status.text = "$prefix${item.displayName}"
        val work = File(cacheDir, "work/${UUID.randomUUID()}")

        client.convert(item.file, target, password, work, object : EngineClient.Callback {
            override fun onProgress(text: String) {
                status.text = "$prefix${item.displayName}\n$text"
            }

            override fun onDone(output: File) {
                Thread {
                    val name = resultName(item.displayName, target)
                    val res = runCatching { Saver.save(this@MainActivity, output, name, target.mime) }
                    work.deleteRecursively()
                    runOnUiThread {
                        res.onSuccess { addResultRow(name, it, target.mime) }
                            .onFailure { addResultNote("${item.displayName}: 저장하지 못했습니다 (${it.message})") }
                        queue.removeFirst()
                        runQueue(queue, target, done + 1, total)
                    }
                }.start()
            }

            override fun onNeedPassword(wrongPassword: Boolean) {
                work.deleteRecursively()
                askPassword(item.displayName, wrongPassword,
                    onPassword = { pwd -> runQueue(queue, target, done, total, pwd) },
                    onSkip = {
                        addResultNote("${item.displayName}: 비밀번호를 입력하지 않아 건너뛰었습니다.")
                        queue.removeFirst()
                        runQueue(queue, target, done + 1, total)
                    })
            }

            override fun onError(message: String) {
                work.deleteRecursively()
                addResultNote("${item.displayName}: $message")
                queue.removeFirst()
                runQueue(queue, target, done + 1, total)
            }
        })
    }

    private fun resultName(original: String, target: Target): String {
        val base = original.substringBeforeLast('.', original).ifBlank { "문서" }
        return if (target == Target.IMAGES) "${base}_이미지.zip" else "$base.${target.ext}"
    }

    private fun askPassword(name: String, wrong: Boolean, onPassword: (String) -> Unit, onSkip: () -> Unit) {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            hint = getString(R.string.password_title)
        }
        val box = LinearLayout(this).apply {
            val pad = (20 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, 0)
            addView(input, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.password_title)
            .setMessage(if (wrong) getString(R.string.password_wrong) else getString(R.string.password_needed, name))
            .setView(box)
            .setCancelable(false)
            .setPositiveButton(R.string.ok) { _, _ -> onPassword(input.text.toString()) }
            .setNegativeButton(R.string.skip) { _, _ -> onSkip() }
            .show()
    }

    // ------------------------------------------------------------------ 화면

    private fun setBusy(b: Boolean) {
        busy = b
        progress.visibility = if (b) View.VISIBLE else View.GONE
        convertBtn.isEnabled = !b && picked.any { it.format != null }
        pickBtn.isEnabled = !b
        for (i in 0 until targetsView.childCount) targetsView.getChildAt(i).isEnabled = !b
    }

    private fun addResultRow(name: String, uri: Uri, mime: String) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 16, 0, 16)
        }
        row.addView(TextView(this).apply { text = "✓ $name"; textSize = 17f })
        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        buttons.addView(Button(this).apply {
            text = getString(R.string.open)
            setOnClickListener {
                val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                runCatching { startActivity(view) }.onFailure { toast("이 파일을 열 수 있는 앱이 없습니다.") }
            }
        })
        buttons.addView(Button(this).apply {
            text = getString(R.string.share)
            setOnClickListener {
                val send = Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                startActivity(Intent.createChooser(send, name))
            }
        })
        row.addView(buttons)
        results.addView(row)
    }

    private fun addResultNote(text: String) {
        results.addView(TextView(this).apply {
            this.text = "• $text"
            textSize = 15f
            setPadding(0, 8, 0, 8)
        })
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    companion object {
        private const val KEY_LAST_TARGET = "last_target"
    }
}
