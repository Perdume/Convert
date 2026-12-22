package com.convert.app

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import java.io.File
import java.util.UUID

/** 화면 쪽에서 엔진 서비스(:engine 프로세스)에 변환을 맡기는 창구. 모든 콜백은 메인 스레드. */
class EngineClient(private val context: Context) {

    interface Callback {
        fun onProgress(text: String)
        fun onDone(output: File)
        fun onNeedPassword(wrongPassword: Boolean)
        fun onError(message: String)
    }

    private var service: Messenger? = null
    private var bound = false
    private val pending = ArrayDeque<() -> Unit>()
    private val jobs = HashMap<String, Callback>()
    var onStatus: ((engineInstalled: Boolean) -> Unit)? = null

    private val incoming = Messenger(object : Handler(Looper.getMainLooper()) {
        override fun handleMessage(msg: Message) {
            val d = msg.data
            if (msg.what == EngineService.MSG_STATUS) {
                onStatus?.invoke(d.getBoolean(EngineService.KEY_INSTALLED))
                return
            }
            val id = d.getString(EngineService.KEY_JOB) ?: return
            val cb = jobs[id] ?: return
            when (msg.what) {
                EngineService.MSG_PROGRESS -> cb.onProgress(d.getString(EngineService.KEY_TEXT).orEmpty())
                EngineService.MSG_DONE -> { jobs.remove(id); cb.onDone(File(d.getString(EngineService.KEY_OUTPUT)!!)) }
                EngineService.MSG_NEED_PASSWORD -> { jobs.remove(id); cb.onNeedPassword(d.getBoolean(EngineService.KEY_WRONG)) }
                EngineService.MSG_ERROR -> { jobs.remove(id); cb.onError(d.getString(EngineService.KEY_TEXT).orEmpty()) }
            }
        }
    })

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            service = Messenger(binder)
            send(EngineService.MSG_STATUS, Bundle())
            while (pending.isNotEmpty()) pending.removeFirst().invoke()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            // 엔진 프로세스가 죽음 (보통 문서 때문에 LibreOffice가 멈춘 경우). 시스템이 다시 연결해 준다.
            service = null
            val failed = jobs.values.toList()
            jobs.clear()
            failed.forEach { it.onError("문서 엔진이 이 파일을 처리하다 멈췄습니다. 파일이 손상되었거나 너무 복잡할 수 있습니다.") }
        }
    }

    fun bind() {
        if (!bound) {
            bound = context.bindService(Intent(context, EngineService::class.java), connection, Context.BIND_AUTO_CREATE)
        }
    }

    fun unbind() {
        if (bound) {
            context.unbindService(connection)
            bound = false
            service = null
        }
    }

    /** 엔진이 설치되어 있는지 다시 묻는다 (결과는 [onStatus] 로 온다) */
    fun requestStatus() {
        if (service != null) send(EngineService.MSG_STATUS, Bundle()) else bind()
    }

    fun convert(input: File, target: Target, password: String?, work: File, cb: Callback) {
        val id = UUID.randomUUID().toString()
        jobs[id] = cb
        val data = Bundle().apply {
            putString(EngineService.KEY_JOB, id)
            putString(EngineService.KEY_INPUT, input.path)
            putString(EngineService.KEY_WORK, work.path)
            putString(EngineService.KEY_TARGET, target.name)
            if (password != null) putString(EngineService.KEY_PASSWORD, password)
        }
        val job = { send(EngineService.MSG_CONVERT, data) }
        if (service != null) job() else { pending.addLast(job); bind() }
    }

    private fun send(what: Int, data: Bundle) {
        val s = service ?: return
        try {
            s.send(Message.obtain(null, what).apply { this.data = data; replyTo = incoming })
        } catch (_: android.os.RemoteException) {
            // 엔진 프로세스가 막 죽은 경우 — onServiceDisconnected 가 작업 실패를 알린다
        }
    }
}
