package com.congge.musewrite.priv

import android.content.Context
import com.congge.musewrite.contract.BridgeStatus
import com.congge.musewrite.contract.Channel
import com.congge.musewrite.contract.ExecResult
import com.congge.musewrite.contract.PrivilegedBridge
import java.io.BufferedReader
import java.util.concurrent.TimeUnit

/**
 * CONTRACT §6.3 二级通道：su -c。每次起进程，超时 destroyForcibly。
 * 首次调用可能弹 Magisk 授权框；只用 ASCII 命令（中文回填不走这里，见 §4.2）。
 */
class SuBridge(@Suppress("UNUSED_PARAMETER") private val ctx: Context) : PrivilegedBridge {

    override fun availableChannels(): List<Channel> = listOf(Channel.SHIZUKU, Channel.SU)

    override suspend fun probe(): BridgeStatus {
        val r = run(arrayOf("su", "-c", "id"), 5000L)
        val ok = r.exitCode == 0 && r.stdout.contains("uid=0")
        return if (ok) {
            BridgeStatus(Channel.SU, 0, "su 就绪")
        } else {
            val detail = if (r.stderr.isBlank()) r.stdout else r.stderr
            BridgeStatus(Channel.NONE, -1, "su 不可用：" + detail.take(60))
        }
    }

    override suspend fun exec(cmd: String, timeoutMs: Long): ExecResult =
        run(arrayOf("su", "-c", cmd), timeoutMs)

    private fun run(argv: Array<String>, timeoutMs: Long): ExecResult {
        var process: Process? = null
        return try {
            process = ProcessBuilder(*argv).start()
            val out = StringBuilder()
            val err = StringBuilder()
            val t1 = Thread { drain(process!!.inputStream.bufferedReader(), out) }
            val t2 = Thread { drain(process!!.errorStream.bufferedReader(), err) }
            t1.start()
            t2.start()
            val finished = process.waitFor(timeoutMs.coerceAtLeast(1000L), TimeUnit.MILLISECONDS)
            if (!finished) {
                process.destroyForcibly()
                ExecResult(124, out.toString(), "timeout")
            } else {
                t1.join(400)
                t2.join(400)
                ExecResult(process.exitValue(), out.toString(), err.toString())
            }
        } catch (e: Throwable) {
            ExecResult(-1, "", e.javaClass.simpleName + ": " + (e.message ?: ""))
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
}
