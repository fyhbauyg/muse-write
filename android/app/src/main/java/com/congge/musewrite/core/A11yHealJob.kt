package com.congge.musewrite.core

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context

/**
 * 无障碍兜底自愈：小米/红米会拦 BOOT_COMPLETED，光靠开机广播不够。
 * 这里排一个持久化周期任务（15 分钟一次），进程被系统拉起时顺便把无障碍写回去。
 */
class A11yHealJob : JobService() {
    override fun onStartJob(params: JobParameters?): Boolean {
        runCatching { PermsHelper.ensureAccessibility(applicationContext) }
        jobFinished(params, false)
        return false
    }

    override fun onStopJob(params: JobParameters?): Boolean = true

    companion object {
        private const val JOB_ID = 4101

        fun schedule(ctx: Context) {
            val js = ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
            if (js.getPendingJob(JOB_ID) != null) return
            val info = JobInfo.Builder(JOB_ID, ComponentName(ctx, A11yHealJob::class.java))
                .setPeriodic(15 * 60 * 1000L)
                .setPersisted(true)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_NONE)
                .build()
            js.schedule(info)
        }
    }
}
