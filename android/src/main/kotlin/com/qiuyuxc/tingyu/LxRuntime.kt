package com.qiuyuxc.tingyu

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
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import org.json.JSONObject

/** Blocking API for IO dispatchers only; the JS engine runs in a disposable separate process. */
internal object LxRuntime {
    const val RUN = 1
    const val CANCEL = 2
    const val RESULT = 3
    const val TIMEOUT_MS = 25_000L
    private val lock = ReentrantLock()
    private val main = Handler(Looper.getMainLooper())

    fun call(context: Context, id: String, request: JSONObject? = null): JSONObject {
        require(request == null || request.optString("source") in LxSource.PLATFORMS) { "不支持的音源平台" }
        check(Looper.myLooper() != Looper.getMainLooper()) { "插件必须在后台线程执行" }
        lock.lockInterruptibly()
        try { return execute(context.applicationContext, id, request) }
        finally { lock.unlock() }
    }

    private fun execute(context: Context, id: String, request: JSONObject?): JSONObject {
        val done = CountDownLatch(1)
        var response: JSONObject? = null
        var error: String? = null
        var remote: Messenger? = null
        var bound = false
        val closed = java.util.concurrent.atomic.AtomicBoolean()
        val reply = Messenger(Handler(Looper.getMainLooper()) { message ->
            if (!closed.get() && message.what == RESULT) {
                error = message.data.getString("error")
                response = runCatching { JSONObject(message.data.getString("result") ?: "{}") }.getOrNull()
                done.countDown()
            }
            true
        })
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                if (closed.get()) return
                remote = Messenger(binder)
                try {
                    remote!!.send(Message.obtain(null, RUN).apply {
                        replyTo = reply
                        data = Bundle().apply { putString("id", id); putString("request", request?.toString()) }
                    })
                } catch (_: Exception) { error = "插件进程连接失败"; done.countDown() }
            }
            override fun onServiceDisconnected(name: ComponentName) {
                if (!closed.get() && done.count > 0) { error = "插件进程退出或运行超时"; done.countDown() }
            }
            override fun onNullBinding(name: ComponentName) { error = "插件进程不可用"; done.countDown() }
        }
        main.post {
            if (!closed.get()) {
                try {
                    bound = context.bindService(Intent(context, LxPluginService::class.java), connection, Context.BIND_AUTO_CREATE)
                    if (!bound) { error = "无法启动插件进程"; done.countDown() }
                } catch (_: Exception) { error = "无法启动插件进程"; done.countDown() }
            }
        }
        try {
            if (!done.await(TIMEOUT_MS + 5000, TimeUnit.MILLISECONDS)) throw IOException("LX 插件运行超时")
            error?.let { throw IOException(it) }
            return response ?: throw IOException("LX 插件没有返回结果")
        } finally {
            closed.set(true)
            main.post {
                runCatching { remote?.send(Message.obtain(null, CANCEL)) }
                if (bound) runCatching { context.unbindService(connection) }
            }
        }
    }
}
