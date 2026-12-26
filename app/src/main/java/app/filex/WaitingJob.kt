package app.filex

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.Looper

/**
 * Some phones shut down apps that are out of sight, whatever they're doing. If that happens while files are
 * waiting for someone, this has Android start Filex again now and then, until they've arrived.
 */
class WaitingJob : JobService() {
    private val handler = Handler(Looper.getMainLooper())

    override fun onStartJob(params: JobParameters): Boolean {
        val engine = (application as FilexApp).engine
        engine.onWokenUp()
        fun look() {
            // The service carries on by itself. Without it, this job is what keeps Filex going, for ten minutes at most.
            if (!engine.waits || LinkService.up) jobFinished(params, false) else handler.postDelayed(::look, 10_000)
        }
        look()
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        handler.removeCallbacksAndMessages(null)
        return false
    }

    companion object {
        private const val ID = 1
        private var on: Boolean? = null

        fun set(context: Context, waits: Boolean) {
            if (on == waits) return
            on = waits
            val jobs = context.getSystemService(JobScheduler::class.java)
            if (!waits) return jobs.cancel(ID)
            jobs.schedule(
                JobInfo.Builder(ID, ComponentName(context, WaitingJob::class.java))
                    // Towards the end of every half hour. Without that, the first time would be at once, when there's no need.
                    .setPeriodic(30 * 60_000L, 10 * 60_000L).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPersisted(true).build(),
            )
        }
    }
}
