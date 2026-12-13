package com.congge.musewrite.priv

import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.util.Base64
import java.io.BufferedReader
import java.util.concurrent.TimeUnit

/**
 * CONTRACT §6.2 一级通道：这个 Service 由 Shizuku / Sui bindUserService 拉起，
 * 运行在 Shizuku 进程里，因此天然具备 shell 或 root 身份。
 * 只接受来自本应用 binder 的 ASCII 命令（命令常量表由 BridgeManager 控制）。
 */
class UserService : Service() {

    private val binder = object : IRemoteService.Stub() {
        override fun exec(command: String, timeoutMs: Long): String {
            // 只接受 root/shell（Shizuku 自己）发来的调用，别让别的应用借道提权。
            val uid = android.os.Binder.getCallingUid()
            if (uid != 0 && uid != 2000) return "denied: caller uid=" + uid
            return runCommand(command, timeoutMs)
        }

        override fun destroy() {
            stopSelf()
            System.exit(0)
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    private fun runCommand(command: String, timeoutMs: Long): String {
        var process: Process? = null
        return try {
            process = ProcessBuilder("sh", "-c", command).start()
            val out = StringBuilder()
            val err = StringBuilder()
            val t1 = Thread { drain(process!!.inputStream.bufferedReader(), out) }
            val t2 = Thread { drain(process!!.errorStream.bufferedReader(), err) }
            t1.start()
            t2.start()
            val finished = process.waitFor(timeoutMs.coerceAtLeast(1000L), TimeUnit.MILLISECONDS)
            if (!finished) {
                process.destroyForcibly()
                "124|" + b64("") + "|" + b64("timeout")
            } else {
                t1.join(500)
                t2.join(500)
                process.exitValue().toString() + "|" + b64(out.toString()) + "|" + b64(err.toString())
            }
        } catch (e: Throwable) {
            "-1|" + b64("") + "|" + b64(e.javaClass.simpleName + ": " + (e.message ?: ""))
        } finally {
            runCatching { process?.destroy() }
        }
    }

    private fun drain(reader: BufferedReader, sink: StringBuilder) {
        runCatching {
            reader.use { r ->
                var line = r.readLine()
                while (line != null) {
                    sink.append(line).append('\n')
                    line = r.readLine()
                }
            }
        }
    }

    private fun b64(s: String): String = Base64.encodeToString(s.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
}
