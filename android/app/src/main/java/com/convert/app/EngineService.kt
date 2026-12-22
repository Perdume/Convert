package com.convert.app

import android.app.Service
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.RemoteException
import android.util.Log
import java.io.File

/**
 * 변환 엔진 서비스. 매니페스트에서 별도 프로세스(:engine)로 띄운다.
 * LibreOffice가 어떤 문서에서 죽더라도 화면(앱 본체)은 살아 있고,
 * 화면 쪽 [EngineClient] 가 "엔진이 멈췄다"고 알린 뒤 다시 연결한다.
 *
 * 작업은 한 번에 하나씩, 들어온 순서대로 처리한다 (LibreOffice 제약).
 */
class EngineService : Service() {

    private lateinit var worker: HandlerThread
    private lateinit var workHandler: Handler
    private lateinit var converter: Converter

    private val messenger by lazy {
        Messenger(object : Handler(Looper.getMainLooper()) {
            override fun handleMessage(msg: Message) {
                val reply = msg.replyTo ?: return
                val data = Bundle(msg.data)
                when (msg.what) {
                    MSG_STATUS -> workHandler.post {
                        send(reply, MSG_STATUS, Bundle().apply { putBoolean(KEY_INSTALLED, converter.engineInstalled()) })
                    }
                    MSG_CONVERT -> workHandler.post { runJob(reply, data) }
                }
            }
        })
    }

    override fun onCreate() {
        super.onCreate()
        converter = Converter(applicationContext)
        worker = HandlerThread("convert-engine").apply { start() }
        workHandler = Handler(worker.looper)
        workHandler.post { converter.warmUp() }
    }

    override fun onBind(intent: Intent?): IBinder = messenger.binder

    override fun onDestroy() {
        worker.quitSafely()
        super.onDestroy()
    }

    private fun runJob(reply: Messenger, data: Bundle) {
        val jobId = data.getString(KEY_JOB)!!
        val input = File(data.getString(KEY_INPUT)!!)
        val work = File(data.getString(KEY_WORK)!!)
        val target = Target.of(data.getString(KEY_TARGET)!!)
        val password = data.getString(KEY_PASSWORD)

        fun out(what: Int, fill: Bundle.() -> Unit = {}) =
            send(reply, what, Bundle().apply { putString(KEY_JOB, jobId); fill() })

        try {
            val result = converter.convert(input, target, password, work) { text ->
                out(MSG_PROGRESS) { putString(KEY_TEXT, text) }
            }
            out(MSG_DONE) { putString(KEY_OUTPUT, result.path) }
        } catch (e: Converter.NeedPassword) {
            out(MSG_NEED_PASSWORD) { putBoolean(KEY_WRONG, e.wrongPassword) }
        } catch (e: Converter.UserError) {
            out(MSG_ERROR) { putString(KEY_TEXT, e.message) }
        } catch (e: OutOfMemoryError) {
            Log.e(TAG, "OOM", e)
            out(MSG_ERROR) { putString(KEY_TEXT, "문서가 너무 커서 메모리가 부족합니다.") }
        } catch (e: Throwable) {
            Log.e(TAG, "conversion failed", e)
            out(MSG_ERROR) { putString(KEY_TEXT, "변환하지 못했습니다. 파일이 손상되었거나 지원하지 않는 기능이 들어 있을 수 있습니다.") }
        }
    }

    private fun send(to: Messenger, what: Int, data: Bundle) {
        try {
            to.send(Message.obtain(null, what).apply { this.data = data })
        } catch (_: RemoteException) {
            // 화면 쪽이 사라짐 — 무시
        }
    }

    companion object {
        private const val TAG = "EngineService"
        const val MSG_STATUS = 1
        const val MSG_CONVERT = 2
        const val MSG_PROGRESS = 3
        const val MSG_DONE = 4
        const val MSG_ERROR = 5
        const val MSG_NEED_PASSWORD = 6

        const val KEY_JOB = "job"
        const val KEY_INPUT = "input"
        const val KEY_WORK = "work"
        const val KEY_TARGET = "target"
        const val KEY_PASSWORD = "password"
        const val KEY_OUTPUT = "output"
        const val KEY_TEXT = "text"
        const val KEY_WRONG = "wrong"
        const val KEY_INSTALLED = "installed"
    }
}
