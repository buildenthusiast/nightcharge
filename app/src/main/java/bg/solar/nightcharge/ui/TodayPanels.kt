package bg.solar.nightcharge.ui

import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import bg.solar.nightcharge.Engine
import bg.solar.nightcharge.core.Planner
import bg.solar.nightcharge.core.pick
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.util.Locale

/**
 * Как Deye записва часа в почасовата история:
 * false = кофа H е H:00–H+1:00 и се сравнява с прогнозата за H;
 * true = кофа H е H-1..H (часът е край на интервала) и се сравнява с прогнозата за H-1.
 */
const val DEYE_HOUR_LABEL_IS_END = false

private const val CHART_HOURS = 24

/**
 * Графиката „Днес по часове“ на „Начало“: стълбове = реалното производство от Deye,
 * линия = почасовата прогноза Open-Meteo (global_tilted_irradiance, превърната в kWh по модела).
 */
@Composable
fun TodayChart(engine: Engine) {
    val scope = rememberCoroutineScope()
    val today = LocalDate.now(Planner.ZONE)
    var actual by remember { mutableStateOf<Map<Int, Double>>(emptyMap()) }
    var forecast by remember { mutableStateOf<List<Double?>>(emptyList()) }
    var err by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    fun refresh() {
        busy = true
        scope.launch {
            val (hours, fc) = withContext(Dispatchers.IO) {
                runCatching { engine.hourly(today) } to runCatching { engine.todayForecastHourly(today) }
            }
            // При грешка в едната част другата се показва; последно известните стойности остават.
            hours.onSuccess { list -> actual = list.associate { it.hour to it.production } }
            fc.onSuccess { forecast = it }
            err = listOfNotNull(hours.exceptionOrNull(), fc.exceptionOrNull())
                .joinToString(" ") { pick("Грешка: ", "Error: ") + (it.message ?: it.toString()) }
            busy = false
        }
    }

    LaunchedEffect(Unit) { refresh() }

    val bars = (0 until CHART_HOURS).map { actual[it] ?: 0.0 }
    // Кофа H се сравнява с прогнозата за H, а при DEYE_HOUR_LABEL_IS_END = true – с прогнозата за H-1.
    val expected = (0 until CHART_HOURS).map { h -> forecast.getOrNull(if (DEYE_HOUR_LABEL_IS_END) h - 1 else h) }
    val hasData = actual.isNotEmpty() || expected.any { it != null }
    val yMax = maxOf(0.5, (bars + expected.filterNotNull()).maxOrNull() ?: 0.0)
    val barColor = SeriesProduction
    val lineColor = MaterialTheme.colorScheme.primary
    val labelColor = MaterialTheme.colorScheme.onSurfaceVariant.toArgb()

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    pick("Днес по часове, kWh", "Today by hour, kWh"),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                OutlinedButton(onClick = { refresh() }, enabled = !busy) { Text(pick("Обнови", "Refresh")) }
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())

            if (!hasData) {
                Text(pick("Няма данни за днес.", "No data for today."))
            } else {
                Canvas(Modifier.fillMaxWidth().height(220.dp)) {
                    val labelArea = 18.dp.toPx()
                    val plotH = size.height - labelArea
                    val slot = size.width / CHART_HOURS
                    fun y(v: Double): Float = plotH - (v / yMax * plotH).toFloat()

                    drawLine(Color.Gray.copy(alpha = 0.6f), Offset(0f, plotH), Offset(size.width, plotH), strokeWidth = 1.dp.toPx())

                    bars.forEachIndexed { h, v ->
                        if (v > 0.0) {
                            drawRect(
                                barColor,
                                topLeft = Offset(h * slot + slot * 0.15f, y(v)),
                                size = Size(slot * 0.7f, plotH - y(v)),
                            )
                        }
                    }

                    // Линията прекъсва там, където прогнозата няма стойност за часа.
                    var prev: Offset? = null
                    expected.forEachIndexed { h, v ->
                        if (v == null) {
                            prev = null
                        } else {
                            val p = Offset(h * slot + slot / 2, y(v))
                            prev?.let { drawLine(lineColor, it, p, strokeWidth = 2.dp.toPx()) }
                            drawCircle(lineColor, radius = 2.5.dp.toPx(), center = p)
                            prev = p
                        }
                    }

                    val paint = Paint().apply {
                        isAntiAlias = true
                        textAlign = Paint.Align.CENTER
                        textSize = 10.sp.toPx()
                        color = labelColor
                    }
                    val canvas = drawContext.canvas.nativeCanvas
                    for (h in 0 until CHART_HOURS step 3) {
                        canvas.drawText(String.format(Locale.US, "%02d", h), h * slot + slot / 2, size.height - 4.dp.toPx(), paint)
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Text("■ " + pick("Реално (Deye)", "Actual (Deye)"), color = barColor, style = MaterialTheme.typography.bodySmall)
                    Text("● " + pick("Прогноза (Open-Meteo)", "Forecast (Open-Meteo)"), color = lineColor, style = MaterialTheme.typography.bodySmall)
                }
            }
            if (err.isNotEmpty()) Text(err, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }
    }
}

/** Блокът „Днес“ в дъното на „Живо“: заредено, изхарчено, произведено и т.н. за текущия ден. */
@Composable
fun TodayTotals(engine: Engine) {
    val scope = rememberCoroutineScope()
    val today = LocalDate.now(Planner.ZONE)
    var fields by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var todayErr by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    fun refresh() {
        busy = true
        scope.launch {
            val day = withContext(Dispatchers.IO) { runCatching { engine.todayRawFields(today) } }
            day.onSuccess { fields = it; todayErr = "" }
                .onFailure { todayErr = pick("Грешка: ", "Error: ") + (it.message ?: it.toString()) }
            busy = false
        }
    }

    LaunchedEffect(Unit) { refresh() }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(pick("Днес", "Today"), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                OutlinedButton(onClick = { refresh() }, enabled = !busy) { Text(pick("Обнови", "Refresh")) }
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            todayRows().forEach { (label, match) ->
                val v = fieldValue(fields, match)
                Row(Modifier.fillMaxWidth()) {
                    Text(label, Modifier.weight(1f))
                    Text(
                        v?.let { String.format(Locale.US, "%.2f kWh", it) } ?: "–",
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
            if (todayErr.isNotEmpty()) Text(todayErr, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            // Суровите ключове от облака: по тях се проверява кое поле е кое.
            Text(
                pick("Суровите ключове за днес (ключ = стойност):", "Raw keys for today (key = value):"),
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Bold,
            )
            Text(
                if (fields.isEmpty()) pick("Няма данни за днес.", "No data for today.")
                else fields.joinToString("\n") { "${it.first} = ${it.second}" },
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

/** Редовете на „Днес“ и как се намира всяко поле по ключ (малки букви, без регистър). */
private fun todayRows(): List<Pair<String, (String) -> Boolean>> = listOf(
    pick("Заредено в батерията", "Charged into battery") to { k: String -> k.contains("charg") && !k.contains("discharg") },
    pick("Изхарчено от батерията", "Used from battery") to { k: String -> k.contains("discharg") },
    pick("Произведено (PV)", "Produced (PV)") to { k: String -> k == "generationvalue" },
    pick("Консумирано", "Consumed") to { k: String -> k == "consumptionvalue" },
    pick("Купено от мрежата", "Bought from grid") to { k: String -> listOf("buy", "purchase", "import").any { k.contains(it) } },
    pick("Продадено към мрежата", "Sold to grid") to { k: String -> listOf("sell", "export", "feed").any { k.contains(it) } },
)

/** Стойността на първото поле, чийто ключ отговаря; null, ако няма такова или не е число. */
private fun fieldValue(fields: List<Pair<String, String>>, match: (String) -> Boolean): Double? =
    fields.firstOrNull { match(it.first.lowercase(Locale.ROOT)) }?.second?.toDoubleOrNull()

