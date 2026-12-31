package bg.solar.nightcharge

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import bg.solar.nightcharge.core.DayRecord
import bg.solar.nightcharge.core.Planner
import bg.solar.nightcharge.core.Proposal
import bg.solar.nightcharge.core.Savings
import bg.solar.nightcharge.core.Settings
import bg.solar.nightcharge.core.TouSlot
import bg.solar.nightcharge.core.pick
import bg.solar.nightcharge.data.DeyeApi
import bg.solar.nightcharge.data.ForecastApi
import bg.solar.nightcharge.data.GrowattApi
import bg.solar.nightcharge.data.Store
import bg.solar.nightcharge.data.VictronApi
import bg.solar.nightcharge.inverter.Account
import bg.solar.nightcharge.inverter.Brand
import bg.solar.nightcharge.inverter.Capability
import bg.solar.nightcharge.inverter.HourPoint
import bg.solar.nightcharge.inverter.Inverter
import bg.solar.nightcharge.inverter.InverterProvider
import bg.solar.nightcharge.inverter.Live
import bg.solar.nightcharge.ui.SolarWidget
import java.io.File
import java.io.IOException
import java.time.LocalDate
import java.util.Locale

/**
 * Свързва прогнозата, историята и инвертора на избраната марка с планировчика.
 * Всичко тук върви по мрежата. Функциите, които марката не поддържа, се прескачат или отказват ясно.
 */
class Engine(ctx: Context) {
    private val appCtx = ctx.applicationContext
    val store = Store(ctx)

    private val api: InverterProvider get() = providerFor(store.brand())

    private fun providerFor(brand: Brand): InverterProvider = when (brand) {
        Brand.DEYE -> DeyeApi(store)
        Brand.GROWATT -> GrowattApi(store)
        Brand.VICTRON -> VictronApi(store)
    }

    /** Марката, избрана в Настройки. */
    fun brand(): Brand = store.brand()

    /** Какво умее избраната марка. */
    fun supports(c: Capability): Boolean = c in api.capabilities

    /** Възможностите на произволна марка, за да може Настройките да ги покажат преди запис. */
    fun capabilitiesOf(brand: Brand): Set<Capability> = providerFor(brand).capabilities

    /** Дали са попълнени данните за вход за избраната марка. */
    fun accountConfigured(): Boolean = store.account(brand()).configured(brand())

    /** Инверторите на избраната марка от последната проверка. */
    fun inverters(): List<Inverter> = store.inverters(brand())

    /** Серийният номер на избрания инвертор. */
    fun selectedSn(): String = store.account(brand()).deviceSn

    fun refresh(): Proposal {
        ready()
        val s = store.settings()
        val today = LocalDate.now(Planner.ZONE)
        val result = ForecastApi.dailyModelKwh(s)
        val perArray = result.daily
        val model = perArray.mapValues { it.value.sum() }
        store.saveModel(model)
        store.saveHourlyModel(result.hourly)

        val history: Map<String, DayRecord> = if (supports(Capability.HISTORY)) {
            // Старата история няма серии за батерията и мрежата: при първото обновяване с новата версия се взима наново.
            val full = !store.historyComplete()
            val h = (if (full) emptyMap() else store.history()).toMutableMap()
            val from = today.minusDays(if (h.isEmpty()) 365 else 7)
            h.putAll(api.history(from, today))
            store.saveHistory(h)
            store.markHistoryComplete()
            updateNightStats(today)
            h
        } else {
            // Без история прогнозата се смята с настройките по подразбиране.
            emptyMap()
        }

        val tomorrow = today.plusDays(1).toString()
        val p = Planner.propose(s, history, model, today, api.live().soc, arrayRawKwh = perArray[tomorrow].orEmpty())
        store.savePending(p)
        store.logProposal(p)
        return p
    }

    /** Активните аварии на инвертора, ако марката ги показва. */
    fun activeAlarms(): List<String> {
        ready()
        return api.activeAlarms()
    }

    /** Текущите показания на инвертора за екрана „Живо“. Запазват се и за уиджета на началния екран. */
    fun live(): Live {
        ready()
        val l = api.live()
        store.saveLastLive(l.soc, l.pvW)
        SolarWidget.update(appCtx)
        return l
    }

    /**
     * За последните 31 дни, които още ги няма, смята покупката през нощта и разреждането през деня.
     * Всеки ден е една заявка и се пази, за да не се тегли повторно.
     */
    private fun updateNightStats(today: LocalDate) {
        val s = store.settings()
        val known = store.computedNights()
        val added = HashMap<String, Pair<Double, Double>>()
        for (i in 1L..31L) {
            val day = today.minusDays(i)
            if (day.toString() in known) continue
            // Празен отговор не е нула: денят остава без данни и се опитва пак.
            runCatching { nightOf(day, s) }.getOrNull()?.let { added[day.toString()] = it }
        }
        store.addNightStats(added)
    }

    /** Зареденото от мрежата през нощта и разреденото през деня за един ден. Null, ако облакът няма почасови данни за него. */
    private fun nightOf(day: LocalDate, s: Settings): Pair<Double, Double>? {
        val hours = api.hourly(day)
        if (hours.isEmpty()) return null
        // Нощта е зимно 22–06 или лятно 23–07, според това дали денят е в лятно часово време.
        val (ns, ne) = Planner.nightWindow(day, s)
        val isNight = { h: Int -> h >= ns || h < ne }
        val night = hours.filter { isNight(it.hour) }
        // За всеки час: купеното от мрежата над консумацията на къщата е влязло в батерията.
        // Смята се по часове, за да не се вади консумацията от часовете, в които къщата е била на батерия.
        val nightCharge = night.sumOf { (it.purchased - it.consumption).coerceAtLeast(0.0) }
        val dayDischarge = hours.filter { !isNight(it.hour) }.sumOf { it.discharge }
        return nightCharge to dayDischarge
    }

    /**
     * Изтегля нощите отпреди последните 31 дни, най-много година назад, само за дните от историята.
     * Записва на части, за да продължи оттам, ако се прекъсне. Спира след [EMPTY_LIMIT] поредни дни без данни:
     * по-старите вече не се пазят в облака. [onProgress] може да хвърли, за да прекъсне.
     */
    fun backfillNights(today: LocalDate, onProgress: (done: Int, total: Int) -> Unit) {
        if (!supports(Capability.HISTORY) || store.nightBackfillDone()) return
        ready()
        val s = store.settings()
        val sn = selectedSn()
        val known = store.computedNights()
        val history = store.history()
        val days = (32L..365L).map { today.minusDays(it) }.filter { it.toString() in history && it.toString() !in known }
        val chunk = HashMap<String, Pair<Double, Double>>()
        // Ако междувременно е избран друг инвертор, данните не са за него.
        fun flush() {
            if (selectedSn() == sn) store.addNightStats(chunk)
            chunk.clear()
        }
        var empty = 0
        try {
            for ((i, day) in days.withIndex()) {
                if (selectedSn() != sn) return
                val night = nightOf(day, s)
                if (night == null) empty++ else { empty = 0; chunk[day.toString()] = night }
                if (empty >= EMPTY_LIMIT) break
                if (chunk.size >= 10) flush()
                onProgress(i + 1, days.size)
            }
        } finally {
            flush()
        }
        if (selectedSn() == sn) store.setNightBackfillDone(true)
    }

    /** Почасовите стойности за деня (графиката „Ден“). Без история марката връща празно. */
    fun hourly(day: LocalDate): List<HourPoint> {
        if (!supports(Capability.HISTORY)) return emptyList()
        ready()
        return api.hourly(day)
    }

    /** Почасовата прогноза (kWh) за деня: 24 кофи, кофа H = H:00–H+1:00. Null, ако няма стойност за часа. */
    fun todayForecastHourly(day: LocalDate): List<Double?> = ForecastApi.todayHourlyKwh(store.settings(), day)

    /** Суровите полета за деня от облака (за блока „Днес“). Празно за марките, които не ги връщат. */
    fun todayRawFields(day: LocalDate): List<Pair<String, String>> {
        ready()
        return api.dayRawFields(day)
    }

    /** Чете часовите слотове за зареждане и ги запазва като резервно копие. Нищо не записва. */
    fun readInverterSettings(): List<TouSlot> {
        val p = scheduleApi()
        val schedule = p.readSchedule()
        store.saveTouBackup(schedule.raw)
        return schedule.slots
    }

    /** Връща в инвертора последното запазено копие. */
    fun restoreInverterSettings(): String {
        val raw = store.touBackup()?.first
            ?: throw IllegalStateException(pick("Няма запазено копие. Първо прочети настройките на инвертора.", "No saved backup. Read the inverter settings first."))
        return scheduleApi().writeSchedule(raw)
    }

    /** Връща настройките, които са били в инвертора преди последния запис от приложението. */
    fun undoLast(): String {
        val raw = store.undo()
            ?: throw IllegalStateException(pick("Няма предишна настройка за връщане.", "There is no previous setting to go back to."))
        val result = scheduleApi().writeSchedule(raw)
        store.clearUndo()
        return result
    }

    fun canUndo(): Boolean = store.undo() != null

    /** Запазва текущите часови слотове, преди приложението да ги промени. Ако не могат да се прочетат, нищо не се пази. */
    private fun keepUndoPoint() {
        runCatching { store.saveUndo(api.readSchedule().raw) }
    }

    fun apply(p: Proposal, targetSoc: Int = p.targetSoc): Proposal {
        val s = store.settings()
        val charge = targetSoc > s.minSoc
        val inv = scheduleApi()
        keepUndoPoint()
        inv.applySchedule(Planner.touSlots(s, targetSoc, charge, p.nightStart, p.nightEnd))
        return mark(p.copy(targetSoc = targetSoc, charge = charge), Proposal.STATUS_APPLIED)
    }

    /**
     * Отказът изключва зареждането от мрежата в инвертора. Иначе там остава
     * последно записаната настройка, например зареждане от предната нощ.
     */
    fun reject(p: Proposal): Proposal {
        val s = store.settings()
        val inv = scheduleApi()
        keepUndoPoint()
        inv.applySchedule(Planner.touSlots(s, s.minSoc, false, p.nightStart, p.nightEnd))
        return mark(p, Proposal.STATUS_REJECTED)
    }

    private fun mark(p: Proposal, status: String): Proposal {
        val updated = p.copy(status = status)
        store.savePending(updated)
        store.logProposal(updated)
        return updated
    }

    /** Кратко за вчера: произведено и спестено. Показва се във вечерното известие. */
    fun yesterdaySummary(): String {
        val s = store.settings()
        val day = LocalDate.now(Planner.ZONE).minusDays(1).toString()
        val pv = store.history()[day]?.pvKwh
        val night = store.nightStats()[day]
        val saving = night?.let { Savings.perDay(it.first, it.second, s.dayPrice, s.nightPrice) }
        val pvText = pv?.let { String.format(Locale.US, "%.1f kWh", it) } ?: "–"
        val savingText = saving?.let { String.format(Locale.US, "%.2f €", it) } ?: "–"
        return pick("Вчера: произведени $pvText, спестено ~$savingText.", "Yesterday: produced $pvText, saved ~$savingText.")
    }

    /** Цялата история като CSV: дата, производство, консумация, покупка, зареждане, разреждане, подаване и спестяване. */
    fun exportCsv(): String {
        val s = store.settings()
        val history = store.history()
        val nights = store.nightStats()
        val forecasts = store.forecasts()
        val sb = StringBuilder()
        sb.append("date,production_kwh,consumption_kwh,bought_kwh,charge_kwh,discharge_kwh,feed_in_kwh,night_charge_kwh,day_discharge_kwh,saving_eur,forecast_kwh\n")
        for (day in (history.keys + nights.keys + forecasts.keys).toSortedSet()) {
            val r = history[day]
            val n = nights[day]
            val saving = n?.let { Savings.perDay(it.first, it.second, s.dayPrice, s.nightPrice) }
            sb.append(
                listOf(
                    day,
                    r?.let { f3(it.pvKwh) } ?: "", r?.let { f3(it.consKwh) } ?: "", r?.let { f3(it.purchasedKwh) } ?: "",
                    r?.let { f3(it.chargeKwh) } ?: "", r?.let { f3(it.dischargeKwh) } ?: "", r?.let { f3(it.feedInKwh) } ?: "",
                    n?.let { f3(it.first) } ?: "", n?.let { f3(it.second) } ?: "", saving?.let { f2(it) } ?: "",
                    forecasts[day]?.let { f3(it) } ?: "",
                ).joinToString(","),
            ).append('\n')
        }
        return sb.toString()
    }

    /**
     * Връща историята, нощните зареждания и прогнозите от архивен CSV (записан от „Запиши историята“).
     * Добавя само дните, които ги няма; вече записаните не се променят.
     */
    fun importCsv(text: String): String {
        val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        if (lines.isEmpty()) throw IOException(pick("Файлът е празен.", "The file is empty."))
        val head = lines.first().split(",")
        fun col(name: String) = head.indexOf(name)
        val iDate = col("date")
        if (iDate < 0) throw IOException(pick("Това не е архив на BE Solar.", "This is not a BE Solar backup."))
        val history = store.history().toMutableMap()
        val nights = store.nightStats()
        val addedNights = HashMap<String, Pair<Double, Double>>()
        val forecasts = store.forecasts().toMutableMap()
        var days = 0
        var fc = 0
        for (line in lines.drop(1)) {
            val c = line.split(",")
            fun num(name: String): Double? = col(name).takeIf { it >= 0 && it < c.size }?.let { c[it].toDoubleOrNull() }
            val date = c.getOrNull(iDate) ?: continue
            if (!Regex("\\d{4}-\\d{2}-\\d{2}").matches(date)) continue
            val pv = num("production_kwh")
            if (pv != null && date !in history) {
                history[date] = DayRecord(
                    date, pv, num("consumption_kwh") ?: 0.0,
                    purchasedKwh = num("bought_kwh") ?: 0.0, chargeKwh = num("charge_kwh") ?: 0.0,
                    dischargeKwh = num("discharge_kwh") ?: 0.0, feedInKwh = num("feed_in_kwh") ?: 0.0,
                )
                days++
            }
            val nc = num("night_charge_kwh")
            val dd = num("day_discharge_kwh")
            if (nc != null && dd != null && date !in nights) addedNights[date] = nc to dd
            val f = num("forecast_kwh")
            if (f != null && date !in forecasts) {
                forecasts[date] = f
                fc++
            }
        }
        store.saveHistory(history)
        store.addNightStats(addedNights)
        store.saveForecasts(forecasts)
        return pick("Върнати са $days дни история и $fc дни прогноза.", "Restored $days days of history and $fc days of forecast.")
    }

    /**
     * Пази цялата история и спестяванията като CSV в „Изтегляния/SolarEnthusiast“.
     * Файлът не се трие при обновяване или преинсталиране на приложението.
     */
    fun backupToDownloads(): String {
        val csv = exportCsv().toByteArray(Charsets.UTF_8)
        val name = "solar-enthusiast-history.csv"
        val done = pick("Историята е записана в Изтегляния/SolarEnthusiast.", "History saved to Downloads/SolarEnthusiast.")
        if (Build.VERSION.SDK_INT >= 29) {
            val resolver = appCtx.contentResolver
            val relative = "${Environment.DIRECTORY_DOWNLOADS}/SolarEnthusiast/"
            val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            // Старият файл се трие, за да няма дубликати.
            resolver.delete(
                collection,
                "${MediaStore.Downloads.DISPLAY_NAME} = ? AND ${MediaStore.Downloads.RELATIVE_PATH} = ?",
                arrayOf(name, relative),
            )
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, "text/csv")
                put(MediaStore.Downloads.RELATIVE_PATH, relative)
            }
            val uri = resolver.insert(collection, values) ?: throw IOException("MediaStore")
            resolver.openOutputStream(uri)?.use { it.write(csv) }
        } else {
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "SolarEnthusiast")
            dir.mkdirs()
            File(dir, name).writeBytes(csv)
        }
        return done
    }

    /** Проверка на връзката: намира инверторите и чете каквото може за избрания. */
    fun testConnection(): String {
        val b = brand()
        val chosen = discover()
        val live = api.live()
        val count = store.inverters(b).size
        return buildString {
            append(pick("Станция ${chosen.stationId}, инвертор ${chosen.deviceSn}, SOC ${live.soc}%.", "Station ${chosen.stationId}, inverter ${chosen.deviceSn}, SOC ${live.soc}%."))
            if (count > 1) {
                append("\n" + pick("В акаунта има $count инвертора, избери кой да управлявам по-долу.", "The account has $count inverters, choose which one to manage below."))
            }
            append("\n").append(detectSpecs())
            if (supports(Capability.SCHEDULE)) {
                val slots = runCatching { api.readSchedule().slots.size.toString() }
                    .getOrElse { pick("не може да се прочете", "cannot be read") + " (${it.message})" }
                append("\n" + pick("Часови слотове за зареждане: ", "Time-of-use slots: ")).append(slots)
            }
        }
    }

    /** Избира друг инвертор от списъка и чете неговите данни. */
    fun select(inverter: Inverter): String {
        val b = brand()
        store.saveAccount(b, store.account(b).copy(stationId = inverter.stationId, deviceSn = inverter.deviceSn))
        // Историята и прогнозата са за предишния инвертор.
        clearHistory()
        return pick("Избран е инвертор ${inverter.deviceSn}.\n", "Inverter ${inverter.deviceSn} selected.\n") + detectSpecs()
    }

    private fun clearHistory() {
        store.saveHistory(emptyMap())
        store.clearNightStats()
    }

    /**
     * Записва марката и данните за вход. Празно поле с „без промяна“ пази старата стойност.
     * Ако се е сменила марката или някое поле, избраният инвертор и токенът се изчистват,
     * а историята и спестяванията от предишната марка се премахват.
     */
    fun saveBrand(brand: Brand, input: Map<String, String>) {
        val previous = store.brand()
        val old = store.account(brand)
        val fields = brand.form.associate { f ->
            val raw = input[f.key].orEmpty()
            f.key to when {
                raw.isEmpty() && f.keepIfEmpty -> old[f.key]
                f.hashed -> DeyeApi.sha256(raw)
                else -> raw.trim()
            }
        }
        if (brand != previous) {
            // Историята и спестяванията са от предишната марка.
            clearHistory()
        }
        store.setBrand(brand)
        val changed = fields != old.fields
        store.saveAccount(brand, if (changed) Account(fields = fields) else old)
    }

    /** Проверява дали има избран инвертор; ако няма, взима първия от акаунта. */
    private fun ready() {
        if (store.account(brand()).deviceSn.isBlank()) discover()
    }

    /** Обновява списъка с инвертори. Запазва избрания, ако още е в акаунта, иначе избира първия. */
    private fun discover(): Inverter {
        val b = brand()
        val list = api.inverters()
        if (list.isEmpty()) {
            throw IOException(pick("В този ${b.cloudName} акаунт няма инвертор.", "This ${b.cloudName} account has no inverter."))
        }
        store.saveInverters(b, list)
        val a = store.account(b)
        val chosen = list.firstOrNull { it.deviceSn == a.deviceSn } ?: list.first()
        store.saveAccount(b, a.copy(stationId = chosen.stationId, deviceSn = chosen.deviceSn))
        return chosen
    }

    /** Записите за зареждане са достъпни само ако марката ги поддържа. */
    private fun scheduleApi(): InverterProvider {
        if (!supports(Capability.SCHEDULE)) {
            throw IllegalStateException(pick("${brand().label} не поддържа запис на зареждане от мрежата.", "${brand().label} does not support writing the grid charge schedule."))
        }
        ready()
        return api
    }

    /** Записва в настройките номиналната мощност и батерията, ако облакът ги върне. */
    private fun detectSpecs(): String {
        val specs = runCatching { api.specs() }.getOrElse {
            return pick(
                "Не успях да прочета данните на инвертора (${it.message}). Въведи ги ръчно в Настройки.",
                "Could not read the inverter data (${it.message}). Enter them manually in Settings.",
            )
        }
        var s = store.settings()
        val found = mutableListOf<String>()
        specs.model?.let { found.add(pick("модел $it", "model $it")) }
        specs.ratedPowerW?.let {
            s = s.copy(inverterRatedW = it, chargePowerW = minOf(s.chargePowerW, it))
            found.add(pick("мощност $it W", "power $it W"))
        }
        specs.batteryKwh?.let {
            val kwh = Math.round(it * 10) / 10.0
            s = s.copy(batteryKwh = kwh)
            found.add(pick("батерия", "battery") + " ${String.format(Locale.US, "%.1f", kwh)} kWh")
        }
        store.save(s)
        val missing = buildList {
            if (specs.ratedPowerW == null) add(pick("мощността", "power"))
            if (specs.batteryKwh == null) add(pick("капацитета на батерията", "battery capacity"))
        }
        return buildString {
            append(
                if (found.isEmpty()) pick("От инвертора не се прочетоха данни.", "No data was read from the inverter.")
                else pick("Прочетено от инвертора: ", "Read from the inverter: ") + "${found.joinToString(", ")}.",
            )
            if (missing.isNotEmpty()) {
                append(pick(" Провери ръчно ", " Check manually: ") + missing.joinToString(pick(" и ", " and ")) + pick(" в Настройки.", " in Settings."))
            }
        }
    }

    private fun f2(v: Double) = String.format(Locale.US, "%.2f", v)
    private fun f3(v: Double) = String.format(Locale.US, "%.3f", v)

    private companion object {
        /** След толкова поредни дни без почасови данни се приема, че облакът не пази по-стари. */
        const val EMPTY_LIMIT = 14
    }
}
