package bg.solar.nightcharge.data

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt

/**
 * Измислен хибриден инвертор за демо режима. Отговаря със същата форма като Deye Cloud,
 * за да може приложението да се разгледа без профил. Нищо не се изпраща по мрежата.
 */
object DemoDeye {
    const val APP_ID = "demo"
    private const val STATION = 1L
    private const val SN = "DEMO000001"
    private val tou = JSONArray()

    fun respond(path: String, body: JSONObject): JSONObject {
        val r = JSONObject().put("success", true).put("code", "1000000")
        when (path) {
            "/station/listWithDevice" -> r.put(
                "stationList",
                JSONArray().put(
                    JSONObject().put("id", STATION).put("name", "Демо къща").put(
                        "deviceListItems",
                        JSONArray().put(JSONObject().put("deviceSn", SN).put("deviceType", "INVERTER").put("productId", "SUN-8K-SG04LP1-EU")),
                    ),
                ),
            )
            "/station/latest" -> r.put("batterySOC", 46.0).put("generationPower", 0.0).put("consumptionPower", 420.0)
            "/device/latest" -> r.put(
                "deviceDataList",
                JSONArray().put(
                    JSONObject().put("deviceSn", SN).put(
                        "dataList",
                        JSONArray()
                            .put(point("RatedPower", "8000", "W"))
                            .put(point("BatteryVoltage", "52.1", "V"))
                            .put(point("SOC", "46", "%")),
                    ),
                ),
            )
            "/config/battery" -> r.put("battCapacity", 200.0)
            "/config/tou" -> r.put("timeUseSettingItems", tou)
            "/order/sys/tou/update" -> {
                val items = body.optJSONArray("timeUseSettingItems") ?: JSONArray()
                while (tou.length() > 0) tou.remove(0)
                for (i in 0 until items.length()) tou.put(items.get(i))
                r.put("orderId", 0).put("message", "Демо: нищо не е изпратено към истински инвертор.")
            }
            "/station/history" -> r.put("stationDataItems", if (body.optInt("granularity") == 1) hourly(body) else history(body))
        }
        return r
    }

    private fun point(key: String, value: String, unit: String) =
        JSONObject().put("key", key).put("value", value).put("unit", unit)

    /** Сезонно производство за 6 kWp и консумация около 14 kWh на ден. */
    private fun history(body: JSONObject): JSONArray {
        val out = JSONArray()
        val from = LocalDate.parse(body.optString("startAt"))
        val to = LocalDate.parse(body.optString("endAt"))
        val today = LocalDate.now()
        var d = from
        while (d.isBefore(to) && d.isBefore(today)) {
            val season = 0.5 - 0.5 * cos(2 * PI * (d.dayOfYear - 10) / 365.0)
            val weather = 0.55 + 0.45 * ((d.toEpochDay() * 7919 % 100) / 100.0)
            val pv = ((6.0 + 30.0 * season) * weather * 10).roundToInt() / 10.0
            val cons = ((14.0 + 4.0 * (1 - season) + (d.toEpochDay() % 5) * 0.4) * 10).roundToInt() / 10.0
            out.put(
                JSONObject().put("year", d.year).put("month", d.monthValue).put("day", d.dayOfMonth)
                    .put("generationValue", pv).put("consumptionValue", cons),
            )
            d = d.plusDays(1)
        }
        return out
    }

    /** Почасови записи за един ден (granularity 1): слънце от 7 до 19 ч., батерия през нощта. Днес спира до сегашния час. */
    private fun hourly(body: JSONObject): JSONArray {
        val out = JSONArray()
        val day = LocalDate.parse(body.optString("startAt"))
        val zone = ZoneId.of("Europe/Sofia")
        val now = ZonedDateTime.now(zone)
        val season = 0.5 - 0.5 * cos(2 * PI * (day.dayOfYear - 10) / 365.0)
        var soc = 46.0
        for (h in 0 until 24) {
            val t = day.atTime(h, 30).atZone(zone)
            if (t.isAfter(now)) break
            val sun = if (h in 7..18) sin(PI * (h - 6.5) / 12.0) else 0.0
            val pv = max(0.0, (1500.0 + 4500.0 * season) * sun)
            val load = 350.0 + if (h in 7..8 || h in 18..22) 900.0 else 0.0
            val surplus = pv - load
            val charge = if (surplus > 0 && soc < 100) surplus.coerceAtMost(3000.0) else 0.0
            // През зимата батерията се дозарежда от мрежата в нощните часове.
            val fromGrid = if (h in 1..3) 2500.0 * (1 - season) else 0.0
            val discharge = if (surplus < 0 && soc > 20 && fromGrid < 100) (-surplus).coerceAtMost(2500.0) else 0.0
            val purchase = max(0.0, load - pv - discharge) + fromGrid
            soc = (soc + (charge + fromGrid - discharge) / 100.0).coerceIn(10.0, 100.0)
            out.put(
                JSONObject().put("timeStamp", t.toEpochSecond())
                    .put("generationPower", pv).put("consumptionPower", load)
                    .put("purchasePower", purchase).put("chargePower", charge + fromGrid).put("dischargePower", discharge)
                    .put("batterySOC", soc),
            )
        }
        return out
    }

}
