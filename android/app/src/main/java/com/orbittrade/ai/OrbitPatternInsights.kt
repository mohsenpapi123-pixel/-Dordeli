package com.orbittrade.ai

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONObject
import kotlin.math.abs

private data class OrbitPivot(val index: Int, val price: Double, val rsi: Double, val macd: Double)
private data class OrbitPatternResult(
    val rsiDivergence: String,
    val macdDivergence: String,
    val trap: String,
    val detail: String
)

private fun orbitEma(values: List<Double>, period: Int): List<Double> {
    if (values.isEmpty()) return emptyList()
    val alpha = 2.0 / (period + 1.0)
    val out = MutableList(values.size) { Double.NaN }
    var ema = values.first()
    values.forEachIndexed { i, value ->
        ema = if (i == 0) value else alpha * value + (1.0 - alpha) * ema
        out[i] = ema
    }
    return out
}

private fun orbitRsi(values: List<Double>, period: Int = 14): List<Double> {
    if (values.size < period + 1) return List(values.size) { Double.NaN }
    val out = MutableList(values.size) { Double.NaN }
    var gains = 0.0
    var losses = 0.0
    for (i in 1..period) {
        val delta = values[i] - values[i - 1]
        if (delta >= 0) gains += delta else losses -= delta
    }
    var avgGain = gains / period
    var avgLoss = losses / period
    out[period] = if (avgLoss == 0.0) 100.0 else 100.0 - (100.0 / (1.0 + avgGain / avgLoss))
    for (i in period + 1 until values.size) {
        val delta = values[i] - values[i - 1]
        avgGain = (avgGain * (period - 1) + maxOf(delta, 0.0)) / period
        avgLoss = (avgLoss * (period - 1) + maxOf(-delta, 0.0)) / period
        out[i] = if (avgLoss == 0.0) 100.0 else 100.0 - (100.0 / (1.0 + avgGain / avgLoss))
    }
    return out
}

private fun orbitPatternAnalysis(candles: List<JSONObject>): OrbitPatternResult {
    val bars = candles.mapNotNull { bar ->
        val high = bar.optDouble("high", Double.NaN)
        val low = bar.optDouble("low", Double.NaN)
        val close = bar.optDouble("close", Double.NaN)
        if (high.isFinite() && low.isFinite() && close.isFinite() && high >= low && close > 0.0)
            Triple(high, low, close) else null
    }
    if (bars.size < 40) return OrbitPatternResult("داده ناکافی", "داده ناکافی", "داده ناکافی", "برای تحلیل معتبر حداقل ۴۰ کندل لازم است.")
    val closes = bars.map { it.third }
    val rsi = orbitRsi(closes)
    val ema12 = orbitEma(closes, 12)
    val ema26 = orbitEma(closes, 26)
    val macdLine = closes.indices.map { ema12[it] - ema26[it] }
    val signalLine = orbitEma(macdLine, 9)
    val macdHist = macdLine.indices.map { macdLine[it] - signalLine[it] }

    val lowPivots = mutableListOf<OrbitPivot>()
    val highPivots = mutableListOf<OrbitPivot>()
    for (i in 2 until bars.size - 2) {
        if (!rsi[i].isFinite() || !macdHist[i].isFinite()) continue
        val lo = bars[i].second
        val hi = bars[i].first
        if ((i - 2 until i).all { lo < bars[it].second } && (i + 1..i + 2).all { lo <= bars[it].second })
            lowPivots += OrbitPivot(i, lo, rsi[i], macdHist[i])
        if ((i - 2 until i).all { hi > bars[it].first } && (i + 1..i + 2).all { hi >= bars[it].first })
            highPivots += OrbitPivot(i, hi, rsi[i], macdHist[i])
    }
    fun divergence(pivots: List<OrbitPivot>, lows: Boolean, useRsi: Boolean): String {
        if (pivots.size < 2) return "هنوز شناسایی نشد"
        val a = pivots[pivots.size - 2]
        val b = pivots.last()
        if (b.index - a.index < 3) return "هنوز شناسایی نشد"
        val av = if (useRsi) a.rsi else a.macd
        val bv = if (useRsi) b.rsi else b.macd
        val priceMove = if (lows) b.price < a.price else b.price > a.price
        val indicatorMove = if (lows) bv > av else bv < av
        val hiddenPriceMove = if (lows) b.price > a.price else b.price < a.price
        val hiddenIndicatorMove = if (lows) bv < av else bv > av
        return when {
            priceMove && indicatorMove -> if (lows) "واگرایی مثبت معمولی" else "واگرایی منفی معمولی"
            hiddenPriceMove && hiddenIndicatorMove -> if (lows) "واگرایی مثبت مخفی" else "واگرایی منفی مخفی"
            else -> "واگرایی تأیید نشد"
        }
    }
    val rsiBull = divergence(lowPivots, true, true)
    val rsiBear = divergence(highPivots, false, true)
    val macdBull = divergence(lowPivots, true, false)
    val macdBear = divergence(highPivots, false, false)
    fun choose(a: String, b: String): String = when {
        a.contains("مثبت معمولی") || b.contains("مثبت معمولی") -> "واگرایی مثبت معمولی"
        a.contains("منفی معمولی") || b.contains("منفی معمولی") -> "واگرایی منفی معمولی"
        a.contains("مثبت مخفی") || b.contains("مثبت مخفی") -> "واگرایی مثبت مخفی"
        a.contains("منفی مخفی") || b.contains("منفی مخفی") -> "واگرایی منفی مخفی"
        else -> "واگرایی تأیید نشد"
    }
    val rsiResult = choose(rsiBull, rsiBear)
    val macdResult = choose(macdBull, macdBear)

    val last = bars.last()
    val prior = bars.takeLast(21).dropLast(1)
    val priorHigh = prior.maxOf { it.first }
    val priorLow = prior.minOf { it.second }
    val bullTrap = last.first > priorHigh && last.third < priorHigh
    val bearTrap = last.second < priorLow && last.third > priorLow
    val trap = when {
        bullTrap && bearTrap -> "حرکت غیرعادی؛ بررسی دستی لازم است"
        bullTrap -> "احتمال تله خریداران (Bull Trap)"
        bearTrap -> "احتمال تله فروشندگان (Bear Trap)"
        else -> "تله واضحی در آخرین کندل دیده نشد"
    }
    val confirmations = listOf(rsiResult, macdResult).count { it.contains("واگرایی") && !it.contains("تأیید نشد") }
    val detail = when {
        bullTrap -> "سقف ۲۰ کندل قبلی شکسته شد، اما قیمت زیر آن بسته شد."
        bearTrap -> "کف ۲۰ کندل قبلی شکسته شد، اما قیمت بالای آن بسته شد."
        confirmations == 2 -> "RSI و MACD هر دو واگرایی نشان می‌دهند؛ این وضعیت به‌تنهایی سیگنال ورود نیست."
        confirmations == 1 -> "فقط یکی از دو اندیکاتور واگرایی نشان می‌دهد؛ منتظر تأیید قیمت بمانید."
        else -> "واگرایی یا تله مشخصی تأیید نشده است."
    }
    return OrbitPatternResult(rsiResult, macdResult, trap, detail)
}

@Composable
internal fun OrbitPatternInsightsCard(symbol: String, timeframe: String, candles: List<JSONObject>) {
    val result = orbitPatternAnalysis(candles)
    val positive = result.trap.contains("فروشندگان") || result.rsiDivergence.contains("مثبت") || result.macdDivergence.contains("مثبت")
    val negative = result.trap.contains("خریداران") || result.rsiDivergence.contains("منفی") || result.macdDivergence.contains("منفی")
    val accent = when { positive && !negative -> Color(0xFF35D6A0); negative && !positive -> Color(0xFFFF7888); else -> Color(0xFFFFC15A) }
    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp), colors = CardDefaults.cardColors(containerColor = Color(0xFF0D1B32))) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Text("واگرایی و تله‌های بازار", color = Color(0xFFEAF2FF), fontSize = 14.sp, fontWeight = FontWeight.Bold)
            Text("$symbol • ${timeframe.uppercase()} • بر پایه کندل‌های دریافتی", color = Color(0xFF91A9C4), fontSize = 9.sp)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("RSI", color = Color(0xFF91A9C4), fontSize = 10.sp)
                    Text(result.rsiDivergence, color = if (result.rsiDivergence.contains("مثبت")) Color(0xFF35D6A0) else if (result.rsiDivergence.contains("منفی")) Color(0xFFFF7888) else Color(0xFFEAF2FF), fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("MACD", color = Color(0xFF91A9C4), fontSize = 10.sp)
                    Text(result.macdDivergence, color = if (result.macdDivergence.contains("مثبت")) Color(0xFF35D6A0) else if (result.macdDivergence.contains("منفی")) Color(0xFFFF7888) else Color(0xFFEAF2FF), fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                }
            }
            Text("تله بازار", color = Color(0xFF91A9C4), fontSize = 10.sp)
            Text(result.trap, color = accent, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Text(result.detail, color = Color(0xFFB8C9DC), fontSize = 10.sp, lineHeight = 15.sp)
            Text("تشخیص الگوریتمی اولیه است؛ آخرین کندل ممکن است هنوز باز باشد. این هشدار به‌تنهایی BUY/SELL صادر نمی‌کند.", color = Color(0xFF829BB7), fontSize = 9.sp, lineHeight = 13.sp)
        }
    }
}
