package com.congge.musewrite.priv

import android.content.ComponentName
import android.content.Context
import com.congge.musewrite.contract.BridgeStatus
import com.congge.musewrite.contract.Channel
import com.congge.musewrite.contract.ExecResult
import com.congge.musewrite.service.ReaderService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * CONTRACT §6.4 唯一入口：probe() 决定 SHIZUKU -> SU -> NONE，结果缓存 30s；
 * exec 遇到通道类异常就清缓存、降一级重试一次。
 * 安全：exec 的 cmd 只允许内部常量表（重启无障碍 / input keyevent / settings 读写 / logcat 导出）。
 */
class BridgeManager private constructor(private val ctx: Context) {

    companion object {
        const val CACHE_MS = 30_000L

        @Volatile
        private var instance: BridgeManager? = null

        fun get(ctx: Context): BridgeManager =
            instance ?: synchronized(this) {
                instance ?: BridgeManager(ctx.applicationContext).also { instance = it }
            }
    }

    private val shizuku = ShizukuBridge(ctx)
    private val su = SuBridge(ctx)

    @Volatile
    private var cached: BridgeStatus = BridgeStatus(Channel.NONE, -1, "未探测")

    @Volatile
    private var cachedAt = 0L

    fun availableChannels(): List<Channel> = listOf(Channel.SHIZUKU, Channel.SU)

    fun shizukuServiceRunning(): Boolean = shizuku.serviceRunning()

    fun shizukuGranted(): Boolean = shizuku.permissionGranted()

    fun shizukuCanRequest(): Boolean =
        shizuku.serviceRunning() && !shizuku.permissionGranted() && shizuku.canRequestPermission()

    fun requestShizukuPermission(): Boolean = shizuku.requestPermission()

    fun lastStatus(): BridgeStatus = cached

    suspend fun probe(force: Boolean = false): BridgeStatus {
        val now = System.currentTimeMillis()
        if (!force && now - cachedAt < CACHE_MS) return cached
        val status = withContext(Dispatchers.IO) {
            var s = shizuku.probe()
            if (s.channel != Channel.SHIZUKU) {
                val suStatus = su.probe()
                s = if (suStatus.channel == Channel.SU) {
                    BridgeStatus(Channel.SU, 0, "Shizuku 未就绪，改用 su")
                } else {
                    BridgeStatus(Channel.NONE, -1, s.detail + "；" + suStatus.detail)
                }
            }
            s
        }
        cached = status
        cachedAt = System.currentTimeMillis()
        return status
    }

    suspend fun exec(cmd: String, timeoutMs: Long = 8000L): ExecResult = withContext(Dispatchers.IO) {
        var status = probe()
        var result = runChannel(status.channel, cmd, timeoutMs)
        if (!result.ok()) {
            status = probe(force = true)
            result = runChannel(status.channel, cmd, timeoutMs)
        }
        result
    }

    private suspend fun runChannel(channel: Channel, cmd: String, timeoutMs: Long): ExecResult = when (channel) {
        Channel.SHIZUKU -> shizuku.exec(cmd, timeoutMs)
        Channel.SU -> su.exec(cmd, timeoutMs)
        Channel.NONE -> ExecResult(-1, "", "MW-E150")
    }

    private fun ExecResult.ok(): Boolean =
        exitCode == 0 && !stderr.contains("permission denied", ignoreCase = true)

    /** 内部常量表 1：重启无障碍服务（CONTRACT §6.1 第 1 项）。 */
    suspend fun restartAccessibility(): ExecResult {
        val flat = ComponentName(ctx.packageName, ReaderService::class.java.name).flattenToString()
        val cmd = "settings put secure enabled_accessibility_services " + flat +
            " ; settings put secure accessibility_enabled 1"
        return exec(cmd, 8000L)
    }

    /** 内部常量表 2：input keyevent（仅 ASCII）。 */
    suspend fun inputKeyEvent(code: Int): ExecResult = exec("input keyevent " + code, 5000L)

    /** 内部常量表 3：导出最近 logcat（诊断用，默认不自动执行）。 */
    suspend fun dumpLogcat(lines: Int = 300): ExecResult {
        val safe = lines.coerceIn(50, 2000)
        return exec("logcat -d -t " + safe, 12000L)
    }
}
