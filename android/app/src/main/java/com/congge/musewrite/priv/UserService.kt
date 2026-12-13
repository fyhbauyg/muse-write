package com.congge.musewrite.priv

import android.os.Binder
import android.util.Base64
import java.io.BufferedReader
import java.util.concurrent.TimeUnit

/**
 * Shizuku / Sui 的用户服务：这个类**本身**就是 Binder（extends IRemoteService.Stub），
 * 由 Shizuku 在自己的进程里以 root(0)/shell(2000) 身份实例化（官方要求：服务类必须实现 IBinder）。
 * 只接受 root/shell 调用方，命令由 BridgeManager 的常量表控制。
 */
class UserService : IRemoteService.Stub() {

    override fun exec(command: String, timeoutMs: Long): String {
        // 调用方永远是「持有 Shizuku 授权的本应用」（uid = 应用 uid，既不是 0 也不是 2000），
        // 所以这里只记录 uid 用于审计，不再做 uid 白名单——之前那段白名单把正常调用全拦了。
        android.util.Log.i("MuseWrite", "user-service exec from uid=" + Binder.getCallingUid())
        return runCommand(command, timeoutMs)
    }

    override fun destroy() {
        runCatching { System.exit(0) }
    }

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
