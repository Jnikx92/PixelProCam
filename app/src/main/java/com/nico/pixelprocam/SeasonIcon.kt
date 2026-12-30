package com.nico.pixelprocam

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.PackageManager.ComponentEnabledSetting
import android.os.Build
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * L'icona con il cappello di Natale dura fino all'Epifania, poi torna quella di sempre, da sola. Nel manifesto le due icone
 * sono due ingressi della stessa app: qui se ne chiude uno e si apre l'altro. Android, chiudendo un ingresso, toglie dalle app
 * recenti quella aperta da lì: per questo il cambio si fa solo a telefono fermo da un po', di solito di notte.
 */
object SeasonIcon {
    /** Il primo giorno con l'icona definitiva. */
    val NORMAL_FROM: LocalDate = LocalDate.of(2027, 1, 7)
    private const val JOB = 107
    private const val FESTIVE = "com.nico.pixelprocam.IconaFeste"
    private const val NORMAL = "com.nico.pixelprocam.IconaNormale"

    fun festive(day: LocalDate): Boolean = day < NORMAL_FROM

    /** Quanto manca (ms) al momento in cui l'icona può cambiare: 0 se è già ora. */
    fun waitFrom(now: LocalDateTime): Long = Duration.between(now, NORMAL_FROM.atStartOfDay()).toMillis().coerceAtLeast(0L)

    /** All'apertura dell'app e dopo ogni aggiornamento: se l'icona è ancora quella delle feste prenota il cambio. */
    fun plan(context: Context) {
        try {
            if (isNormal(context)) return
            val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
            if (scheduler.getPendingJob(JOB) != null) return
            scheduler.schedule(
                JobInfo.Builder(JOB, ComponentName(context, SeasonIconJob::class.java))
                    .setMinimumLatency(waitFrom(LocalDateTime.now()))
                    .setRequiresDeviceIdle(true)
                    .setPersisted(true)
                    .build()
            )
        } catch (_: Exception) {
            // Un'icona non vale un errore: ci si riprova alla prossima apertura
        }
    }

    private fun isNormal(context: Context): Boolean =
        context.packageManager.getComponentEnabledSetting(ComponentName(context.packageName, NORMAL)) ==
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED

    /** Passa all'icona definitiva. Prima si apre l'ingresso nuovo e poi si chiude il vecchio: uno c'è sempre. */
    fun becomeNormal(context: Context) {
        val manager = context.packageManager
        val normal = ComponentName(context.packageName, NORMAL)
        val festive = ComponentName(context.packageName, FESTIVE)
        val on = PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        val off = PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            manager.setComponentEnabledSettings(
                listOf(
                    ComponentEnabledSetting(normal, on, PackageManager.DONT_KILL_APP),
                    ComponentEnabledSetting(festive, off, PackageManager.DONT_KILL_APP)
                )
            )
        } else {
            manager.setComponentEnabledSetting(normal, on, PackageManager.DONT_KILL_APP)
            manager.setComponentEnabledSetting(festive, off, PackageManager.DONT_KILL_APP)
        }
    }
}

/** Il cambio d'icona vero e proprio, quando il telefono è fermo. */
class SeasonIconJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        try {
            // L'orologio può essere tornato indietro, per esempio cambiando fuso: in quel caso si riprenota all'apertura
            if (!SeasonIcon.festive(LocalDate.now())) SeasonIcon.becomeNormal(this)
        } catch (_: Exception) {
        }
        return false
    }

    override fun onStopJob(params: JobParameters): Boolean = false
}

/** Dopo un aggiornamento dal Play Store prenota il cambio anche se l'app non viene aperta. */
class SeasonIconReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) SeasonIcon.plan(context)
    }
}
