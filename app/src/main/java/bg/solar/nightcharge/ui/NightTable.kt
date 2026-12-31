package bg.solar.nightcharge.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import bg.solar.nightcharge.Engine
import bg.solar.nightcharge.core.DayRecord
import bg.solar.nightcharge.core.Grouping
import bg.solar.nightcharge.core.NightReport
import bg.solar.nightcharge.core.NightRow
import bg.solar.nightcharge.core.pick
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.util.Locale

/**
 * Общата таблица: производство, консумация, заредено на нощна тарифа и спестено, по дни, седмици, месеци и години.
 * Докато е отворена, изтегля минали нощи. Ако се затвори, продължава оттам при следващото отваряне.
 */
@Composable
fun NightTableCard(engine: Engine, history: Map<String, DayRecord>, today: LocalDate) {
    val settings = remember { engine.store.settings() }
    var nights by remember { mutableStateOf(engine.store.nightStats()) }
    var grouping by remember { mutableStateOf(Grouping.MONTHS) }
    var selected by remember(grouping) { mutableIntStateOf(0) }
    var progress by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var error by remember { mutableStateOf("") }
    var attempt by remember { mutableIntStateOf(0) }

    LaunchedEffect(attempt) {
        error = ""
        try {
            withContext(Dispatchers.IO) {
                engine.backfillNights(today) { done, total ->
                    ensureActive()
                    progress = done to total
                    nights = engine.store.nightStats()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = pick("Миналите нощи не се изтеглиха докрай: ", "Past nights did not finish downloading: ") + (e.message ?: e.toString())
        }
        nights = engine.store.nightStats()
        progress = null
    }

    val rows = remember(history, nights, grouping) {
        NightReport.rows(history, nights, grouping, today, settings.dayPrice, settings.nightPrice)
    }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(pick("Енергия и нощна тарифа", "Energy and night tariff"), style = MaterialTheme.typography.titleMedium)
            GroupingPicker(grouping) { grouping = it }

            rows.getOrNull(selected)?.let { Headline(it) }

            Column {
                Cells(
                    listOf(
                        pick("Период", "Period"), pick("Произв.", "Prod."), pick("Консум.", "Cons."),
                        pick("Нощно", "Night"), pick("Спестено", "Saved"),
                    ),
                    header = true,
                )
                rows.forEachIndexed { i, r ->
                    HorizontalDivider()
                    val number: (Double) -> String = if (grouping == Grouping.DAYS || grouping == Grouping.WEEKS) ::n1 else ::n0
                    Cells(
                        listOf(
                            r.label, number(r.pvKwh), number(r.consKwh),
                            r.nightKwh?.let { number(it) + if (r.incomplete) "*" else "" } ?: "–",
                            r.savedEur?.let { "${n2(it)} €" } ?: "–",
                        ),
                        selected = i == selected,
                    ) { selected = i }
                }
            }

            progress?.let { (done, total) ->
                LinearProgressIndicator(progress = { done.toFloat() / total }, modifier = Modifier.fillMaxWidth())
                Note(pick("Изтеглям минали нощи: $done от $total", "Downloading past nights: $done of $total"))
            }
            if (error.isNotEmpty()) {
                Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = { attempt++ }) { Text(pick("Опитай пак", "Try again")) }
            }
            if (rows.any { it.incomplete && it.nightKwh != null }) {
                Note(pick("* Няма нощни данни за всички дни от периода.", "* Night data is missing for some days of the period."))
            }
            Note(
                pick(
                    "В kWh, до вчера. „Нощно“ е оценка: купеното от мрежата през нощната тарифа без консумацията на къщата. Сумите са по сегашните цени от Настройки.",
                    "In kWh, up to yesterday. “Night” is an estimate: energy bought during the night tariff minus house consumption. Amounts use the current prices from Settings.",
                ),
            )
        }
    }
}

@Composable
private fun GroupingPicker(selected: Grouping, onSelect: (Grouping) -> Unit) {
    val pad = PaddingValues(horizontal = 2.dp, vertical = 6.dp)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Grouping.entries.forEach { g ->
            if (g == selected) {
                Button(onClick = { onSelect(g) }, modifier = Modifier.weight(1f), contentPadding = pad) {
                    Text(g.label, fontSize = 12.sp, maxLines = 1)
                }
            } else {
                OutlinedButton(onClick = { onSelect(g) }, modifier = Modifier.weight(1f), contentPadding = pad) {
                    Text(g.label, fontSize = 12.sp, maxLines = 1)
                }
            }
        }
    }
}

/** Трите големи числа за избрания ред. */
@Composable
private fun Headline(r: NightRow) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(r.label, fontWeight = FontWeight.Medium)
        Row(Modifier.fillMaxWidth()) {
            listOf(
                (r.nightKwh?.let { "${n1(it)} kWh" } ?: "–") to pick("заредено нощем", "charged at night"),
                (r.paidEur?.let { "${n2(it)} €" } ?: "–") to pick("платено", "paid"),
                (r.savedEur?.let { "~${n2(it)} €" } ?: "–") to pick("спестено", "saved"),
            ).forEach { (value, label) ->
                Column(Modifier.weight(1f)) {
                    Text(value, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                    Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

private val WEIGHTS = listOf(1.5f, 1f, 1f, 1f, 1.2f)

@Composable
private fun Cells(values: List<String>, header: Boolean = false, selected: Boolean = false, onClick: (() -> Unit)? = null) {
    val base = Modifier.fillMaxWidth().background(if (selected) MaterialTheme.colorScheme.surfaceVariant else Color.Transparent)
    Row((if (onClick != null) base.clickable { onClick() } else base).padding(vertical = 7.dp)) {
        values.forEachIndexed { i, v ->
            Text(
                v,
                Modifier.weight(WEIGHTS[i]),
                fontSize = if (header) 11.sp else 13.sp,
                fontWeight = if (header || i == 3) FontWeight.Bold else FontWeight.Normal,
                color = if (i == 3 && !header) MaterialTheme.colorScheme.primary else Color.Unspecified,
                textAlign = if (i == 0) TextAlign.Start else TextAlign.End,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun Note(text: String) =
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

private fun n0(v: Double) = String.format(Locale.US, "%.0f", v)
private fun n1(v: Double) = String.format(Locale.US, "%.1f", v)
private fun n2(v: Double) = String.format(Locale.US, "%.2f", v)
