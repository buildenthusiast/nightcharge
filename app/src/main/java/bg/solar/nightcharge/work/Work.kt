package bg.solar.nightcharge.work

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import bg.solar.nightcharge.Engine
import bg.solar.nightcharge.R
import bg.solar.nightcharge.core.Planner
import bg.solar.nightcharge.core.Proposal
import bg.solar.nightcharge.core.pick
import bg.solar.nightcharge.inverter.Capability
import bg.solar.nightcharge.core.Settings
import bg.solar.nightcharge.ui.MainActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Duration
import java.time.LocalDate
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit

private val ONLINE = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

object Scheduler {
    private const val NAME = "evening-proposal"

    /** Всяка вечер в часа на решението се прави ново предложение. */
    fun schedule(ctx: Context, s: Settings, replace: Boolean) {
        val now = ZonedDateTime.now(Planner.ZONE)
        var next = now.withHour(s.decisionHour).withMinute(s.decisionMinute).withSecond(0)
        if (!next.isAfter(now)) next = next.plusDays(1)
        val work = PeriodicWorkRequestBuilder<EveningWorker>(24, TimeUnit.HOURS)
            .setInitialDelay(Duration.between(now, next).toMinutes(), TimeUnit.MINUTES)
            .setConstraints(ONLINE)
            .build()
        val policy = if (replace) ExistingPeriodicWorkPolicy.CANCEL_AND_REENQUEUE else ExistingPeriodicWorkPolicy.KEEP
        WorkManager.getInstance(ctx).enqueueUniquePeriodicWork(NAME, policy, work)
    }
}

class EveningWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val engine = Engine(applicationContext)
        val p = try {
            engine.refresh()
        } catch (e: Exception) {
            if (runAttemptCount < 3) return@withContext Result.retry()
            Notifier.message(applicationContext, pick("Няма предложение за тази вечер", "No proposal for tonight"), e.message ?: e.toString())
            return@withContext Result.success()
        }
        // Историята и спестяванията се пазят и в „Изтегляния“, за да не се губят при обновяване.
        runCatching { engine.backupToDownloads() }
        // Марка без запис на зареждане само показва предложението: няма какво да се одобрява или записва.
        if (!engine.supports(Capability.SCHEDULE)) {
            Notifier.message(applicationContext, pick("Прогнозата за тази нощ е готова", "Tonight's forecast is ready"), p.reason)
            return@withContext Result.success()
        }
        if (!engine.store.settings().autoApply) {
            Notifier.proposal(applicationContext, p, engine.yesterdaySummary())
            return@withContext Result.success()
        }
        try {
            val done = engine.apply(p)
            Notifier.message(applicationContext, pick("Записано в инвертора", "Written to the inverter"), chargeText(done))
            Result.success()
        } catch (e: Exception) {
            if (runAttemptCount < 3) return@withContext Result.retry()
            Notifier.message(applicationContext, pick("Неуспешен запис в инвертора", "Failed to write to the inverter"), e.message ?: e.toString())
            Result.success()
        }
    }
}

/** Проверява заряда на батерията на час и известява, ако е близо до минималния. Най-много веднъж на ден. */
class SocWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val engine = Engine(applicationContext)
        val soc = try {
            engine.live().soc
        } catch (e: Exception) {
            return@withContext Result.success()
        }
        val minSoc = engine.store.settings().minSoc
        val today = LocalDate.now(Planner.ZONE).toString()
        if (soc <= minSoc + SOC_MARGIN && engine.store.appPref(SOC_ALERT_KEY, "") != today) {
            Notifier.message(
                applicationContext,
                pick("Батерията е почти на минимума", "The battery is almost at the minimum"),
                pick("Зарядът е $soc%, а минимумът е $minSoc%.", "Charge is $soc%, the minimum is $minSoc%."),
            )
            engine.store.setAppPref(SOC_ALERT_KEY, today)
        }
        Result.success()
    }

    companion object {
        /** Сигналът се дава, когато зарядът е в тази близост до минималния, в проценти. */
        const val SOC_MARGIN = 5
        const val SOC_ALERT_KEY = "soc_alert_day"
    }
}

object SocWatch {
    /** Проверка на всеки час, когато има интернет. Не се пренасрочва при всяко отваряне. */
    fun schedule(ctx: Context) {
        val work = PeriodicWorkRequestBuilder<SocWorker>(1, TimeUnit.HOURS).setConstraints(ONLINE).build()
        WorkManager.getInstance(ctx).enqueueUniquePeriodicWork("soc-watch", ExistingPeriodicWorkPolicy.KEEP, work)
    }
}

/** Текст за известието след записа: колко се зарежда тази нощ. */
private fun chargeText(p: Proposal): String =
    if (p.charge) {
        pick(
            "Инверторът ще зареди до ${p.targetSoc}% между ${Planner.hh(p.nightStart)} и ${Planner.hh(p.nightEnd)}.",
            "The inverter will charge to ${p.targetSoc}% between ${Planner.hh(p.nightStart)} and ${Planner.hh(p.nightEnd)}.",
        )
    } else {
        pick("Зареждането от мрежата е изключено за тази нощ.", "Grid charging is off for tonight.")
    }

/** Записва в инвертора одобреното предложение или, при отказ, изключва зареждането от мрежата. */
class ApplyWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val engine = Engine(applicationContext)
        val p = engine.store.pending() ?: return@withContext Result.success()
        val reject = inputData.getBoolean(KEY_REJECT, false)
        try {
            val text = if (reject) {
                engine.reject(p)
                pick("Зареждането от мрежата е изключено за тази нощ.", "Grid charging is off for tonight.")
            } else {
                chargeText(engine.apply(p))
            }
            Notifier.message(applicationContext, pick("Записано в инвертора", "Written to the inverter"), text)
            Result.success()
        } catch (e: Exception) {
            if (runAttemptCount < 3) return@withContext Result.retry()
            Notifier.message(applicationContext, pick("Неуспешен запис в инвертора", "Failed to write to the inverter"), e.message ?: e.toString())
            Result.success()
        }
    }

    companion object {
        const val KEY_REJECT = "reject"
    }
}

class ActionReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        Notifier.cancel(ctx)
        val reject = when (intent.action) {
            ACTION_APPROVE -> false
            ACTION_REJECT -> true
            else -> return
        }
        val work = OneTimeWorkRequestBuilder<ApplyWorker>()
            .setInputData(workDataOf(ApplyWorker.KEY_REJECT to reject))
            .setConstraints(ONLINE)
            .build()
        WorkManager.getInstance(ctx).enqueue(work)
    }

    companion object {
        const val ACTION_APPROVE = "bg.solar.nightcharge.APPROVE"
        const val ACTION_REJECT = "bg.solar.nightcharge.REJECT"
    }
}

object Notifier {
    private const val CHANNEL = "proposals"
    private const val ID_PROPOSAL = 1
    private const val ID_MESSAGE = 2

    private fun manager(ctx: Context): NotificationManager {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, pick("Предложения за зареждане", "Charging proposals"), NotificationManager.IMPORTANCE_HIGH),
        )
        return nm
    }

    private fun openApp(ctx: Context) = PendingIntent.getActivity(
        ctx, 0, Intent(ctx, MainActivity::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun action(ctx: Context, action: String, code: Int) = PendingIntent.getBroadcast(
        ctx, code, Intent(ctx, ActionReceiver::class.java).setAction(action),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    fun proposal(ctx: Context, p: Proposal, extra: String = "") {
        val body = if (extra.isEmpty()) p.reason else p.reason + "\n" + extra
        val title = if (p.charge) {
            pick("Да заредя ли до ${p.targetSoc}% тази нощ?", "Charge to ${p.targetSoc}% tonight?")
        } else {
            pick("Тази нощ без зареждане от мрежата?", "No grid charging tonight?")
        }
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_sun)
            .setContentTitle(title)
            .setContentText(p.reason)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(openApp(ctx))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .addAction(0, pick("Одобри", "Approve"), action(ctx, ActionReceiver.ACTION_APPROVE, 1))
            .addAction(0, pick("Откажи", "Reject"), action(ctx, ActionReceiver.ACTION_REJECT, 2))
            .build()
        manager(ctx).notify(ID_PROPOSAL, n)
    }

    fun message(ctx: Context, title: String, text: String) {
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_sun)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(openApp(ctx))
            .setAutoCancel(true)
            .build()
        manager(ctx).notify(ID_MESSAGE, n)
    }

    fun cancel(ctx: Context) = manager(ctx).cancel(ID_PROPOSAL)
}
