package com.orbittrade.ai.chart

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Reusable calculation and persistence layer for ORBIT's seven advanced chart features.
 * Candles must be ordered oldest -> newest. Volume is never fabricated.
 */
data class OrbitChartCandle(
    val timestamp: Long,
    val open: Double,
    val high: Double,
    val low: Double,
    val close: Double,
    val volume: Double?,
    val volumeIsValid: Boolean
) {
    fun isValid(): Boolean =
        timestamp > 0 && listOf(open, high, low, close).all { it.isFinite() && it > 0.0 } &&
            high >= max(open, close) && low <= min(open, close) && high >= low
}

data class OrbitFibLevel(val ratio: Double, val price: Double, val label: String)

object OrbitFibonacci {
    private val retracementRatios = listOf(0.0, 0.236, 0.382, 0.5, 0.618, 0.786, 1.0)
    private val extensionRatios = listOf(1.0, 1.272, 1.414, 1.618, 2.0, 2.618)

    /** Two manually selected anchors. Anchor A -> B defines impulse direction. */
    fun retracement(anchorA: Double, anchorB: Double): List<OrbitFibLevel> {
        require(anchorA.isFinite() && anchorB.isFinite() && anchorA > 0.0 &&
            anchorB > 0.0 && anchorA != anchorB)
        val low = min(anchorA, anchorB)
        val high = max(anchorA, anchorB)
        val bullish = anchorB > anchorA
        val span = high - low
        return retracementRatios.map { ratio ->
            val price = if (bullish) high - span * ratio else low + span * ratio
            OrbitFibLevel(ratio, price, "${(ratio * 100).toInt()}%")
        }
    }

    /** Three anchors: A->B is the impulse, C is the pullback endpoint. */
    fun extension(pointA: Double, pointB: Double, pointC: Double): List<OrbitFibLevel> {
        require(listOf(pointA, pointB, pointC).all { it.isFinite() && it > 0.0 })
        require(pointA != pointB) { "Impulse anchors A and B must differ." }
        val impulse = pointB - pointA
        return extensionRatios.map { ratio ->
            OrbitFibLevel(ratio, pointC + impulse * ratio, "${ratio}x")
        }
    }
}

data class OrbitVolumeProfile(
    val bins: List<Bin>,
    val pointOfControl: Double,
    val valueAreaHigh: Double,
    val valueAreaLow: Double,
    val totalVolume: Double
) {
    data class Bin(val priceLow: Double, val priceHigh: Double, val volume: Double)
}

/**
 * OHLCV approximation: each candle's volume is distributed evenly across its
 * low-high range. This is not tick-by-tick volume-at-price.
 */
object OrbitVolumeAnalytics {
    const val DEFAULT_PROFILE_BINS = 30

    fun volumeProfile(
        candles: List<OrbitChartCandle>,
        binCount: Int = DEFAULT_PROFILE_BINS,
        valueAreaFraction: Double = 0.70
    ): OrbitVolumeProfile? {
        require(binCount in 5..200)
        require(valueAreaFraction in 0.5..0.95)
        val valid = candles.filter {
            it.isValid() && it.volumeIsValid && (it.volume ?: 0.0) > 0.0
        }
        if (valid.isEmpty()) return null
        val minPrice = valid.minOf { it.low }
        val maxPrice = valid.maxOf { it.high }
        if (maxPrice <= minPrice) return null
        val step = (maxPrice - minPrice) / binCount
        val volumes = DoubleArray(binCount)
        valid.forEach { candle ->
            val first = floor((candle.low - minPrice) / step).toInt().coerceIn(0, binCount - 1)
            val last = floor((candle.high - minPrice) / step).toInt().coerceIn(0, binCount - 1)
            val share = (candle.volume ?: 0.0) / (last - first + 1).coerceAtLeast(1)
            for (i in first..last) volumes[i] += share
        }
        val total = volumes.sum()
        if (total <= 0.0) return null
        val pocIndex = volumes.indices.maxByOrNull { volumes[it] } ?: return null
        var left = pocIndex
        var right = pocIndex
        var accumulated = volumes[pocIndex]
        val target = total * valueAreaFraction
        while (accumulated < target && (left > 0 || right < binCount - 1)) {
            val lv = if (left > 0) volumes[left - 1] else -1.0
            val rv = if (right < binCount - 1) volumes[right + 1] else -1.0
            if (rv > lv) { right++; accumulated += volumes[right] }
            else { left--; accumulated += volumes[left] }
        }
        val bins = volumes.indices.map { i ->
            OrbitVolumeProfile.Bin(minPrice + i * step, minPrice + (i + 1) * step, volumes[i])
        }
        return OrbitVolumeProfile(
            bins,
            minPrice + (pocIndex + 0.5) * step,
            minPrice + (right + 1) * step,
            minPrice + left * step,
            total
        )
    }

    /** Caller supplies the session start in the chart's chosen timezone. */
    fun sessionVwap(candles: List<OrbitChartCandle>, sessionStartEpochMillis: Long): Double? {
        val session = candles.filter {
            it.timestamp >= sessionStartEpochMillis && it.isValid() &&
                it.volumeIsValid && (it.volume ?: 0.0) > 0.0
        }
        if (session.isEmpty()) return null
        var priceVolume = 0.0
        var totalVolume = 0.0
        session.forEach {
            val typicalPrice = (it.high + it.low + it.close) / 3.0
            val volume = it.volume ?: 0.0
            priceVolume += typicalPrice * volume
            totalVolume += volume
        }
        return if (totalVolume > 0.0) priceVolume / totalVolume else null
    }
}

data class OrbitVolumeBar(val timestamp: Long, val volume: Double, val isValid: Boolean)

object OrbitVolumeBars {
    fun from(candles: List<OrbitChartCandle>): List<OrbitVolumeBar> = candles.map {
        val valid = it.isValid() && it.volumeIsValid && (it.volume ?: 0.0) >= 0.0
        OrbitVolumeBar(it.timestamp, if (valid) it.volume ?: 0.0 else 0.0, valid)
    }
}

data class OrbitSignalMarker(
    val signalId: String,
    val timestamp: Long,
    val side: String,
    val entry: Double?,
    val stopLoss: Double?,
    val takeProfits: List<Double>,
    val exitPrice: Double? = null,
    val exitTimestamp: Long? = null
) {
    fun valid(): Boolean = signalId.isNotBlank() &&
        side.uppercase() in setOf("BUY", "SELL") &&
        listOfNotNull(entry, stopLoss, exitPrice).all { it.isFinite() && it > 0.0 } &&
        takeProfits.all { it.isFinite() && it > 0.0 }
}

data class OrbitSymbolSeries(val symbol: String, val candles: List<OrbitChartCandle>)

/** Normalize instruments to a common 100 baseline instead of comparing raw prices. */
object OrbitSymbolComparison {
    data class Point(val timestamp: Long, val normalized: Double)
    data class Series(val symbol: String, val points: List<Point>)

    fun normalize(series: List<OrbitSymbolSeries>): List<Series> = series.mapNotNull { item ->
        val valid = item.candles.filter { it.isValid() }
        val base = valid.firstOrNull()?.close ?: return@mapNotNull null
        if (base <= 0.0) return@mapNotNull null
        Series(item.symbol, valid.map { Point(it.timestamp, it.close / base * 100.0) })
    }
}

data class OrbitDrawing(
    val id: String,
    val symbol: String,
    val timeframe: String,
    val type: String,
    val startIndex: Int,
    val startPrice: Double,
    val endIndex: Int,
    val endPrice: Double,
    val thirdIndex: Int? = null,
    val thirdPrice: Double? = null
) {
    fun valid(): Boolean = id.isNotBlank() && symbol.isNotBlank() && timeframe.isNotBlank() &&
        type in setOf("TREND", "HORIZONTAL", "CHANNEL", "FIB_RETRACEMENT", "FIB_EXTENSION") &&
        startIndex >= 0 && endIndex >= 0 &&
        startPrice.isFinite() && endPrice.isFinite() && startPrice > 0.0 && endPrice > 0.0 &&
        (thirdPrice == null || (thirdPrice.isFinite() && thirdPrice > 0.0))
}

/** Local persistence isolated by symbol AND timeframe. */
class OrbitDrawingStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(
        "orbit_chart_drawings_v1", Context.MODE_PRIVATE
    )

    private fun key(symbol: String, timeframe: String) =
        "drawings_${symbol.uppercase()}_${timeframe.lowercase()}"

    fun load(symbol: String, timeframe: String): List<OrbitDrawing> {
        val raw = prefs.getString(key(symbol, timeframe), null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { i ->
                val o = array.optJSONObject(i) ?: return@mapNotNull null
                val drawing = OrbitDrawing(
                    id = o.optString("id"),
                    symbol = o.optString("symbol"),
                    timeframe = o.optString("timeframe"),
                    type = o.optString("type"),
                    startIndex = o.optInt("startIndex", -1),
                    startPrice = o.optDouble("startPrice", Double.NaN),
                    endIndex = o.optInt("endIndex", -1),
                    endPrice = o.optDouble("endPrice", Double.NaN),
                    thirdIndex = if (o.isNull("thirdIndex")) null else o.optInt("thirdIndex"),
                    thirdPrice = if (o.isNull("thirdPrice")) null else o.optDouble("thirdPrice")
                )
                drawing.takeIf {
                    it.valid() && it.symbol.equals(symbol, true) &&
                        it.timeframe.equals(timeframe, true)
                }
            }
        }.getOrDefault(emptyList())
    }

    fun save(symbol: String, timeframe: String, drawings: List<OrbitDrawing>) {
        require(drawings.all {
            it.valid() && it.symbol.equals(symbol, true) &&
                it.timeframe.equals(timeframe, true)
        }) { "Every drawing must be valid and belong to the requested symbol/timeframe." }
        val array = JSONArray()
        drawings.forEach { d ->
            array.put(JSONObject().apply {
                put("id", d.id); put("symbol", d.symbol); put("timeframe", d.timeframe)
                put("type", d.type); put("startIndex", d.startIndex); put("startPrice", d.startPrice)
                put("endIndex", d.endIndex); put("endPrice", d.endPrice)
                if (d.thirdIndex == null) put("thirdIndex", JSONObject.NULL)
                else put("thirdIndex", d.thirdIndex)
                if (d.thirdPrice == null) put("thirdPrice", JSONObject.NULL)
                else put("thirdPrice", d.thirdPrice)
            })
        }
        check(prefs.edit().putString(key(symbol, timeframe), array.toString()).commit()) {
            "Could not persist chart drawings."
        }
    }

    fun clear(symbol: String, timeframe: String) {
        prefs.edit().remove(key(symbol, timeframe)).apply()
    }
}

/** Prevent volume studies on demo, synthetic, unknown or tick-only volume feeds. */
data class OrbitVolumeCapability(
    val provider: String,
    val isDemo: Boolean,
    val volumeKind: String,
    val trustworthy: Boolean
) {
    fun supportsVolumeStudies(): Boolean =
        !isDemo && trustworthy && volumeKind == "TRADED" && provider.isNotBlank()
}
