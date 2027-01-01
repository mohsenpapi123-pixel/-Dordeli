package com.orbittrade.ai

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import com.orbittrade.ai.data.Api
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable
fun EconomicCalendarPage() {
    var events by remember { mutableStateOf(emptyList<JSONObject>()) }
    var countryOptions by remember { mutableStateOf(emptyList<JSONObject>()) }
    var loading by remember { mutableStateOf(true) }
    var countriesLoading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var countriesError by remember { mutableStateOf<String?>(null) }
    var stale by remember { mutableStateOf(false) }
    var countriesStale by remember { mutableStateOf(false) }
    var updatedAt by remember { mutableStateOf("") }
    var reload by remember { mutableIntStateOf(0) }
    var currencyFilter by remember { mutableStateOf("ALL") }
    var countryFilter by remember { mutableStateOf("ALL") }
    var importanceFilter by remember { mutableStateOf("all") }
    var dateFilter by remember { mutableStateOf("7d") }
    var clock by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val zone = remember { ZoneId.systemDefault() }
    val today = remember(clock) { Instant.ofEpochMilli(clock).atZone(zone).toLocalDate() }
    val nextMonday = remember(today) { today.with(java.time.temporal.TemporalAdjusters.next(java.time.DayOfWeek.MONDAY)) }
    val nextSunday = remember(nextMonday) { nextMonday.plusDays(6) }

    LaunchedEffect(Unit) {
        countriesLoading = true
        countriesError = null
        runCatching { withContext(Dispatchers.IO) { Api.economicCalendarCountries() } }
            .onSuccess { payload ->
                val array = payload.optJSONArray("countries")
                countryOptions = (0 until (array?.length() ?: 0)).mapNotNull { array?.optJSONObject(it) }
                countriesStale = payload.optBoolean("stale", false)
                if (countryOptions.isEmpty()) countriesError = "فهرست کشورها از منبع دریافت نشد."
            }
            .onFailure { countriesError = it.message ?: "دریافت فهرست کشورها ناموفق بود." }
        countriesLoading = false
    }

    LaunchedEffect(reload, dateFilter) {
        loading = true
        error = null
        val range = when (dateFilter) {
            "today" -> today to today
            "7d" -> today to today.plusDays(6)
            "next_week" -> nextMonday to nextSunday
            else -> null
        }
        runCatching {
            withContext(Dispatchers.IO) {
                Api.economicCalendar(range?.first?.toString() ?: "", range?.second?.toString() ?: "")
            }
        }.onSuccess { payload ->
            val array = payload.optJSONArray("events")
            events = (0 until (array?.length() ?: 0)).mapNotNull { array?.optJSONObject(it) }
            stale = payload.optBoolean("stale", false)
            updatedAt = payload.optString("updated_at", "")
            if (events.isEmpty()) error = "برای این بازه رویدادی از منبع دریافت نشد."
        }.onFailure { error = it.message ?: "دریافت تقویم ناموفق بود." }
        loading = false
    }

    LaunchedEffect(Unit) {
        while (true) { clock = System.currentTimeMillis(); delay(30_000) }
    }

    val currencies = remember(events, countryOptions) {
        (events.map { it.optString("currency") } + countryOptions.map { it.optString("currency") })
            .filter { it.isNotBlank() }.distinct().sorted()
    }
    val visible = remember(events, currencyFilter, countryFilter, importanceFilter, dateFilter, clock) {
        events.filter { event ->
            val currencyOk = currencyFilter == "ALL" || event.optString("currency") == currencyFilter
            val countryOk = countryFilter == "ALL" || event.optString("countryCode") == countryFilter
            val rawImportance = event.optString("importance").lowercase()
            val level = when (rawImportance) {
                "3", "high", "زیاد" -> 3
                "2", "medium", "متوسط" -> 2
                else -> 1
            }
            val importanceOk = when (importanceFilter) {
                "high" -> level >= 3
                "medium" -> level >= 2
                "low" -> level == 1
                else -> true
            }
            val dateOk = runCatching {
                val raw = event.optString("time")
                val date = runCatching { Instant.parse(raw).atZone(zone).toLocalDate() }
                    .getOrElse { java.time.OffsetDateTime.parse(raw).atZoneSameInstant(zone).toLocalDate() }
                when (dateFilter) {
                    "today" -> date == today
                    "7d" -> !date.isBefore(today) && !date.isAfter(today.plusDays(6))
                    "next_week" -> !date.isBefore(nextMonday) && !date.isAfter(nextSunday)
                    else -> true
                }
            }.getOrDefault(false)
            currencyOk && countryOk && importanceOk && dateOk
        }.sortedBy { it.optString("time") }
    }

    Column(Modifier.fillMaxWidth().background(Navy).padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(20.dp)) {
            Column(Modifier.padding(15.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("تقویم رویدادهای اقتصادی", color = TextMain, fontSize = 18.sp, fontWeight = FontWeight.ExtraBold)
                    Text(if (stale || countriesStale) "داده ذخیره‌شده" else "B I Q U O T E",
                        color = if (stale || countriesStale) Warning else AccentCyan, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                }
                Text("زمان رویدادها بر اساس منطقه زمانی گوشی • مقادیر واقعی فقط پس از انتشار منبع نمایش داده می‌شوند.", color = TextMuted, fontSize = 11.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    listOf("today" to "امروز", "7d" to "۷ روز", "next_week" to "هفته آینده", "all" to "همه").forEach { (key, label) ->
                        FilterChip(selected = dateFilter == key, onClick = { if (dateFilter != key) { dateFilter = key; reload++ } }, label = { Text(label, fontSize = 10.sp) })
                    }
                }
                Text(if (dateFilter == "next_week") "بازه هفته آینده: $nextMonday تا $nextSunday" else "بازه انتخاب‌شده: " + when(dateFilter) {
                    "today" -> today.toString()
                    "7d" -> "$today تا ${today.plusDays(6)}"
                    else -> "بدون محدودیت تاریخ"
                }, color = TextMuted, fontSize = 10.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
                    listOf("all" to "همه اهمیت", "high" to "زیاد", "medium" to "متوسط و زیاد", "low" to "کم").forEach { (key, label) ->
                        FilterChip(selected = importanceFilter == key, onClick = { importanceFilter = key }, label = { Text(label, fontSize = 9.sp) })
                    }
                }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("ارز:", color = TextMuted, fontSize = 11.sp)
                    FilterChip(selected = currencyFilter == "ALL", onClick = { currencyFilter = "ALL" }, label = { Text("همه") })
                    currencies.forEach { code ->
                        FilterChip(selected = currencyFilter == code, onClick = { currencyFilter = code }, label = { Text(code, fontSize = 10.sp) })
                    }
                }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("کشور:", color = TextMuted, fontSize = 11.sp)
                    FilterChip(selected = countryFilter == "ALL", onClick = { countryFilter = "ALL" }, label = { Text("همه") })
                    countryOptions.forEach { country ->
                        val code = country.optString("code")
                        if (code.isNotBlank()) FilterChip(
                            selected = countryFilter == code, onClick = { countryFilter = code },
                            label = { Text(country.optString("name", code), fontSize = 10.sp) }
                        )
                    }
                }
                if (countriesLoading) LinearProgressIndicator(Modifier.fillMaxWidth(), color = AccentCyan)
                countriesError?.let { Text(it, color = Warning, fontSize = 10.sp) }
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth(), color = AccentCyan)
                error?.let { Text(it, color = if (events.isEmpty()) Warning else TextMuted, fontSize = 11.sp) }
                if (updatedAt.isNotBlank()) Text("آخرین به‌روزرسانی: $updatedAt UTC • منبع: Biquote", color = TextMuted, fontSize = 9.sp)
                TextButton(onClick = { reload++ }) { Text("به‌روزرسانی رویدادها") }
                if (stale || countriesStale) Text("اتصال زنده برقرار نیست؛ داده ذخیره‌شده نمایش داده می‌شود.", color = Warning, fontSize = 10.sp)
            }
        }
        if (!loading && visible.isEmpty() && events.isNotEmpty()) Text("رویدادی با این فیلترها پیدا نشد.", color = TextMuted)
        visible.forEach { event ->
            val rawTime = event.optString("time")
            val parsed = remember(event) {
                runCatching { Instant.parse(rawTime) }
                    .recoverCatching { java.time.OffsetDateTime.parse(rawTime).toInstant() }.getOrNull()
            }
            val exactTime = event.optString("timeMode") == "exact"
            val timeText = if (!exactTime) {
                runCatching { LocalDate.parse(rawTime.take(10)).format(DateTimeFormatter.ofPattern("EEE, d MMM", Locale.getDefault())) }.getOrDefault(rawTime)
            } else parsed?.atZone(zone)?.format(DateTimeFormatter.ofPattern("EEE d MMM • HH:mm", Locale.getDefault())) ?: rawTime
            val remaining = parsed?.toEpochMilli()?.minus(clock)
            val countdown = if (remaining == null || !exactTime) "زمان دقیق اعلام نشده"
                else if (remaining <= 0) "زمان انتشار رسیده"
                else { val mins = remaining / 60_000; "تا انتشار: ${mins / 60}س ${mins % 60}د" }
            val importance = event.optString("importance").lowercase()
            val high = importance in setOf("high", "3", "زیاد")
            val medium = importance in setOf("medium", "2", "متوسط")
            val country = event.optString("countryCode")
            val flag = country.takeIf { it.length == 2 }?.uppercase()?.map { it.code + 127397 }?.joinToString("") { String(Character.toChars(it)) } ?: "🌐"
            Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(17.dp), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(13.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("$flag  ${event.optString("currency")} • ${event.optString("name")}", color = TextMain, fontWeight = FontWeight.Bold, fontSize = 13.sp, modifier = Modifier.weight(1f))
                        Text(if (high) "● زیاد" else if (medium) "● متوسط" else "● کم", color = if (high) Warning else AccentCyan, fontSize = 10.sp)
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(timeText, color = TextMuted, fontSize = 10.sp)
                        Text(countdown, color = if (remaining != null && remaining in 0L..900_000L) Warning else AccentCyan, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        CalendarValue("قبلی", event.opt("previous"))
                        CalendarValue("پیش‌بینی", event.opt("forecast"))
                        CalendarValue("واقعی", event.opt("actual"))
                    }
                    event.opt("revisedPrevious")?.takeUnless { it == JSONObject.NULL }?.let { CalendarValue("قبلیِ اصلاح‌شده", it) }
                    val diff = event.opt("actualForecastDifference")
                    if (diff != null && diff != JSONObject.NULL) Text("اختلاف واقعی با پیش‌بینی: $diff", color = if ((diff as? Number)?.toDouble()?.let { it >= 0 } == true) Mint else Warning, fontSize = 10.sp)
                    Text("کشور: ${event.optString("countryCode")} • منبع: ${event.optString("source", "Biquote")}", color = TextMuted, fontSize = 9.sp)
                }
            }
        }
        if (events.isEmpty() && !loading && error == null) Text("در حال حاضر رویدادی برای نمایش در دسترس نیست.", color = TextMuted)
    }
}

@Composable
private fun CalendarValue(label: String, value: Any?) {
    val shown = if (value == null || value == JSONObject.NULL || value.toString().isBlank()) "—" else value.toString()
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.widthIn(min = 65.dp)) {
        Text(label, color = TextMuted, fontSize = 9.sp)
        Text(shown, color = TextMain, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
    }
}
