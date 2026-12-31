package bg.solar.nightcharge.core

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters

/** Как се групират редовете в таблицата „Енергия и нощна тарифа“. [maxRows]: колко последни периода се показват. */
enum class Grouping(private val bgLabel: String, private val enLabel: String, val maxRows: Int) {
    DAYS("Дни", "Days", 31),
    WEEKS("Седмици", "Weeks", 26),
    MONTHS("Месеци", "Months", 24),
    YEARS("Години", "Years", 50);

    val label: String get() = pick(bgLabel, enLabel)
}

/**
 * Един ред от таблицата. [nightKwh], [paidEur] и [savedEur] са null, ако за целия период няма нощни данни.
 * [nightDays] е за колко от всичките [days] дни има нощни данни.
 */
data class NightRow(
    val label: String,
    val pvKwh: Double,
    val consKwh: Double,
    val nightKwh: Double?,
    val paidEur: Double?,
    val savedEur: Double?,
    val days: Int,
    val nightDays: Int,
) {
    val incomplete: Boolean get() = nightDays < days
}

/** Събира дневната история и нощното зареждане по периоди. */
object NightReport {
    private val DAY = DateTimeFormatter.ofPattern("dd.MM")
    private val MONTH = DateTimeFormatter.ofPattern("MM.yyyy")

    /**
     * Най-новият период е първи. Днешният ден не влиза, защото още не е приключил.
     * [nights]: по дни, зареденото от мрежата през нощта и разреденото през деня (kWh).
     */
    fun rows(
        history: Map<String, DayRecord>,
        nights: Map<String, Pair<Double, Double>>,
        grouping: Grouping,
        today: LocalDate,
        dayPrice: Double,
        nightPrice: Double,
    ): List<NightRow> =
        (history.keys + nights.keys)
            .map { LocalDate.parse(it) }
            .filter { it.isBefore(today) }
            .groupBy { start(it, grouping) }
            .toSortedMap(reverseOrder())
            .entries.take(grouping.maxRows)
            .map { (start, days) ->
                val records = days.mapNotNull { history[it.toString()] }
                val known = days.mapNotNull { nights[it.toString()] }
                val charged = known.sumOf { it.first }
                NightRow(
                    label = label(start, grouping),
                    pvKwh = records.sumOf { it.pvKwh },
                    consKwh = records.sumOf { it.consKwh },
                    nightKwh = charged.takeIf { known.isNotEmpty() },
                    paidEur = (charged * nightPrice).takeIf { known.isNotEmpty() },
                    savedEur = known.sumOf { Savings.perDay(it.first, it.second, dayPrice, nightPrice) }.takeIf { known.isNotEmpty() },
                    days = days.size,
                    nightDays = known.size,
                )
            }

    /** Седмицата започва в понеделник и може да премине през Нова година. */
    private fun start(d: LocalDate, g: Grouping): LocalDate = when (g) {
        Grouping.DAYS -> d
        Grouping.WEEKS -> d.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        Grouping.MONTHS -> d.withDayOfMonth(1)
        Grouping.YEARS -> d.withDayOfYear(1)
    }

    private fun label(start: LocalDate, g: Grouping): String = when (g) {
        Grouping.DAYS -> start.format(DAY)
        Grouping.WEEKS -> "${start.format(DAY)}–${start.plusDays(6).format(DAY)}"
        Grouping.MONTHS -> start.format(MONTH)
        Grouping.YEARS -> start.year.toString()
    }
}
