package com.congge.musewrite.priv

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.util.Base64
import com.congge.musewrite.contract.BridgeStatus
import com.congge.musewrite.contract.Channel
import com.congge.musewrite.contract.ExecResult
import com.congge.musewrite.contract.PrivilegedBridge
import rikka.shizuku.Shizuku
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * CONTRACT §6.2 一级通道：标准 Shizuku API，Sui 作为 provider 提供同一套实现。
 * 不区分 Sui 与官方 Shizuku，统一按 API 判定。
 */
class ShizukuBridge(private val ctx: Context) : PrivilegedBridge {

    companion object {
        const val REQ_SHIZUKU = 4242
        private const val BIND_TIMEOUT_MS = 10_000L
    }

    @Volatile
    private var remote: IRemoteService? = null
    private var connection: ServiceConnection? = null
    private val lock = Any()

    override fun availableChannels(): List<Channel> = listOf(Channel.SHIZUKU, Channel.SU)

    private fun serviceArgs(): Shizuku.UserServiceArgs =
        Shizuku.UserServiceArgs(ComponentName(ctx.packageName, UserService::class.java.name))
            .daemon(false)
            .processNameSuffix("musewrite")
            .debuggable(false)
            .version(1)

    fun serviceRunning(): Boolean = runCatching { Shizuku.pingBinder() }.getOrDefault(false)

    fun permissionGranted(): Boolean = runCatching {
        Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    fun canRequestPermission(): Boolean = runCatching {
        !Shizuku.isPreV11() && !Shizuku.shouldShowRequestPermissionRationale()
    }.getOrDefault(false)

    fun requestPermission(): Boolean = runCatching {
        Shizuku.requestPermission(REQ_SHIZUKU)
        true
    }.getOrDefault(false)

    fun uid(): Int = runCatching { Shizuku.getUid() }.getOrDefault(-1)

    fun bindAndWait(timeoutMs: Long = BIND_TIMEOUT_MS): Boolean {
        if (remote != null) return true
        if (!serviceRunning() || !permissionGranted()) return false
        // 用户服务首次拉起要 fork 进程，慢一点正常；失败重试一次。
        if (bindOnce(timeoutMs)) return true
        runCatching { Thread.sleep(400) }
        return bindOnce(timeoutMs)
    }

    private fun bindOnce(timeoutMs: Long): Boolean {
        val latch = CountDownLatch(1)
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                remote = service?.let { IRemoteService.Stub.asInterface(it) }
                com.congge.musewrite.core.MwLog.tryLog("priv", "onServiceConnected binder=" + (service != null))
                latch.countDown()
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                remote = null
                com.congge.musewrite.core.MwLog.tryLog("priv", "onServiceDisconnected")
            }
        }
        synchronized(lock) { connection = conn }
        val bindTry = runCatching { Shizuku.bindUserService(serviceArgs(), conn) }
        com.congge.musewrite.core.MwLog.tryLog(
            "priv",
            "bindUserService ok=" + bindTry.isSuccess +
                (bindTry.exceptionOrNull()?.let { " err=" + it.javaClass.simpleName + ":" + it.message } ?: "")
        )
        if (bindTry.isFailure) return false
        val ok = runCatching { latch.await(timeoutMs, TimeUnit.MILLISECONDS) }.getOrDefault(false)
        return ok && remote != null
    }

    override suspend fun probe(): BridgeStatus {
        if (!serviceRunning()) return BridgeStatus(Channel.NONE, -1, "Shizuku 未运行")
        if (!permissionGranted()) return BridgeStatus(Channel.NONE, -1, "Shizuku 未授权")
        val ok = bindAndWait()
        return if (ok) {
            val u = uid()
            val who = when (u) { 0 -> "root"; 2000 -> "Shell"; else -> "UID $u" }
            BridgeStatus(Channel.SHIZUKU, u, "UID $u（$who）· binder 已连接")
        } else {
            BridgeStatus(Channel.NONE, -1, "Shizuku 绑定超时")
        }
    }

    override suspend fun exec(cmd: String, timeoutMs: Long): ExecResult {
        if (remote == null && !bindAndWait()) return ExecResult(-1, "", "shizuku not bound")
        val svc = remote ?: return ExecResult(-1, "", "shizuku not bound")
        val raw = runCatching { svc.exec(cmd, timeoutMs) }.getOrElse { e ->
            remote = null
            return ExecResult(-1, "", e.javaClass.simpleName + ": " + (e.message ?: ""))
        }
        return parse(raw)
    }

    private fun parse(raw: String): ExecResult {
        val parts = raw.split("|", limit = 3)
        if (parts.size < 3) return ExecResult(-1, raw, "")
        val code = parts[0].toIntOrNull() ?: -1
        val out = String(Base64.decode(parts[1], Base64.NO_WRAP), Charsets.UTF_8)
        val err = String(Base64.decode(parts[2], Base64.NO_WRAP), Charsets.UTF_8)
        return ExecResult(code, out, err)
    }
}
