package com.orbittrade.ai

import android.os.Bundle
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import androidx.fragment.app.FragmentActivity
import androidx.biometric.BiometricPrompt
import androidx.biometric.BiometricManager
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.orbittrade.ai.data.Api
import org.json.JSONObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import android.util.Base64
import java.util.concurrent.Executor

private data class OrbitPalette(
    val background: Color, val backgroundBottom: Color, val panel: Color,
    val panelRaised: Color, val border: Color, val accent: Color,
    val text: Color, val muted: Color
)
private fun formatOrbitPrice(symbol: String, raw: String?): String {
    val value = raw?.replace(",", "")?.trim()?.toDoubleOrNull() ?: return "—"
    if (!value.isFinite()) return "—"
    val decimals = when (symbol.uppercase()) {
        "NAS100", "NASDAQ100", "US100", "USTEC", "US30", "DJI30", "DJ30", "DOW30", "WALLSTREET30" -> 0
        "XAUUSD", "GOLD" -> 1
        "EURUSD", "GBPUSD", "USDJPY" -> 5
        else -> 2
    }
    return String.format(java.util.Locale.US, "%,.${decimals}f", value)
}
private fun orbitColorFromHex(raw: String, fallback: Color): Color = runCatching {
    Color(android.graphics.Color.parseColor(if (raw.startsWith("#")) raw else "#$raw"))
}.getOrDefault(fallback)
private fun orbitPaletteFor(theme: String, customAccent: String, customBackground: String = "", customText: String = ""): OrbitPalette {
    val base = when (theme) {
        "emerald" -> OrbitPalette(Color(0xFF071A18), Color(0xFF0B2823), Color(0xFF0D2925), Color(0xFF143A32), Color(0xFF28594E), Color(0xFF42D6A4), Color(0xFFF0FFF9), Color(0xFFB7D9CD))
        "purple" -> OrbitPalette(Color(0xFF140F26), Color(0xFF201638), Color(0xFF241A3A), Color(0xFF30224A), Color(0xFF51406F), Color(0xFFB69CFF), Color(0xFFF7F1FF), Color(0xFFD0C3E8))
        "graphite" -> OrbitPalette(Color(0xFF11151C), Color(0xFF1A2029), Color(0xFF1D2530), Color(0xFF293442), Color(0xFF3B4B5D), Color(0xFFFFB86B), Color(0xFFF5F7FA), Color(0xFFC2CCD8))
        "light" -> OrbitPalette(Color(0xFFF1F5FA), Color(0xFFE4EBF3), Color(0xFFFFFFFF), Color(0xFFF8FAFD), Color(0xFFCBD5E1), Color(0xFF1769AA), Color(0xFF142235), Color(0xFF526579))
        "sunset" -> OrbitPalette(Color(0xFF24121D), Color(0xFF3A1D2A), Color(0xFF321B29), Color(0xFF482638), Color(0xFF704052), Color(0xFFFF8C69), Color(0xFFFFF3EC), Color(0xFFE4BFB4))
        "ocean" -> OrbitPalette(Color(0xFF061B2B), Color(0xFF0A3044), Color(0xFF0C293B), Color(0xFF12415A), Color(0xFF23617A), Color(0xFF42D9E8), Color(0xFFE9FCFF), Color(0xFFB3D6DF))
        "royal" -> OrbitPalette(Color(0xFF17132D), Color(0xFF29204A), Color(0xFF211B3D), Color(0xFF332A59), Color(0xFF51447C), Color(0xFFE0B65C), Color(0xFFFFF9E9), Color(0xFFD5C9E8))
        else -> OrbitPalette(Color(0xFF071226), Color(0xFF091D35), Color(0xFF0D1B32), Color(0xFF132946), Color(0xFF284768), Color(0xFF62D9FF), Color(0xFFF0F6FF), Color(0xFFC7D8E9))
    }
    val accent = if (customAccent.isBlank()) base.accent else orbitColorFromHex(customAccent, base.accent)
    val background = if (customBackground.isBlank()) base.background else orbitColorFromHex(customBackground, base.background)
    val text = if (customText.isBlank()) base.text else orbitColorFromHex(customText, base.text)
    return base.copy(background = background, backgroundBottom = if (customBackground.isBlank()) base.backgroundBottom else background, accent = accent, text = text, muted = if (customText.isBlank()) base.muted else text)
}
private var activeOrbitPalette by mutableStateOf(orbitPaletteFor("midnight", ""))

/**
 * Routes decorative blue/neutral UI colors through the active palette.
 * Semantic market colors (BUY/SELL, warning and profit/loss colors) are preserved.
 */
private fun orbitThemeColor(source: Color): Color {
    val hsv = FloatArray(3)
    android.graphics.Color.RGBToHSV(
        (source.red * 255f).toInt().coerceIn(0, 255),
        (source.green * 255f).toInt().coerceIn(0, 255),
        (source.blue * 255f).toInt().coerceIn(0, 255),
        hsv
    )
    val hue = hsv[0]
    val saturation = hsv[1]
    val value = hsv[2]
    val palette = activeOrbitPalette
    val isBlueFamily = hue in 185f..285f
    if (saturation < 0.16f) {
        return when {
            value < 0.12f -> palette.background
            value < 0.29f -> palette.panel
            value < 0.52f -> palette.panelRaised
            value > 0.88f -> palette.text
            value > 0.62f -> palette.muted
            else -> palette.border
        }
    }
    if (isBlueFamily) {
        return when {
            value < 0.16f -> palette.background
            value < 0.30f -> palette.panel
            value < 0.48f -> palette.panelRaised
            saturation < 0.38f && value > 0.82f -> palette.muted
            saturation < 0.38f -> palette.border
            value > 0.72f -> palette.accent
            else -> palette.panelRaised
        }
    }
    return source
}
private val Navy: Color get() = activeOrbitPalette.background
private val Panel: Color get() = activeOrbitPalette.panel
private val Mint: Color get() = activeOrbitPalette.accent
private val BlueDeep = orbitThemeColor(Color(0xFFEAF4FF))
private val AccentCyan: Color get() = activeOrbitPalette.accent
private val PanelRaised: Color get() = activeOrbitPalette.panelRaised
private val BorderBlue: Color get() = activeOrbitPalette.border
private val BlueSoft: Color get() = activeOrbitPalette.panelRaised
private val TextMain: Color get() = activeOrbitPalette.text
private val TextMuted: Color get() = activeOrbitPalette.muted
private val Warning = orbitThemeColor(Color(0xFFFFC15A))

class MainActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Api.initialize(this)
        // Start persistent market monitoring as soon as the app is opened.
        scheduleOrbitPriceAlerts(applicationContext)
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 7301)
        }
        setContent { OrbitLaunchHost() }
    }
}



private fun newOrbitSalt(): String { val bytes = ByteArray(16); SecureRandom().nextBytes(bytes); return Base64.encodeToString(bytes, Base64.NO_WRAP) }
private fun hashOrbitPin(pin: String, salt: String): String {
    val saltBytes = Base64.decode(salt, Base64.NO_WRAP)
    val spec = PBEKeySpec(pin.toCharArray(), saltBytes, 120_000, 256)
    return try { Base64.encodeToString(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded, Base64.NO_WRAP) } finally { spec.clearPassword() }
}
private fun constantTimeEquals(first: String, second: String): Boolean = java.security.MessageDigest.isEqual(first.toByteArray(Charsets.UTF_8), second.toByteArray(Charsets.UTF_8))

@Composable
private fun OrbitLaunchHost() {
    var splashVisible by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) {
        delay(1400)
        splashVisible = false
    }
    if (splashVisible) {
        OrbitSplashScreen()
    } else {
        OrbitApp()
    }
}

@Composable
private fun TechnicalAnalysisIcon(modifier: Modifier = Modifier) {
    Box(modifier = modifier.size(38.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val candleColors = listOf(orbitThemeColor(Color(0xFF35D6B0)), orbitThemeColor(Color(0xFF35D6B0)), orbitThemeColor(Color(0xFFFF647C)))
            val xs = listOf(w * 0.22f, w * 0.47f, w * 0.70f)
            val tops = listOf(h * 0.25f, h * 0.12f, h * 0.34f)
            val bottoms = listOf(h * 0.70f, h * 0.62f, h * 0.77f)
            xs.forEachIndexed { index, x ->
                val color = candleColors[index]
                drawLine(color, Offset(x, h * 0.08f), Offset(x, h * 0.91f), strokeWidth = w * 0.055f)
                drawRoundRect(color = color, topLeft = Offset(x - w * 0.075f, tops[index]), size = Size(w * 0.15f, bottoms[index] - tops[index]), cornerRadius = androidx.compose.ui.geometry.CornerRadius(w * 0.025f))
            }
        }
        Box(Modifier.align(Alignment.BottomEnd).size(18.dp).clip(RoundedCornerShape(50)).background(orbitThemeColor(Color(0xFF183A60))), contentAlignment = Alignment.Center) {
            Text("$", color = orbitThemeColor(Color(0xFFFFD166)), fontSize = 12.sp, fontWeight = FontWeight.Black)
        }
    }
}
@Composable
private fun OrbitLogoMark(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val c = center
        val globeRadius = size.minDimension * 0.29f
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(orbitThemeColor(Color(0xFFB7F1FF)), orbitThemeColor(Color(0xFF238FE8)), orbitThemeColor(Color(0xFF063A86))),
                center = Offset(c.x - globeRadius * 0.28f, c.y - globeRadius * 0.34f),
                radius = globeRadius * 1.65f
            ),
            radius = globeRadius,
            center = c
        )
        drawCircle(
            color = orbitThemeColor(Color(0xFF7EDFFF)).copy(alpha = 0.55f),
            radius = globeRadius * 0.76f,
            center = c,
            style = Stroke(width = size.minDimension * 0.012f)
        )
        rotate(degrees = -24f, pivot = c) {
            drawOval(
                color = orbitThemeColor(Color(0xFF42BFFF)),
                topLeft = Offset(c.x - size.width * 0.48f, c.y - size.height * 0.19f),
                size = Size(size.width * 0.96f, size.height * 0.38f),
                style = Stroke(width = size.minDimension * 0.075f)
            )
            drawOval(
                color = orbitThemeColor(Color(0xFFB6EEFF)).copy(alpha = 0.9f),
                topLeft = Offset(c.x - size.width * 0.48f, c.y - size.height * 0.19f),
                size = Size(size.width * 0.96f, size.height * 0.38f),
                style = Stroke(width = size.minDimension * 0.012f)
            )
        }
        drawCircle(
            color = orbitThemeColor(Color(0xFFB8F2FF)),
            radius = size.minDimension * 0.025f,
            center = Offset(c.x - globeRadius * 0.34f, c.y - globeRadius * 0.42f)
        )
    }
}

@Composable
private fun OrbitSplashScreen() {
    Box(
        modifier = Modifier.fillMaxSize().background(
            Brush.verticalGradient(
                colorStops = arrayOf(
                    0.0f to orbitThemeColor(Color(0xFF071226)),
                    0.52f to orbitThemeColor(Color(0xFF060F20)),
                    1.0f to orbitThemeColor(Color(0xFF050D1B))
                )
            )
        ),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier.fillMaxSize().padding(28.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(Modifier.weight(1f))
            OrbitLogoMark(Modifier.size(136.dp))
            Spacer(Modifier.height(25.dp))
            Text(
                "ORBIT",
                color = activeOrbitPalette.text,
                fontSize = 34.sp,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = 6.sp
            )
            Spacer(Modifier.height(5.dp))
            Text(
                "TRADE AI",
                color = orbitThemeColor(Color(0xFF52D8FF)),
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 4.sp
            )
            Spacer(Modifier.height(16.dp))
            Text(
                "تحلیل هوشمند بازارهای مالی",
                color = orbitThemeColor(Color(0xFFB8D7F5)),
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium
            )
            Spacer(Modifier.weight(1f))
            LinearProgressIndicator(
                modifier = Modifier.width(116.dp).height(3.dp).clip(RoundedCornerShape(8.dp)),
                color = orbitThemeColor(Color(0xFF52D8FF)),
                trackColor = orbitThemeColor(Color(0xFF1F436A))
            )
            Spacer(Modifier.height(14.dp))
            Text(
                "SMART MARKET INTELLIGENCE",
                color = orbitThemeColor(Color(0xFF6F8EAE)),
                fontSize = 8.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.8.sp
            )
            Spacer(Modifier.height(22.dp))
        }
    }
}

private fun orbitCurrencyFlag(code: String): String = when (code.uppercase()) {
    "USD" -> "🇺🇸"
    "EUR" -> "🇪🇺"
    "GBP" -> "🇬🇧"
    "JPY" -> "🇯🇵"
    "CHF" -> "🇨🇭"
    "CAD" -> "🇨🇦"
    "AUD" -> "🇦🇺"
    "NZD" -> "🇳🇿"
    "CNY" -> "🇨🇳"
    "HKD" -> "🇭🇰"
    "SGD" -> "🇸🇬"
    "SEK" -> "🇸🇪"
    "NOK" -> "🇳🇴"
    "MXN" -> "🇲🇽"
    "ZAR" -> "🇿🇦"
    "TRY" -> "🇹🇷"
    "PLN" -> "🇵🇱"
    "CZK" -> "🇨🇿"
    "HUF" -> "🇭🇺"
    else -> "🌐"
}

private fun orbitMarketFlag(market: String, symbol: String, baseAsset: String, quoteAsset: String): String {
    if (market.equals("forex", ignoreCase = true)) {
        val clean = symbol.uppercase().filter { it in 'A'..'Z' }
        val base = baseAsset.ifBlank { clean.take(3) }
        val quote = quoteAsset.ifBlank { clean.drop(3).take(3) }
        return orbitCurrencyFlag(base) + orbitCurrencyFlag(quote)
    }
    return when (market.uppercase()) {
        "CRYPTO" -> "₿"
        "INDICES" -> "▥"
        "COMMODITIES" -> "◈"
        else -> "◉"
    }
}

@Composable
private fun OrbitHomeDashboard(
    symbol: String, timeframe: String, candles: List<JSONObject>,
    marketData: JSONObject?, signal: JSONObject?, dataStatus: String,
    onAnalyze: () -> Unit, onRefresh: () -> Unit, onTimeframeChange: (String) -> Unit,
    isRefreshing: Boolean
) {
    val dashboardContext = LocalContext.current
    var monitorStatus by remember { mutableStateOf("starting") }
    var monitorLastChecked by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) {
        while (true) {
            val prefs = dashboardContext.getSharedPreferences("orbit_price_alerts", android.content.Context.MODE_PRIVATE)
            monitorStatus = prefs.getString("multi_watch_status", "starting") ?: "starting"
            monitorLastChecked = prefs.getLong("multi_watch_checked_at", 0L)
            delay(60_000)
        }
    }
    val closes = candles.mapNotNull { it.optDouble("close").takeIf { v -> v.isFinite() && v > 0.0 } }
    val price = marketData?.optDouble("last_price", Double.NaN)?.takeIf { it.isFinite() && it > 0.0 } ?: closes.lastOrNull()
    val barsPerDay = when (timeframe) { "1m" -> 1440; "5m" -> 288; "15m" -> 96; "1h" -> 24; "4h" -> 6; "1d" -> 1; else -> 0 }
    val dailyChange = if (barsPerDay > 0 && closes.size > barsPerDay) {
        val prior = closes[closes.size - 1 - barsPerDay]
        if (prior > 0.0) ((closes.last() - prior) / prior) * 100.0 else null
    } else null
    // Buyer/seller strength is derived from candle-body pressure, not forecast probability.
    // Spot FX volume is not centralized, so this intentionally does not claim order-flow volume.
    val strengthBars = candles.takeLast(20)
    val candlePressures = strengthBars.mapNotNull { bar ->
        val high = bar.optDouble("high", Double.NaN)
        val low = bar.optDouble("low", Double.NaN)
        val open = bar.optDouble("open", Double.NaN)
        val close = bar.optDouble("close", Double.NaN)
        val range = high - low
        if (high.isFinite() && low.isFinite() && open.isFinite() && close.isFinite() && range > 0.0) {
            ((close - open) / range).coerceIn(-1.0, 1.0)
        } else null
    }
    val pressureMean = candlePressures.takeIf { it.isNotEmpty() }?.average()
    val buyerStrength = pressureMean?.let { ((50.0 + it * 50.0).toInt()).coerceIn(0, 100) }
    val sellerStrength = buyerStrength?.let { 100 - it }
    val pressureMagnitude = candlePressures.sumOf { kotlin.math.abs(it) }
    val pressureConsistency = if (pressureMagnitude > 0.0) {
        (kotlin.math.abs(candlePressures.sum()) / pressureMagnitude).coerceIn(0.0, 1.0)
    } else 0.0
    val calculationReliability = if (candlePressures.isNotEmpty()) {
        ((candlePressures.size / 20.0) * 50.0 + pressureConsistency * 50.0).toInt().coerceIn(0, 100)
    } else null
    val demoFeed = signal?.optBoolean("demo_data", true) != false
    val freshFeed = !demoFeed && signal?.optString("freshness_status") == "recent"
    val high = candles.mapNotNull { it.optDouble("high").takeIf { v -> v.isFinite() && v > 0 } }.maxOrNull()
    val low = candles.mapNotNull { it.optDouble("low").takeIf { v -> v.isFinite() && v > 0 } }.minOrNull()
    val latestTime = candles.lastOrNull()?.let { bar ->
        bar.optString("timestamp").takeIf { !it.isNullOrBlank() && it != "null" }
            ?: bar.optString("time").takeIf { !it.isNullOrBlank() && it != "null" }
    } ?: "—"
    val fmt: (Double?) -> String = { v -> v?.let { formatOrbitPrice(symbol, it.toString()) } ?: "—" }
    val positive = dailyChange?.let { it >= 0 } ?: false
    val cyan = AccentCyan
    val navy = PanelRaised
    val panel = Panel
    val bg = Brush.verticalGradient(listOf(Navy, activeOrbitPalette.backgroundBottom, PanelRaised))
    Column(Modifier.fillMaxWidth().background(bg).padding(horizontal = 10.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        val checkedAgoMinutes = if (monitorLastChecked > 0L)
            ((System.currentTimeMillis() - monitorLastChecked).coerceAtLeast(0L) / 60_000L) else null
        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = orbitThemeColor(Color(0xFF102A43)),
            shape = RoundedCornerShape(12.dp)
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    Box(Modifier.size(7.dp).clip(RoundedCornerShape(50)).background(
                        if (monitorStatus == "ok") orbitThemeColor(Color(0xFF42D9B0)) else orbitThemeColor(Color(0xFFFFC15A))
                    ))
                    Text("پایش خودکار", color = orbitThemeColor(Color(0xFF8BD8FF)), fontWeight = FontWeight.Bold, fontSize = 11.sp)
                    Text(
                        when (monitorStatus) {
                            "ok" -> "فعال"
                            "partial" -> "در حال تکمیل"
                            "offline" -> "قطع اتصال"
                            else -> "در انتظار"
                        },
                        color = if (monitorStatus == "ok") orbitThemeColor(Color(0xFF42D9B0)) else orbitThemeColor(Color(0xFFFFC15A)),
                        fontSize = 10.sp
                    )
                }
                Text(
                    checkedAgoMinutes?.let { "آخرین بررسی: ${it} دقیقه قبل" } ?: "بررسی خودکار هر ۵ دقیقه",
                    color = orbitThemeColor(Color(0xFF9FB5CE)), fontSize = 9.sp
                )
            }
        }
        Column(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Text(
                "◉  ORBIT TRADE AI",
                modifier = Modifier.fillMaxWidth(),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                color = orbitThemeColor(Color(0xFFF2F7FF)), fontSize = 19.sp, fontWeight = FontWeight.Black
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    color = if (isRefreshing) orbitThemeColor(Color(0xFF18334B)) else orbitThemeColor(Color(0xFF123B35)),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.clickable(enabled = !isRefreshing, onClick = onRefresh)
                ) {
                    Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (isRefreshing) CircularProgressIndicator(
                            color = orbitThemeColor(Color(0xFF8BD8FF)), modifier = Modifier.size(14.dp), strokeWidth = 2.dp
                        ) else Text("↻", color = orbitThemeColor(Color(0xFF8BD8FF)), fontSize = 17.sp, fontWeight = FontWeight.Bold)
                        Text(if (isRefreshing) "در حال دریافت" else "تازه‌سازی",
                            color = orbitThemeColor(Color(0xFFEAF4FF)), fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    }
                }
                Surface(
                    color = if (freshFeed) orbitThemeColor(Color(0xFF123B35)) else orbitThemeColor(Color(0xFF3D3020)),
                    shape = RoundedCornerShape(24.dp)
                ) {
                    Row(Modifier.padding(horizontal = 11.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Box(Modifier.size(7.dp).clip(RoundedCornerShape(50)).background(
                            if (freshFeed) orbitThemeColor(Color(0xFF42D9B0)) else orbitThemeColor(Color(0xFFFFC15A))
                        ))
                        Text(
                            if (demoFeed) "داده آزمایشی" else if (freshFeed) "داده زنده" else "داده قدیمی",
                            color = if (freshFeed) orbitThemeColor(Color(0xFF42D9B0)) else orbitThemeColor(Color(0xFFFFC15A)),
                            fontSize = 10.sp, fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
        Card(shape = RoundedCornerShape(24.dp), colors = CardDefaults.cardColors(containerColor = navy), modifier = Modifier.fillMaxWidth()) {
            Row(Modifier.fillMaxWidth().height(188.dp).padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1.05f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text(symbol.uppercase(), color = activeOrbitPalette.text, fontSize = 23.sp, fontWeight = FontWeight.Black)
                    Text(when (symbol.uppercase()) { "XAUUSD" -> "طلا / دلار آمریکا"; "NAS100" -> "شاخص نزدک ۱۰۰"; "US30" -> "شاخص داوجونز"; "UKOIL" -> "نفت برنت"; "USOIL" -> "نفت خام آمریکا"; "EURUSD" -> "یورو / دلار آمریکا"; "GBPUSD" -> "پوند / دلار آمریکا"; "USDJPY" -> "دلار / ین ژاپن"; "BTCUSDT" -> "بیت‌کوین / تتر"; "ETHUSDT" -> "اتریوم / تتر"; else -> "قیمت بازار • ${symbol.uppercase()}" }, color = orbitThemeColor(Color(0xFFD8E8FF)), fontSize = 12.sp)
                    Text(fmt(price), color = activeOrbitPalette.text, fontSize = 31.sp, fontWeight = FontWeight.Black, maxLines = 1)
                    Text(dailyChange?.let { (if (positive) "▲ +" else "▼ ") + String.format(java.util.Locale.US, "%.2f%%", it) } ?: "تغییر روزانه: —",
                        color = if (dailyChange == null) activeOrbitPalette.muted else if (positive) orbitThemeColor(Color(0xFF2EE68B)) else orbitThemeColor(Color(0xFFFF687A)), fontSize = 17.sp, fontWeight = FontWeight.Bold)
                    Text("تایم‌فریم ${timeframe.uppercase()}", color = orbitThemeColor(Color(0xFFB7D3F2)), fontSize = 10.sp)
                }
                Box(Modifier.weight(0.95f).fillMaxHeight().clip(RoundedCornerShape(18.dp)).background(Brush.linearGradient(listOf(orbitThemeColor(Color(0xFF172A42)), orbitThemeColor(Color(0xFF244765)), orbitThemeColor(Color(0xFF101D32))))), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                        Text(when (symbol.uppercase()) { "XAUUSD" -> "Au"; "NAS100" -> "NDX"; "US30" -> "DJI"; "UKOIL", "USOIL" -> "OIL"; "EURUSD", "GBPUSD", "USDJPY" -> "FX"; "BTCUSDT" -> "₿"; "ETHUSDT" -> "Ξ"; else -> symbol.take(5) }, color = orbitThemeColor(Color(0xFF8BD8FF)), fontSize = 34.sp, fontWeight = FontWeight.Black)
                        Text(symbol.uppercase(), color = orbitThemeColor(Color(0xFFD8E8FF)), fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            @Composable fun stat(label: String, value: String, icon: String, color: Color = activeOrbitPalette.text) {
                Column(Modifier.weight(1f).height(78.dp).clip(RoundedCornerShape(14.dp)).background(orbitThemeColor(Color(0xFF0D1B32))).padding(7.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                    Text(icon, color = orbitThemeColor(Color(0xFF42D9B0)), fontSize = 17.sp); Text(label, color = orbitThemeColor(Color(0xFF9BB2CC)), fontSize = 9.sp, maxLines = 1); Text(value, color = orbitThemeColor(Color(0xFFEAF2FF)), fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                }
            }
            stat("آخرین به‌روزرسانی", latestTime.take(10), "◷")
            stat("بالاترین بازه", fmt(high), "↗")
            stat("پایین‌ترین بازه", fmt(low), "↓")
            stat("تغییر روزانه", dailyChange?.let { String.format(java.util.Locale.US,"%+.2f%%",it) } ?: "—", "▮", if (positive) orbitThemeColor(Color(0xFF35E68B)) else orbitThemeColor(Color(0xFFFF7B88)))
        }
        Card(shape = RoundedCornerShape(20.dp), colors = CardDefaults.cardColors(containerColor = orbitThemeColor(Color(0xFF0D1B32))), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("نمودار کندل‌های بازار  ↗", color = orbitThemeColor(Color(0xFFEAF2FF)), fontSize = 15.sp, fontWeight = FontWeight.Bold)
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        listOf("1m", "5m", "15m", "1h", "4h", "1d").forEach { tf ->
                            val active = timeframe.equals(tf, ignoreCase = true)
                            Surface(
                                color = if (active) orbitThemeColor(Color(0xFF52C8FF)) else orbitThemeColor(Color(0xFF162B44)),
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier.clickable { onTimeframeChange(tf) }
                            ) {
                                Text(tf.uppercase(), color = if (active) activeOrbitPalette.text else orbitThemeColor(Color(0xFFB7C9DD)), fontSize = 9.sp,
                                    fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 5.dp))
                            }
                        }
                    }
                }
                val chartBars = candles.takeLast(48)
                val chartLows = chartBars.mapNotNull { it.optDouble("low").takeIf { v -> v.isFinite() && v > 0 } }
                val chartHighs = chartBars.mapNotNull { it.optDouble("high").takeIf { v -> v.isFinite() && v > 0 } }
                // Include the live quote in the viewport so its reference line
                // remains visible even when it moves beyond the last closed candle.
                val chartMin = listOfNotNull(chartLows.minOrNull(), price).minOrNull()
                val chartMax = listOfNotNull(chartHighs.maxOrNull(), price).maxOrNull()
                val chartRange = ((chartMax ?: 0.0) - (chartMin ?: 0.0)).takeIf { it > 0 } ?: 1.0
                Row(Modifier.fillMaxWidth().height(190.dp), verticalAlignment = Alignment.CenterVertically) {
                    Canvas(Modifier.weight(1f).fillMaxHeight()) {
                        repeat(5) { i -> val y=size.height*i/4f; drawLine(orbitThemeColor(Color(0xFF203650)),Offset(0f,y),Offset(size.width,y),1.dp.toPx()) }
                        if (chartBars.isNotEmpty() && chartMin != null && chartMax != null) {
                            val mn=chartMin; val range=chartRange
                            val slot=size.width/chartBars.size
                            chartBars.forEachIndexed { i,b ->
                                val o=b.optDouble("open",Double.NaN); val c=b.optDouble("close",Double.NaN)
                                val h=b.optDouble("high",Double.NaN); val l=b.optDouble("low",Double.NaN)
                                if(listOf(o,c,h,l).all { it.isFinite() && it>0 }) {
                                    val x=slot*(i+.5f)
                                    fun y(v:Double)=size.height-((v-mn)/range).toFloat()*size.height*.84f-size.height*.08f
                                    val rising=c>=o; val candleColor=if(rising) orbitThemeColor(Color(0xFF28D7A0)) else orbitThemeColor(Color(0xFFFF667D))
                                    drawLine(candleColor,Offset(x,y(h)),Offset(x,y(l)),1.4.dp.toPx())
                                    val top=minOf(y(o),y(c)); val bottom=maxOf(y(o),y(c))
                                    drawRect(candleColor,topLeft=Offset(x-slot*.27f,top),size=Size(slot*.54f,maxOf(bottom-top,2.dp.toPx())))
                                }
                            }
                            price?.let { livePrice ->
                                val liveY = size.height-((livePrice-mn)/range).toFloat()*size.height*.84f-size.height*.08f
                                drawLine(orbitThemeColor(Color(0xFFFFD166)),Offset(0f,liveY),Offset(size.width,liveY),2.dp.toPx(),
                                    pathEffect=androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(8f,5f)))
                                drawCircle(orbitThemeColor(Color(0xFFFFD166)),4.dp.toPx(),Offset(size.width-2.dp.toPx(),liveY))
                                val livePaint=android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                                     color=android.graphics.Color.WHITE; textSize=20f; textAlign=android.graphics.Paint.Align.CENTER
                                     typeface=android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT,android.graphics.Typeface.BOLD)
                                 }
                                 val labelY = (liveY - 14.dp.toPx()).coerceIn(2.dp.toPx(), size.height - 30.dp.toPx())
                                 val labelRect = android.graphics.RectF(size.width - 126.dp.toPx(), labelY, size.width - 3.dp.toPx(), labelY + 27.dp.toPx())
                                 drawContext.canvas.nativeCanvas.drawRoundRect(labelRect, 6.dp.toPx(), 6.dp.toPx(), android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.rgb(184, 135, 35) })
                                 drawContext.canvas.nativeCanvas.drawText(fmt(livePrice),labelRect.centerX(),labelY + 19.dp.toPx(),livePaint)
                            }
                        }
                    }
                    Column(Modifier.width(68.dp).fillMaxHeight(), verticalArrangement=Arrangement.SpaceBetween, horizontalAlignment=Alignment.End) {
                        if (chartMin != null && chartMax != null) {
                            (0..4).forEach { i ->
                                val level = chartMax - (chartRange * i / 4.0)
                                Text(String.format(java.util.Locale.US, "%.2f", level), color=orbitThemeColor(Color(0xFFB7C9DD)), fontSize=9.sp, maxLines=1)
                            }
                        } else {
                            repeat(5) { Text("—", color=orbitThemeColor(Color(0xFF91A9C4)), fontSize=10.sp) }
                        }
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement=Arrangement.End) {
                    Text("آخرین قیمت کندل بسته‌شده: ${fmt(price)}", color=orbitThemeColor(Color(0xFFFFD166)), fontSize=12.sp, fontWeight=FontWeight.Bold)
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Card(Modifier.weight(1.2f), shape=RoundedCornerShape(18.dp), colors=CardDefaults.cardColors(containerColor=orbitThemeColor(Color(0xFF0D1B32)))) {
                Column(Modifier.padding(12.dp), verticalArrangement=Arrangement.spacedBy(8.dp)) {
                    Text("قدرت خریداران و فروشندگان", color=orbitThemeColor(Color(0xFFEAF2FF)), fontSize=12.sp, fontWeight=FontWeight.Bold)
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Canvas(Modifier.size(92.dp)) {
                            val stroke=14.dp.toPx()
                            val buySweep = (buyerStrength ?: 0).toFloat() * 3.6f
                            drawArc(orbitThemeColor(Color(0xFF2DE58C)),-90f,buySweep,false,style=Stroke(stroke,cap=androidx.compose.ui.graphics.StrokeCap.Round))
                            drawArc(orbitThemeColor(Color(0xFFFF6475)),-90f+buySweep,(sellerStrength ?: 0).toFloat()*3.6f,false,style=Stroke(stroke,cap=androidx.compose.ui.graphics.StrokeCap.Round))
                        }
                        Column(Modifier.padding(start=8.dp), verticalArrangement=Arrangement.spacedBy(5.dp)) {
                            Text("🟢 خریداران ${buyerStrength?.let{"$it%"}?:"—"}", color=orbitThemeColor(Color(0xFFEAF2FF)), fontSize=11.sp)
                            Text("🔴 فروشندگان ${sellerStrength?.let{"$it%"}?:"—"}", color=orbitThemeColor(Color(0xFFEAF2FF)), fontSize=11.sp)
                        }
                    }
                    Row(Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(8.dp)).background(orbitThemeColor(Color(0xFF1B3048)))) {
                        if(buyerStrength!=null && sellerStrength!=null) {
                            if(buyerStrength>0) Box(Modifier.weight(buyerStrength.toFloat()).fillMaxHeight().background(orbitThemeColor(Color(0xFF2DE58C))))
                            if(sellerStrength>0) Box(Modifier.weight(sellerStrength.toFloat()).fillMaxHeight().background(orbitThemeColor(Color(0xFFFF6475))))
                        }
                    }
                    Text("ثبات محاسبه: ${calculationReliability?.let{"$it/100"}?:"داده ناکافی"} • ${candlePressures.size}/۲۰ کندل معتبر",
                        color=orbitThemeColor(Color(0xFF9FB5CE)), fontSize=9.sp)
                    Text("روش: میانگین نسبت بدنه به دامنه کندل‌های اخیر؛ تخمین فشار قیمتی، نه حجم واقعی سفارش‌ها یا احتمال برد.",
                        color=orbitThemeColor(Color(0xFF829BB7)), fontSize=8.sp, lineHeight=11.sp)
                }
            }
            Card(Modifier.weight(0.9f), shape=RoundedCornerShape(18.dp), colors=CardDefaults.cardColors(containerColor=orbitThemeColor(Color(0xFF0D1B32)))) {
                Column(Modifier.padding(12.dp), verticalArrangement=Arrangement.spacedBy(12.dp)) {
                    Text("وضعیت بازار", color=orbitThemeColor(Color(0xFFEAF2FF)), fontSize=13.sp, fontWeight=FontWeight.Bold)
                    val action=signal?.optString("directional_action","unknown")?.lowercase() ?: "unknown"
                    Text("روند کلی", color=orbitThemeColor(Color(0xFF91A9C4)), fontSize=10.sp)
                    Text(if(action=="buy") "صعودی" else if(action=="sell") "نزولی" else "نامشخص", color=if(action=="buy") orbitThemeColor(Color(0xFF35E6A1)) else if(action=="sell") orbitThemeColor(Color(0xFFFF7587)) else activeOrbitPalette.muted, fontSize=13.sp, fontWeight=FontWeight.Bold)
                    Text("قدرت روند", color=orbitThemeColor(Color(0xFF91A9C4)), fontSize=10.sp)
                    Text(signal?.optString("strength_label","نامشخص") ?: "نامشخص", color=orbitThemeColor(Color(0xFFEAF2FF)), fontSize=12.sp)
                    Text("نوسانات", color=orbitThemeColor(Color(0xFF91A9C4)), fontSize=10.sp)
                    Text("بر اساس دادهٔ موجود", color=orbitThemeColor(Color(0xFFEAF2FF)), fontSize=10.sp)
                }
            }
        }
        OrbitPatternInsightsCard(symbol = symbol, timeframe = timeframe, candles = candles)
        Card(Modifier.fillMaxWidth().clickable(onClick=onAnalyze), shape=RoundedCornerShape(18.dp), colors=CardDefaults.cardColors(containerColor=orbitThemeColor(Color(0xFF0D1B32)))) {
            Row(Modifier.fillMaxWidth().padding(15.dp), verticalAlignment=Alignment.CenterVertically, horizontalArrangement=Arrangement.SpaceBetween) {
                Text("◎", color=orbitThemeColor(Color(0xFF42D9B0)), fontSize=40.sp)
                Column(Modifier.weight(1f).padding(horizontal=10.dp)) {
                    Text("تحلیل هوشمند ORBIT", color=orbitThemeColor(Color(0xFFF2F7FF)), fontSize=17.sp, fontWeight=FontWeight.Black)
                    Text("بررسی روند، نقاط ورود و خروج و ارائه سیگنال دقیق", color=orbitThemeColor(Color(0xFFC6D7EA)), fontSize=10.sp)
                }
                Text("❯", color=orbitThemeColor(Color(0xFF52C8FF)), fontSize=25.sp)
            }
        }
        TextButton(onClick=onRefresh, modifier=Modifier.align(Alignment.CenterHorizontally)) { Text("↻ تازه‌سازی داده‌های بازار", color=orbitThemeColor(Color(0xFF52C8FF))) }
    }
}

@Composable
fun OrbitApp() {
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        ProvideTextStyle(
            MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Content)
        ) {
            OrbitAppContent()
        }
    }
}

@Composable
private fun OrbitAppContent() {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val themePrefs = remember { context.getSharedPreferences("orbit_appearance", android.content.Context.MODE_PRIVATE) }
    var selectedTheme by remember { mutableStateOf(themePrefs.getString("theme", "midnight") ?: "midnight") }
    var customAccentHex by remember { mutableStateOf(themePrefs.getString("custom_accent", "") ?: "") }
    var customBackgroundHex by remember { mutableStateOf(themePrefs.getString("custom_background", "") ?: "") }
    var customTextHex by remember { mutableStateOf(themePrefs.getString("custom_text", "") ?: "") }
    var customBackgroundInput by remember { mutableStateOf(customBackgroundHex) }
    var customTextInput by remember { mutableStateOf(customTextHex) }
    var customAccentInput by remember { mutableStateOf(customAccentHex) }
    var themeMessage by remember { mutableStateOf("") }
    LaunchedEffect(selectedTheme, customAccentHex, customBackgroundHex, customTextHex) {
        activeOrbitPalette = orbitPaletteFor(selectedTheme, customAccentHex, customBackgroundHex, customTextHex)
        themePrefs.edit().putString("theme", selectedTheme).putString("custom_accent", customAccentHex).putString("custom_background", customBackgroundHex).putString("custom_text", customTextHex).apply()
    }
    val securityPrefs = remember { context.getSharedPreferences("orbit_security", android.content.Context.MODE_PRIVATE) }
    var pinHash by remember { mutableStateOf(securityPrefs.getString("pin_hash", null)) }
    var pinSalt by remember { mutableStateOf(securityPrefs.getString("pin_salt", null)) }
    var biometricEnabled by remember { mutableStateOf(securityPrefs.getBoolean("biometric_enabled", false)) }
    var locked by remember { mutableStateOf(pinHash != null) }
    var unlockPin by remember { mutableStateOf("") }
    var lockError by remember { mutableStateOf("") }
    var securityPin by remember { mutableStateOf("") }
    var securityPinConfirm by remember { mutableStateOf("") }
    var changePinCurrent by remember { mutableStateOf("") }
    var disablePinConfirm by remember { mutableStateOf("") }
    var securityMessage by remember { mutableStateOf("") }
    val activity = context as? FragmentActivity
    val biometricExecutor = remember { ContextCompat.getMainExecutor(context) }
    fun verifyPin(candidate: String): Boolean = runCatching { pinHash != null && pinSalt != null &&
        constantTimeEquals(pinHash!!, hashOrbitPin(candidate, pinSalt!!)) }.getOrDefault(false)
    fun verifyUnlockPin(candidate: String): Boolean {
        val now = System.currentTimeMillis()
        val lockoutUntil = securityPrefs.getLong("pin_lockout_until", 0L)
        if (lockoutUntil > now) {
            val seconds = ((lockoutUntil - now + 999L) / 1000L).coerceAtLeast(1L)
            lockError = "به‌دلیل تلاش‌های ناموفق، $seconds ثانیه دیگر دوباره تلاش کن."
            return false
        }
        if (candidate.length != 6) {
            lockError = "رمز ورود باید ۶ رقم باشد."
            return false
        }
        if (verifyPin(candidate)) {
            securityPrefs.edit().remove("pin_failed_attempts").remove("pin_lockout_until").apply()
            return true
        }
        val attempts = securityPrefs.getInt("pin_failed_attempts", 0) + 1
        if (attempts >= 5) {
            securityPrefs.edit().putInt("pin_failed_attempts", 0)
                .putLong("pin_lockout_until", now + 30_000L).apply()
            lockError = "۵ تلاش ناموفق؛ ورود تا ۳۰ ثانیه قفل شد."
        } else {
            securityPrefs.edit().putInt("pin_failed_attempts", attempts).apply()
            lockError = "رمز نادرست است. تلاش باقی‌مانده: ${5 - attempts}"
        }
        return false
    }
    fun promptBiometric() {
        if (activity == null) { lockError = "احراز هویت زیستی در این دستگاه در دسترس نیست."; return }
        val availability = BiometricManager.from(context).canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK)
        if (availability != BiometricManager.BIOMETRIC_SUCCESS) { lockError = "اثر انگشت فعال یا ثبت نشده است؛ با رمز وارد شوید."; return }
        val prompt = BiometricPrompt(activity, biometricExecutor, object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) { securityPrefs.edit().remove("pin_failed_attempts").remove("pin_lockout_until").apply(); locked = false; unlockPin = ""; lockError = "" }
            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) { lockError = errString.toString() }
            override fun onAuthenticationFailed() { lockError = "اثر انگشت تأیید نشد؛ دوباره تلاش کنید." }
        })
        val info = BiometricPrompt.PromptInfo.Builder().setTitle("قفل امنیتی ORBIT")
            .setSubtitle("برای ورود اثر انگشت خود را تأیید کنید")
            .setNegativeButtonText("استفاده از رمز").build()
        prompt.authenticate(info)
    }
    DisposableEffect(lifecycleOwner, pinHash) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP && pinHash != null) locked = true }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    var status by remember { mutableStateOf("در حال اتصال به سرور…") }
    var apiBaseUrl by remember { mutableStateOf(Api.currentBaseUrl()) }
    var apiToken by remember { mutableStateOf("") }
    var apiTokenVisible by remember { mutableStateOf(false) }
    var connectionStatus by remember { mutableStateOf("نشانی سرور را بررسی کنید.") }
    var selected by remember { mutableStateOf("XAUUSD") }
    var selectedTab by remember { mutableStateOf("signals") }
    val orbitDrawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val orbitScope = rememberCoroutineScope()
    var signal by remember { mutableStateOf<JSONObject?>(null) }
    var signalBusy by remember { mutableStateOf(false) }
    var aiExplanation by remember { mutableStateOf<String?>(null) }
    var aiExplanationStatus by remember { mutableStateOf("") }
    var signalRequestId by remember { mutableIntStateOf(0) }
    var loadedAnalysisKey by remember { mutableStateOf("") }
    var trendData by remember { mutableStateOf<JSONObject?>(null) }
    var trendBusy by remember { mutableStateOf(false) }
    var trendError by remember { mutableStateOf<String?>(null) }
    var trendLoadedSymbol by remember { mutableStateOf("") }
    var chartTimeframe by remember { mutableStateOf("1h") }
    var chartCandles by remember { mutableStateOf(listOf<JSONObject>()) }
    var liquidityByTimeframe by remember { mutableStateOf<Map<String, List<String>>>(emptyMap()) }
    var liquidityBusy by remember { mutableStateOf(false) }
    var chartLevels by remember { mutableStateOf(listOf<Double>()) }
    var chartTrendLines by remember { mutableStateOf(listOf<ChartTrendLine>()) }
    var pendingTrendPoint by remember { mutableStateOf<Pair<Int, Double>?>(null) }
    var pendingChannelLine by remember { mutableStateOf<ChartTrendLine?>(null) }
    var chartInteractionMode by remember { mutableStateOf("inspect") }
    var showChartFvg by remember { mutableStateOf(false) }
    var showChartSupplyDemand by remember { mutableStateOf(false) }
    var showChartLiquidity by remember { mutableStateOf(false) }
    var showChartStructure by remember { mutableStateOf(false) }
    var showChartFibonacci by remember { mutableStateOf(false) }
    var showChartTrendLines by remember { mutableStateOf(false) }
    var showChartPatterns by remember { mutableStateOf(true) }
    var showChartLevels by remember { mutableStateOf(false) }
    var showChartSupportResistance by remember { mutableStateOf(true) }
    var showChartIchimoku by remember { mutableStateOf(false) }
    var showChartEma20 by remember { mutableStateOf(false) }
    var showChartEma50 by remember { mutableStateOf(false) }
    var showChartEma200 by remember { mutableStateOf(false) }
    var chartProvider by remember { mutableStateOf("orbit") }
    var selectedCandleIndex by remember { mutableStateOf<Int?>(null) }
    var chartFullscreen by remember { mutableStateOf(false) }
    var chartStatus by remember { mutableStateOf("در حال دریافت نمودار…") }
    var marketDataInfo by remember { mutableStateOf<JSONObject?>(null) }
    var goldReference by remember { mutableStateOf<JSONObject?>(null) }
    var backtest by remember { mutableStateOf<JSONObject?>(null) }
    var loadedBacktestKey by remember { mutableStateOf("") }
    var backtestBusy by remember { mutableStateOf(false) }
    var backtestRequestId by remember { mutableIntStateOf(0) }
    var calibration by remember { mutableStateOf<JSONObject?>(null) }
    var calibrationBusy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var marketItems by remember { mutableStateOf(listOf<JSONObject>()) }
    var marketWarnings by remember { mutableStateOf(listOf<String>()) }
    var marketCatalogLoaded by remember { mutableStateOf(false) }
    var marketSearch by remember { mutableStateOf("") }
    var marketFilter by remember { mutableStateOf("ALL") }
    var marketsExpanded by remember { mutableStateOf(true) }
    var newsItems by remember { mutableStateOf(listOf<JSONObject>()) }
    var newsTopic by remember { mutableStateOf("all") }
    var newsRequestId by remember { mutableIntStateOf(0) }
    var newsStatus by remember { mutableStateOf("در حال دریافت خبرهای فارکس…") }
    var accountData by remember { mutableStateOf<JSONObject?>(null) }
    var accountStatus by remember { mutableStateOf("برای دریافت اطلاعات حساب، اتصال امن MT5 لازم است.") }
    var accountBusy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val uriHandler = LocalUriHandler.current

    val defaultWatchlistSymbols = listOf("UKOIL", "XAUUSD", "NAS100", "US30", "EURUSD", "BTCUSDT")
    val watchlistDisplayNames = mapOf(
        "UKOIL" to "نفت برنت",
        "XAUUSD" to "طلا",
        "NAS100" to "نزدک",
        "US30" to "داوجونز",
        "EURUSD" to "یورو / دلار",
        "BTCUSDT" to "بیت‌کوین"
    )
    var watchlistSymbols by remember {
        mutableStateOf(run {
            val prefs = context.getSharedPreferences("orbit_watchlist", android.content.Context.MODE_PRIVATE)
            val saved = prefs.getStringSet("symbols", null).orEmpty().toSet()
            val merged = saved + defaultWatchlistSymbols
            if (merged != saved) prefs.edit().putStringSet("symbols", merged).apply()
            merged
        })
    }
    var watchlistQuotes by remember { mutableStateOf<Map<String, JSONObject>>(emptyMap()) }
    var watchlistRequestId by remember { mutableIntStateOf(0) }
    var watchlistStatus by remember { mutableStateOf("برای دریافت قیمت‌ها در حال اتصال…") }

    fun persistWatchlist(next: Set<String>) {
        watchlistSymbols = next
        context.getSharedPreferences("orbit_watchlist", android.content.Context.MODE_PRIVATE)
            .edit().putStringSet("symbols", next.toSet()).apply()
    }
    fun toggleWatchlist(symbol: String) {
        if (symbol in defaultWatchlistSymbols && symbol in watchlistSymbols) return
        persistWatchlist(if (symbol in watchlistSymbols) watchlistSymbols - symbol else watchlistSymbols + symbol)
    }

    suspend fun refreshWatchlistQuotes(symbols: List<String>) {
        val requestId = ++watchlistRequestId
        val requestedSymbols = symbols.distinct()
        if (requestedSymbols.isEmpty()) {
            watchlistStatus = "واچ‌لیست خالی است."
            watchlistQuotes = emptyMap()
            return
        }
        watchlistStatus = "در حال دریافت قیمت‌ها…"
        val fetched = withContext(Dispatchers.IO) {
            requestedSymbols.associateWith { symbol ->
                runCatching {
                    val quote = Api.marketStatus(symbol, "1m")
                    val price = quote.optDouble("last_price", Double.NaN)
                    if (price.isFinite() && price > 0.0) quote else null
                }.getOrNull()
            }
        }
        // A slower, older refresh must never overwrite a newer response or
        // repopulate symbols that were removed while the request was running.
        if (requestId != watchlistRequestId) return
        val activeSymbols = watchlistSymbols
        val successful = fetched.filterValues { it != null }
            .filterKeys { it in activeSymbols }
            .mapValues { (_, quote) ->
                JSONObject(quote!!.toString())
                    .put("_orbit_cache_stale", false)
                    .put("_orbit_received_at_ms", System.currentTimeMillis())
            }
        // Keep the last known quote during a provider outage, but explicitly mark
        // it stale so the UI never presents cached data as a fresh live quote.
        val retained = watchlistQuotes.filterKeys { it in activeSymbols && it in requestedSymbols }
            .mapValues { (_, quote) ->
                JSONObject(quote.toString()).put("_orbit_cache_stale", true)
            }
        watchlistQuotes = retained + successful
        watchlistStatus = when {
            successful.isEmpty() -> "دریافت قیمت جدید ناموفق بود؛ آخرین قیمت‌های قبلی حفظ شدند."
            successful.size < requestedSymbols.size ->
                "قیمت ${successful.size} از ${requestedSymbols.size} نماد تازه شد؛ مقادیر قبلی بقیه حفظ شدند."
            else -> "قیمت ${successful.size} نماد با موفقیت تازه شد."
        }
    }
    val filteredMarkets = marketItems.filter { instrument ->
        val query = marketSearch.trim().lowercase()
        val marketMatches = marketFilter == "ALL" ||
            instrument.optString("market").equals(marketFilter, ignoreCase = true)
        val marketName = when (instrument.optString("market").lowercase()) {
            "forex" -> "فارکس ارز جفت ارز ارزها"
            "indices" -> "شاخص شاخص‌ها ایندکس"
            "crypto" -> "کریپتو رمزارز ارز دیجیتال"
            "commodities" -> "کالا کالاها طلا نفت فلزات"
            "other" -> "سایر"
            else -> ""
        }
        val searchableFields = listOf(
            instrument.optString("symbol"),
            instrument.optString("display_symbol"),
            instrument.optString("broker_symbol"),
            instrument.optString("market"),
            marketName,
            instrument.optString("category"),
            instrument.optString("base_asset"),
            instrument.optString("quote_asset"),
            instrument.optString("provider"),
            instrument.optString("description"),
            instrument.optString("path"),
            instrument.optString("trade_status"),
            instrument.optString("status")
        )
        marketMatches && (query.isEmpty() || searchableFields.any {
            it.lowercase().contains(query)
        })
    }

    fun refreshMarkets(forceRefresh: Boolean = false) {
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) { Api.markets(refresh = forceRefresh) }
                val array = result.optJSONArray("items")
                marketItems = if (array == null) emptyList() else
                    (0 until array.length()).mapNotNull { array.optJSONObject(it) }
                val warnings = result.optJSONArray("warnings")
                marketWarnings = if (warnings == null) emptyList() else
                    (0 until warnings.length()).map { warnings.optString(it) }
                marketCatalogLoaded = true
            } catch (e: Exception) {
                error = e.message ?: "Could not load market catalogue"
            }
        }
    }

    fun refreshForexNews(topic: String = newsTopic, forceRefresh: Boolean = false) {
        val requestId = ++newsRequestId
        scope.launch {
            newsStatus = "در حال دریافت خبرهای فارکس…"
            try {
                val result = withContext(Dispatchers.IO) { Api.forexNews(refresh = forceRefresh, topic = topic) }
                if (requestId != newsRequestId || topic != newsTopic) return@launch
                val array = result.optJSONArray("items")
                newsItems = if (array == null) emptyList() else
                    (0 until array.length()).mapNotNull { array.optJSONObject(it) }
                val baseStatus = if (newsItems.isEmpty()) "خبری در دسترس نیست" else
                    "${newsItems.size} خبر • ${result.optString("topic_label", "همه موضوعات")}"
                val stale = result.optBoolean("stale", false)
                val staleAge = result.optLong("stale_age_seconds", -1L)
                val freshnessWarning = if (stale) {
                    val ageLabel = if (staleAge >= 0) " (قدمت: ${staleAge / 60} دقیقه)" else ""
                    " • ⚠ خبرهای ذخیره‌شده؛ خوراک زنده قطع است$ageLabel"
                } else ""
                val warningArray = result.optJSONArray("warnings")
                val feedWarning = if (warningArray != null && warningArray.length() > 0) {
                    " • هشدار خوراک: " + (0 until warningArray.length())
                        .joinToString("؛ ") { warningArray.optString(it) }
                } else ""
                newsStatus = baseStatus + freshnessWarning + feedWarning
            } catch (e: Exception) {
                if (requestId == newsRequestId) newsStatus = e.message ?: "دریافت اخبار امکان‌پذیر نیست"
            }
        }
    }

    suspend fun refreshAccount() {
        accountBusy = true
        accountStatus = "در حال دریافت اطلاعات فقط‌خواندنی حساب از MT5…"
        try {
            accountData = withContext(Dispatchers.IO) { Api.mt5Account() }
            val receivedAt = accountData?.optString("received_at").orEmpty()
            accountStatus = if (receivedAt.isNotBlank()) {
                "اتصال حساب تأیید شد • آخرین دریافت: ${formatPublishedAt(receivedAt)}"
            } else {
                "اطلاعات حساب دریافت شد."
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            accountData = null
            accountStatus = e.message ?: "اطلاعات حساب MT5 در دسترس نیست."
        } finally {
            accountBusy = false
        }
    }

    fun refreshSignal() {
        val requestedSymbol = selected
        val requestedTimeframe = chartTimeframe
        context.getSharedPreferences("orbit_price_alerts", android.content.Context.MODE_PRIVATE)
            .edit().putString("watched_symbol", requestedSymbol)
            .putString("watched_timeframe", requestedTimeframe).apply()
        val requestKey = "$requestedSymbol|$requestedTimeframe"
        val requestId = ++signalRequestId
        if (loadedAnalysisKey != requestKey) {
            signal = null
            aiExplanation = null
            aiExplanationStatus = ""
            chartCandles = emptyList()
            liquidityByTimeframe = emptyMap()
            liquidityBusy = false
            chartLevels = emptyList()
            chartTrendLines = emptyList()
            pendingTrendPoint = null
            selectedCandleIndex = null
            calibration = null
            if (loadedBacktestKey != requestKey) backtest = null
            marketDataInfo = null
            goldReference = null
            status = "در حال دریافت داده‌های $requestedSymbol…"
            chartStatus = "در حال دریافت نمودار $requestedSymbol…"
        }
        signalBusy = true
        // Load chart candles independently of signal calculation. A slow or failed
        // signal endpoint must not leave the technical workspace blank.
        scope.launch {
            try {
                val rawCandles = withContext(Dispatchers.IO) {
                    Api.candles(requestedSymbol, requestedTimeframe, 150)
                }
                val candles = (0 until rawCandles.length()).mapNotNull { rawCandles.optJSONObject(it) }
                if (requestId == signalRequestId &&
                    selected == requestedSymbol && chartTimeframe == requestedTimeframe) {
                    val previousCandles = chartCandles
                    val selectedTimestamp = selectedCandleIndex
                        ?.let { previousCandles.getOrNull(it)?.optString("timestamp") }
                        ?.takeIf { !it.isNullOrBlank() }
                    chartTrendLines = chartTrendLines.mapNotNull { line ->
                        val startTimestamp = previousCandles.getOrNull(line.startIndex)?.optString("timestamp")
                        val endTimestamp = previousCandles.getOrNull(line.endIndex)?.optString("timestamp")
                        if (startTimestamp.isNullOrBlank() || endTimestamp.isNullOrBlank()) null
                        else {
                            val startIndex = candles.indexOfFirst { it.optString("timestamp") == startTimestamp }
                            val endIndex = candles.indexOfFirst { it.optString("timestamp") == endTimestamp }
                            if (startIndex < 0 || endIndex < 0) null
                            else line.copy(startIndex = startIndex, endIndex = endIndex)
                        }
                    }
                    selectedCandleIndex = selectedTimestamp?.let { timestamp ->
                        candles.indexOfFirst { it.optString("timestamp") == timestamp }.takeIf { it >= 0 }
                    }
                    chartCandles = candles
                    OrbitSignalJournal.evaluate(context, candles, requestedSymbol, requestedTimeframe)
                    chartStatus = if (candles.isEmpty()) {
                        "کندلی از منبع داده دریافت نشد"
                    } else {
                        "نمودار مستقل • ${candles.size} کندل دریافت شد"
                    }
                }
            } catch (chartError: Exception) {
                if (requestId == signalRequestId &&
                    selected == requestedSymbol && chartTimeframe == requestedTimeframe &&
                    chartCandles.isEmpty()) {
                    chartStatus = "دریافت کندل‌ها ناموفق بود: ${chartError.message ?: "خطای نامشخص"}"
                }
            }
        }
        // Refresh trend intelligence on every explicit analysis refresh so cached
        // multi-timeframe values cannot silently look live after the market moves.
        trendData = null
        trendError = null
        trendBusy = true
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) { Api.trends(requestedSymbol) }
                if (requestId == signalRequestId) {
                    trendData = result
                    trendLoadedSymbol = requestedSymbol
                }
            } catch (e: Exception) {
                if (requestId == signalRequestId) trendError = e.message ?: "دریافت اطلاعات روند ناموفق بود."
            } finally {
                if (requestId == signalRequestId) trendBusy = false
            }
        }
        scope.launch {
            error = null
            try {
                // The signal is the primary result. Optional chart/status/reference requests
                // must never prevent a valid signal from being displayed.
                val result = withContext(Dispatchers.IO) {
                    Api.signal(requestedSymbol, requestedTimeframe)
                }
                if (requestId != signalRequestId) return@launch
                signal = result
                OrbitSignalJournal.record(context, requestedSymbol, requestedTimeframe, result)
                OrbitSignalJournal.evaluate(context, chartCandles, requestedSymbol, requestedTimeframe)
                loadedAnalysisKey = requestKey
                status = if (result.optBoolean("demo_data", true)) "داده نمایشی • غیرزنده" else "داده زنده بازار"

                aiExplanation = null
                aiExplanationStatus = "در حال دریافت توضیح هوش مصنوعی…"
                scope.launch {
                    try {
                        val explanationResponse = withContext(Dispatchers.IO) {
                            Api.signalExplanation(requestedSymbol, requestedTimeframe)
                        }
                        if (requestId == signalRequestId) {
                            val ai = explanationResponse.optJSONObject("ai_explanation")
                            val groqText = ai?.optString("explanation")?.takeIf { it.isNotBlank() && it != "null" }
                            val reasons = result.optJSONArray("reasons")
                            val reasonSummary = if (reasons == null || reasons.length() == 0) {
                                "موتور تحلیل دلیل فنی مشخصی برنگردانده است."
                            } else {
                                (0 until minOf(3, reasons.length())).joinToString("؛ ") { reasons.optString(it) }
                            }
                            val directionFa = when (result.optString("directional_action").lowercase()) {
                                "buy" -> "جهت غالب بازار صعودی است"
                                "sell" -> "جهت غالب بازار نزولی است"
                                else -> "جهت بازار هنوز برتری روشنی ندارد"
                            }
                            val entryState = if (result.optBoolean("signal_eligible", false)) {
                                "شرایط داده و فیلترهای ورود تأیید شده‌اند."
                            } else {
                                "در حال حاضر ورود معتبر تأیید نشده؛ از این خروجی به‌عنوان دستور معامله استفاده نکن."
                            }
                            val localSummary = "$directionFa. امتیاز تحلیل ${result.optInt("score", 0)} از ۱۰۰ در بازه ${requestedTimeframe.uppercase()}. $entryState دلایل اصلی: $reasonSummary"
                            aiExplanation = groqText ?: localSummary
                            aiExplanationStatus = when (ai?.optString("status")) {
                                "available" -> ""
                                "disabled" -> "جمع‌بندی فارسی محلی نمایش داده شده؛ سرویس توضیح هوش مصنوعی روی سرور فعال نیست."
                                else -> "جمع‌بندی فارسی محلی نمایش داده شده؛ سرویس هوش مصنوعی فعلاً پاسخ نداده است."
                            }
                        }
                    } catch (_: Exception) {
                        if (requestId == signalRequestId) aiExplanationStatus = "اتصال به سرویس توضیح هوشمند برقرار نشد."
                    }
                }

                // Six additional candle requests are only needed on the technical page.
                if (selectedTab == "technical") {
                    try {
                        if (requestId == signalRequestId) {
                            liquidityBusy = true
                            liquidityByTimeframe = emptyMap()
                        }
                        try {
                            val liquidityFrames = listOf("1m", "5m", "15m", "1h", "4h", "1d")
                            val liquidityResults = withContext(Dispatchers.IO) {
                                liquidityFrames.associateWith { timeframe ->
                                    runCatching {
                                        val raw = Api.candles(requestedSymbol, timeframe, 100)
                                        val frameCandles = (0 until raw.length()).mapNotNull { raw.optJSONObject(it) }
                                        detectChartStructure(frameCandles).liquidityZones
                                    }.getOrDefault(emptyList())
                                }
                            }
                            if (requestId == signalRequestId) liquidityByTimeframe = liquidityResults
                        } finally {
                            if (requestId == signalRequestId) liquidityBusy = false
                        }
                    } catch (chartError: Exception) {
                        if (requestId == signalRequestId) {
                            chartStatus = "نمودار در دسترس نیست: ${chartError.message ?: "خطای دریافت کندل"}"
                        }
                    }
                }

                try {
                    val marketStatus = withContext(Dispatchers.IO) {
                        Api.marketStatus(requestedSymbol, requestedTimeframe)
                    }
                    if (requestId == signalRequestId) marketDataInfo = marketStatus
                } catch (statusError: Exception) {
                    if (requestId == signalRequestId) {
                        marketDataInfo = null
                        chartStatus = chartStatus + " • وضعیت منبع قیمت دریافت نشد"
                    }
                }

                if (requestedSymbol == "XAUUSD") {
                    goldReference = runCatching {
                        withContext(Dispatchers.IO) { Api.goldSpotReference() }
                    }.getOrNull()
                } else {
                    goldReference = null
                }
            } catch (e: Exception) {
                if (requestId == signalRequestId) {
                    status = "دریافت تحلیل ناموفق بود"
                    error = e.message ?: "Signal request failed"
                    chartStatus = "تحلیل دریافت نشد؛ دریافت مستقل کندل‌ها در حال تلاش است…"
                }
                // The technical chart must not depend on the signal endpoint.
                // Keep candle loading available even when analysis returns an error.
                runCatching {
                    val rawCandles = withContext(Dispatchers.IO) {
                        Api.candles(requestedSymbol, requestedTimeframe, 100)
                    }
                    val candles = (0 until rawCandles.length()).mapNotNull { rawCandles.optJSONObject(it) }
                    if (requestId == signalRequestId) {
                        chartCandles = candles
                        OrbitSignalJournal.evaluate(context, candles, requestedSymbol, requestedTimeframe)
                        chartStatus = if (candles.isEmpty()) {
                            "کندلی از منبع داده دریافت نشد"
                        } else {
                            "نمودار مستقل • ${candles.size} کندل • تحلیل سیگنال ناموفق بود"
                        }
                    }
                }.onFailure { chartError ->
                    if (requestId == signalRequestId) {
                        chartStatus = "دریافت مستقل نمودار هم ناموفق بود: ${chartError.message ?: "خطای نامشخص"}"
                    }
                }
            } finally {
                if (requestId == signalRequestId) signalBusy = false
            }
        }
    }

    fun refreshCalibration() {
        scope.launch {
            calibrationBusy = true
            error = null
            try {
                calibration = withContext(Dispatchers.IO) {
                    Api.calibration(selected, chartTimeframe)
                }
            } catch (e: Exception) {
                error = e.message ?: "Calibration evaluation failed"
            } finally {
                calibrationBusy = false
            }
        }
    }

    fun refreshBacktest() {
        val requestedSymbol = selected
        val requestedTimeframe = chartTimeframe
        val requestKey = "$requestedSymbol|$requestedTimeframe"
        val requestId = ++backtestRequestId
        if (loadedBacktestKey != requestKey) backtest = null
        scope.launch {
            backtestBusy = true
            error = null
            try {
                val result = withContext(Dispatchers.IO) {
                    Api.backtest(requestedSymbol, requestedTimeframe)
                }
                if (requestId == backtestRequestId &&
                    requestedSymbol == selected && requestedTimeframe == chartTimeframe) {
                    backtest = result
                    loadedBacktestKey = requestKey
                }
            } catch (e: Exception) {
                if (requestId == backtestRequestId) {
                    error = e.message ?: "Backtest request failed"
                }
            } finally {
                if (requestId == backtestRequestId) backtestBusy = false
            }
        }
    }

    LaunchedEffect(Unit) {
        // Start signal monitoring automatically on app launch; users should not
        // have to open the alerts panel to activate background signal checks.
        context.getSharedPreferences("orbit_price_alerts", android.content.Context.MODE_PRIVATE)
            .edit().putString("watched_symbol", selected)
            .putString("watched_timeframe", chartTimeframe)
            .putBoolean("multi_watch_enabled", true).apply()
        // WorkManager and notification permission are initialized once in MainActivity.onCreate().
        refreshSignal()
        // Load the full instrument catalogue only when the user opens Markets.
    }

    LaunchedEffect(Unit) {
        // In-app checks run every five minutes while the app remains open.
        // Android WorkManager background periodic checks retain the 15-minute platform minimum.
        while (true) {
            delay(5 * 60_000L)
            requestOrbitImmediateScan(context.applicationContext)
        }
    }

    LaunchedEffect(selectedTab) {
        if (selectedTab == "markets" && !marketCatalogLoaded) refreshMarkets()
    }

    // Re-read persisted symbols whenever the watchlist page is opened.
    // This also recovers entries if the activity was recreated after adding them.
    LaunchedEffect(selectedTab) {
        if (selectedTab == "watchlist") {
            val prefs = context.getSharedPreferences("orbit_watchlist", android.content.Context.MODE_PRIVATE)
            val saved = prefs.getStringSet("symbols", emptySet()).orEmpty().toSet() + defaultWatchlistSymbols
            if (saved != watchlistSymbols) {
                watchlistSymbols = saved
                prefs.edit().putStringSet("symbols", saved).apply()
            }
        }
    }

    LaunchedEffect(selectedTab, watchlistSymbols) {
        if (selectedTab == "watchlist") {
            if (watchlistSymbols.isEmpty()) {
                watchlistStatus = "هنوز نمادی به واچ‌لیست اضافه نکرده‌ای."
            }
            while (true) {
                val symbols = watchlistSymbols.toList()
                refreshWatchlistQuotes(symbols)
                delay(60_000)
            }
        }
    }

    LaunchedEffect(selectedTab) {
        if (selectedTab == "accounts") {
            while (true) {
                refreshAccount()
                delay(60_000)
            }
        }
    }

    LaunchedEffect(selected, chartTimeframe, selectedTab) {
        if (selectedTab == "analysis_detail") {
            // Entering the detail page must always produce a request, even when
            // navigation did not originate from a symbol chip/button callback.
            val analysisKey = "$selected|$chartTimeframe"
            if (loadedAnalysisKey != analysisKey && !signalBusy) refreshSignal()
            while (true) {
                delay(5 * 60_000L)
                refreshSignal()
            }
        } else if (selectedTab == "signals" || selectedTab == "technical") {
            // Re-fetch when the chart is empty even if the signal endpoint previously
            // succeeded. Signal success must not mark the chart as loaded.
            val analysisKey = "$selected|$chartTimeframe"
            val chartNeedsData = selectedTab == "technical" && chartCandles.isEmpty()
            if ((loadedAnalysisKey != analysisKey || chartNeedsData) && !signalBusy) refreshSignal()
            while (true) {
                delay(5 * 60_000L)
                refreshSignal()
            }
        }
    }

    LaunchedEffect(selected, chartTimeframe, selectedTab, marketDataInfo?.optBoolean("is_mt5", false)) {
        if ((selectedTab == "signals" || selectedTab == "technical") && marketDataInfo?.optBoolean("is_mt5", false) == true) {
            while (true) {
                delay(60_000)
                runCatching {
                    marketDataInfo = withContext(Dispatchers.IO) {
                        Api.marketStatus(selected, chartTimeframe)
                    }
                }
            }
        }
    }

    val pageTitle = when (selectedTab) {
        "signals" -> "خانه و تحلیل بازار"
        "analysis_detail" -> "تحلیل نماد $selected"
        "signal_history" -> "تاریخچه سیگنال‌ها"
        "performance" -> "ارزیابی عملکرد"
        "replay" -> "بازپخش بازار"
        "markets" -> "بازارهای جهانی"
        "watchlist" -> "واچ‌لیست قیمت زنده"
        "technical" -> "تحلیل تکنیکال"
        "reports" -> "گزارش‌های معاملاتی"
        "accounts" -> "حساب‌های من"
        "settings" -> "تنظیمات"
        "more" -> "مرکز امکانات ORBIT"
        "security" -> "قفل امنیتی"
        else -> "ORBIT TRADE AI"
    }
    val pageSubtitle = when (selectedTab) {
        "signals" -> "تحلیل هوشمند • طلا • نزدک • داوجونز"
        "analysis_detail" -> "تحلیل زنده • امتیاز • سیگنال • دلایل"
        "signal_history" -> "ثبت محلی • فیلتر • حذف • خروجی CSV"
        "performance" -> "نتایج واقعی کندل‌ها • آمار استراتژی‌ها"
        "replay" -> "بازپخش کندل‌های تاریخی بدون نگاه به آینده"
        "markets" -> "فهرست نمادها و دسته‌بندی بازارها"
        "technical" -> "نمودار حرفه‌ای • اندیکاتورها • ابزارهای ترسیم"
        "reports" -> "عملکرد، آمار و آزمون تاریخی"
        "accounts" -> "نمای کلی حساب‌ها و وضعیت اتصال"
        "settings" -> "اتصال سرور، امنیت و ترجیحات"
        "more" -> "دسترسی سریع به بخش‌های برنامه"
        "security" -> "رمز ورود و اثر انگشت"
        else -> "Your Personal Trading Partner"
    }

    MaterialTheme(colorScheme = darkColorScheme(
        primary = AccentCyan, secondary = AccentCyan, tertiary = Mint,
        background = Navy, surface = Panel, surfaceVariant = PanelRaised,
        outline = BorderBlue, onPrimary = orbitThemeColor(Color(0xFF071226)),
        onBackground = TextMain, onSurface = TextMain, onSurfaceVariant = TextMuted
    )) {
        ModalNavigationDrawer(
            drawerState = orbitDrawerState,
            gesturesEnabled = true,
            drawerContent = {
                ModalDrawerSheet(
                    modifier = Modifier.width(304.dp).fillMaxHeight(),
                    drawerContainerColor = orbitThemeColor(Color(0xFF0A192D)),
                    drawerContentColor = TextMain
                ) {
                    Column(Modifier.fillMaxSize().padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(11.dp)) {
                            OrbitLogoMark(Modifier.size(52.dp))
                            Column {
                                Text("ORBIT", color = activeOrbitPalette.text, fontSize = 20.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 2.sp)
                                Text("TRADE AI • CONTROL CENTER", color = AccentCyan, fontSize = 8.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                        HorizontalDivider(color = orbitThemeColor(Color(0xFF254A72)))
                        Text("منوی اصلی", color = TextMuted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        val drawerItems = listOf(
                            Triple("signals", "خانه و تحلیل", "⌂"),
                            Triple("markets", "بازارهای جهانی", "◫"),
                            Triple("watchlist", "واچ‌لیست من", "★"),
                            Triple("technical", "تحلیل تکنیکال", "⌁"),
                            Triple("signal_history", "تاریخچه سیگنال‌ها", "▤"),
                            Triple("performance", "ارزیابی عملکرد", "▥"),
                            Triple("replay", "بازپخش بازار", "⏵"),
                            Triple("reports", "گزارش‌های معاملاتی", "▤"),
                            Triple("more", "مرکز امکانات", "⋯"),
                            Triple("accounts", "حساب‌های من", "▣"),
                            Triple("settings", "تنظیمات", "⚙"),
                        )
                        drawerItems.forEach { (key, label, glyph) ->
                            NavigationDrawerItem(
                                label = { Text(label, fontWeight = FontWeight.SemiBold, fontSize = 13.sp) },
                                selected = selectedTab == key,
                                icon = { if (key == "technical") TechnicalAnalysisIcon(Modifier.size(26.dp)) else Text(glyph, color = if (selectedTab == key) AccentCyan else TextMuted, fontSize = 19.sp) },
                                onClick = {
                                    selectedTab = key
                                    if (key == "markets") refreshMarkets()
                                    orbitScope.launch { orbitDrawerState.close() }
                                },
                                colors = NavigationDrawerItemDefaults.colors(
                                    selectedContainerColor = orbitThemeColor(Color(0xFF1C4773)),
                                    selectedTextColor = activeOrbitPalette.text,
                                    unselectedTextColor = TextMain,
                                    unselectedIconColor = TextMuted,
                                    selectedIconColor = AccentCyan
                                )
                            )
                        }
                        Spacer(Modifier.weight(1f))
                        Surface(color = orbitThemeColor(Color(0xFF10223D)), shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                            Text("محیط امن • فقط‌خواندنی\nبدون اجرای معامله خودکار",
                                Modifier.padding(13.dp), color = orbitThemeColor(Color(0xFFB8D7F5)), fontSize = 11.sp)
                        }
                    }
                }
            }
        ) {
        Surface(modifier = Modifier.fillMaxSize(), color = Navy) {
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
                colorStops = arrayOf(
                    0.0f to Navy,
                    0.48f to activeOrbitPalette.backgroundBottom,
                    1.0f to PanelRaised
                )
            ))) {
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(start = 18.dp, end = 18.dp, top = 14.dp, bottom = 90.dp),
                verticalArrangement = Arrangement.spacedBy(17.dp)
            ) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                OrbitLogoMark(Modifier.size(48.dp))
                                Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {

                                    Text("D&D", color = orbitThemeColor(Color(0xFFFFD166)), fontSize = 9.sp,

                                        fontWeight = FontWeight.Black, letterSpacing = 2.2.sp)

                                    Text("ORBIT", color = activeOrbitPalette.text, fontSize = 20.sp,

                                        fontWeight = FontWeight.ExtraBold, letterSpacing = 2.sp)

                                    Text("TRADE AI  •  SMARTER TRADING", color = AccentCyan,

                                        fontSize = 8.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.1.sp)

                                }
                            }
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                                Surface(color = orbitThemeColor(Color(0xFF102541)), shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.clickable { orbitScope.launch { orbitDrawerState.open() } }) {
                                    Text("☰", Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                        color = AccentCyan, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                                }
                                val systemStateLabel = when {
                                    error != null || status == "اتصال برقرار نیست" -> "CHECK"
                                    status == "داده زنده بازار" -> "LIVE"
                                    status == "داده نمایشی • غیرزنده" -> "DEMO"
                                    else -> "CONNECT"
                                }
                                val systemStateColor = when (systemStateLabel) {
                                    "LIVE" -> orbitThemeColor(Color(0xFF25D69A))
                                    "DEMO" -> Warning
                                    "CHECK" -> orbitThemeColor(Color(0xFFFF7185))
                                    else -> AccentCyan
                                }
                                Surface(color = orbitThemeColor(Color(0xFF0D1D34)), shape = RoundedCornerShape(30.dp)) {
                                    Row(Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                        Box(Modifier.size(6.dp).clip(RoundedCornerShape(50))
                                            .background(systemStateColor))
                                        Text(systemStateLabel, color = systemStateColor,
                                            fontSize = 9.sp, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        }
                        if (selectedTab != "signals") {
                            Column(
                                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp))
                                    .background(Brush.linearGradient(listOf(orbitThemeColor(Color(0xFF102541)), orbitThemeColor(Color(0xFF123C70)), orbitThemeColor(Color(0xFF0B1A30)))))
                                    .padding(horizontal = 18.dp, vertical = 16.dp),
                                verticalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Text(pageTitle, color = activeOrbitPalette.text, fontSize = 22.sp,
                                    fontWeight = FontWeight.ExtraBold)
                                Text(pageSubtitle, color = orbitThemeColor(Color(0xFFB8D7F5)), fontSize = 11.sp)
                                Row(Modifier.fillMaxWidth().padding(top = 7.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically) {
                                    Text("وضعیت سامانه", color = TextMuted, fontSize = 10.sp)
                                    Text(status, color = if (error == null) AccentCyan else Warning,
                                        fontWeight = FontWeight.Bold, fontSize = 10.sp, maxLines = 1)
                                }
                            }
                        }
                    }
                }
                if (selectedTab == "analysis_detail") {
                    when {
                        signalBusy && signal == null -> item {
                            Card(colors = CardDefaults.cardColors(containerColor = Panel),
                                shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
                                Row(Modifier.fillMaxWidth().padding(18.dp), verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    CircularProgressIndicator(color = AccentCyan, modifier = Modifier.size(24.dp))
                                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text("در حال تحلیل $selected", color = TextMain, fontWeight = FontWeight.Bold)
                                        Text("داده‌های بازار و شاخص‌ها در حال بررسی هستند…", color = TextMuted, fontSize = 10.sp)
                                    }
                                }
                            }
                        }
                        signal == null -> item {
                            Card(colors = CardDefaults.cardColors(containerColor = orbitThemeColor(Color(0xFF3A2030))),
                                shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
                                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                                    Text("تحلیل دریافت نشد", color = orbitThemeColor(Color(0xFFFF9AAA)), fontWeight = FontWeight.Bold)
                                    Text(error ?: "هنوز خروجی تحلیلی برای این نماد دریافت نشده است.", color = TextMain, fontSize = 11.sp)
                                    Button(onClick = { refreshSignal() }, modifier = Modifier.fillMaxWidth()) { Text("تلاش مجدد") }
                                }
                            }
                        }
                        else -> {
                            val detail = signal!!
                            val direction = detail.optString("directional_action").lowercase()
                            val upPct = detail.optInt("probability_up_pct", 50).coerceIn(0, 100)
                            val downPct = detail.optInt("probability_down_pct", 50).coerceIn(0, 100)
                            val entryAction = detail.optString("action", "hold").lowercase()
                            val reasons = detail.optJSONArray("reasons")
                            item {
                                Card(colors = CardDefaults.cardColors(containerColor = orbitThemeColor(Color(0xFF16385B))),
                                    shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth()) {
                                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                        Text("نتیجه تحلیل $selected", color = AccentCyan, fontWeight = FontWeight.Bold)
                                        Text(if (direction == "buy") "BUY • جهت غالب صعودی" else if (direction == "sell") "SELL • جهت غالب نزولی" else "جهت غالب نامشخص",
                                            color = if (direction == "buy") Mint else orbitThemeColor(Color(0xFFFF8290)), fontSize = 21.sp, fontWeight = FontWeight.ExtraBold)
                                        Text("صعود: $upPct٪                         نزول: $downPct٪", color = TextMain, fontWeight = FontWeight.Bold)
                                        if (detail.optString("probability_basis") == "indicator_ensemble_uncalibrated") {
                                            Text(
                                                "توجه: این درصدها برآورد جهت از ترکیب اندیکاتورها هستند، نه احتمال سود؛ اعتبار آماری آن‌ها هنوز تأیید نشده است.",
                                                color = Warning, fontSize = 11.sp
                                            )
                                        }
                                        Row(Modifier.fillMaxWidth().height(10.dp).clip(RoundedCornerShape(8.dp)).background(orbitThemeColor(Color(0xFF284768)))) {
                                            if (upPct > 0) Box(Modifier.weight(upPct.toFloat()).fillMaxHeight().background(Mint))
                                            if (downPct > 0) Box(Modifier.weight(downPct.toFloat()).fillMaxHeight().background(orbitThemeColor(Color(0xFFFF7185))))
                                        }
                                        Text("وضعیت ورود: " + when (entryAction) {
                                            "buy" -> "ورود خرید مجاز"
                                            "sell" -> "ورود فروش مجاز"
                                            else -> "انتظار • شرایط ورود کامل نیست"
                                        }, color = if (entryAction == "hold") Warning else Mint, fontWeight = FontWeight.Bold)
                                        Text("امتیاز تحلیل: ${detail.optInt("score", 0)} از 100 • تایم‌فریم: ${chartTimeframe.uppercase()}", color = TextMuted, fontSize = 11.sp)
                                                                        Text("قیمت مرجع ورود: ${formatOrbitPrice(selected, if (detail.isNull("entry")) null else detail.optString("entry"))}", color = TextMain, fontSize = 12.sp)
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            listOf("حد ضرر" to "stop_loss", "هدف ۱" to "take_profit_1").forEach { (label, key) ->
                                                Column(Modifier.weight(1f).clip(RoundedCornerShape(10.dp))
                                                    .background(orbitThemeColor(Color(0xFF102A43))).padding(10.dp),
                                                    verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                                    Text(label, color = TextMuted, fontSize = 10.sp)
                                                    Text(formatOrbitPrice(selected, if (detail.isNull(key)) null else detail.optString(key)),
                                                        color = TextMain, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                                }
                                            }
                                        }
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            listOf("هدف ۲" to "take_profit_2", "هدف ۳" to "take_profit_3").forEach { (label, key) ->
                                                Column(Modifier.weight(1f).clip(RoundedCornerShape(10.dp))
                                                    .background(orbitThemeColor(Color(0xFF102A43))).padding(10.dp),
                                                    verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                                    Text(label, color = TextMuted, fontSize = 10.sp)
                                                    Text(formatOrbitPrice(selected, if (detail.isNull(key)) null else detail.optString(key)),
                                                        color = TextMain, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                                }
                                            }
                                        }
                                        Text("مبنای درصدها: برآورد اندیکاتوری و کالیبره‌نشده؛ تضمین احتمال موفقیت نیست.", color = Warning, fontSize = 10.sp)
                                    }
                                }
                            }
                            item {
                                Card(colors = CardDefaults.cardColors(containerColor = Panel),
                                    shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
                                    Column(Modifier.fillMaxWidth().padding(15.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                            Text("اطلاعات روند", color = AccentCyan, fontWeight = FontWeight.ExtraBold, fontSize = 16.sp)
                                            Text(if (trendBusy) "در حال بررسی…" else "چندتایم‌فریمی", color = TextMuted, fontSize = 9.sp)
                                        }
                                        Text("جهت روند هر بازه از کندل‌های بسته‌شده و EMA20/EMA50، شیب EMA20 و ADX محاسبه می‌شود.", color = TextMuted, fontSize = 10.sp, lineHeight = 16.sp)
                                        val trendItems = trendData?.optJSONArray("items")
                                        if (trendItems != null && trendItems.length() > 0) {
                                            for (index in 0 until trendItems.length()) {
                                                val trend = trendItems.optJSONObject(index) ?: continue
                                                val trendDirection = trend.optString("direction")
                                                val trendColor = when (trendDirection) {
                                                    "bullish" -> Mint
                                                    "bearish" -> orbitThemeColor(Color(0xFFFF7185))
                                                    "ranging" -> Warning
                                                    else -> TextMuted
                                                }
                                                Row(
                                                    Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                                                        .background(orbitThemeColor(Color(0xFF10243D))).padding(horizontal = 11.dp, vertical = 10.dp),
                                                    horizontalArrangement = Arrangement.SpaceBetween,
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    Text(trend.optString("label", trend.optString("timeframe")), color = TextMain, fontWeight = FontWeight.Bold, fontSize = 11.sp)
                                                    Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                                        Text(trend.optString("direction_fa", "نامشخص"), color = trendColor, fontWeight = FontWeight.ExtraBold, fontSize = 12.sp)
                                                        if (trend.optString("status") == "available") {
                                                            Text("ADX ${trend.optString("adx", "—")} • +DI ${trend.optString("plus_di", "—")} • -DI ${trend.optString("minus_di", "—")}", color = TextMuted, fontSize = 9.sp)
                                                            Text("EMA20 ${trend.optString("ema20", "—")} • EMA50 ${trend.optString("ema50", "—")}", color = TextMuted, fontSize = 8.sp)
                                                            Text("کندل: ${trend.optString("latest_candle", "—")}", color = TextMuted, fontSize = 8.sp, maxLines = 1)
                                                        } else {
                                                            Text(trend.optString("error", "داده کافی نیست"), color = Warning, fontSize = 8.sp, maxLines = 2)
                                                        }
                                                    }
                                                }
                                            }
                                            val bullishFrames = (0 until trendItems.length()).count { trendItems.optJSONObject(it)?.optString("direction") == "bullish" }
                                            val bearishFrames = (0 until trendItems.length()).count { trendItems.optJSONObject(it)?.optString("direction") == "bearish" }
                                            val rangingFrames = (0 until trendItems.length()).count { trendItems.optJSONObject(it)?.optString("direction") == "ranging" }
                                            Text("هم‌جهتی تایم‌فریم‌ها: صعودی $bullishFrames • نزولی $bearishFrames • رنج $rangingFrames", color = AccentCyan, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                            Text("منبع: ${trendData?.optString("provider", "نامشخص")} • فقط داده‌های بسته‌شده", color = TextMuted, fontSize = 9.sp)
                                        } else if (trendBusy) {
                                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                CircularProgressIndicator(color = AccentCyan, modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                                                Text("در حال محاسبه روند تایم‌فریم‌ها…", color = TextMuted, fontSize = 10.sp)
                                            }
                                        } else {
                                            Text(trendError ?: "اطلاعات روند هنوز دریافت نشده است.", color = Warning, fontSize = 10.sp)
                                        }
                                        OutlinedButton(onClick = {
                                            trendData = null
                                            trendLoadedSymbol = ""
                                            refreshSignal()
                                        }, modifier = Modifier.fillMaxWidth(), enabled = !trendBusy) {
                                            Text("به‌روزرسانی اطلاعات روند")
                                        }
                                    }
                                }
                            }
                            item {
                                Card(colors = CardDefaults.cardColors(containerColor = Panel),
                                    shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
                                    Column(Modifier.fillMaxWidth().padding(15.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                                        Text("دلایل و جزئیات تحلیل", color = Mint, fontWeight = FontWeight.ExtraBold, fontSize = 16.sp)
                                        if (reasons == null || reasons.length() == 0) {
                                            Text("موتور تحلیل دلیلی در پاسخ برنگردانده است.", color = Warning, fontSize = 11.sp)
                                        } else {
                                            for (index in 0 until reasons.length()) {
                                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
                                                    Text("•", color = AccentCyan, fontWeight = FontWeight.ExtraBold)
                                                    Text(reasons.optString(index), color = TextMain, fontSize = 11.sp, lineHeight = 18.sp, modifier = Modifier.weight(1f))
                                                }
                                            }
                                        }
                                        val higher = detail.optString("higher_timeframe")
                                        if (higher.isNotBlank() && higher != "null") {
                                            Text("تأیید تایم‌فریم بالاتر: $higher • ${detail.optString("timeframe_alignment", "نامشخص")}", color = Warning, fontSize = 10.sp)
                                        }
                                    }
                                }
                            }
                            item {
                                Card(colors = CardDefaults.cardColors(containerColor = Panel),
                                    shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
                                    Column(Modifier.fillMaxWidth().padding(15.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                                        Text("توضیح هوش مصنوعی", color = AccentCyan, fontWeight = FontWeight.Bold)
                                        Text(aiExplanation ?: aiExplanationStatus.ifBlank { "توضیح تکمیلی در دسترس نیست؛ دلایل فنی بالا مستقیماً از موتور تحلیل دریافت شده‌اند." },
                                            color = TextMain, fontSize = 11.sp, lineHeight = 18.sp)
                                    }
                                }
                            }
                            item {
                                val detailChartStructure = remember(chartCandles) { detectChartStructure(chartCandles) }
                                Card(colors = CardDefaults.cardColors(containerColor = Panel),
                                    shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
                                    Column(Modifier.fillMaxWidth().padding(15.dp),
                                        verticalArrangement = Arrangement.spacedBy(9.dp)) {
                                        Text("نمودار قیمت و نشانه‌های تحلیل", color = AccentCyan,
                                            fontWeight = FontWeight.ExtraBold, fontSize = 15.sp)
                                        Text("سطوح حمایت و مقاومت، خطوط روند و محدوده‌های ورود و خروج روی کندل‌ها نمایش داده می‌شوند.",
                                            color = TextMuted, fontSize = 10.sp, lineHeight = 16.sp)
                                        if (chartCandles.isNotEmpty()) {
                                            CandleChart(
                                                candles = chartCandles,
                                                levels = detailChartStructure.levels,
                                                signal = detail,
                                                interactionMode = "inspect",
                                                selectedCandleIndex = null,
                                                onAddLevel = {},
                                                onSelectCandle = {},
                                                trendLines = detailChartStructure.trendLines,
                                                liquidityLevels = detailChartStructure.liquidityPrices,
                                                zones = detailChartStructure.fairValueGapZones + detailChartStructure.supplyDemandZones,
                                                supportLevel = detailChartStructure.support,
                                                resistanceLevel = detailChartStructure.resistance,
                                                structureMarkers = detailChartStructure.structureMarkers,
                                                fibonacciLevels = detailChartStructure.fibonacciLevels,
                                                onChartTap = { chartFullscreen = true },
                                                currentPrice = marketDataInfo?.optDouble("last_price", Double.NaN)?.takeIf { it.isFinite() && it > 0.0 }
                                            )
                                            OutlinedButton(onClick = { chartFullscreen = true }, modifier = Modifier.fillMaxWidth()) {
                                                Text("بازکردن نمودار بزرگ و بررسی دقیق قیمت‌ها")
                                            }
                                            Row(horizontalArrangement = Arrangement.spacedBy(9.dp),
                                                verticalAlignment = Alignment.CenterVertically) {
                                                Text("● ورود", color = orbitThemeColor(Color(0xFF42BFFF)), fontSize = 9.sp)
                                                Text("● حد ضرر", color = orbitThemeColor(Color(0xFFD9485F)), fontSize = 9.sp)
                                                Text("● اهداف", color = orbitThemeColor(Color(0xFF20A477)), fontSize = 9.sp)
                                                Text("● حمایت/مقاومت", color = Warning, fontSize = 9.sp)
                                            }
                                            detailChartStructure.labels.forEach { label ->
                                                Text("• $label", color = TextMain, fontSize = 10.sp, lineHeight = 15.sp)
                                            }
                                            if (detailChartStructure.labels.isEmpty()) {
                                                Text("در داده‌های فعلی الگوی واضح و معتبری شناسایی نشد.",
                                                    color = TextMuted, fontSize = 10.sp)
                                            }
                                        } else {
                                            Text("کندل‌های نمودار هنوز دریافت نشده‌اند: $chartStatus",
                                                color = Warning, fontSize = 11.sp)
                                            OutlinedButton(onClick = { refreshSignal() },
                                                modifier = Modifier.fillMaxWidth(), enabled = !signalBusy) {
                                                Text("تلاش دوباره برای دریافت نمودار")
                                            }
                                        }
                                    }
                                }
                            }
                            item {
                                OutlinedButton(onClick = { refreshSignal() }, modifier = Modifier.fillMaxWidth(), enabled = !signalBusy) {
                                    Text(if (signalBusy) "در حال به‌روزرسانی…" else "به‌روزرسانی تحلیل")
                                }
                            }
                        }
                    }
                }
                if (selectedTab == "signals") {
                    item {
                        OrbitHomeDashboard(
                            symbol = selected, timeframe = chartTimeframe, candles = chartCandles,
                            marketData = marketDataInfo, signal = signal, dataStatus = status,
                            onAnalyze = { selectedTab = "analysis_detail"; if (signal == null) refreshSignal() },
                            onRefresh = { if (!signalBusy) refreshSignal() },
                            onTimeframeChange = { tf -> if (chartTimeframe != tf) chartTimeframe = tf },
                            isRefreshing = signalBusy
                        )
                    }
                    item {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = orbitThemeColor(Color(0xFF102541))),
                            shape = RoundedCornerShape(20.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                Modifier.fillMaxWidth().padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(9.dp)
                            ) {
                                Text("ORBIT TRADE AI", color = orbitThemeColor(Color(0xFF8FE5F2)), fontSize = 10.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 1.4.sp)
                                Text("دستیار تحلیل بازارهای مالی", color = activeOrbitPalette.text, fontSize = 20.sp, fontWeight = FontWeight.ExtraBold)
                                Text(
                                    "نمادهای بازار را انتخاب کن، نمودارها را بررسی کن و سیگنال‌های تحلیلی را دریافت کن.",
                                    color = orbitThemeColor(Color(0xFFE0ECF8)), fontSize = 11.sp, lineHeight = 18.sp
                                )
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    listOf("بازارها", "سیگنال‌ها", "تکنیکال").forEach { label ->
                                        Box(
                                            Modifier.weight(1f).clip(RoundedCornerShape(9.dp))
                                                .background(orbitThemeColor(Color(0xFF132946))).padding(vertical = 7.dp, horizontal = 3.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(label, color = activeOrbitPalette.text, fontSize = 9.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                                        }
                                    }
                                }
                                Text("فقط مشاهده و تحلیل • بدون اجرای خودکار معامله", color = orbitThemeColor(Color(0xFF9FE8D8)), fontSize = 10.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Card(
                                colors = CardDefaults.cardColors(containerColor = orbitThemeColor(Color(0xFF10213A))),
                                shape = RoundedCornerShape(17.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    Modifier.fillMaxWidth().padding(horizontal = 13.dp, vertical = 11.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Box(
                                        Modifier.size(43.dp).clip(RoundedCornerShape(50))
                                            .background(Brush.linearGradient(listOf(orbitThemeColor(Color(0xFF2878C8)), orbitThemeColor(Color(0xFF163459))))),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text("MP", color = activeOrbitPalette.text, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                                    }
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text("Mohsen Papi", color = activeOrbitPalette.text, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                                        Text("وضعیت حساب • پس از اتصال بروکر", color = AccentCyan, fontSize = 9.sp)
                                    }
                                    Text("⌄", color = AccentCyan, fontSize = 23.sp)
                                }
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                                listOf("موجودی حساب" to "—", "سود/زیان امروز" to "—").forEach { (label, value) ->
                                    Column(
                                        Modifier.weight(1f).clip(RoundedCornerShape(15.dp))
                                            .background(orbitThemeColor(Color(0xFF10213A))).padding(12.dp),
                                        verticalArrangement = Arrangement.spacedBy(5.dp)
                                    ) {
                                        Text(label, color = orbitThemeColor(Color(0xFFB7CBE3)), fontSize = 10.sp)
                                        Text(value, color = activeOrbitPalette.text, fontSize = 19.sp, fontWeight = FontWeight.ExtraBold)
                                        Text("پس از اتصال حساب", color = TextMuted, fontSize = 8.sp)
                                    }
                                }
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OrbitShortcut("▦", "بازارها", Modifier.weight(1f)) { selectedTab = "markets"; refreshMarkets() }
                                OrbitShortcut("⌁", "تحلیل", Modifier.weight(1f)) { selectedTab = "signals" }
                                OrbitShortcut("▤", "گزارش‌ها", Modifier.weight(1f)) { selectedTab = "reports" }
                            }
                        }
                    }
                    item {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = orbitThemeColor(Color(0xFF0E2039))),
                            shape = RoundedCornerShape(18.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(Modifier.fillMaxWidth().padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(9.dp)) {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically) {
                                    Text("MARKET SNAPSHOT", color = AccentCyan,
                                        fontSize = 10.sp, fontWeight = FontWeight.ExtraBold,
                                        letterSpacing = 1.sp)
                                    Text(chartTimeframe.uppercase(), color = TextMuted,
                                        fontSize = 9.sp, fontWeight = FontWeight.Bold)
                                }
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically) {
                                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                        Text(selected, color = activeOrbitPalette.text, fontSize = 18.sp,
                                            fontWeight = FontWeight.ExtraBold)
                                        Text(
                                            marketDataInfo?.optString("source_label")?.takeIf { !it.isNullOrBlank() }
                                                ?: "منبع قیمت هنوز دریافت نشده",
                                            color = TextMuted, fontSize = 10.sp
                                        )
                                    }
                                    Column(horizontalAlignment = Alignment.End,
                                        verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                        Text(
                                            marketDataInfo?.let {
                                                val price = it.optDouble("last_price")
                                                if (price.isFinite() && price > 0.0)
                                                    "%.5f".format(java.util.Locale.US, price) else "—"
                                            } ?: "—",
                                            color = AccentCyan, fontSize = 17.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                        Text(
                                            when (marketDataInfo?.optString("freshness_status")) {
                                                "recent" -> "داده نسبتاً تازه"
                                                "old" -> "داده قدیمی"
                                                "demo" -> "داده آزمایشی"
                                                else -> "در انتظار داده"
                                            },
                                            color = when (marketDataInfo?.optString("freshness_status")) {
                                                "old" -> Warning
                                                "recent" -> Mint
                                                else -> TextMuted
                                            }, fontSize = 9.sp, fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                                Divider(color = BorderBlue)
                                Text(
                                    chartStatus,
                                    color = TextMuted, fontSize = 10.sp, maxLines = 1
                                )
                            }
                        }
                    }
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                            Card(
                                colors = CardDefaults.cardColors(containerColor = Color.Transparent),
                                shape = RoundedCornerShape(22.dp),
                                elevation = CardDefaults.cardElevation(defaultElevation = 5.dp)
                            ) {
                                Column(
                                    Modifier.fillMaxWidth()
                                        .background(
                                            Brush.linearGradient(
                                                listOf(orbitThemeColor(Color(0xFF102440)), orbitThemeColor(Color(0xFF0B1A30)), orbitThemeColor(Color(0xFF08172B)))
                                            )
                                        )
                                        .padding(15.dp),
                                    verticalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    Row(
                                        Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                            Text("ACCOUNT OVERVIEW", color = AccentCyan,
                                                fontSize = 9.sp, fontWeight = FontWeight.ExtraBold,
                                                letterSpacing = 1.2.sp)
                                            Text("وضعیت سرمایه و حساب", color = activeOrbitPalette.text,
                                                fontSize = 16.sp, fontWeight = FontWeight.ExtraBold)
                                            Text("نمایش موجودی و عملکرد روزانه پس از اتصال حساب",
                                                color = orbitThemeColor(Color(0xFFB8D7F5)), fontSize = 10.sp)
                                        }
                                        Box(
                                            Modifier.size(42.dp).clip(RoundedCornerShape(14.dp))
                                                .background(orbitThemeColor(Color(0xFF15385D))),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text("▣", color = AccentCyan, fontSize = 23.sp,
                                                fontWeight = FontWeight.Bold)
                                        }
                                    }
                                    val homeCurrency = accountData?.optString("currency").orEmpty()
                                    val homeAccountValues = if (accountData != null) listOf(
                                        "موجودی کل" to String.format(java.util.Locale.US, "%.2f", accountData!!.optDouble("balance", 0.0)),
                                        "سود شناور" to String.format(java.util.Locale.US, "%.2f", accountData!!.optDouble("profit", 0.0)),
                                        "ارزش حساب" to String.format(java.util.Locale.US, "%.2f", accountData!!.optDouble("equity", 0.0))
                                    ) else listOf("موجودی کل" to "—", "سود شناور" to "—", "ارزش حساب" to "—")
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        homeAccountValues.forEach { (label, value) ->
                                            Column(
                                                Modifier.weight(1f).clip(RoundedCornerShape(12.dp))
                                                    .background(orbitThemeColor(Color(0xFF163559))).padding(10.dp),
                                                verticalArrangement = Arrangement.spacedBy(5.dp)
                                            ) {
                                                Text(label, color = TextMuted, fontSize = 9.sp)
                                                Text(value, color = activeOrbitPalette.text, fontSize = 14.sp,
                                                    fontWeight = FontWeight.ExtraBold, maxLines = 1)
                                                Text(if (homeCurrency.isNotBlank()) homeCurrency else "پس از اتصال",
                                                    color = orbitThemeColor(Color(0xFF8DAAC8)), fontSize = 8.sp)
                                            }
                                        }
                                    }
                                    Row(
                                        Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Surface(color = orbitThemeColor(Color(0x3327B8FF)), shape = RoundedCornerShape(9.dp)) {
                                            Text(
                                                if (accountData != null) "●  حساب متصل • فقط مشاهده" else "●  حساب هنوز متصل نیست",
                                                Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                                                color = if (accountData != null) Mint else orbitThemeColor(Color(0xFFD8F3FF)),
                                                fontSize = 9.sp, fontWeight = FontWeight.Bold
                                            )
                                        }
                                        TextButton(onClick = { selectedTab = "accounts" }) {
                                            Text("مدیریت حساب‌ها  ›", color = AccentCyan, fontSize = 10.sp)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                if (selectedTab == "signals" && false) {
                    item {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = Panel),
                            shape = RoundedCornerShape(22.dp),
                            elevation = CardDefaults.cardElevation(defaultElevation = 5.dp)
                        ) {
                            Column(Modifier.padding(horizontal = 17.dp, vertical = 15.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("◉  محیط تحلیل فقط‌خواندنی", color = Mint,
                                    fontSize = 13.sp, fontWeight = FontWeight.ExtraBold)
                                Text("ORBIT تحلیل و سیگنال ارائه می‌کند و هیچ معامله‌ای به‌صورت خودکار انجام نمی‌دهد.",
                                    color = TextMuted, fontSize = 12.sp)
                            }
                        }
                    }
                }
                if (selectedTab == "signals" && false) {
                    item {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = Panel),
                            shape = RoundedCornerShape(22.dp),
                            elevation = CardDefaults.cardElevation(defaultElevation = 4.dp)
                        ) {
                            Column(
                                Modifier.fillMaxWidth().padding(15.dp),
                                verticalArrangement = Arrangement.spacedBy(11.dp)
                            ) {
                                Text("انتخاب بازار برای تحلیل", color = activeOrbitPalette.text,
                                    fontSize = 16.sp, fontWeight = FontWeight.ExtraBold)
                                Text("نماد موردنظر و بازه زمانی را انتخاب کن؛ سپس دکمه شروع تحلیل را بزن.",
                                    color = TextMuted, fontSize = 11.sp)
                                val quickSymbols = listOf("EURUSD", "GBPUSD", "USDJPY", "XAUUSD",
                                    "BTCUSDT", "ETHUSDT", "US30", "NAS100", "USOIL", "UKOIL")
                                    .filter { symbol ->
                                        marketItems.any { it.optString("symbol") == symbol &&
                                            it.optBoolean("analysis_supported", false) } ||
                                            marketItems.isEmpty()
                                    }
                                Row(
                                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                                ) {
                                    quickSymbols.forEach { symbol ->
                                        FilterChip(
                                            selected = selected.equals(symbol, true),
                                            onClick = {
                                                selected = symbol
                                                signal = null
                                                error = null
                                                selectedTab = "analysis_detail"
                                                refreshSignal()
                                            },
                                            label = { Text(symbol, fontSize = 10.sp) },
                                            enabled = !signalBusy
                                        )
                                    }
                                }
                                TextButton(
                                    onClick = { selectedTab = "markets"; refreshMarkets() },
                                    modifier = Modifier.align(Alignment.End)
                                ) { Text("جست‌وجو و انتخاب از همه نمادها  ›", color = AccentCyan) }
                                Text("بازه زمانی", color = TextMuted, fontSize = 11.sp)
                                Row(
                                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                                ) {
                                    listOf("1m", "5m", "15m", "1h", "4h", "1d").forEach { frame ->
                                        FilterChip(
                                            selected = chartTimeframe == frame,
                                            onClick = {
                                                chartTimeframe = frame
                                                signal = null
                                                error = null
                                                refreshSignal()
                                            },
                                            label = { Text(frame) },
                                            enabled = !signalBusy
                                        )
                                    }
                                }
                                Button(
                                    onClick = { selectedTab = "analysis_detail"; refreshSignal() },
                                    enabled = !signalBusy,
                                    modifier = Modifier.fillMaxWidth().height(50.dp)
                                ) {
                                    if (signalBusy) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(18.dp),
                                            color = activeOrbitPalette.text,
                                            strokeWidth = 2.dp
                                        )
                                        Spacer(Modifier.width(9.dp))
                                        Text("در حال دریافت داده و تحلیل…")
                                    } else {
                                        Text("شروع تحلیل بازار  •  $selected / ${chartTimeframe.uppercase()}",
                                            fontWeight = FontWeight.Bold)
                                    }
                                }
                                Text(
                                    when {
                                        signalBusy -> "درخواست تحلیل به سرور ارسال شده است."
                                        error != null -> "تحلیل ناموفق بود؛ جزئیات خطا پایین صفحه نمایش داده می‌شود."
                                        signal != null -> "آخرین تحلیل برای $selected دریافت شده است."
                                        else -> "برای دریافت سیگنال، شروع تحلیل را لمس کن."
                                    },
                                    color = if (error != null) orbitThemeColor(Color(0xFFFF7185)) else TextMuted,
                                    fontSize = 10.sp
                                )
                            }
                        }
                    }
                }
                if (selectedTab == "signals" && false) {
                    item {
                        when {
                            signalBusy && signal == null -> Card(
                                colors = CardDefaults.cardColors(containerColor = Panel),
                                shape = RoundedCornerShape(18.dp)
                            ) {
                                Row(
                                    Modifier.fillMaxWidth().padding(16.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    CircularProgressIndicator(color = AccentCyan, modifier = Modifier.size(22.dp))
                                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                        Text("در حال تحلیل $selected", color = TextMain, fontWeight = FontWeight.Bold)
                                        Text("در حال دریافت داده زنده و محاسبه شاخص‌ها…", color = TextMuted, fontSize = 10.sp)
                                    }
                                }
                            }
                            signal == null && error != null -> Card(
                                colors = CardDefaults.cardColors(containerColor = orbitThemeColor(Color(0xFF3A2030))),
                                shape = RoundedCornerShape(18.dp)
                            ) {
                                Column(Modifier.fillMaxWidth().padding(15.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                                    Text("تحلیل دریافت نشد", color = orbitThemeColor(Color(0xFFFF9AAA)), fontWeight = FontWeight.Bold)
                                    Text(error ?: "خطای نامشخص", color = TextMain, fontSize = 11.sp)
                                    Button(onClick = { refreshSignal() }, modifier = Modifier.fillMaxWidth()) {
                                        Text("تلاش مجدد برای دریافت تحلیل")
                                    }
                                }
                            }
                            signal != null -> {
                                val result = signal!!
                                val direction = result.optString("directional_action").lowercase()
                                val up = result.optInt("probability_up_pct", 50).coerceIn(0, 100)
                                val down = result.optInt("probability_down_pct", 50).coerceIn(0, 100)
                                val directionColor = if (direction == "buy") Mint else orbitThemeColor(Color(0xFFFF7185))
                                val entryAction = result.optString("action").lowercase()
                                Card(
                                    colors = CardDefaults.cardColors(containerColor = orbitThemeColor(Color(0xFF16385B))),
                                    shape = RoundedCornerShape(20.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                                Text("خروجی تحلیل بازار", color = AccentCyan, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                                Text("$selected • ${chartTimeframe.uppercase()}", color = TextMain, fontWeight = FontWeight.ExtraBold, fontSize = 17.sp)
                                            }
                                            Surface(color = directionColor.copy(alpha = 0.16f), shape = RoundedCornerShape(12.dp)) {
                                                Text(
                                                    if (direction == "buy") "BUY • صعود" else if (direction == "sell") "SELL • نزول" else "جهت نامشخص",
                                                    Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                                                    color = directionColor, fontWeight = FontWeight.Black, fontSize = 15.sp
                                                )
                                            }
                                        }
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                            Text("صعود $up٪", color = Mint, fontWeight = FontWeight.Bold)
                                            Text("نزول $down٪", color = orbitThemeColor(Color(0xFFFF7185)), fontWeight = FontWeight.Bold)
                                        }
                                        Row(Modifier.fillMaxWidth().height(9.dp).clip(RoundedCornerShape(8.dp)).background(orbitThemeColor(Color(0xFF284768)))) {
                                            if (up > 0) Box(Modifier.weight(up.toFloat()).fillMaxHeight().background(Mint))
                                            if (down > 0) Box(Modifier.weight(down.toFloat()).fillMaxHeight().background(orbitThemeColor(Color(0xFFFF7185))))
                                        }
                                        Text(
                                            if (entryAction == "buy") "وضعیت ورود: خرید تأیید شده" else if (entryAction == "sell") "وضعیت ورود: فروش تأیید شده" else "وضعیت ورود: فعلاً انتظار؛ جهت بازار جداگانه نمایش داده شده",
                                            color = if (entryAction == "hold") Warning else TextMain,
                                            fontWeight = FontWeight.Bold, fontSize = 11.sp
                                        )
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                                            listOf("ورود" to "entry", "حد ضرر" to "stop_loss", "هدف اول" to "take_profit_1").forEach { (label, key) ->
                                                Column(Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).background(orbitThemeColor(Color(0xFF0D2744))).padding(9.dp)) {
                                                    Text(label, color = TextMuted, fontSize = 9.sp)
                                                    Text(formatOrbitPrice(selected, if (result.isNull(key)) null else result.optString(key)), color = TextMain, fontWeight = FontWeight.Bold, fontSize = 10.sp)
                                                }
                                            }
                                        }
                                        Text("امتیاز شاخصی است، نه احتمال آماری کالیبره‌شده یا تضمین نتیجه.", color = TextMuted, fontSize = 9.sp)
                                        Button(onClick = { selectedTab = "analysis_detail" }, modifier = Modifier.fillMaxWidth()) {
                                            Text("مشاهده تحلیل کامل و دلایل")
                                        }
                                        if (error != null) Text("هشدار تکمیلی: $error", color = Warning, fontSize = 9.sp)
                                    }
                                }
                            }
                        }
                    }
                }
                if (selectedTab == "signals" && signal != null) {
                    item {
                        Card(colors = CardDefaults.cardColors(containerColor = Panel),
                            shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                    Text("اطلاعات روند", color = AccentCyan, fontWeight = FontWeight.ExtraBold, fontSize = 15.sp)
                                    Text(if (trendBusy) "در حال محاسبه…" else "زنده", color = TextMuted, fontSize = 9.sp)
                                }
                                val items = trendData?.optJSONArray("items")
                                if (items != null) {
                                    for (index in 0 until items.length()) {
                                        val item = items.optJSONObject(index) ?: continue
                                        val direction = item.optString("direction")
                                        val color = when (direction) {
                                            "bullish" -> Mint
                                            "bearish" -> orbitThemeColor(Color(0xFFFF7185))
                                            "ranging" -> Warning
                                            else -> TextMuted
                                        }
                                        Row(Modifier.fillMaxWidth().background(orbitThemeColor(Color(0xFF10243D)), RoundedCornerShape(9.dp)).padding(10.dp),
                                            horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                            Text(item.optString("label", item.optString("timeframe")), color = TextMain, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                            Text(item.optString("direction_fa", "نامشخص"), color = color, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                    Text("تشخیص با EMA20/50، شیب میانگین و ADX؛ فقط کندل‌های بسته‌شده.", color = TextMuted, fontSize = 9.sp)
                                } else {
                                    Text(if (trendBusy) "در حال دریافت روند تایم‌فریم‌ها…" else trendError ?: "اطلاعات روند در دسترس نیست.", color = if (trendBusy) TextMuted else Warning, fontSize = 10.sp)
                                }
                                OutlinedButton(onClick = {
                                    trendData = null
                                    trendLoadedSymbol = ""
                                    refreshSignal()
                                }, modifier = Modifier.fillMaxWidth(), enabled = !trendBusy) {
                                    Text("به‌روزرسانی اطلاعات روند")
                                }
                            }
                        }
                    }
                }
                if (selectedTab == "settings") {
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = Color.Transparent),
                        shape = RoundedCornerShape(22.dp),
                        elevation = CardDefaults.cardElevation(defaultElevation = 6.dp)
                    ) {
                        Box(
                            Modifier.fillMaxWidth().background(
                                Brush.linearGradient(
                                    listOf(orbitThemeColor(Color(0xFF1766A8)), orbitThemeColor(Color(0xFF1B4570)), orbitThemeColor(Color(0xFF08172B)))
                                )
                            ).padding(17.dp)
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(13.dp)) {
                                Row(
                                    Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text("ORBIT CONTROL", color = orbitThemeColor(Color(0xFF8EDBFF)),
                                            fontSize = 9.sp, fontWeight = FontWeight.ExtraBold,
                                            letterSpacing = 1.4.sp)
                                        Text("تنظیمات و امنیت", color = activeOrbitPalette.text,
                                            fontSize = 21.sp, fontWeight = FontWeight.ExtraBold)
                                        Text("مدیریت اتصال، دسترسی و به‌روزرسانی", color = orbitThemeColor(Color(0xFFD0E4F7)),
                                            fontSize = 10.sp)
                                    }
                                    Box(
                                        Modifier.size(54.dp).clip(RoundedCornerShape(17.dp))
                                            .background(orbitThemeColor(Color(0xFF1C5687))),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text("⚙", color = AccentCyan, fontSize = 30.sp,
                                            fontWeight = FontWeight.Bold)
                                    }
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                                    listOf("اتصال امن", "فقط‌خواندنی", "بدون معامله خودکار").forEach { label ->
                                        Surface(color = orbitThemeColor(Color(0x3327B8FF)),
                                            shape = RoundedCornerShape(8.dp)) {
                                            Text(label, Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                                color = activeOrbitPalette.text, fontSize = 9.sp,
                                                fontWeight = FontWeight.SemiBold)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                item {
                    Card(colors = CardDefaults.cardColors(containerColor = Panel),
                        shape = RoundedCornerShape(22.dp),
                        elevation = CardDefaults.cardElevation(defaultElevation = 3.dp)) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("اتصال خودکار به سرور", color = Mint, fontWeight = FontWeight.Bold)
                            Text("برنامه به‌صورت خودکار به سرور رسمی ORBIT متصل می‌شود. نیازی به واردکردن آدرس سرور، کلید API یا روشن‌بودن رایانه شخصی نیست.",
                                color = TextMuted, fontSize = 11.sp)
                            Text("کلیدهای سرویس‌های داده فقط روی سرور نگهداری می‌شوند و داخل APK قرار نمی‌گیرند.",
                                color = AccentCyan, fontSize = 10.sp)
                        }
                    }
                }
                    item {
                        Card(colors = CardDefaults.cardColors(containerColor = PanelRaised),
                            shape = RoundedCornerShape(22.dp), modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.fillMaxWidth().padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                Text("ظاهر و رنگ برنامه", color = AccentCyan,
                                    fontSize = 17.sp, fontWeight = FontWeight.ExtraBold)
                                Text("پوسته دلخواه را انتخاب کن؛ تغییرات بلافاصله در برنامه اعمال و روی همین دستگاه ذخیره می‌شوند.",
                                    color = TextMuted, fontSize = 11.sp)
                                val themes = listOf(
                                    Triple("midnight", "نیمه‌شب آبی", orbitThemeColor(Color(0xFF62D9FF))),
                                    Triple("emerald", "زمردی", orbitThemeColor(Color(0xFF42D6A4))),
                                    Triple("purple", "بنفش", orbitThemeColor(Color(0xFFB69CFF))),
                                    Triple("graphite", "ذغالی طلایی", orbitThemeColor(Color(0xFFFFB86B))), Triple("light", "روشن مینیمال", orbitThemeColor(Color(0xFF1769AA))), Triple("sunset", "غروب مخملی", orbitThemeColor(Color(0xFFFF8C69))), Triple("ocean", "اقیانوس عمیق", orbitThemeColor(Color(0xFF42D9E8))), Triple("royal", "سلطنتی", orbitThemeColor(Color(0xFFE0B65C)))
                                )
                                themes.forEach { (key, label, swatch) ->
                                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(13.dp))
                                        .background(if (selectedTheme == key) BorderBlue else Panel)
                                        .clickable {
                                            selectedTheme = key
                                            customAccentHex = ""
                                            customAccentInput = ""
                                            themeMessage = "پوسته $label فعال شد."
                                        }.padding(12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween) {
                                        Row(verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                            Box(Modifier.size(25.dp).clip(RoundedCornerShape(8.dp))
                                                .background(swatch))
                                            Text(label, color = TextMain, fontWeight = FontWeight.SemiBold,
                                                fontSize = 12.sp)
                                        }
                                        Text(if (selectedTheme == key) "✓ انتخاب‌شده" else "انتخاب",
                                            color = if (selectedTheme == key) AccentCyan else TextMuted,
                                            fontSize = 10.sp)
                                    }
                                }
                                Divider(color = BorderBlue)
                                Text("شخصی‌سازی مستقل", color = TextMain, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                OutlinedTextField(value = customBackgroundInput, onValueChange = { customBackgroundInput = it.take(7).uppercase() }, label = { Text("رنگ پس‌زمینه HEX") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                                Button(onClick = { val v = customBackgroundInput.trim(); if (v.matches(Regex("^#?[0-9A-Fa-f]{6}$"))) { customBackgroundHex = if (v.startsWith("#")) v else "#$v"; themeMessage = "پس‌زمینه اعمال شد." } else themeMessage = "کد رنگ پس‌زمینه معتبر نیست." }, modifier = Modifier.fillMaxWidth()) { Text("اعمال پس‌زمینه") }
                                OutlinedTextField(value = customTextInput, onValueChange = { customTextInput = it.take(7).uppercase() }, label = { Text("رنگ نوشته HEX") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                                Button(onClick = { val v = customTextInput.trim(); if (v.matches(Regex("^#?[0-9A-Fa-f]{6}$"))) { customTextHex = if (v.startsWith("#")) v else "#$v"; themeMessage = "رنگ نوشته اعمال شد." } else themeMessage = "کد رنگ نوشته معتبر نیست." }, modifier = Modifier.fillMaxWidth()) { Text("اعمال رنگ نوشته") }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                 TextButton(onClick = { customBackgroundHex = ""; customBackgroundInput = ""; themeMessage = "پس‌زمینه پیش‌فرض شد." }) { Text("بازنشانی پس‌زمینه") }
                                 TextButton(onClick = { customTextHex = ""; customTextInput = ""; themeMessage = "رنگ نوشته پیش‌فرض شد." }) { Text("بازنشانی نوشته") }
                                }
                                Text("رنگ دلخواه", color = TextMain, fontWeight = FontWeight.Bold,
                                    fontSize = 13.sp)
                                Text("کد رنگ HEX وارد کن؛ نمونه: #FFB000", color = TextMuted,
                                    fontSize = 10.sp)
                                OutlinedTextField(value = customAccentInput,
                                    onValueChange = { customAccentInput = it.take(7).uppercase() },
                                    label = { Text("کد رنگ") }, singleLine = true,
                                    modifier = Modifier.fillMaxWidth())
                                Button(onClick = {
                                    val normalized = customAccentInput.trim()
                                    val valid = normalized.matches(Regex("^#?[0-9A-Fa-f]{6}$"))
                                    if (valid) {
                                        customAccentHex = if (normalized.startsWith("#")) normalized else "#$normalized"
                                        selectedTheme = "midnight"
                                        themeMessage = "رنگ دلخواه ذخیره و اعمال شد."
                                    } else {
                                        themeMessage = "کد رنگ معتبر نیست؛ مانند #FFB000 وارد کن."
                                    }
                                }, modifier = Modifier.fillMaxWidth()) {
                                    Text("اعمال رنگ دلخواه")
                                }
                                if (customAccentHex.isNotBlank()) {
                                    Row(verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Box(Modifier.size(18.dp).clip(RoundedCornerShape(5.dp))
                                            .background(orbitColorFromHex(customAccentHex, AccentCyan)))
                                        Text("رنگ سفارشی فعال: $customAccentHex", color = TextMuted,
                                            fontSize = 10.sp)
                                        TextButton(onClick = {
                                            customAccentHex = ""
                                            customAccentInput = ""
                                            themeMessage = "رنگ پیش‌فرض پوسته بازیابی شد."
                                        }) { Text("بازنشانی") }
                                    }
                                }
                                if (themeMessage.isNotBlank()) {
                                    Text(themeMessage, color = AccentCyan, fontSize = 10.sp)
                                }
                            }
                        }
                    }
                }
                if (selectedTab == "settings") {
                    item { OrbitPriceAlertsPanel(currentSymbol = selected, currentTimeframe = chartTimeframe) }
                    item { UpdateCard() }
                }
                if (selectedTab == "markets") {
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = orbitThemeColor(Color(0xFF0D1D34))),
                        shape = RoundedCornerShape(23.dp)
                    ) {
                        Box(
                            Modifier.fillMaxWidth().background(
                                Brush.linearGradient(listOf(orbitThemeColor(Color(0xFF123C70)), orbitThemeColor(Color(0xFF102541)), orbitThemeColor(Color(0xFF09182D))))
                            ).padding(17.dp)
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically) {
                                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text("GLOBAL MARKETS", color = AccentCyan, fontSize = 9.sp,
                                            fontWeight = FontWeight.ExtraBold, letterSpacing = 1.3.sp)
                                        Text("بازارهای جهانی", color = activeOrbitPalette.text, fontSize = 21.sp,
                                            fontWeight = FontWeight.ExtraBold)
                                        Text("نمادهای بروکر و دارایی‌های قابل بررسی", color = orbitThemeColor(Color(0xFFB8D7F5)), fontSize = 10.sp)
                                    }
                                    Box(Modifier.size(49.dp).clip(RoundedCornerShape(16.dp))
                                        .background(orbitThemeColor(Color(0xFF15385D))), contentAlignment = Alignment.Center) {
                                        Text("◫", color = AccentCyan, fontSize = 27.sp, fontWeight = FontWeight.Bold)
                                    }
                                }
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    listOf(
                                        Triple("نمادها", marketItems.size.toString(), Modifier.weight(1f)),
                                        Triple("انتخاب", selected, Modifier.weight(1.35f)),
                                        Triple("حالت", "فقط مشاهده", Modifier.weight(1f))
                                    ).forEach { (label, value, weightModifier) ->
                                        Column(
                                            weightModifier.clip(RoundedCornerShape(12.dp))
                                                .background(orbitThemeColor(Color(0xFF0C1C33))).padding(9.dp),
                                            verticalArrangement = Arrangement.spacedBy(4.dp)
                                        ) {
                                            Text(label, color = TextMuted, fontSize = 9.sp)
                                            Text(value, color = activeOrbitPalette.text, fontSize = 11.sp,
                                                fontWeight = FontWeight.Bold, maxLines = 1)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                item {
                    Card(colors = CardDefaults.cardColors(containerColor = Panel),
                        shape = RoundedCornerShape(20.dp),
                        elevation = CardDefaults.cardElevation(defaultElevation = 4.dp)) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("◈  فهرست نمادهای بازار", color = Mint, fontWeight = FontWeight.ExtraBold, fontSize = 16.sp)
                            Text("${marketItems.size} نماد فهرست‌شده • فقط مشاهده",
                                color = TextMuted, fontSize = 12.sp)
                            OutlinedTextField(
                                value = marketSearch,
                                onValueChange = { marketSearch = it },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true,
                                label = { Text("جست‌وجوی نماد، دارایی یا منبع") }
                            )
                            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                                listOf(
                                    "ALL" to "همه",
                                    "FOREX" to "فارکس",
                                    "INDICES" to "شاخص‌ها",
                                    "CRYPTO" to "کریپتو",
                                    "COMMODITIES" to "کالاها",
                                    "OTHER" to "سایر"
                                ).forEach { (category, label) ->
                                    FilterChip(
                                        selected = marketFilter == category,
                                        onClick = { marketFilter = category },
                                        label = { Text(label) }
                                    )
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = { refreshMarkets(forceRefresh = true) }) { Text("به‌روزرسانی فهرست") }
                                TextButton(onClick = { marketsExpanded = !marketsExpanded }) {
                                    Text(if (marketsExpanded) "بستن فهرست" else "نمایش نتایج")
                                }
                                Text("${filteredMarkets.size} نتیجه", color = TextMuted,
                                    modifier = Modifier.padding(top = 12.dp), fontSize = 12.sp)
                            }
                            marketWarnings.forEach { warning ->
                                Text(warning, color = Warning, fontSize = 11.sp)
                            }
                            Text(
                                when {
                                    marketItems.any { it.optString("provider") == "AMARKETS_MT5" } ->
                                        "قیمت طلا و شاخص‌ها از خوراک حساب AMarkets MT5 خوانده می‌شود؛ نماد بروکر و زمان آخرین تیک در بخش منبع قیمت مشخص است."
                                    marketItems.any { it.optString("broker_catalog_source") == "AMARKETS_MT5" } ->
                                        "فهرست نمادهای ترمینال AMarkets نیز نمایش داده می‌شود؛ نمادهای فقط‌فهرست قیمت و تحلیل مستقل ندارند. قیمت نمادهای فعال از منبع ابری مشخص‌شده دریافت می‌شود."
                                    else ->
                                        "قیمت نمادهای شاخص و طلا ممکن است از قرارداد آتی به‌عنوان جانشین دریافت شود؛ منبع قیمت همیشه نمایش داده می‌شود."
                                },
                                color = Warning, fontSize = 11.sp
                            )
                        }
                    }
                }
                if (marketsExpanded) {
                items(filteredMarkets, key = { it.optString("symbol") }) { instrument ->
                    val instrumentSymbol = instrument.optString("symbol")
                    val supported = instrument.optBoolean("analysis_supported", false)
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = if (selected == instrumentSymbol) orbitThemeColor(Color(0xFF1C3D64)) else Panel),
                        shape = RoundedCornerShape(15.dp),
                        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
                    ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = supported) {
                                selected = instrumentSymbol
                                backtest = null
                                calibration = null
                                selectedTab = "analysis_detail"
                                refreshSignal()
                            }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            Modifier.size(43.dp).clip(RoundedCornerShape(14.dp))
                                .background(orbitThemeColor(Color(0xFF1C436F))),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                orbitMarketFlag(
                                    instrument.optString("market"),
                                    instrument.optString("symbol"),
                                    instrument.optString("base_asset"),
                                    instrument.optString("quote_asset")
                                ),
                                color = if (instrument.optString("market").equals("forex", true))
                                    activeOrbitPalette.text else AccentCyan,
                                fontSize = if (instrument.optString("market").equals("forex", true)) 16.sp else 22.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1
                            )
                        }
                        Spacer(Modifier.width(11.dp))
                        Column(Modifier.weight(1f)) {
                            Text(instrument.optString("display_symbol", instrumentSymbol),
                                color = if (selected == instrumentSymbol) AccentCyan else TextMain,
                                fontWeight = FontWeight.ExtraBold, fontSize = 14.sp)
                            Text("${instrument.optString("market").uppercase()} • ${instrument.optString("provider")}",
                                color = TextMuted, fontSize = 10.sp)
                            val marketCategory = instrument.optString("category")
                            if (marketCategory.isNotBlank()) {
                                Text("گروه: $marketCategory", color = TextMuted, fontSize = 9.sp)
                            }
                            val brokerSymbol = instrument.optString("broker_symbol")
                            if (brokerSymbol.isNotBlank() && brokerSymbol != instrumentSymbol) {
                                Text("نماد بروکر: $brokerSymbol", color = AccentCyan, fontSize = 9.sp)
                            }
                            if (instrument.optString("provider") == "AMARKETS_MT5_CATALOG_ONLY") {
                                Text("فقط فهرست بروکر • قیمت و تحلیل این نماد در خوراک ابری فعال نیست",
                                    color = Warning, fontSize = 9.sp)
                            }
                            if (supported) {
                                Text(if (selected == instrumentSymbol) "انتخاب‌شده • لمس برای تحلیل" else "لمس برای تحلیل",
                                    color = Mint, fontSize = 9.sp)
                            }
                            val hasBrokerMetadata = instrument.optString("provider") in setOf("AMARKETS_MT5", "AMARKETS_MT5_CATALOG_ONLY") ||
                                instrument.optString("broker_catalog_source") == "AMARKETS_MT5"
                            if (hasBrokerMetadata) {
                                val tradeStatus = when (instrument.optString("broker_trade_status", instrument.optString("trade_status"))) {
                                    "full" -> "وضعیت بروکر: خرید و فروش مجاز"
                                    "long_only" -> "وضعیت بروکر: فقط خرید"
                                    "short_only" -> "وضعیت بروکر: فقط فروش"
                                    "close_only" -> "وضعیت بروکر: فقط بستن معاملات"
                                    "disabled" -> "وضعیت بروکر: غیرفعال"
                                    else -> "وضعیت بروکر: نامشخص"
                                }
                                val terminalFlags = listOf(
                                    if (instrument.optBoolean("broker_visible", instrument.optBoolean("visible", false))) "قابل مشاهده" else "در Market Watch مخفی",
                                    if (instrument.optBoolean("broker_selected", instrument.optBoolean("selected", false))) "انتخاب‌شده در ترمینال" else "انتخاب‌نشده در ترمینال",
                                    if (instrument.optBoolean("broker_custom", instrument.optBoolean("custom", false))) "نماد سفارشی" else null
                                ).filterNotNull().joinToString(" • ")
                                Text(tradeStatus, color = TextMuted, fontSize = 9.sp)
                                Text(terminalFlags, color = TextMuted, fontSize = 9.sp)
                                if (instrument.optInt("terminal_symbol_count", -1) >= 0) {
                                    Text(
                                        "نمادهای دریافتی: ${instrument.optInt("returned_symbol_count", 0)} از ${instrument.optInt("terminal_symbol_count")}",
                                        color = TextMuted, fontSize = 9.sp
                                    )
                                }
                                if (!instrument.optBoolean("broker_catalog_complete", instrument.optBoolean("catalog_complete", true))) {
                                    Text("کامل‌بودن فهرست بروکر تأیید نشده است.",
                                        color = Warning, fontSize = 9.sp)
                                }
                                if (instrument.optString("provider") in setOf("AMARKETS_MT5", "AMARKETS_MT5_CATALOG_ONLY")) {
                                    Text(
                                        if (instrument.optBoolean("paper_supported", false))
                                            "معاملات آزمایشی: مجاز"
                                        else
                                            "معاملات آزمایشی: پشتیبانی‌نشده",
                                        color = Warning, fontSize = 9.sp
                                    )
                                }
                            }
                        }
                        Text(
                            if (supported) "قابل تحلیل" else "فقط در فهرست",
                            color = if (supported) Mint else Warning,
                            fontSize = 10.sp, fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(top = 4.dp)
                        )
                        Button(
                            onClick = { toggleWatchlist(instrumentSymbol) },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 5.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (instrumentSymbol in watchlistSymbols) orbitThemeColor(Color(0xFF25415D)) else orbitThemeColor(Color(0xFF0878D1))
                            )
                        ) {
                            Text(
                                if (instrumentSymbol in watchlistSymbols) "★ حذف" else "＋ افزودن",
                                color = activeOrbitPalette.text,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                    }
                }
                }
                }

                if (selectedTab == "watchlist") {
                    item {
                        Card(colors = CardDefaults.cardColors(containerColor = orbitThemeColor(Color(0xFF0D1D34))),
                            shape = RoundedCornerShape(22.dp), modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("LIVE WATCHLIST", color = AccentCyan, fontSize = 9.sp, fontWeight = FontWeight.ExtraBold)
                                Text("واچ‌لیست من", color = activeOrbitPalette.text, fontSize = 21.sp, fontWeight = FontWeight.ExtraBold)
                                Text("تعداد نمادهای ذخیره‌شده: ${watchlistSymbols.size}", color = Mint,
                                    fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                Text("قیمت آخرین دریافت‌شده از منبع بازار • فقط مشاهده، بدون اجرای معامله",
                                    color = orbitThemeColor(Color(0xFFB8D7F5)), fontSize = 10.sp)
                                Text(watchlistStatus, color = TextMuted, fontSize = 10.sp)
                                Text("به‌روزرسانی خودکار هر ۱۵ ثانیه هنگام باز بودن این صفحه",
                                    color = AccentCyan, fontSize = 10.sp)
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(
                                        onClick = { selectedTab = "markets"; refreshMarkets() },
                                        modifier = Modifier.weight(1.2f),
                                        colors = ButtonDefaults.buttonColors(containerColor = orbitThemeColor(Color(0xFF0878D1)))
                                    ) {
                                        Text("＋ افزودن نماد", fontSize = 11.sp)
                                    }
                                    OutlinedButton(
                                        onClick = {
                                            val symbols = watchlistSymbols.toList()
                                            scope.launch { refreshWatchlistQuotes(symbols) }
                                        },
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text("↻ تازه‌سازی قیمت", fontSize = 11.sp)
                                    }
                                }
                            }
                        }
                    }
                    if (watchlistSymbols.isEmpty()) {
                        item {
                            Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(16.dp)) {
                                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text("واچ‌لیست خالی است", color = TextMain, fontWeight = FontWeight.Bold)
                                    Text("از بخش «بازارها» کنار هر نماد، افزودن به واچ‌لیست را بزن.",
                                        color = TextMuted, fontSize = 11.sp)
                                    Button(onClick = { selectedTab = "markets"; refreshMarkets() }) { Text("رفتن به بازارها") }
                                }
                            }
                        }
                    } else {
                        items(watchlistSymbols.toList().sortedWith(
                            compareBy<String> { defaultWatchlistSymbols.indexOf(it).let { index -> if (index < 0) Int.MAX_VALUE else index } }
                                .thenBy { it }
                        ), key = { it }) { symbol ->
                            val quote = watchlistQuotes[symbol]
                            val price = quote?.optDouble("last_price", Double.NaN) ?: Double.NaN
                            val fresh = quote?.optString("freshness_status").orEmpty()
                            Card(colors = CardDefaults.cardColors(containerColor = Panel),
                                shape = RoundedCornerShape(15.dp), modifier = Modifier.fillMaxWidth()) {
                                Row(Modifier.fillMaxWidth().padding(13.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text(watchlistDisplayNames[symbol]?.let { "$it  •  $symbol" } ?: symbol,
                                            color = AccentCyan, fontWeight = FontWeight.ExtraBold, fontSize = 15.sp)
                                        Text(quote?.optString("source_label")?.takeIf { it.isNotBlank() }
                                            ?: "در انتظار دریافت منبع قیمت", color = TextMuted, fontSize = 9.sp)
                                        val cachedStale = quote?.optBoolean("_orbit_cache_stale", false) == true
                                        Text(when {
                                            cachedStale -> "آخرین قیمت ذخیره‌شده؛ دریافت تازه ناموفق"
                                            fresh == "recent" -> "داده نسبتاً تازه"
                                            fresh == "old" -> "قیمت قدیمی؛ زنده محسوب نمی‌شود"
                                            fresh == "demo" -> "داده آزمایشی؛ قیمت زنده نیست"
                                            else -> "قیمت هنوز دریافت نشده"
                                        }, color = when {
                                            cachedStale -> Warning
                                            fresh == "recent" -> Mint
                                            fresh == "old" || fresh == "demo" -> Warning
                                            else -> TextMuted
                                        }, fontSize = 9.sp)
                                    }
                                    Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                        val priceFormat = if (symbol in setOf("XAUUSD", "NAS100", "US30", "UKOIL", "BTCUSDT")) "%.2f" else "%.5f"
                                        Text(if (price.isFinite() && price > 0.0)
                                            priceFormat.format(java.util.Locale.US, price) else "—",
                                            color = activeOrbitPalette.text, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                                        TextButton(onClick = {
                                            selected = symbol
                                            selectedTab = "analysis_detail"
                                            refreshSignal()
                                        }) { Text("تحلیل") }
                                        if (symbol in defaultWatchlistSymbols) {
                                            Text("ثابت", color = Mint, fontSize = 10.sp)
                                        } else {
                                            TextButton(onClick = { toggleWatchlist(symbol) }) {
                                                Text("حذف", color = Warning, fontSize = 10.sp)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                if (selectedTab == "more") {
                    item {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = orbitThemeColor(Color(0xFF0D1D34))),
                            shape = RoundedCornerShape(24.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Box(
                                Modifier.fillMaxWidth().background(
                                    Brush.linearGradient(
                                        listOf(orbitThemeColor(Color(0xFF123C70)), orbitThemeColor(Color(0xFF183E68)), orbitThemeColor(Color(0xFF09182D)))
                                    )
                                ).padding(19.dp)
                            ) {
                                Row(
                                    Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(
                                        Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Text("ORBIT CONTROL CENTER", color = AccentCyan,
                                            fontSize = 9.sp, fontWeight = FontWeight.ExtraBold,
                                            letterSpacing = 1.2.sp)
                                        Text("مرکز امکانات", color = activeOrbitPalette.text,
                                            fontSize = 22.sp, fontWeight = FontWeight.ExtraBold)
                                        Text("دسترسی سریع به ابزارها و تنظیمات برنامه",
                                            color = orbitThemeColor(Color(0xFFBBD5EF)), fontSize = 11.sp)
                                    }
                                    Box(
                                        Modifier.size(58.dp).clip(RoundedCornerShape(19.dp))
                                            .background(orbitThemeColor(Color(0xFF1E4D7C))),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text("◉", color = AccentCyan, fontSize = 36.sp,
                                            fontWeight = FontWeight.Black)
                                    }
                                }
                            }
                        }
                    }
                    item { OrbitPriceAlertsPanel(currentSymbol = selected, currentTimeframe = chartTimeframe) }
                    item {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("بخش‌های برنامه", color = TextMain,
                                fontSize = 15.sp, fontWeight = FontWeight.ExtraBold)
                            Text("۹ ابزار فعال", color = AccentCyan, fontSize = 10.sp,
                                fontWeight = FontWeight.Bold)
                        }
                    }
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                OrbitMenuTile("▤", "گزارش‌ها", "آمار و آزمون تاریخی", Modifier.weight(1f)) { selectedTab = "reports" }
                                OrbitMenuTile("🔒", "قفل امنیتی", "رمز ۶ رقمی و اثر انگشت", Modifier.weight(1f)) { selectedTab = "security" }
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                OrbitMenuTile("▤", "تاریخچه سیگنال‌ها", "مدیریت و خروجی سیگنال‌ها", Modifier.weight(1f)) { selectedTab = "signal_history" }
                                OrbitMenuTile("▥", "ارزیابی عملکرد", "نرخ برد و نتیجه استراتژی‌ها", Modifier.weight(1f)) { selectedTab = "performance" }
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                OrbitMenuTile("⏵", "بازپخش بازار", "حرکت کندل‌های گذشته", Modifier.weight(1f)) { selectedTab = "replay" }
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                OrbitMenuTile("▣", "حساب‌ها", "وضعیت اتصال حساب", Modifier.weight(1f)) { selectedTab = "accounts" }
                                OrbitMenuTile("⚙", "تنظیمات", "اتصال و امنیت", Modifier.weight(1f)) { selectedTab = "settings" }
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                OrbitMenuTile("◫", "بازارها", "فهرست نمادهای بروکر", Modifier.weight(1f)) { selectedTab = "markets"; refreshMarkets() }
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                OrbitMenuTile("⇄", "همبستگی نمادها", "مقایسه مستقل دارایی‌ها", Modifier.weight(1f)) { selectedTab = "correlation" }
                                OrbitMenuTile("◷", "ساعت‌های طلایی", "آمار ساعتی نوسان بازار", Modifier.weight(1f)) { selectedTab = "golden_hours" }
                                OrbitMenuTile("◉", "احساسات بازار", "لحن تیترهای منابع رسمی", Modifier.weight(1f)) { selectedTab = "sentiment" }
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                OrbitMenuTile("⌁", "تکنیکال", "نمودار داخلی و خطوط تحلیل", Modifier.weight(1f)) {
                                    selectedTab = "technical"
                                    chartProvider = "orbit"
                                    refreshSignal()
                                }
                                Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                    item {
                        Card(colors = CardDefaults.cardColors(containerColor = Panel),
                            shape = RoundedCornerShape(18.dp)) {
                            Row(Modifier.fillMaxWidth().padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text("ⓘ", color = AccentCyan, fontSize = 22.sp)
                                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Text("محیط امن و فقط‌خواندنی", color = TextMain,
                                        fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                    Text("ORBIT برای تحلیل و مشاهده طراحی شده و سفارش خرید یا فروش ارسال نمی‌کند.",
                                        color = TextMuted, fontSize = 10.sp)
                                }
                            }
                        }
                    }
                }
                if (selectedTab == "correlation") { item { OrbitCorrelationPage(symbol = selected, timeframe = chartTimeframe) } }
                if (selectedTab == "golden_hours") { item { OrbitGoldenHoursPage(symbol = selected) } }
                if (selectedTab == "sentiment") { item { OrbitMarketSentimentPage() } }
                if (selectedTab == "signal_history") { item { OrbitSignalHistoryPage() } }
                if (selectedTab == "performance") { item { OrbitSignalPerformancePage() } }
                if (selectedTab == "replay") { item { OrbitMarketReplayPage(symbol = selected, timeframe = chartTimeframe) } }
                if (selectedTab == "security") {
                    item {
                        Card(colors = CardDefaults.cardColors(containerColor = PanelRaised), shape = RoundedCornerShape(22.dp), modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                Text("امنیت و ورود", color = AccentCyan, fontSize = 18.sp, fontWeight = FontWeight.ExtraBold)
                                Text(if (pinHash == null) "برای فعال‌کردن قفل، یک رمز ۶ رقمی بسازید." else "قفل برنامه فعال است؛ برای ورود رمز یا اثر انگشت لازم است.", color = TextMuted, fontSize = 12.sp)
                                if (pinHash != null) {
                                    OutlinedTextField(value = changePinCurrent, onValueChange = { changePinCurrent = it.filter(Char::isDigit).take(6); securityMessage = "" }, label = { Text("رمز فعلی برای تغییر رمز") }, visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth())
                                }
                                OutlinedTextField(value = securityPin, onValueChange = { securityPin = it.filter(Char::isDigit).take(6); securityMessage = "" }, label = { Text("رمز ۶ رقمی جدید") }, visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth())
                                OutlinedTextField(value = securityPinConfirm, onValueChange = { securityPinConfirm = it.filter(Char::isDigit).take(6); securityMessage = "" }, label = { Text("تکرار رمز") }, visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth())
                                Button(onClick = {
                                    if (pinHash != null && (changePinCurrent.length != 6 || !verifyPin(changePinCurrent))) {
                                        changePinCurrent = ""
                                        securityMessage = "رمز فعلی نادرست است؛ رمز جدید ذخیره نشد."
                                    } else if (securityPin.length != 6 || securityPinConfirm.length != 6) securityMessage = "رمز باید دقیقاً ۶ رقم باشد."
                                    else if (securityPin != securityPinConfirm) securityMessage = "دو رمز یکسان نیستند."
                                    else {
                                        val salt = newOrbitSalt()
                                        val hash = hashOrbitPin(securityPin, salt)
                                        securityPrefs.edit().putString("pin_salt", salt).putString("pin_hash", hash).remove("pin_failed_attempts").remove("pin_lockout_until").apply()
                                        pinSalt = salt; pinHash = hash; locked = false
                                        securityPin = ""; securityPinConfirm = ""; changePinCurrent = ""
                                        securityMessage = "رمز با موفقیت ذخیره شد."
                                    }
                                }, modifier = Modifier.fillMaxWidth()) { Text(if (pinHash == null) "فعال‌سازی قفل" else "تغییر رمز") }
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                                    Column(Modifier.weight(1f)) { Text("ورود با اثر انگشت", color = TextMain, fontWeight = FontWeight.Bold); Text("در کنار رمز، به‌عنوان روش سریع ورود", color = TextMuted, fontSize = 10.sp) }
                                    Switch(checked = biometricEnabled, enabled = pinHash != null, onCheckedChange = { enabled ->
                                        if (!enabled) { biometricEnabled = false; securityPrefs.edit().putBoolean("biometric_enabled", false).apply() }
                                        else { val can = BiometricManager.from(context).canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK) == BiometricManager.BIOMETRIC_SUCCESS; if (can) { biometricEnabled = true; securityPrefs.edit().putBoolean("biometric_enabled", true).apply(); securityMessage = "ورود با اثر انگشت فعال شد." } else securityMessage = "ابتدا اثر انگشت را در تنظیمات گوشی ثبت کنید." }
                                    })
                                }
                                if (pinHash != null) {
                                    Divider(color = BorderBlue)
                                    Text("غیرفعال‌سازی قفل", color = Warning, fontWeight = FontWeight.Bold)
                                    Text("برای حذف قفل، رمز فعلی ۶ رقمی را وارد کنید. با این کار ورود با اثر انگشت هم خاموش می‌شود.", color = TextMuted, fontSize = 10.sp)
                                    OutlinedTextField(value = disablePinConfirm, onValueChange = { disablePinConfirm = it.filter(Char::isDigit).take(6); securityMessage = "" }, label = { Text("رمز فعلی برای حذف قفل") }, visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth())
                                    OutlinedButton(onClick = {
                                        if (disablePinConfirm.length != 6) securityMessage = "برای حذف قفل، رمز فعلی ۶ رقمی را وارد کنید."
                                        else if (!verifyPin(disablePinConfirm)) { disablePinConfirm = ""; securityMessage = "رمز فعلی اشتباه است؛ قفل حذف نشد." }
                                        else {
                                            securityPrefs.edit().remove("pin_hash").remove("pin_salt").remove("pin_failed_attempts").remove("pin_lockout_until").putBoolean("biometric_enabled", false).apply()
                                            pinHash = null; pinSalt = null; biometricEnabled = false; locked = false
                                            unlockPin = ""; disablePinConfirm = ""; securityPin = ""; securityPinConfirm = ""
                                            securityMessage = "قفل برنامه با موفقیت غیرفعال شد."
                                        }
                                    }, modifier = Modifier.fillMaxWidth()) { Text("تأیید و حذف قفل امنیتی") }
                                    OutlinedButton(onClick = { locked = true; unlockPin = ""; lockError = ""; selectedTab = "signals" }, modifier = Modifier.fillMaxWidth()) { Text("قفل‌کردن برنامه همین حالا") }
                                }
                                if (securityMessage.isNotBlank()) Text(securityMessage, color = if (securityMessage.contains("موفق") || securityMessage.contains("فعال شد")) Mint else Warning, fontSize = 11.sp)
                                Text("رمز فقط به‌صورت مشتق‌شده و محلی روی دستگاه نگهداری می‌شود؛ هیچ رمزی به سرور ارسال نمی‌شود.", color = TextMuted, fontSize = 10.sp)
                            }
                        }
                    }
                }
                if (selectedTab == "accounts") {
                    item {
                        Card(colors = CardDefaults.cardColors(containerColor = PanelRaised),
                            shape = RoundedCornerShape(22.dp)) {
                            Column(Modifier.fillMaxWidth().padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(11.dp)) {
                                Row(Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically) {
                                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                        Text("LIVE ACCOUNT • READ ONLY", color = AccentCyan,
                                            fontSize = 9.sp, fontWeight = FontWeight.ExtraBold)
                                        Text("اطلاعات واقعی حساب", color = activeOrbitPalette.text,
                                            fontSize = 18.sp, fontWeight = FontWeight.ExtraBold)
                                    }
                                    OutlinedButton(onClick = { scope.launch { refreshAccount() } }, enabled = !accountBusy) {
                                        Text(if (accountBusy) "دریافت…" else "↻ تازه‌سازی")
                                    }
                                }
                                Text(accountStatus, color = if (accountData != null) Mint else Warning,
                                    fontSize = 10.sp)
                                accountData?.let { snapshot ->
                                    val currency = snapshot.optString("currency", "")
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                                        listOf(
                                            "موجودی" to snapshot.optDouble("balance", 0.0),
                                            "ارزش حساب" to snapshot.optDouble("equity", 0.0),
                                            "سود شناور" to snapshot.optDouble("profit", 0.0)
                                        ).forEach { (label, amount) ->
                                            Column(Modifier.weight(1f).clip(RoundedCornerShape(11.dp))
                                                .background(orbitThemeColor(Color(0xFF102541))).padding(9.dp),
                                                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                                Text(label, color = TextMuted, fontSize = 9.sp)
                                                Text(String.format(java.util.Locale.US, "%.2f", amount),
                                                    color = if (label == "سود شناور" && amount < 0) orbitThemeColor(Color(0xFFFF8290)) else activeOrbitPalette.text,
                                                    fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                                                Text(currency, color = AccentCyan, fontSize = 8.sp)
                                            }
                                        }
                                    }
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Text("مارجین: " + String.format(java.util.Locale.US, "%.2f", snapshot.optDouble("margin", 0.0)),
                                            color = TextMuted, fontSize = 10.sp)
                                        Text("آزاد: " + String.format(java.util.Locale.US, "%.2f", snapshot.optDouble("margin_free", 0.0)),
                                            color = TextMuted, fontSize = 10.sp)
                                        Text("اهرم 1:${snapshot.optInt("leverage")}", color = TextMuted, fontSize = 10.sp)
                                    }
                                } ?: Text("موجودی و سوابق فقط پس از دریافت داده معتبر از ترمینال رسمی MT5 نمایش داده می‌شوند؛ هیچ مقدار آزمایشی جایگزین نمی‌شود.",
                                    color = TextMuted, fontSize = 11.sp)
                            }
                        }
                    }
                    if (accountData != null) {
                        val snapshot = accountData!!
                        val positions = snapshot.optJSONArray("positions")
                        val deals = snapshot.optJSONArray("deals")
                        item {
                            Card(colors = CardDefaults.cardColors(containerColor = Panel),
                                shape = RoundedCornerShape(20.dp)) {
                                Column(Modifier.fillMaxWidth().padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(9.dp)) {
                                    Text("موقعیت‌های باز • فقط مشاهده", color = Mint,
                                        fontSize = 15.sp, fontWeight = FontWeight.ExtraBold)
                                    if (positions == null || positions.length() == 0) {
                                        Text("در حال حاضر موقعیت بازی ثبت نشده است.", color = TextMuted, fontSize = 11.sp)
                                    } else {
                                        for (index in 0 until minOf(positions.length(), 100)) {
                                            val position = positions.optJSONObject(index) ?: continue
                                            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                                                .background(orbitThemeColor(Color(0xFF102541))).padding(10.dp),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically) {
                                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                                    Text(position.optString("symbol") + " • " + position.optString("side").uppercase(),
                                                        color = activeOrbitPalette.text, fontWeight = FontWeight.Bold, fontSize = 11.sp)
                                                    Text("حجم: ${position.optString("volume")} • ورود: ${position.optString("price_open")}",
                                                        color = TextMuted, fontSize = 9.sp)
                                                }
                                                Text(String.format(java.util.Locale.US, "%.2f", position.optDouble("profit", 0.0)),
                                                    color = if (position.optDouble("profit", 0.0) < 0) orbitThemeColor(Color(0xFFFF8290)) else Mint,
                                                    fontWeight = FontWeight.Bold, fontSize = 11.sp)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        item {
                            Card(colors = CardDefaults.cardColors(containerColor = Panel),
                                shape = RoundedCornerShape(20.dp)) {
                                Column(Modifier.fillMaxWidth().padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text("تاریخچه معاملات و گردش حساب", color = Mint,
                                        fontSize = 15.sp, fontWeight = FontWeight.ExtraBold)
                                    Text(
                                        if (snapshot.optBoolean("history_available", false))
                                            "۹۰ روز اخیر • نمایش ۳۰ رویداد آخر از حداکثر ۲۵۰ مورد"
                                        else
                                            "تاریخچه معاملات از ترمینال MT5 دریافت نشد؛ موجودی و موقعیت‌ها جداگانه نمایش داده می‌شوند.",
                                        color = if (snapshot.optBoolean("history_available", false)) TextMuted else Warning,
                                        fontSize = 9.sp
                                    )
                                    if (deals == null || deals.length() == 0) {
                                        Text("رویدادی در بازه دریافت‌شده وجود ندارد.", color = TextMuted, fontSize = 11.sp)
                                    } else {
                                        for (index in 0 until minOf(deals.length(), 30)) {
                                            val deal = deals.optJSONObject(index) ?: continue
                                            Row(Modifier.fillMaxWidth().padding(vertical = 5.dp),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically) {
                                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                                    Text("${deal.optString("symbol")} • ${deal.optString("type")} / ${deal.optString("entry")}",
                                                        color = TextMain, fontWeight = FontWeight.SemiBold, fontSize = 10.sp)
                                                    Text(formatPublishedAt(deal.optString("time")),
                                                        color = TextMuted, fontSize = 8.sp)
                                                }
                                                Column(horizontalAlignment = Alignment.End,
                                                    verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                                    Text(String.format(java.util.Locale.US, "%.2f", deal.optDouble("profit", 0.0)),
                                                        color = if (deal.optDouble("profit", 0.0) < 0) orbitThemeColor(Color(0xFFFF8290)) else Mint,
                                                        fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                                    Text("کمیسیون ${String.format(java.util.Locale.US, "%.2f", deal.optDouble("commission", 0.0))}",
                                                        color = TextMuted, fontSize = 8.sp)
                                                }
                                            }
                                            if (index < minOf(deals.length(), 30) - 1) HorizontalDivider(color = BorderBlue)
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (accountData == null) {
                        item {
                            Card(
                            colors = CardDefaults.cardColors(containerColor = Color.Transparent),
                            shape = RoundedCornerShape(23.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Box(
                                Modifier.fillMaxWidth().background(
                                    Brush.linearGradient(
                                        listOf(orbitThemeColor(Color(0xFF123C70)), orbitThemeColor(Color(0xFF102541)), orbitThemeColor(Color(0xFF09182D)))
                                    )
                                ).padding(17.dp)
                            ) {
                                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                    Row(
                                        Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                            Text("ACCOUNT OVERVIEW", color = AccentCyan,
                                                fontSize = 9.sp, fontWeight = FontWeight.ExtraBold,
                                                letterSpacing = 1.2.sp)
                                            Text("نمای کلی حساب معاملاتی", color = activeOrbitPalette.text,
                                                fontSize = 20.sp, fontWeight = FontWeight.ExtraBold)
                                            Text("موجودی و وضعیت سرمایه پس از اتصال منبع معتبر", 
                                                color = orbitThemeColor(Color(0xFFB8D7F5)), fontSize = 10.sp)
                                        }
                                        Box(
                                            Modifier.size(49.dp).clip(RoundedCornerShape(16.dp))
                                                .background(orbitThemeColor(Color(0xFF15385D))),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text("▣", color = AccentCyan, fontSize = 27.sp,
                                                fontWeight = FontWeight.Bold)
                                        }
                                    }
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        listOf("موجودی" to "—", "ارزش حساب" to "—", "مارجین آزاد" to "—").forEach { (label, value) ->
                                            Column(
                                                Modifier.weight(1f).clip(RoundedCornerShape(12.dp))
                                                    .background(orbitThemeColor(Color(0xFF0C1C33))).padding(10.dp),
                                                verticalArrangement = Arrangement.spacedBy(5.dp)
                                            ) {
                                                Text(label, color = TextMuted, fontSize = 9.sp)
                                                Text(value, color = activeOrbitPalette.text, fontSize = 16.sp,
                                                    fontWeight = FontWeight.ExtraBold)
                                                Text("پس از اتصال", color = orbitThemeColor(Color(0xFF8DAAC8)), fontSize = 8.sp)
                                            }
                                        }
                                    }
                                    Surface(color = orbitThemeColor(Color(0x3327B8FF)), shape = RoundedCornerShape(9.dp)) {
                                        Text("●  منبع حساب هنوز متصل نیست",
                                            Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                            color = orbitThemeColor(Color(0xFFD8F3FF)), fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        }
                    }
                    item {
                        Card(colors = CardDefaults.cardColors(containerColor = PanelRaised),
                            shape = RoundedCornerShape(22.dp)) {
                            Column(Modifier.fillMaxWidth().padding(18.dp),
                                verticalArrangement = Arrangement.spacedBy(11.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Text("▣", color = AccentCyan, fontSize = 27.sp)
                                    Column {
                                        Text("حساب‌های متصل", color = TextMain, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                                        Text("نمایش فقط‌خواندنی", color = AccentCyan, fontSize = 10.sp)
                                    }
                                }
                                Divider(color = BorderBlue)
                                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(15.dp))
                                    .background(orbitThemeColor(Color(0xFF1B3D65))).padding(14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    Text("▣", color = AccentCyan, fontSize = 29.sp)
                                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                        Text("حساب اصلی", color = activeOrbitPalette.text, fontWeight = FontWeight.Bold)
                                        Text("در انتظار اتصال منبع حساب", color = TextMuted, fontSize = 10.sp)
                                    }
                                }
                                Text("هنوز حسابی برای نمایش موجودی و تاریخچه به ORBIT متصل نشده است.",
                                    color = TextMain, fontSize = 13.sp)
                                Text("برای جلوگیری از نمایش اطلاعات ساختگی، موجودی، سود و تراکنش‌ها تا زمان دریافت داده معتبر نمایش داده نمی‌شوند.",
                                    color = TextMuted, fontSize = 11.sp)
                                Button(onClick = { selectedTab = "settings" },
                                    modifier = Modifier.fillMaxWidth(),
                                    colors = ButtonDefaults.buttonColors(containerColor = orbitThemeColor(Color(0xFF0878D1)))) {
                                    Text("بررسی تنظیمات اتصال")
                                }
                            }
                        }
                    }
                    }
                    item {
                        Card(colors = CardDefaults.cardColors(containerColor = Panel),
                            shape = RoundedCornerShape(18.dp)) {
                            Column(Modifier.padding(15.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("امنیت حساب", color = AccentCyan, fontWeight = FontWeight.Bold)
                                Text("این نسخه برای تحلیل و مشاهده طراحی شده است و هیچ دستور خرید یا فروشی به بروکر ارسال نمی‌کند.",
                                    color = TextMuted, fontSize = 11.sp)
                            }
                        }
                    }
                }
                if (selectedTab == "calendar") {
                    item {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = Panel),
                            shape = RoundedCornerShape(20.dp)
                        ) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("◷  تقویم اقتصادی فارکس", color = Mint, fontWeight = FontWeight.ExtraBold, fontSize = 18.sp)
                                Text("همه رویدادها در یک‌جا: پرچم کشور، ارز، درجه اهمیت، تاریخ و ساعت، مقادیر قبلی، پیش‌بینی و واقعی؛ داده‌ها مستقیم از Myfxbook.",
                                    color = TextMuted, fontSize = 11.sp)
                                Text("منبع تقویم: Myfxbook • برای دریافت داده زنده، اتصال اینترنت لازم است.",
                                    color = Warning, fontSize = 10.sp)
                            }
                        }
                    }
                    item {
                        MyfxbookCalendar()
                    }
                }
                if (selectedTab == "news") {
                    item {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = orbitThemeColor(Color(0xFF193E69))),
                            shape = RoundedCornerShape(22.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically) {
                                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                        Text("ORBIT • MARKET PULSE", color = orbitThemeColor(Color(0xFF9FC5FF)), fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                        Text("مرکز اخبار بازارهای مالی", color = activeOrbitPalette.text, fontSize = 19.sp, fontWeight = FontWeight.Bold)
                                    }
                                    val feedLabel = when {
                                        newsStatus.contains("در حال دریافت") -> "CONNECTING"
                                        newsStatus.contains("خوراک زنده قطع است") -> "CACHED FEED"
                                        newsItems.isEmpty() -> "NO DATA"
                                        else -> "LIVE FEED"
                                    }
                                    Text(feedLabel,
                                        color = when (feedLabel) {
                                            "LIVE FEED" -> orbitThemeColor(Color(0xFFB7F7D1))
                                            "CACHED FEED" -> Warning
                                            "CONNECTING" -> AccentCyan
                                            else -> TextMuted
                                        },
                                        fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                }
                                Text(newsStatus, color = orbitThemeColor(Color(0xFFE0EAF8)), fontSize = 11.sp)
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically) {
                                    Text("خبرهای رسمی و دارای منبع", color = orbitThemeColor(Color(0xFFB8CBE3)), fontSize = 10.sp)
                                    TextButton(onClick = { refreshForexNews(forceRefresh = true) }) {
                                        Text("↻ تازه‌سازی", color = activeOrbitPalette.text, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        }
                    }
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(
                                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(7.dp)
                            ) {
                                listOf(
                                    "all" to "همه خبرها",
                                    "central_banks" to "بانک‌های مرکزی",
                                    "economic_data" to "داده‌های اقتصادی",
                                    "inflation" to "تورم",
                                    "geopolitics" to "ژئوپلیتیک",
                                    "market_analysis" to "تحلیل بازار"
                                ).forEach { (topic, label) ->
                                    FilterChip(
                                        selected = newsTopic == topic,
                                        onClick = {
                                            newsTopic = topic
                                            refreshForexNews(topic)
                                        },
                                        label = { Text(label, fontSize = 10.sp) },
                                        colors = FilterChipDefaults.filterChipColors(
                                            selectedContainerColor = BlueSoft,
                                            selectedLabelColor = Mint
                                        )
                                    )
                                }
                            }
                            Text("خبرها بر اساس زمان انتشار مرتب شده‌اند. دسته‌بندی موضوعی خودکار است؛ اهمیت معاملاتی یا اثر قطعی بر قیمت ادعا نمی‌شود.",
                                color = TextMuted, fontSize = 10.sp)
                        }
                    }
                    if (newsItems.isNotEmpty()) {
                        item {
                            val lead = newsItems.first()
                            Card(
                                colors = CardDefaults.cardColors(containerColor = orbitThemeColor(Color(0xFF1D3C62))),
                                shape = RoundedCornerShape(20.dp),
                                modifier = Modifier.fillMaxWidth().clickable {
                                    val url = lead.optString("url")
                                    if (url.startsWith("https://")) uriHandler.openUri(url)
                                }
                            ) {
                                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically) {
                                        Text("TOP STORY", color = Mint, fontSize = 10.sp, fontWeight = FontWeight.ExtraBold)
                                        Text(lead.optString("topic_label", "خبر بازار"), color = BlueDeep,
                                            fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                    }
                                    Text(lead.optString("title"), color = activeOrbitPalette.text,
                                        fontSize = 17.sp, fontWeight = FontWeight.Bold)
                                    Text(lead.optString("summary").ifBlank { "برای مشاهده جزئیات، متن کامل را در منبع اصلی بخوانید." },
                                        color = TextMuted, fontSize = 12.sp)
                                    Divider(color = orbitThemeColor(Color(0xFFD4E2F5)))
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text(lead.optString("source"), color = Mint, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                        Text(formatPublishedAt(lead.optString("published_at")), color = TextMuted, fontSize = 10.sp)
                                    }
                                    Text("باز کردن منبع اصلی ↗", color = Mint, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                    items(newsItems.drop(1), key = { it.optString("url") }) { headline ->
                        Card(
                            colors = CardDefaults.cardColors(containerColor = Panel),
                            shape = RoundedCornerShape(18.dp),
                            elevation = CardDefaults.cardElevation(defaultElevation = 3.dp),
                            modifier = Modifier.fillMaxWidth().clickable {
                                val url = headline.optString("url")
                                if (url.startsWith("https://")) uriHandler.openUri(url)
                            }
                        ) {
                            Row(Modifier.padding(14.dp), horizontalArrangement = Arrangement.spacedBy(11.dp)) {
                                Box(
                                    Modifier.width(4.dp).height(72.dp).clip(RoundedCornerShape(4.dp))
                                        .background(Mint)
                                )
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                    Text(headline.optString("title"), color = TextMain,
                                        fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                                    Text(headline.optString("summary").ifBlank { "خلاصه‌ای از سوی منبع منتشر نشده است." },
                                        color = TextMuted, fontSize = 10.sp, maxLines = 3)
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text(headline.optString("source"), color = Mint, fontSize = 9.sp)
                                        Text(formatPublishedAt(headline.optString("published_at")), color = TextMuted, fontSize = 9.sp)
                                    }
                                }
                            }
                        }
                    }
                    if (newsItems.isEmpty()) {
                        item {
                            Card(colors = CardDefaults.cardColors(containerColor = Panel),
                                shape = RoundedCornerShape(16.dp)) {
                                Column(Modifier.fillMaxWidth().padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text("فعلاً خبری دریافت نشد", color = TextMain, fontWeight = FontWeight.Bold)
                                    Text("اتصال سرور و اینترنت را بررسی کن و دوباره تلاش کن.", color = TextMuted, fontSize = 11.sp)
                                    Button(onClick = { refreshForexNews(forceRefresh = true) }) { Text("تلاش مجدد") }
                                }
                            }
                        }
                    }
    
                } else {
                if (selectedTab == "signals" && false) {
                item {
                    val preferredInstruments = listOf(
                        Triple("XAUUSD", "طلا", "XAUUSD"),
                        Triple("NAS100", "نزدک", "NAS100"),
                        Triple("US30", "داوجونز", "US30")
                    )
                    Card(
                        colors = CardDefaults.cardColors(containerColor = Panel),
                        shape = RoundedCornerShape(21.dp),
                        elevation = CardDefaults.cardElevation(defaultElevation = 5.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                            Text("◈  دارایی‌های منتخب برای تحلیل", color = Mint, fontWeight = FontWeight.ExtraBold, fontSize = 15.sp)
                            preferredInstruments.forEach { (canonical, title, _) ->
                                val aliases = when (canonical) {
                                    "XAUUSD" -> setOf("XAUUSD", "GOLD")
                                    "NAS100" -> setOf("NAS100", "NASDAQ100", "US100", "USTEC")
                                    else -> setOf("US30", "DJI30", "DJ30", "DOW30", "WALLSTREET30")
                                }
                                val instrument = marketItems.firstOrNull {
                                    aliases.contains(it.optString("symbol").uppercase()) ||
                                        aliases.contains(it.optString("display_symbol").uppercase())
                                }
                                val available = instrument?.optBoolean("analysis_supported", false) == true
                                val actualSymbol = instrument?.optString("symbol")?.takeIf { it.isNotBlank() } ?: canonical
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(if (selected == actualSymbol) BlueSoft else orbitThemeColor(Color(0xFF183455)))
                                        .clickable(enabled = available) {
                                            selected = actualSymbol
                                            backtest = null
                                            calibration = null
                                            refreshSignal()
                                        }
                                        .padding(horizontal = 12.dp, vertical = 11.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column {
                                        Text(title, color = if (selected == actualSymbol) Mint else TextMain,
                                            fontWeight = FontWeight.Bold)
                                        Text(
                                            if (available) instrument?.optString("display_symbol", actualSymbol) ?: actualSymbol
                                            else "نماد هنوز در فهرست تحلیلی بروکر تأیید نشده",
                                            color = if (available) TextMuted else Warning,
                                            fontSize = 10.sp
                                        )
                                    }
                                    Text(
                                        when {
                                            !available -> "غیرفعال"
                                            selected == actualSymbol -> "انتخاب شده"
                                            else -> "تحلیل"
                                        },
                                        color = if (available) Mint else Warning,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                        }
                    }
                }
                item {
                    Card(colors = CardDefaults.cardColors(containerColor = Panel),
                        shape = RoundedCornerShape(20.dp),
                        elevation = CardDefaults.cardElevation(defaultElevation = 4.dp)) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(if (chartProvider == "tradingview") "نمودار TradingView • ${selected}" else "نمودار داخلی ORBIT • ${selected}",
                                    color = Mint, fontWeight = FontWeight.Bold)
                                Text("مرجع سیگنال: " + (chartCandles.lastOrNull()?.let { "%.2f".format(java.util.Locale.US, it.optDouble("close")) } ?: "—"),
                                    color = TextMain, fontWeight = FontWeight.Bold, fontSize = 11.sp)
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilterChip(selected = chartProvider == "tradingview",
                                    onClick = { chartProvider = "tradingview" }, label = { Text("TradingView") })
                                FilterChip(selected = chartProvider == "orbit",
                                    onClick = { chartProvider = "orbit" }, label = { Text("نمودار داخلی ORBIT") })
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                listOf("1m", "5m", "15m", "1h", "4h", "1d").forEach { frame ->
                                    FilterChip(selected = chartTimeframe == frame,
                                        onClick = {
                                            chartTimeframe = frame
                                            chartLevels = emptyList()
                                            chartTrendLines = emptyList()
                                            pendingTrendPoint = null
                                            selectedCandleIndex = null
                                            refreshSignal()
                                        }, label = { Text(frame) })
                                }
                            }
                            Text(chartStatus, color = TextMuted, fontSize = 10.sp)
                            Text("به‌روزرسانی خودکار هر ۶۰ ثانیه؛ قیمت لحظه‌ای تیک‌به‌تیک نیست.",
                                color = TextMuted, fontSize = 10.sp)
                            val marketPatterns = remember(chartCandles, chartTimeframe) {
                                analyzeOrbitMarketPatterns(chartCandles)
                            }
                            Card(colors = CardDefaults.cardColors(containerColor = orbitThemeColor(Color(0xFF142D4A))),
                                shape = RoundedCornerShape(14.dp)) {
                                Column(Modifier.fillMaxWidth().padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(7.dp)) {
                                    Text("واگرایی RSI / MACD", color = AccentCyan, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                    Text(marketPatterns.divergence, color = TextMain, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                    Text(marketPatterns.divergenceDetail, color = TextMuted, fontSize = 10.sp, lineHeight = 16.sp)
                                    Divider(color = BorderBlue)
                                    Text("ردیاب تله خریداران و فروشندگان", color = AccentCyan, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                    Text(marketPatterns.trap, color = if (marketPatterns.trap.contains("محتمل")) Warning else TextMain,
                                        fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                    Text(marketPatterns.trapDetail, color = TextMuted, fontSize = 10.sp, lineHeight = 16.sp)
                                    Divider(color = BorderBlue)
                                    Text("اعتبار شکست سطح", color = AccentCyan, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                    Text(marketPatterns.breakout, color = if (marketPatterns.breakout.contains("جعلی")) Warning else TextMain,
                                        fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                    Text(marketPatterns.breakoutDetail, color = TextMuted, fontSize = 10.sp, lineHeight = 16.sp)
                                    Text("بر پایه کندل‌های دریافت‌شده؛ نتیجه احتمالی است و به‌تنهایی سیگنال ورود صادر نمی‌کند.",
                                        color = TextMuted, fontSize = 9.sp)
                                }
                            }
                            signal?.let { forecast ->
                                val upPct = forecast.optInt("probability_up_pct", 50).coerceIn(0, 100)
                                val downPct = forecast.optInt("probability_down_pct", 50).coerceIn(0, 100)
                                Card(
                                    colors = CardDefaults.cardColors(containerColor = orbitThemeColor(Color(0xFF1D3C62))),
                                    shape = RoundedCornerShape(14.dp)
                                ) {
                                    Column(Modifier.fillMaxWidth().padding(12.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Text("برآورد جهت حرکت قیمت • افق ${chartTimeframe}",
                                            color = TextMain, fontWeight = FontWeight.Bold)
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                            Text("صعود $upPct٪", color = Mint, fontWeight = FontWeight.Bold)
                                            Text("نزول $downPct٪", color = orbitThemeColor(Color(0xFFD9485F)), fontWeight = FontWeight.Bold)
                                        }
                                        Row(
                                            Modifier.fillMaxWidth().height(10.dp)
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(orbitThemeColor(Color(0xFF23456D)))
                                        ) {
                                            if (upPct > 0) {
                                                Box(Modifier.weight(upPct.toFloat())
                                                    .fillMaxHeight().background(Mint))
                                            }
                                            if (downPct > 0) {
                                                Box(Modifier.weight(downPct.toFloat())
                                                    .fillMaxHeight().background(orbitThemeColor(Color(0xFFD9485F))))
                                            }
                                        }
                                        Text(
                                            "برآورد بر پایه EMA، RSI، MACD، ADX، روند کوتاه‌مدت و حجم است؛ احتمال کالیبره‌شده یا تضمین حرکت نیست.",
                                            color = TextMuted, fontSize = 10.sp
                                        )
                                        val higherTimeframe = forecast.optString("higher_timeframe")
                                            .takeIf { it.isNotBlank() && it != "null" }
                                        if (higherTimeframe != null) {
                                            val alignmentLabel = when (forecast.optString("timeframe_alignment")) {
                                                "aligned" -> "همسو"
                                                "conflict" -> "تعارض • ورود متوقف شد"
                                                "neutral" -> "خنثی"
                                                "unavailable" -> "داده معتبر در دسترس نیست"
                                                else -> "بررسی‌نشده"
                                            }
                                            val higherTrendLabel = when (forecast.optString("higher_timeframe_trend")) {
                                                "bullish" -> "صعودی"
                                                "bearish" -> "نزولی"
                                                else -> "مختلط"
                                            }
                                            val higherAdx = forecast.optDouble("higher_timeframe_adx", 0.0)
                                            Text(
                                                "فیلتر چندبازه‌ای • $higherTimeframe: روند $higherTrendLabel • ADX ${"%.1f".format(java.util.Locale.US, higherAdx)} • $alignmentLabel",
                                                color = if (forecast.optString("timeframe_alignment") != "aligned") Warning else AccentCyan,
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.SemiBold
                                            )
                                        }
                                    }
                                }
                            }
                            if (!aiExplanation.isNullOrBlank() || aiExplanationStatus.isNotBlank()) {
                                Card(
                                    colors = CardDefaults.cardColors(containerColor = orbitThemeColor(Color(0xFF102B49))),
                                    shape = RoundedCornerShape(14.dp)
                                ) {
                                    Column(Modifier.fillMaxWidth().padding(12.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Text("توضیح هوشمند سیگنال", color = AccentCyan,
                                            fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                        if (!aiExplanation.isNullOrBlank()) {
                                            Text(aiExplanation!!, color = TextMain,
                                                fontSize = 11.sp, lineHeight = 18.sp)
                                        } else {
                                            Text(aiExplanationStatus, color = TextMuted, fontSize = 10.sp)
                                        }
                                        Text("این توضیح فقط تفسیر داده‌های محاسبه‌شده است و اعداد یا سیگنال را تغییر نمی‌دهد.",
                                            color = TextMuted, fontSize = 9.sp)
                                    }
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilterChip(selected = chartInteractionMode == "inspect",
                                    onClick = { chartInteractionMode = "inspect" },
                                    label = { Text("بررسی کندل") })
                                FilterChip(selected = chartInteractionMode == "draw",
                                    onClick = { chartInteractionMode = "draw" },
                                    label = { Text("رسم سطح") })
                            }
                            marketDataInfo?.let { info ->
                                Text("منبع قیمت: ${info.optString("source_label")} • ${info.optString("mode")}",
                                    color = Mint, fontSize = 10.sp)
                                Text("آخرین قیمت کندل بسته‌شده: ${"%.5f".format(java.util.Locale.US, info.optDouble("last_price"))}",
                                    color = TextMain, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                if (info.optBoolean("is_mt5", false) && info.optDouble("last_bid") > 0) {
                                    Text("قیمت زنده AMarkets • Bid: ${"%.5f".format(java.util.Locale.US, info.optDouble("last_bid"))}  |  Ask: ${"%.5f".format(java.util.Locale.US, info.optDouble("last_ask"))}",
                                        color = Mint, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                    val tickAge = info.optLong("last_tick_age_seconds", -1L)
                                    Text("نماد بروکر: ${info.optString("broker_symbol")} • سرور: ${info.optString("mt5_server")}",
                                        color = TextMuted, fontSize = 10.sp)
                                    Text("آخرین تیک: ${info.optString("last_tick_at").take(19).replace("T", " ")} UTC • سن تیک: ${if (tickAge < 0) "نامشخص" else "$tickAge ثانیه"}",
                                        color = if (tickAge > 15) Warning else TextMuted, fontSize = 10.sp)
                                }
                                if (info.optBoolean("is_mt5", false)) {
                                    if (!info.optBoolean("mt5_tick_fresh", false)) {
                                        Text("هشدار: تازگی قیمت لحظه‌ای MT5 تأیید نشده است؛ تا دریافت تیک معتبر به Bid/Ask اعتماد نکن.",
                                            color = Warning, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                    }
                                    if (info.optBoolean("mt5_clock_warning", false)) {
                                        val skew = info.optDouble("mt5_clock_skew_seconds", 0.0)
                                        Text("هشدار اختلاف ساعت پل MT5 و سرور: ${"%.1f".format(java.util.Locale.US, skew)} ثانیه؛ ساعت ویندوز را بررسی کن.",
                                            color = Warning, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                    }
                                    if (info.optBoolean("mt5_identity_changed", false)) {
                                        Text("هشدار: سرور یا حساب MT5 تغییر کرده است؛ تاریخچه اتصال قبلی نباید با این حساب ترکیب شود.",
                                            color = Warning, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                    }
                                }
                                val feedCandleTime = info.optString("last_candle_at")
                                Text("زمان آخرین کندل بسته‌شده (UTC): ${feedCandleTime.takeIf { it.isNotBlank() && it != "null" }?.take(19)?.replace("T", " ") ?: "—"}",
                                    color = TextMuted, fontSize = 10.sp)
                                val ageSeconds = info.optLong("data_age_seconds", -1L)
                                val ageText = if (ageSeconds < 0) "نامشخص" else when {
                                    ageSeconds < 3600 -> "${ageSeconds / 60} دقیقه"
                                    ageSeconds < 86400 -> "${ageSeconds / 3600} ساعت"
                                    else -> "${ageSeconds / 86400} روز"
                                }
                                val freshness = info.optString("freshness_status", "unknown")
                                val freshnessLabel = when (freshness) {
                                    "recent" -> "سن داده در محدوده بررسی: $ageText"
                                    "old" -> "هشدار: داده قدیمی‌تر از آستانه بررسی • $ageText"
                                    "demo" -> "داده آزمایشی • سن آن معیار زنده بودن نیست"
                                    else -> "سن داده: $ageText"
                                }
                                Text(freshnessLabel,
                                    color = if (freshness == "old") Warning else TextMuted,
                                    fontSize = 10.sp, fontWeight = if (freshness == "old") FontWeight.Bold else FontWeight.Normal)
                                Text(info.optString("freshness_note"), color = Warning, fontSize = 10.sp)
                                Text(info.optString("data_note"), color = Warning, fontSize = 10.sp)
                            }
                            if (selected == "XAUUSD") {
                                goldReference?.let { reference ->
                                    Text("مرجع مستقل اسپات طلا: ${"%.2f".format(java.util.Locale.US, reference.optDouble("price"))} ${reference.optString("quote_currency", "USD")} / اونس تروا",
                                        color = TextMain, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                    Text("Goldprice.dev • تأخیر اعلام‌شده: ${reference.optInt("delayed_minutes", 15)} دقیقه • زمان محاسبه UTC: ${reference.optString("computed_at").take(19).replace("T", " ")}",
                                        color = TextMuted, fontSize = 10.sp)
                                    Text("قیمت مرجع مستقل و غیرقابل‌استفاده برای محاسبه سیگنال؛ منبع نمودار/سیگنال ORBIT همچنان جداست. مشاهده منبع Goldprice.dev",
                                        modifier = Modifier.clickable { uriHandler.openUri("https://goldprice.dev") },
                                        color = Mint, fontSize = 10.sp)
                                    if (reference.optBoolean("is_stale", false)) {
                                        Text("هشدار: منبع مرجع این قیمت را قدیمی علامت‌گذاری کرده است.", color = Warning, fontSize = 10.sp)
                                    }
                                }
                            }
                            if (chartProvider == "tradingview") {
                                TradingViewChart(
                                    symbol = tradingViewSymbol(selected),
                                    interval = tradingViewInterval(chartTimeframe)
                                )
                                Text("منبع نمودار: TradingView • ممکن است قیمت و زمان به‌روزرسانی با منبع موتور سیگنال متفاوت باشد.",
                                    color = Warning, fontSize = 10.sp)
                                Text("برای اندیکاتورها، زوم و جابه‌جایی، از ابزارهای خود نمودار استفاده کن. رابط خود TradingView فعلاً انگلیسی است و داده برخی بازارها ممکن است با تأخیر باشد.",
                                    color = TextMuted, fontSize = 10.sp)
                            } else {
                            if (chartCandles.isNotEmpty()) {
                                val liveChartStructure = remember(chartCandles) { detectChartStructure(chartCandles) }
                                CandleChart(
                                    candles = chartCandles,
                                    levels = (chartLevels + liveChartStructure.levels).distinct(),
                                    signal = signal,
                                    interactionMode = chartInteractionMode,
                                    selectedCandleIndex = selectedCandleIndex,
                                    onAddLevel = { level -> chartLevels = chartLevels + level },
                                    onSelectCandle = { index -> selectedCandleIndex = index },
                                    trendLines = liveChartStructure.trendLines,
                                    liquidityLevels = liveChartStructure.liquidityPrices,
                                    zones = liveChartStructure.fairValueGapZones + liveChartStructure.supplyDemandZones,
                                    supportLevel = liveChartStructure.support,
                                    resistanceLevel = liveChartStructure.resistance,
                                    structureMarkers = liveChartStructure.structureMarkers,
                                     fibonacciLevels = liveChartStructure.fibonacciLevels,
                                     currentPrice = marketDataInfo?.optDouble("last_price", Double.NaN)?.takeIf { it.isFinite() && it > 0.0 }
                                )
                                MultiTimeframeAlignmentPanel(if (trendLoadedSymbol == selected) trendData else null)
                                signal?.let { analysis ->
                                    Text("نقشه تحلیل روی نمودار", color = Mint, fontWeight = FontWeight.Bold)
                                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        Text("● ورود ${analysis.optDouble("entry")}", color = orbitThemeColor(Color(0xFF2563EB)), fontSize = 10.sp)
                                        if (!analysis.isNull("stop_loss")) Text("● حد ضرر ${analysis.optDouble("stop_loss")}", color = orbitThemeColor(Color(0xFFD9485F)), fontSize = 10.sp)
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        if (!analysis.isNull("take_profit_1")) Text("● هدف ۱ ${analysis.optDouble("take_profit_1")}", color = orbitThemeColor(Color(0xFF16845B)), fontSize = 10.sp)
                                        if (!analysis.isNull("take_profit_2")) Text("● هدف ۲ ${analysis.optDouble("take_profit_2")}", color = orbitThemeColor(Color(0xFF0D9488)), fontSize = 10.sp)
                                        if (!analysis.isNull("take_profit_3")) Text("● هدف ۳ ${analysis.optDouble("take_profit_3")}", color = orbitThemeColor(Color(0xFF0A7F78)), fontSize = 10.sp)
                                    }
                                    Text("خطوط ورود، حد ضرر و اهداف از خروجی موتور سیگنال رسم شده‌اند؛ خطوط زرد، سطوحی هستند که دستی اضافه کرده‌ای.",
                                        color = TextMuted, fontSize = 10.sp)
                                }
                                val inspectedCandle = selectedCandleIndex?.let { chartCandles.getOrNull(it) }
                                inspectedCandle?.let { candle ->
                                    val candleOpen = candle.optDouble("open")
                                    val candleClose = candle.optDouble("close")
                                    val candleUp = candleClose >= candleOpen
                                    val candleAccent = if (candleUp) orbitThemeColor(Color(0xFF32D6B0)) else orbitThemeColor(Color(0xFFFF7185))
                                    Card(
                                        modifier = Modifier.fillMaxWidth(),
                                        colors = CardDefaults.cardColors(containerColor = orbitThemeColor(Color(0xFF1B395D))),
                                        shape = RoundedCornerShape(16.dp),
                                        border = androidx.compose.foundation.BorderStroke(1.dp, candleAccent.copy(alpha = 0.35f))
                                    ) {
                                        Column(
                                            Modifier.fillMaxWidth().padding(12.dp),
                                            verticalArrangement = Arrangement.spacedBy(10.dp)
                                        ) {
                                            Row(
                                                Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                                    Text("اطلاعات کندل انتخاب‌شده", color = TextMain,
                                                        fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                                    Text(candle.optString("timestamp"), color = TextMuted, fontSize = 9.sp)
                                                }
                                                Box(
                                                    Modifier.clip(RoundedCornerShape(20.dp))
                                                        .background(candleAccent.copy(alpha = 0.14f))
                                                        .padding(horizontal = 10.dp, vertical = 5.dp)
                                                ) {
                                                    Text(if (candleUp) "صعودی" else "نزولی",
                                                        color = candleAccent, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                                }
                                            }
                                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                                                listOf(
                                                    "باز" to candleOpen,
                                                    "بیشینه" to candle.optDouble("high"),
                                                    "کمینه" to candle.optDouble("low"),
                                                    "بسته" to candleClose
                                                ).forEach { (label, value) ->
                                                    Column(
                                                        Modifier.weight(1f).clip(RoundedCornerShape(10.dp))
                                                            .background(orbitThemeColor(Color(0xFF173353))).padding(horizontal = 7.dp, vertical = 9.dp),
                                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                                    ) {
                                                        Text(label, color = TextMuted, fontSize = 9.sp)
                                                        Text(String.format(java.util.Locale.US, "%.2f", value),
                                                            color = if (label == "بسته") candleAccent else TextMain,
                                                            fontSize = 10.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                                Text(
                                    if (chartInteractionMode == "draw") "برای رسم حمایت یا مقاومت روی نمودار لمس کن."
                                    else "برای بررسی قیمت‌های باز، بیشینه، کمینه و بسته‌شدن، یک کندل را لمس کن.",
                                    color = TextMuted, fontSize = 11.sp
                                )
                                if (chartLevels.isNotEmpty()) {
                                    chartLevels.forEachIndexed { index, level ->
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                            Text("سطح ${index + 1}: ${"%.2f".format(java.util.Locale.US, level)}",
                                                color = Warning, fontSize = 11.sp)
                                            TextButton(onClick = { chartLevels = chartLevels.filterIndexed { i, _ -> i != index } }) {
                                                Text("حذف")
                                            }
                                        }
                                    }
                                    TextButton(onClick = { chartLevels = emptyList() }) { Text("پاک‌کردن همه خطوط") }
                                }
                            } else {
                                Text("نمودار هنوز داده‌ای دریافت نکرده است.", color = Warning)
                            }
                            }
                        }
                    }
                }
                item {
                    Button(onClick = { refreshSignal() }, modifier = Modifier.fillMaxWidth()) {
                        Text("تحلیل بازار")
                    }
                }
                }
                }
                if (selectedTab == "technical") {
                    item {
                        Column(
                            Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Card(
                                colors = CardDefaults.cardColors(containerColor = orbitThemeColor(Color(0xFF0D1D34))),
                                shape = RoundedCornerShape(22.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    Modifier.fillMaxWidth().padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    Text("ORBIT • TECHNICAL", color = AccentCyan, fontSize = 10.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 1.3.sp)
                                    Text("تحلیل تکنیکال", color = activeOrbitPalette.text, fontSize = 22.sp, fontWeight = FontWeight.Black)
                                    Text("نمودار، ساختار بازار و سطوح ورود و خروج؛ بدون اجرای معامله.", color = TextMuted, fontSize = 11.sp)
                                    Row(
                                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                        horizontalArrangement = Arrangement.spacedBy(7.dp)
                                    ) {
                                        defaultWatchlistSymbols.forEach { symbol ->
                                            val displayName = watchlistDisplayNames[symbol] ?: symbol
                                            FilterChip(
                                                selected = selected.equals(symbol, true),
                                                onClick = {
                                                    if (!selected.equals(symbol, true)) {
                                                        selected = symbol
                                                        selectedCandleIndex = null
                                                        chartLevels = emptyList()
                                                        chartTrendLines = emptyList()
                                                        pendingTrendPoint = null
                                                        refreshSignal()
                                                    }
                                                },
                                                label = { Text("$displayName ($symbol)", fontSize = 10.sp, maxLines = 1) }
                                            )
                                        }
                                    }
                                    Row(
                                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        listOf("1m", "5m", "15m", "1h", "4h", "1d").forEach { frame ->
                                            FilterChip(
                                                selected = chartTimeframe == frame,
                                                onClick = {
                                                    if (chartTimeframe != frame) {
                                                        chartTimeframe = frame
                                                        selectedCandleIndex = null
                                                        chartLevels = emptyList()
                                                        chartTrendLines = emptyList()
                                                        pendingTrendPoint = null
                                                        refreshSignal()
                                                    }
                                                },
                                                label = { Text(frame, fontWeight = FontWeight.Bold) }
                                            )
                                        }
                                    }
                                    Row(
                                        Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text("وضعیت داده", color = TextMuted, fontSize = 10.sp)
                                        Text(
                                            if (chartCandles.isNotEmpty()) "${chartCandles.size} کندل • ${chartTimeframe.uppercase()}" else chartStatus,
                                            color = if (chartCandles.isNotEmpty()) Mint else Warning,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                    Button(
                                        onClick = { refreshSignal() },
                                        modifier = Modifier.fillMaxWidth(),
                                        enabled = !signalBusy
                                    ) {
                                        if (signalBusy) {
                                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                                            Spacer(Modifier.width(8.dp))
                                        }
                                        Text(if (signalBusy) "در حال دریافت داده و تحلیل…" else "به‌روزرسانی نمودار و تحلیل")
                                    }
                                }
                            }

                            Card(
                                colors = CardDefaults.cardColors(containerColor = Panel),
                                shape = RoundedCornerShape(20.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(Modifier.fillMaxWidth().padding(13.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Row(
                                        Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text("${selected} • ${chartTimeframe.uppercase()}", color = activeOrbitPalette.text, fontWeight = FontWeight.ExtraBold, fontSize = 15.sp)
                                        Text(chartStatus, color = TextMuted, fontSize = 9.sp, maxLines = 2)
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                                        FilterChip(selected = chartProvider == "orbit", onClick = { chartProvider = "orbit" }, label = { Text("نمودار داخلی") })
                                        FilterChip(selected = chartProvider == "tradingview", onClick = { chartProvider = "tradingview" }, label = { Text("TradingView") })
                                    }
                                    if (chartProvider == "tradingview") {
                                        TradingViewChart(symbol = tradingViewSymbol(selected), interval = tradingViewInterval(chartTimeframe))
                                        Text("برای بارگذاری نمودار آنلاین، اینترنت لازم است.", color = TextMuted, fontSize = 10.sp)
                                    } else if (chartCandles.isEmpty()) {
                                        Column(
                                            Modifier.fillMaxWidth().padding(vertical = 22.dp),
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            verticalArrangement = Arrangement.spacedBy(9.dp)
                                        ) {
                                            if (signalBusy) CircularProgressIndicator(color = AccentCyan)
                                            Text(
                                                if (chartStatus.isBlank()) "در انتظار دریافت کندل‌ها…" else chartStatus,
                                                color = Warning,
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.Bold
                                            )
                                            Text("اگر داده دریافت نشد، دکمهٔ به‌روزرسانی را بزن.", color = TextMuted, fontSize = 10.sp)
                                            Button(onClick = { refreshSignal() }, enabled = !signalBusy) { Text("تلاش مجدد") }
                                        }
                                    } else {
                                        val technicalStructure = remember(chartCandles) { detectChartStructure(chartCandles) }
                                        Row(
                                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            FilterChip(selected = chartInteractionMode == "inspect", onClick = { chartInteractionMode = "inspect"; pendingTrendPoint = null }, label = { Text("بررسی کندل") })
                                            FilterChip(selected = chartInteractionMode == "draw", onClick = { chartInteractionMode = "draw"; pendingTrendPoint = null }, label = { Text("خط افقی") })
                                            FilterChip(selected = chartInteractionMode == "trendline", onClick = { chartInteractionMode = "trendline"; pendingTrendPoint = null; pendingChannelLine = null }, label = { Text("خط روند") })
                                             FilterChip(selected = chartInteractionMode == "supportline", onClick = { chartInteractionMode = "supportline"; pendingTrendPoint = null; pendingChannelLine = null }, label = { Text("حمایت مورب") })
                                             FilterChip(selected = chartInteractionMode == "resistline", onClick = { chartInteractionMode = "resistline"; pendingTrendPoint = null; pendingChannelLine = null }, label = { Text("مقاومت مورب") })
                                             FilterChip(selected = chartInteractionMode == "channel", onClick = { chartInteractionMode = "channel"; pendingTrendPoint = null; pendingChannelLine = null }, label = { Text("کانال قیمت") })
                                        }
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            OutlinedButton(
                                                onClick = {
                                                    if (chartInteractionMode == "draw" && chartLevels.isNotEmpty()) chartLevels = chartLevels.dropLast(1)
                                                    else if (chartTrendLines.isNotEmpty()) chartTrendLines = chartTrendLines.dropLast(1)
                                                },
                                                modifier = Modifier.weight(1f)
                                            ) { Text("حذف آخرین رسم", fontSize = 10.sp) }
                                            OutlinedButton(
                                                onClick = {
                                                    chartLevels = emptyList()
                                                    chartTrendLines = emptyList()
                                                    pendingTrendPoint = null
                                                },
                                                modifier = Modifier.weight(1f)
                                            ) { Text("پاک‌کردن رسم‌ها", fontSize = 10.sp) }
                                        }
                                        CandleChart(
                                            candles = chartCandles,
                                            levels = if (showChartLevels) (chartLevels + technicalStructure.levels).distinct() else emptyList(),
                                            signal = signal,
                                            interactionMode = chartInteractionMode,
                                            selectedCandleIndex = selectedCandleIndex,
                                            onAddLevel = { chartLevels = chartLevels + it },
                                            onSelectCandle = { selectedCandleIndex = it },
                                            trendLines = chartTrendLines +
                                                (if (showChartPatterns) technicalStructure.trendLines else emptyList()),
                                            liquidityLevels = if (showChartLiquidity) technicalStructure.liquidityPrices else emptyList(),
                                            zones = (if (showChartFvg) technicalStructure.fairValueGapZones else emptyList()) +
                                                (if (showChartSupplyDemand) technicalStructure.supplyDemandZones else emptyList()),
                                            supportLevel = if (showChartSupportResistance) technicalStructure.support else null,
                                            resistanceLevel = if (showChartSupportResistance) technicalStructure.resistance else null,
                                            structureMarkers = technicalStructure.structureMarkers.filter { marker ->
                                                val pattern = marker.label.startsWith("PATTERN") || marker.label.startsWith("BREAK") || marker.label.startsWith("FLAG")
                                                if (pattern) showChartPatterns else showChartStructure
                                            },
                                            fibonacciLevels = if (showChartFibonacci) technicalStructure.fibonacciLevels else emptyList(),
                                            showIchimoku = showChartIchimoku,
                                            emaPeriods = listOfNotNull(20.takeIf { showChartEma20 }, 50.takeIf { showChartEma50 }, 200.takeIf { showChartEma200 }),
                                            onAddTrendPoint = { index, price ->
                                                when (chartInteractionMode) {
                                                    "channel" -> {
                                                        val first = pendingTrendPoint
                                                        val base = pendingChannelLine
                                                        if (base == null) {
                                                            if (first == null) pendingTrendPoint = index to price
                                                            else { pendingChannelLine = ChartTrendLine(first.first, first.second, index, price, "channel"); pendingTrendPoint = null }
                                                        } else {
                                                            val span = (base.endIndex - base.startIndex).toDouble()
                                                            val fraction = if (kotlin.math.abs(span) < 0.0001) 0.5 else ((index - base.startIndex) / span).coerceIn(0.0, 1.0)
                                                            val baseAtTap = base.startPrice + (base.endPrice - base.startPrice) * fraction
                                                            val offset = price - baseAtTap
                                                            val parallel = base.copy(startPrice = base.startPrice + offset, endPrice = base.endPrice + offset, style = "channel")
                                                            chartTrendLines = chartTrendLines + base + parallel
                                                            pendingChannelLine = null; pendingTrendPoint = null
                                                        }
                                                    }
                                                    else -> {
                                                        val first = pendingTrendPoint
                                                        if (first == null) pendingTrendPoint = index to price
                                                        else {
                                                            val style = when (chartInteractionMode) { "supportline" -> "support"; "resistline" -> "resistance"; else -> "trend" }
                                                            chartTrendLines = chartTrendLines + ChartTrendLine(first.first, first.second, index, price, style)
                                                            pendingTrendPoint = null
                                                        }
                                                    }
                                                }
                                            },
                                            onChartTap = { chartFullscreen = true },
                                            currentPrice = marketDataInfo?.optDouble("last_price", Double.NaN)?.takeIf { it.isFinite() && it > 0.0 }
                                        )
                                        selectedCandleIndex?.let { index ->
                                            chartCandles.getOrNull(index)?.let { candle ->
                                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                                    listOf("باز" to "open", "بیشینه" to "high", "کمینه" to "low", "بسته" to "close").forEach { (label, key) ->
                                                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                                            Text(label, color = TextMuted, fontSize = 9.sp)
                                                            Text(
                                                                "%.5f".format(java.util.Locale.US, candle.optDouble(key)),
                                                                color = activeOrbitPalette.text,
                                                                fontSize = 10.sp,
                                                                fontWeight = FontWeight.Bold
                                                            )
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                        Text(
                                            when (chartInteractionMode) {
                                                "draw" -> "برای افزودن خط افقی، روی نمودار لمس کن."
                                                "trendline" -> if (pendingTrendPoint == null) "برای رسم خط روند، نقطهٔ اول را انتخاب کن." else "نقطهٔ اول ثبت شد؛ نقطهٔ دوم را انتخاب کن."
                                                else -> "برای دیدن OHLC، یک کندل را لمس کن."
                                            },
                                            color = TextMuted,
                                            fontSize = 10.sp
                                        )
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                            TextButton(onClick = { chartLevels = emptyList(); chartTrendLines = emptyList(); pendingTrendPoint = null }) {
                                                Text("پاک‌کردن ترسیم‌ها", color = Warning, fontSize = 10.sp)
                                            }
                                            Text("${chartCandles.size} کندل بارگذاری‌شده", color = Mint, fontSize = 10.sp)
                                        }
                                        HorizontalDivider(color = BorderBlue)
                                        Text("لایه‌های تحلیل روی نمودار", color = AccentCyan, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                        val layerRows = listOf(
                                            "FVG" to showChartFvg,
                                            "عرضه و تقاضا" to showChartSupplyDemand,
                                            "نقدینگی" to showChartLiquidity,
                                            "حمایت/مقاومت" to showChartSupportResistance,
                                            "BOS / CHOCH" to showChartStructure,
                                            "فیبوناچی" to showChartFibonacci,
                                            "خط روند" to showChartTrendLines,
                                            "الگوها" to showChartPatterns,
                                            "سطوح" to showChartLevels,
                                            "ایچیموکو" to showChartIchimoku,
                                            "EMA 20" to showChartEma20,
                                            "EMA 50" to showChartEma50,
                                            "EMA 200" to showChartEma200
                                        )
                                        layerRows.chunked(3).forEach { row ->
                                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                                row.forEach { (label, checked) ->
                                                    Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                                                        Checkbox(
                                                            checked = checked,
                                                            onCheckedChange = { value ->
                                                                when (label) {
                                                                    "FVG" -> showChartFvg = value
                                                                    "عرضه و تقاضا" -> showChartSupplyDemand = value
                                                                    "نقدینگی" -> showChartLiquidity = value
                                                                    "حمایت/مقاومت" -> showChartSupportResistance = value
                                                                    "BOS / CHOCH" -> showChartStructure = value
                                                                    "فیبوناچی" -> showChartFibonacci = value
                                                                    "خط روند" -> showChartTrendLines = value
                                                                    "الگوها" -> showChartPatterns = value
                                                                    "سطوح" -> showChartLevels = value
                                                                    "ایچیموکو" -> showChartIchimoku = value
                                                                    "EMA 20" -> showChartEma20 = value
                                                                    "EMA 50" -> showChartEma50 = value
                                                                    "EMA 200" -> showChartEma200 = value
                                                                }
                                                            }
                                                        )
                                                        Text(label, color = TextMain, fontSize = 9.sp)
                                                    }
                                                }
                                                repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                                            }
                                        }
                                        MultiTimeframeAlignmentPanel(if (trendLoadedSymbol == selected) trendData else null)
                                        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                            Text("تشخیص ساختار بازار", color = AccentCyan, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                            if (technicalStructure.labels.isEmpty()) {
                                                Text("در داده‌های فعلی ساختار یا الگوی تأییدشده‌ای پیدا نشد.", color = TextMuted, fontSize = 10.sp)
                                            } else {
                                                technicalStructure.labels.forEach { Text("• $it", color = TextMain, fontSize = 10.sp, lineHeight = 15.sp) }
                                            }
                                            technicalStructure.liquidityZones.forEach { Text("• $it", color = Warning, fontSize = 10.sp, lineHeight = 15.sp) }
                                        }
                                    }
                                }
                            }

                            val structureSummary = remember(chartCandles) { detectChartStructure(chartCandles) }
                            Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
                                Column(Modifier.fillMaxWidth().padding(15.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                                    Text("سطوح کلیدی بازار", color = AccentCyan, fontSize = 14.sp, fontWeight = FontWeight.ExtraBold)
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Column(Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).background(orbitThemeColor(Color(0xFF123C35))).padding(11.dp)) {
                                            Text("حمایت", color = Mint, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                            Text(structureSummary.support?.let { "%.5f".format(java.util.Locale.US, it) } ?: "—", color = activeOrbitPalette.text, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                                        }
                                        Column(Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).background(orbitThemeColor(Color(0xFF482632))).padding(11.dp)) {
                                            Text("مقاومت", color = orbitThemeColor(Color(0xFFFF8290)), fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                            Text(structureSummary.resistance?.let { "%.5f".format(java.util.Locale.US, it) } ?: "—", color = activeOrbitPalette.text, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                    Text("سطوح فقط وقتی نمایش داده می‌شوند که از کندل‌های دریافتی قابل محاسبه باشند.", color = TextMuted, fontSize = 9.sp)
                                }
                            }

                            signal?.let { s ->
                                val action = s.optString("action").lowercase()
                                val actionColor = when (action) {
                                    "buy" -> Mint
                                    "sell" -> orbitThemeColor(Color(0xFFFF7185))
                                    else -> Warning
                                }
                                Card(colors = CardDefaults.cardColors(containerColor = orbitThemeColor(Color(0xFF10243D))), shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
                                    Column(Modifier.fillMaxWidth().padding(15.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                            Text("نتیجهٔ موتور تحلیل", color = activeOrbitPalette.text, fontSize = 15.sp, fontWeight = FontWeight.ExtraBold)
                                            Text(
                                                when (action) { "buy" -> "خرید"; "sell" -> "فروش"; else -> "بدون ورود" },
                                                color = actionColor,
                                                fontSize = 14.sp,
                                                fontWeight = FontWeight.Black
                                            )
                                        }
                                        Text("${s.optString("symbol", selected)} • ${s.optString("timeframe", chartTimeframe).uppercase()}", color = TextMuted, fontSize = 10.sp)
                                        val signalSymbol = s.optString("symbol", selected).uppercase()
                                        val signalDecimals = when (signalSymbol) {
                                            "NAS100", "NASDAQ100", "US100", "USTEC", "US30", "DJI30", "DJ30", "DOW30", "WALLSTREET30" -> 0
                                            "XAUUSD", "GOLD" -> 1
                                            "EURUSD", "GBPUSD", "USDJPY" -> 5
                                            else -> 2
                                        }
                                        @Composable
                                        fun priceLevel(label: String, key: String) {
                                            val value = s.optDouble(key, Double.NaN)
                                            Column(
                                                Modifier.weight(1f).clip(RoundedCornerShape(11.dp))
                                                    .background(orbitThemeColor(Color(0xFF183653))).padding(horizontal = 8.dp, vertical = 9.dp),
                                                horizontalAlignment = Alignment.CenterHorizontally,
                                                verticalArrangement = Arrangement.spacedBy(5.dp)
                                            ) {
                                                Text(label, color = TextMuted, fontSize = 9.sp, maxLines = 1)
                                                Text(
                                                    if (value.isFinite() && value > 0)
                                                        String.format(java.util.Locale.US, "%.${signalDecimals}f", value) else "—",
                                                    color = activeOrbitPalette.text, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1
                                                )
                                            }
                                        }
                                        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                                                priceLevel("ورود", "entry")
                                                priceLevel("حد ضرر", "stop_loss")
                                            }
                                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                                                priceLevel("هدف ۱", "take_profit_1")
                                                priceLevel("هدف ۲", "take_profit_2")
                                                priceLevel("هدف ۳", "take_profit_3")
                                            }
                                        }
                                        val reasons = s.optJSONArray("reasons")
                                        if (reasons != null && reasons.length() > 0) {
                                            HorizontalDivider(color = BorderBlue)
                                            Text("دلایل تحلیل", color = AccentCyan, fontWeight = FontWeight.Bold, fontSize = 11.sp)
                                            for (i in 0 until reasons.length()) Text("• ${reasons.optString(i)}", color = TextMain, fontSize = 10.sp, lineHeight = 15.sp)
                                            val summaryLabel = when (action) { "buy" -> "جمع‌بندی: صعودی ↑"; "sell" -> "جمع‌بندی: نزولی ↓"; else -> "جمع‌بندی: خنثی / بدون ورود" }
                                            val summaryColor = when (action) { "buy" -> Mint; "sell" -> orbitThemeColor(Color(0xFFFF7185)); else -> Warning }
                                            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(orbitThemeColor(Color(0xFF183653))).padding(10.dp),
                                                horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                                Text(summaryLabel, color = summaryColor, fontWeight = FontWeight.ExtraBold, fontSize = 12.sp)
                                                Text("بر اساس خروجی موتور تحلیل", color = TextMuted, fontSize = 9.sp)
                                            }
                                        }
                                    }
                                }
                            } ?: run {
                                Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(16.dp)) {
                                    Text("هنوز نتیجهٔ تحلیل دریافت نشده است. نمودار می‌تواند مستقل از سیگنال بارگذاری شود.", modifier = Modifier.padding(14.dp), color = TextMuted, fontSize = 11.sp)
                                }
                            }

                            Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
                                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                                    Text("نقدینگی چندتایم‌فریمی", color = AccentCyan, fontSize = 13.sp, fontWeight = FontWeight.ExtraBold)
                                    if (liquidityBusy) {
                                        Text("در حال محاسبهٔ نواحی نقدینگی…", color = TextMuted, fontSize = 10.sp)
                                    } else {
                                        listOf("1m", "5m", "15m", "1h", "4h", "1d").forEach { frame ->
                                            val zones = liquidityByTimeframe[frame].orEmpty()
                                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                                Text(frame.uppercase(), color = Mint, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                                Text(if (zones.isEmpty()) "داده/ناحیهٔ معتبر موجود نیست" else zones.joinToString(" • "), color = TextMain, fontSize = 9.sp)
                                            }
                                        }
                                    }
                                }
                            }

                            Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
                                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                                    Text("توضیح هوشمند تحلیل", color = AccentCyan, fontSize = 13.sp, fontWeight = FontWeight.ExtraBold)
                                    when {
                                        !aiExplanation.isNullOrBlank() -> Text(aiExplanation!!, color = TextMain, fontSize = 11.sp, lineHeight = 18.sp)
                                        aiExplanationStatus.isNotBlank() -> Text(aiExplanationStatus, color = TextMuted, fontSize = 10.sp)
                                        else -> Text("توضیح پس از دریافت نتیجهٔ تحلیل نمایش داده می‌شود.", color = TextMuted, fontSize = 10.sp)
                                    }
                                }
                            }
                        }
                    }
                }
                if (selectedTab == "signals" && false) {
                item {
                    signal?.let { s ->
                        val action = s.optString("action").lowercase()
                        val actionColor = when (action) {
                            "buy" -> orbitThemeColor(Color(0xFF28D7A2))
                            "sell" -> orbitThemeColor(Color(0xFFFF7185))
                            else -> Warning
                        }
                        val score = s.optInt("score").coerceIn(0, 100)
                        val entryPrice = s.optDouble("entry", Double.NaN)
                        val stopPrice = s.optDouble("stop_loss", Double.NaN)
                        val targetPrice = s.optDouble("take_profit_1", Double.NaN)
                        val riskReward = if (
                            entryPrice.isFinite() && stopPrice.isFinite() && targetPrice.isFinite() &&
                            entryPrice > 0.0 && stopPrice > 0.0 && targetPrice > 0.0 &&
                            kotlin.math.abs(entryPrice - stopPrice) > 0.0 &&
                            ((action == "buy" && stopPrice < entryPrice && targetPrice > entryPrice) ||
                             (action == "sell" && stopPrice > entryPrice && targetPrice < entryPrice))
                        ) kotlin.math.abs(targetPrice - entryPrice) / kotlin.math.abs(entryPrice - stopPrice)
                        else Double.NaN
                        Card(
                            colors = CardDefaults.cardColors(containerColor = Color.Transparent),
                            shape = RoundedCornerShape(23.dp),
                            elevation = CardDefaults.cardElevation(defaultElevation = 6.dp)
                        ) {
                            Box(
                                Modifier.fillMaxWidth().background(
                                    Brush.linearGradient(
                                        listOf(orbitThemeColor(Color(0xFF1C4775)), orbitThemeColor(Color(0xFF193C64)), orbitThemeColor(Color(0xFF173355)))
                                    )
                                ).padding(17.dp)
                            ) {
                                Column(verticalArrangement = Arrangement.spacedBy(13.dp)) {
                                    Row(
                                        Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                            Text("ORBIT SIGNAL", color = AccentCyan, fontSize = 9.sp,
                                                fontWeight = FontWeight.ExtraBold, letterSpacing = 1.4.sp)
                                            Text("سیگنال و جمع‌بندی بازار", color = activeOrbitPalette.text,
                                                fontSize = 19.sp, fontWeight = FontWeight.ExtraBold)
                                            Text("تحلیل نماد بر اساس داده‌های دریافتی", color = orbitThemeColor(Color(0xFFD0E4F7)), fontSize = 10.sp)
                                            Text("${s.optString("symbol")}  •  ${s.optString("timeframe").uppercase()}",
                                                color = orbitThemeColor(Color(0xFFB8D7F5)), fontSize = 11.sp)
                                        }
                                        Surface(
                                            color = actionColor.copy(alpha = 0.15f),
                                            shape = RoundedCornerShape(13.dp)
                                        ) {
                                            Text(
                                                when (action) {
                                                    "buy" -> "خرید"
                                                    "sell" -> "فروش"
                                                    else -> "انتظار"
                                                },
                                                modifier = Modifier.padding(horizontal = 15.dp, vertical = 10.dp),
                                                color = actionColor, fontSize = 15.sp, fontWeight = FontWeight.Black
                                            )
                                        }
                                    }
                                    Column(
                                        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                                            .background(orbitThemeColor(Color(0xFF08172B))).padding(12.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically) {
                                            Text("قدرت سیگنال", color = TextMuted, fontSize = 11.sp)
                                            Text("$score / 100", color = activeOrbitPalette.text, fontSize = 14.sp,
                                                fontWeight = FontWeight.Bold)
                                        }
                                        LinearProgressIndicator(
                                            progress = score / 100f,
                                            modifier = Modifier.fillMaxWidth().height(6.dp)
                                                .clip(RoundedCornerShape(8.dp)),
                                            color = actionColor,
                                            trackColor = orbitThemeColor(Color(0xFF426487))
                                        )
                                        Text("این امتیاز احتمال موفقیت معامله نیست.", color = TextMuted, fontSize = 9.sp)
                                    }
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        @Composable
                                        fun SignalValue(label: String, value: String, modifier: Modifier = Modifier) {
                                            Column(
                                                modifier.clip(RoundedCornerShape(12.dp))
                                                    .background(orbitThemeColor(Color(0xFF31577E))).padding(11.dp),
                                                verticalArrangement = Arrangement.spacedBy(5.dp)
                                            ) {
                                                Text(label, color = TextMuted, fontSize = 9.sp)
                                                Text(value, color = activeOrbitPalette.text, fontSize = 12.sp,
                                                    fontWeight = FontWeight.Bold, maxLines = 1)
                                            }
                                        }
                                        SignalValue("قیمت ورود", formatOrbitPrice(s.optString("symbol", selected), if (s.isNull("entry")) null else s.optString("entry")), Modifier.weight(1f))
                                        SignalValue("حد ضرر", formatOrbitPrice(s.optString("symbol", selected), if (s.isNull("stop_loss")) null else s.optString("stop_loss")), Modifier.weight(1f))
                                        SignalValue("هدف ۱", formatOrbitPrice(s.optString("symbol", selected), if (s.isNull("take_profit_1")) null else s.optString("take_profit_1")), Modifier.weight(1f))
                                    }
                                    if (!s.isNull("take_profit_2")) {
                                        Row(
                                            Modifier.fillMaxWidth().clip(RoundedCornerShape(11.dp))
                                                .background(orbitThemeColor(Color(0xFF31577E))).padding(horizontal = 12.dp, vertical = 10.dp),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text("هدف قیمتی دوم", color = TextMuted, fontSize = 10.sp)
                                            Text(formatOrbitPrice(s.optString("symbol", selected), s.optString("take_profit_2")), color = activeOrbitPalette.text, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                    if (!s.isNull("take_profit_3")) {
                                        Row(
                                            Modifier.fillMaxWidth().clip(RoundedCornerShape(11.dp))
                                                .background(orbitThemeColor(Color(0xFF234C55))).padding(horizontal = 12.dp, vertical = 10.dp),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text("هدف قیمتی سوم", color = TextMuted, fontSize = 10.sp)
                                            Text(formatOrbitPrice(s.optString("symbol", selected), s.optString("take_profit_3")), color = activeOrbitPalette.text, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                    if (riskReward.isFinite() && riskReward > 0.0) {
                                        Row(
                                            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                                                .background(orbitThemeColor(Color(0xFF123D4B)))
                                                .padding(horizontal = 12.dp, vertical = 11.dp),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                                Text("نسبت ریسک به بازده", color = orbitThemeColor(Color(0xFFB8D7E8)), fontSize = 10.sp)
                                                Text("بر اساس ورود، حد ضرر و هدف اول", color = orbitThemeColor(Color(0xFF86AFC5)), fontSize = 9.sp)
                                            }
                                            Text(
                                                "1 : ${"%.2f".format(java.util.Locale.US, riskReward)}",
                                                color = orbitThemeColor(Color(0xFF65E0C0)), fontSize = 17.sp,
                                                fontWeight = FontWeight.ExtraBold
                                            )
                                        }
                                    }
                                    val reasons = s.optJSONArray("reasons")
                                    if (reasons != null && reasons.length() > 0) {
                                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                            Text("چرا این سیگنال؟", color = AccentCyan, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                            for (i in 0 until reasons.length()) {
                                                Row(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.Top) {
                                                    Text("✓", color = Mint, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                                    Text(reasons.optString(i), color = TextMain, fontSize = 11.sp, lineHeight = 17.sp)
                                                }
                                            }
                                        }
                                    }
                                    Text(
                                        if (s.optBoolean("demo_data", true)) "داده آزمایشی است؛ قیمت زنده نیست"
                                        else "داده بازار • صرفاً جهت تحلیل و سیگنال",
                                        color = if (s.optBoolean("demo_data", true)) Warning else orbitThemeColor(Color(0xFF77DDBA)),
                                        fontSize = 10.sp, fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    }
                }
                item {
                    error?.let { Text("خطای اتصال: $it", color = orbitThemeColor(Color(0xFFD9485F))) }
                }
                item {
                    Text("نکته درباره داده‌ها", color = Mint, fontWeight = FontWeight.Bold)
                    Text("در حالت آزمایشی، قیمت‌ها ساختگی هستند. برای داده زنده باید منبع بازار در سرور تنظیم و در دسترس باشد. این برنامه فقط سیگنال می‌دهد.",
                        color = TextMuted, fontSize = 12.sp)
                }
                }

            }
            }
            if (chartFullscreen && chartCandles.isNotEmpty()) {
                val fullStructure = remember(chartCandles) { detectChartStructure(chartCandles) }
                androidx.compose.ui.window.Dialog(onDismissRequest = { chartFullscreen = false }, properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
                    Surface(Modifier.fillMaxWidth().fillMaxHeight(0.94f).padding(8.dp), shape = RoundedCornerShape(18.dp), color = orbitThemeColor(Color(0xFF071226))) {
                        Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Column {
                                    Text("${selected} • ${chartTimeframe.uppercase()}", color = activeOrbitPalette.text, fontWeight = FontWeight.Black, fontSize = 17.sp)
                                    Text("نمودار بزرگ • ${chartCandles.size} کندل", color = Mint, fontSize = 10.sp)
                                }
                                TextButton(onClick = { chartFullscreen = false }) { Text("بستن ✕", color = Warning) }
                            }
                            selectedCandleIndex?.let { index -> chartCandles.getOrNull(index)?.let { candle ->
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    listOf("باز" to "open", "سقف" to "high", "کف" to "low", "بسته" to "close").forEach { (label, key) ->
                                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                            Text(label, color = TextMuted, fontSize = 9.sp)
                                            Text("%.5f".format(java.util.Locale.US, candle.optDouble(key)), color = activeOrbitPalette.text, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                }
                            } }
                            CandleChart(
                                candles = chartCandles,
                                levels = if (showChartLevels) (chartLevels + fullStructure.levels).distinct() else emptyList(),
                                signal = signal, interactionMode = "inspect", selectedCandleIndex = selectedCandleIndex,
                                onAddLevel = {}, onSelectCandle = { selectedCandleIndex = it },
                                trendLines = chartTrendLines + (if (showChartPatterns) fullStructure.trendLines else emptyList()),
                                liquidityLevels = if (showChartLiquidity) fullStructure.liquidityPrices else emptyList(),
                                zones = (if (showChartFvg) fullStructure.fairValueGapZones else emptyList()) + (if (showChartSupplyDemand) fullStructure.supplyDemandZones else emptyList()),
                                supportLevel = if (showChartSupportResistance) fullStructure.support else null,
                                resistanceLevel = if (showChartSupportResistance) fullStructure.resistance else null,
                                structureMarkers = if (showChartStructure) fullStructure.structureMarkers else emptyList(),
                                fibonacciLevels = if (showChartFibonacci) fullStructure.fibonacciLevels else emptyList(),
                                showIchimoku = showChartIchimoku,
                                emaPeriods = listOfNotNull(20.takeIf { showChartEma20 }, 50.takeIf { showChartEma50 }, 200.takeIf { showChartEma200 }),
                                 currentPrice = marketDataInfo?.optDouble("last_price", Double.NaN)?.takeIf { it.isFinite() && it > 0.0 },
                                 chartHeight = 570.dp
                            )
                            Text("روی کندل بزن تا OHLC را ببینی؛ با دو انگشت زوم کن و با کشیدن نمودار جابه‌جا شو.", color = TextMuted, fontSize = 10.sp)
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                TextButton(onClick = { selectedCandleIndex = null }) { Text("پاک‌کردن انتخاب", color = TextMuted) }
                                TextButton(onClick = { chartFullscreen = false }) { Text("بازگشت به تحلیل", color = AccentCyan) }
                            }
                        }
                    }
                }
            }
            if (locked && pinHash != null) {
                androidx.compose.ui.window.Dialog(onDismissRequest = {}, properties = androidx.compose.ui.window.DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false, usePlatformDefaultWidth = false)) {
                    Card(Modifier.fillMaxWidth().padding(22.dp), colors = CardDefaults.cardColors(containerColor = orbitThemeColor(Color(0xFF0B1A30))), shape = RoundedCornerShape(26.dp)) {
                        Column(Modifier.fillMaxWidth().padding(22.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(13.dp)) {
                            Text("🔒", fontSize = 38.sp); Text("ORBIT قفل است", color = activeOrbitPalette.text, fontSize = 20.sp, fontWeight = FontWeight.ExtraBold)
                            Text("برای ادامه رمز ۶ رقمی را وارد کنید.", color = TextMuted, fontSize = 12.sp)
                            OutlinedTextField(value = unlockPin, onValueChange = { unlockPin = it.filter(Char::isDigit).take(6); lockError = "" }, label = { Text("رمز ورود") }, visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth())
                            Button(onClick = { if (verifyUnlockPin(unlockPin)) { locked = false; unlockPin = ""; lockError = "" } else { unlockPin = "" } }, modifier = Modifier.fillMaxWidth()) { Text("ورود با رمز") }
                            if (biometricEnabled) OutlinedButton(onClick = { promptBiometric() }, modifier = Modifier.fillMaxWidth()) { Text("ورود با اثر انگشت") }
                            if (lockError.isNotBlank()) Text(lockError, color = Warning, fontSize = 11.sp)
                        }
                    }
                }
            }
            Box(Modifier.fillMaxSize()) {
            NavigationBar(
                modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp).clip(RoundedCornerShape(18.dp)),
                windowInsets = WindowInsets(0),
                containerColor = orbitThemeColor(Color(0xFF071226)),
                contentColor = Mint,
                tonalElevation = 12.dp
            ) {
                val destinations = listOf(
                    "signals" to ("خانه" to "⌂"),
                    "markets" to ("بازارها" to "◫"),
                    "watchlist" to ("واچ‌لیست" to "☆"),
                    "technical" to ("تکنیکال" to "⌁"),
                    "more" to ("بیشتر" to "⋯")
                )
                val activeDestination = if (selectedTab in setOf("accounts", "settings", "security", "correlation", "golden_hours", "sentiment")) "more" else selectedTab
                destinations.forEach { (key, labelAndIcon) ->
                    NavigationBarItem(
                        selected = activeDestination == key,
                        onClick = {
                            selectedTab = key
                            if (key == "markets") refreshMarkets()
                        },
                        icon = { Text(labelAndIcon.second, fontSize = 19.sp, fontWeight = FontWeight.SemiBold) },
                        label = { Text(labelAndIcon.first, fontSize = 10.sp, fontWeight = if (activeDestination == key) FontWeight.Bold else FontWeight.Medium, maxLines = 1) },
                        alwaysShowLabel = true,
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = AccentCyan,
                            selectedTextColor = AccentCyan,
                            indicatorColor = orbitThemeColor(Color(0xFF1E4F7E)),
                            unselectedIconColor = TextMuted,
                            unselectedTextColor = TextMuted
                        )
                    )
                }
            }
            }
        }
        }
    }
}


@Composable
private fun MyfxbookCalendar() {
    var loading by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    var failureMessage by remember { mutableStateOf("ممکن است اینترنت یا دسترسی Myfxbook موقتاً قطع باشد.") }
    var reloadKey by remember { mutableIntStateOf(0) }
    var webView by remember { mutableStateOf<WebView?>(null) }
    var weekOffset by remember { mutableIntStateOf(0) }
    var selectedDate by remember { mutableStateOf(LocalDate.now()) }

    val weekStart = LocalDate.now()
        .with(TemporalAdjusters.previousOrSame(java.time.DayOfWeek.SATURDAY))
        .plusWeeks(weekOffset.toLong())
    val weekDates = (0..6).map { weekStart.plusDays(it.toLong()) }
    val weekdayNames = listOf("شنبه", "یکشنبه", "دوشنبه", "سه‌شنبه", "چهارشنبه", "پنجشنبه", "جمعه")
    val dateFormatter = DateTimeFormatter.ofPattern("MM/dd")
    val selectedDateLabel = JSONObject.quote(selectedDate.format(DateTimeFormatter.ofPattern("EEEE, MMM d, yyyy", java.util.Locale.ENGLISH)))
    val calendarDateFilterScript = """
        (function() {
            var target = $selectedDateLabel;
            window.__orbitCalendarTarget = target;
            function applyOrbitCalendarFilter() {
                var rows = Array.from(document.querySelectorAll("tr"));
                var started = false;
                var active = false;
                var found = false;
                rows.forEach(function(row) {
                    if (!row.hasAttribute("data-orbit-original-display")) {
                        row.setAttribute("data-orbit-original-display", row.style.display || "");
                    }
                    row.style.display = row.getAttribute("data-orbit-original-display") || "";
                    var text = (row.innerText || row.textContent || "").replace(/\\s+/g, " ").trim();
                    var match = text.match(/(Monday|Tuesday|Wednesday|Thursday|Friday|Saturday|Sunday),\\s+(January|February|March|April|May|June|July|August|September|October|November|December)\\s+\\d{1,2},\\s+\\d{4}/i);
                    if (match) {
                        started = true;
                        active = match[0].toLowerCase() === window.__orbitCalendarTarget.toLowerCase();
                        row.style.display = active ? (row.getAttribute("data-orbit-original-display") || "") : "none";
                        if (active) found = true;
                    } else if (started) {
                        row.style.display = active ? (row.getAttribute("data-orbit-original-display") || "") : "none";
                    }
                });
                if (!found) {
                    rows.forEach(function(row) {
                        row.style.display = row.getAttribute("data-orbit-original-display") || "";
                    });
                }
                return found ? "filtered" : "date-not-present";
            }
            if (window.__orbitCalendarObserver) {
                window.__orbitCalendarObserver.disconnect();
            }
            window.__orbitCalendarObserver = new MutationObserver(function() {
                applyOrbitCalendarFilter();
            });
            window.__orbitCalendarObserver.observe(document.documentElement, {
                childList: true,
                subtree: true
            });
            return applyOrbitCalendarFilter();
        })();
    """.trimIndent()

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Card(
            colors = CardDefaults.cardColors(containerColor = Panel),
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically) {
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text("تقویم اقتصادی جهانی", color = activeOrbitPalette.text, fontWeight = FontWeight.ExtraBold, fontSize = 17.sp)
                        Text("رویدادهای اقتصادی • منبع Myfxbook", color = orbitThemeColor(Color(0xFFB6CBE2)), fontSize = 10.sp)
                    }
                    TextButton(onClick = {
                        failed = false
                        failureMessage = "ممکن است اینترنت یا دسترسی Myfxbook موقتاً قطع باشد."
                        loading = true
                        webView?.reload()
                    }) { Text("↻ تازه‌سازی", color = Mint) }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = {
                        weekOffset--
                        selectedDate = selectedDate.minusWeeks(1)
                    }) { Text("‹ هفته قبل", color = Mint) }
                    Text("انتخاب روز خبرها", color = TextMain, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    TextButton(onClick = {
                        weekOffset++
                        selectedDate = selectedDate.plusWeeks(1)
                    }) { Text("هفته بعد ›", color = Mint) }
                }
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    weekDates.forEachIndexed { index, date ->
                        val isSelected = selectedDate == date
                        Surface(
                            onClick = { selectedDate = date },
                            modifier = Modifier.weight(1f),
                            color = if (isSelected) Mint else BlueSoft,
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Column(
                                Modifier.fillMaxWidth().padding(vertical = 9.dp, horizontal = 2.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(weekdayNames[index],
                                    color = if (isSelected) activeOrbitPalette.text else TextMain,
                                    fontSize = 8.sp, fontWeight = FontWeight.Bold,
                                    maxLines = 1)
                                Text(dateFormatter.format(date),
                                    color = if (isSelected) activeOrbitPalette.text else orbitThemeColor(Color(0xFFB6CBE2)),
                                    fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
                Text(
                    "روز انتخاب‌شده: ${weekdayNames[weekDates.indexOf(selectedDate).coerceIn(0, 6)]} • ${selectedDate.format(DateTimeFormatter.ofPattern("yyyy/MM/dd"))}",
                    color = Mint, fontSize = 10.sp, fontWeight = FontWeight.SemiBold
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("زمان محلی", "ارزها", "اهمیت خبر", "واقعی / پیش‌بینی").forEach { label ->
                        Surface(color = BlueSoft, shape = RoundedCornerShape(8.dp)) {
                            Text(label, modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                                color = BlueDeep, fontSize = 9.sp)
                        }
                    }
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(690.dp).clip(RoundedCornerShape(16.dp))
            .background(activeOrbitPalette.text)) {
            key(reloadKey) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { context ->
                        WebView(context).apply {
                            webView = this
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.javaScriptCanOpenWindowsAutomatically = false
                            settings.setSupportMultipleWindows(false)
                            settings.loadsImagesAutomatically = true
                            settings.useWideViewPort = true
                            settings.loadWithOverviewMode = true
                            settings.builtInZoomControls = true
                            settings.displayZoomControls = false
                            webChromeClient = WebChromeClient()
                            webViewClient = object : WebViewClient() {
                                override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                                    loading = true
                                    failed = false
                                    failureMessage = "ممکن است اینترنت یا دسترسی Myfxbook موقتاً قطع باشد."
                                }
                                override fun onPageFinished(view: WebView?, url: String?) {
                                    loading = false
                                    view?.evaluateJavascript(calendarDateFilterScript, null)
                                }
                                override fun onReceivedError(
                                    view: WebView?, request: WebResourceRequest?, error: WebResourceError?
                                ) {
                                    if (request?.isForMainFrame == true) {
                                        loading = false
                                        failed = true
                                        failureMessage = error?.description?.toString()?.takeIf { it.isNotBlank() }
                                            ?: "ارتباط با Myfxbook برقرار نشد."
                                    }
                                }
                                override fun onReceivedHttpError(
                                    view: WebView?, request: WebResourceRequest?, response: WebResourceResponse?
                                ) {
                                    if (request?.isForMainFrame == true) {
                                        loading = false
                                        failed = true
                                        val code = response?.statusCode ?: 0
                                        failureMessage = if (code > 0) {
                                            "Myfxbook پاسخ HTTP $code برگرداند؛ ممکن است دسترسی موقتاً محدود شده باشد."
                                        } else "پاسخ معتبر از Myfxbook دریافت نشد."
                                    }
                                }
                            }
                            isVerticalScrollBarEnabled = true
                            isHorizontalScrollBarEnabled = false
                            setBackgroundColor(android.graphics.Color.WHITE)
                            loadUrl("https://www.myfxbook.com/forex-economic-calendar")
                        }
                    },
                    update = { view ->
                        view.evaluateJavascript(calendarDateFilterScript, null)
                    }
                )
            }
            if (loading) {
                Surface(color = orbitThemeColor(Color(0xF2FFFFFF)), modifier = Modifier.align(Alignment.TopCenter)) {
                    Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = Mint)
                        Spacer(Modifier.width(9.dp))
                        Text("در حال بارگذاری تقویم اقتصادی…", color = BlueDeep, fontSize = 11.sp)
                    }
                }
            }
            if (failed) {
                Card(
                    modifier = Modifier.align(Alignment.Center).padding(20.dp),
                    colors = CardDefaults.cardColors(containerColor = Panel),
                    shape = RoundedCornerShape(18.dp)
                ) {
                    Column(Modifier.padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(9.dp)) {
                        Text("تقویم بارگذاری نشد", color = BlueDeep, fontWeight = FontWeight.Bold)
                        Text(failureMessage, color = TextMuted, fontSize = 11.sp)
                        Button(onClick = {
                            failed = false
                            failureMessage = "ممکن است اینترنت یا دسترسی Myfxbook موقتاً قطع باشد."
                            loading = true
                            reloadKey++
                        }) { Text("تلاش دوباره") }
                    }
                }
            }
        }
        Text("انتخاب روز در سربرگ، روز موردنظر را مشخص می‌کند؛ فیلتر محتوای رویدادها تابع امکانات خود منبع Myfxbook است. اطلاعات مستقیماً از منبع خارجی بارگذاری می‌شوند و داده ساختگی نمایش داده نمی‌شود.",
            color = TextMuted, fontSize = 10.sp)
    }
}

@Composable
private fun EquityCurveChart(values: List<Double>) {
    if (values.size < 2) return
    val minValue = values.minOrNull() ?: return
    val maxValue = values.maxOrNull() ?: return
    val range = (maxValue - minValue).takeIf { it > 0.0 } ?: 1.0
    val rising = values.last() >= values.first()
    val lineColor = if (rising) AccentCyan else orbitThemeColor(Color(0xFFFF7185))
    Canvas(
        modifier = Modifier.fillMaxWidth().height(170.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(
                Brush.verticalGradient(
                    listOf(orbitThemeColor(Color(0xFF1B3C61)), orbitThemeColor(Color(0xFF163251)))
                )
            )
            .padding(11.dp)
    ) {
        val top = 9f
        val bottom = size.height - 10f
        val left = 9f
        val right = size.width - 9f
        repeat(4) { index ->
            val y = top + (bottom - top) * index / 3f
            drawLine(orbitThemeColor(Color(0xFF264A71)), Offset(left, y), Offset(right, y), strokeWidth = 1f)
        }
        repeat(5) { index ->
            val x = left + (right - left) * index / 4f
            drawLine(orbitThemeColor(Color(0xFF1E3F64)), Offset(x, top), Offset(x, bottom), strokeWidth = 1f)
        }
        val points = values.mapIndexed { index, value ->
            val x = left + (right - left) * index / (values.size - 1).toFloat()
            val normalized = ((value - minValue) / range).coerceIn(0.0, 1.0)
            Offset(x, bottom - (bottom - top) * normalized.toFloat())
        }
        val area = androidx.compose.ui.graphics.Path().apply {
            moveTo(points.first().x, bottom)
            points.forEach { lineTo(it.x, it.y) }
            lineTo(points.last().x, bottom)
            close()
        }
        drawPath(
            path = area,
            brush = Brush.verticalGradient(
                colors = listOf(
                    lineColor.copy(alpha = 0.30f),
                    lineColor.copy(alpha = 0.015f)
                ),
                startY = top,
                endY = bottom
            )
        )
        val line = androidx.compose.ui.graphics.Path().apply {
            moveTo(points.first().x, points.first().y)
            points.drop(1).forEach { lineTo(it.x, it.y) }
        }
        drawPath(
            path = line,
            color = lineColor,
            style = androidx.compose.ui.graphics.drawscope.Stroke(
                width = 3.2f,
                cap = androidx.compose.ui.graphics.StrokeCap.Round,
                join = androidx.compose.ui.graphics.StrokeJoin.Round
            )
        )
        points.firstOrNull()?.let { drawCircle(lineColor.copy(alpha = 0.65f), 3.5f, it) }
        points.lastOrNull()?.let { point ->
            drawCircle(lineColor.copy(alpha = 0.20f), 8f, point)
            drawCircle(activeOrbitPalette.text, 4f, point)
        }
    }
}

@Composable
private fun MultiTimeframeAlignmentPanel(trendData: JSONObject?) {
    val items = trendData?.optJSONArray("items") ?: return
    val expectedFrames = listOf("15m", "30m", "1h", "4h", "1d")
    val liveFeed = trendData.optString("data_mode") != "demo"
    val byFrame = (0 until items.length()).mapNotNull { items.optJSONObject(it) }
        .associateBy { it.optString("timeframe") }
    val fresh = expectedFrames.mapNotNull { byFrame[it] }
        .filter { liveFeed && it.optString("status") == "available" && it.optString("freshness_status") == "recent" }
    val bullish = fresh.count { it.optString("direction") == "bullish" }
    val bearish = fresh.count { it.optString("direction") == "bearish" }
    val ranging = fresh.count { it.optString("direction") == "ranging" }
    val mixed = fresh.count { it.optString("direction") == "mixed" }
    val consensus = when {
        fresh.isEmpty() -> "داده تازه کافی نیست"
        bullish > bearish && mixed == 0 -> "تمایل صعودی"
        bearish > bullish && mixed == 0 -> "تمایل نزولی"
        ranging >= maxOf(bullish, bearish) -> "بازار رنج"
        else -> "اجماع ترکیبی"
    }
    val consensusColor = when {
        bullish > bearish && mixed == 0 -> Mint
        bearish > bullish && mixed == 0 -> orbitThemeColor(Color(0xFFFF7185))
        else -> Warning
    }
    val labels = mapOf("15m" to "M15", "30m" to "M30", "1h" to "H1", "4h" to "H4", "1d" to "D1")
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
            .background(orbitThemeColor(Color(0xFF10243D))).padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("تحلیل هم‌زمان پنج تایم‌فریم", color = AccentCyan, fontWeight = FontWeight.Bold, fontSize = 11.sp)
            Text(consensus, color = consensusColor, fontWeight = FontWeight.ExtraBold, fontSize = 10.sp)
        }
        expectedFrames.forEach { frame ->
            val item = byFrame[frame]
            val usable = liveFeed && item?.optString("status") == "available" && item.optString("freshness_status") == "recent"
            val direction = item?.optString("direction") ?: "unavailable"
            val directionFa = when {
                !liveFeed -> "داده آزمایشی"
                item == null -> "داده دریافت نشد"
                item.optString("status") != "available" -> "داده کافی نیست"
                item.optString("freshness_status") != "recent" -> "داده قدیمی"
                else -> item.optString("direction_fa", "نامشخص")
            }
            val color = when {
                !usable -> Warning
                direction == "bullish" -> Mint
                direction == "bearish" -> orbitThemeColor(Color(0xFFFF7185))
                else -> TextMuted
            }
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                    .background(orbitThemeColor(Color(0xFF183452))).padding(horizontal = 9.dp, vertical = 7.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(labels[frame] ?: frame, color = TextMain, fontWeight = FontWeight.Bold, fontSize = 10.sp)
                Text(directionFa, color = color, fontWeight = FontWeight.SemiBold, fontSize = 10.sp)
                if (usable) {
                    Text("ADX ${item?.optString("adx", "—")}", color = TextMuted, fontSize = 8.sp)
                } else {
                    Text("غیرقابل اتکا", color = Warning, fontSize = 8.sp)
                }
            }
        }
        Text(
            "هم‌جهتی داده‌های تازه: صعودی $bullish • نزولی $bearish • رنج $ranging • ترکیبی $mixed • معتبر ${fresh.size}/5",
            color = TextMuted, fontSize = 9.sp
        )
        Text("جهت‌ها از EMA20/EMA50، شیب EMA20 و ADX محاسبه شده‌اند؛ فقط کندل‌های بسته و داده‌های تازه در اجماع شمرده می‌شوند.",
            color = TextMuted, fontSize = 8.sp, lineHeight = 12.sp)
        Text("منبع: ${trendData.optString("provider", "نامشخص")}", color = TextMuted, fontSize = 8.sp)
    }
}

private data class ChartZone(
    val startIndex: Int,
    val endIndex: Int,
    val lowerPrice: Double,
    val upperPrice: Double,
    val bullish: Boolean,
    val label: String
)

private data class ChartStructureMarker(val startIndex: Int, val endIndex: Int, val price: Double, val bullish: Boolean, val label: String)
private data class ChartFibLevel(val ratio: Double, val price: Double, val startIndex: Int, val endIndex: Int)

private data class ChartStructure(val levels: List<Double> = emptyList(), val trendLines: List<ChartTrendLine> = emptyList(), val labels: List<String> = emptyList(), val support: Double? = null, val resistance: Double? = null, val liquidityZones: List<String> = emptyList(), val fairValueGaps: List<String> = emptyList(), val marketPressure: String = "داده کافی نیست", val liquidityPrices: List<Double> = emptyList(), val fairValueGapZones: List<ChartZone> = emptyList(), val supplyDemandZones: List<ChartZone> = emptyList(), val structureMarkers: List<ChartStructureMarker> = emptyList(), val fibonacciLevels: List<ChartFibLevel> = emptyList())

private fun detectChartStructure(candles: List<JSONObject>): ChartStructure {
    if (candles.size < 12) return ChartStructure()
    data class Pivot(val index: Int, val price: Double)
    val from = (candles.size - 60).coerceAtLeast(2)
    val highs = mutableListOf<Pivot>()
    val lows = mutableListOf<Pivot>()
    for (i in from until candles.size - 2) {
        val high = candles[i].optDouble("high", Double.NaN)
        val low = candles[i].optDouble("low", Double.NaN)
        if (!high.isFinite() || !low.isFinite()) continue
        val neighborsHigh = (i - 2..i - 1).map { candles[it].optDouble("high", Double.NaN) } + (i + 1..i + 2).map { candles[it].optDouble("high", Double.NaN) }
        if (neighborsHigh.all { it.isFinite() && high >= it } && neighborsHigh.any { high > it }) highs.add(Pivot(i, high))
        val neighborsLow = (i - 2..i - 1).map { candles[it].optDouble("low", Double.NaN) } + (i + 1..i + 2).map { candles[it].optDouble("low", Double.NaN) }
        if (neighborsLow.all { it.isFinite() && low <= it } && neighborsLow.any { low < it }) lows.add(Pivot(i, low))
    }
    val lastClose = candles.last().optDouble("close", Double.NaN)
    if (!lastClose.isFinite()) return ChartStructure()
    val support = lows.filter { it.price < lastClose }.maxByOrNull { it.price }
    val resistance = highs.filter { it.price > lastClose }.minByOrNull { it.price }
    val levels = mutableListOf<Double>()
    // Support and resistance are passed as typed overlays, not mixed with manual levels.
    val labels = mutableListOf<String>()
    support?.let { labels.add("حمایت نزدیک: ${"%.5f".format(java.util.Locale.US, it.price)}") }
    resistance?.let { labels.add("مقاومت نزدیک: ${"%.5f".format(java.util.Locale.US, it.price)}") }
    val recentHighs = highs.takeLast(3)
    val recentLows = lows.takeLast(3)
    val lines = mutableListOf<ChartTrendLine>()
    fun closeEnough(a: Double, b: Double): Boolean =
        a > 0.0 && b > 0.0 && kotlin.math.abs(a - b) / ((a + b) / 2.0) <= 0.003
    val patternMarkers = mutableListOf<ChartStructureMarker>()
    val lastTwoHighs = highs.takeLast(2)
    val lastTwoLows = lows.takeLast(2)
    if (lastTwoHighs.size == 2 && lastTwoHighs[1].index - lastTwoHighs[0].index >= 4 &&
        closeEnough(lastTwoHighs[0].price, lastTwoHighs[1].price)) {
        val first = lastTwoHighs[0]
        val second = lastTwoHighs[1]
        val neckline = (first.index + 1 until second.index)
            .map { candles[it].optDouble("low", Double.NaN) }
            .filter { it.isFinite() }.minOrNull()
        if (neckline != null && neckline < minOf(first.price, second.price)) {
            val level = (first.price + second.price) / 2.0
            val invalidated = lastClose > maxOf(first.price, second.price) * 1.001
            if (!invalidated) {
                levels.add(level)
                lines.add(ChartTrendLine(first.index, neckline, second.index, neckline))
                val confirmed = lastClose < neckline
                val status = if (confirmed) "تأییدشده؛ بسته‌شدن قیمت زیر خط گردن." else "در حال تشکیل؛ شکست خط گردن هنوز تأیید نشده."
                labels.add("سقف دوقلو ${if (confirmed) "تأییدشده" else "احتمالی"} نزدیک ${"%.5f".format(java.util.Locale.US, level)}؛ خط گردن ${"%.5f".format(java.util.Locale.US, neckline)}. $status")
                if (confirmed) patternMarkers.add(ChartStructureMarker(second.index, candles.lastIndex, neckline, false, "PATTERN ↓"))
            }
        }
    }
    if (lastTwoLows.size == 2 && lastTwoLows[1].index - lastTwoLows[0].index >= 4 &&
        closeEnough(lastTwoLows[0].price, lastTwoLows[1].price)) {
        val first = lastTwoLows[0]
        val second = lastTwoLows[1]
        val neckline = (first.index + 1 until second.index)
            .map { candles[it].optDouble("high", Double.NaN) }
            .filter { it.isFinite() }.maxOrNull()
        if (neckline != null && neckline > maxOf(first.price, second.price)) {
            val level = (first.price + second.price) / 2.0
            val invalidated = lastClose < minOf(first.price, second.price) * 0.999
            if (!invalidated) {
                levels.add(level)
                lines.add(ChartTrendLine(first.index, neckline, second.index, neckline))
                val confirmed = lastClose > neckline
                val status = if (confirmed) "تأییدشده؛ بسته‌شدن قیمت بالای خط گردن." else "در حال تشکیل؛ شکست خط گردن هنوز تأیید نشده."
                labels.add("کف دوقلو ${if (confirmed) "تأییدشده" else "احتمالی"} نزدیک ${"%.5f".format(java.util.Locale.US, level)}؛ خط گردن ${"%.5f".format(java.util.Locale.US, neckline)}. $status")
                if (confirmed) patternMarkers.add(ChartStructureMarker(second.index, candles.lastIndex, neckline, true, "PATTERN ↑"))
            }
        }
    }
    // Pattern confirmation uses candle closes beyond projected boundaries with an ATR buffer.
    val recentRanges = candles.takeLast(20).mapNotNull { bar ->
        val h = bar.optDouble("high", Double.NaN)
        val l = bar.optDouble("low", Double.NaN)
        (h - l).takeIf { h.isFinite() && l.isFinite() && it > 0.0 }
    }
    val patternAtr = recentRanges.takeLast(14).average().takeIf { it.isFinite() && it > 0.0 } ?: 0.0
    val breakoutBuffer = patternAtr * 0.12

    // Head-and-shoulders: use three confirmed swing pivots and two intervening
    // neckline pivots. Unconfirmed structures are labelled probable, not signals.
    if (patternAtr > 0.0 && recentHighs.size == 3 && recentLows.size >= 2) {
        val left = recentHighs[0]
        val head = recentHighs[1]
        val right = recentHighs[2]
        val troughs = recentLows.filter { it.index in (left.index + 1) until right.index }
        val firstTrough = troughs.firstOrNull { it.index < head.index }
        val secondTrough = troughs.lastOrNull { it.index > head.index }
        if (firstTrough != null && secondTrough != null &&
            left.index < firstTrough.index && firstTrough.index < head.index &&
            head.index < secondTrough.index && secondTrough.index < right.index) {
            val shouldersSimilar = kotlin.math.abs(left.price - right.price) <=
                maxOf(patternAtr * 0.75, maxOf(left.price, right.price) * 0.012)
            val headHigher = head.price >= maxOf(left.price, right.price) + patternAtr * 0.35
            val necklineSlope = (secondTrough.price - firstTrough.price) /
                (secondTrough.index - firstTrough.index).coerceAtLeast(1)
            val necklineNow = secondTrough.price + necklineSlope * (candles.lastIndex - secondTrough.index)
            val invalidated = lastClose > head.price + breakoutBuffer
            if (shouldersSimilar && headHigher && necklineNow > 0.0 && !invalidated) {
                val confirmed = lastClose < necklineNow - breakoutBuffer
                lines.add(ChartTrendLine(left.index, left.price, head.index, head.price))
                lines.add(ChartTrendLine(head.index, head.price, right.index, right.price))
                lines.add(ChartTrendLine(firstTrough.index, firstTrough.price, secondTrough.index, secondTrough.price))
                labels.add("سر و شانه نزولی ${if (confirmed) "تأییدشده" else "احتمالی"}؛ خط گردن ${"%.5f".format(java.util.Locale.US, necklineNow)}. ${if (confirmed) "بسته‌شدن قیمت زیر خط گردن با حاشیه ATR ثبت شد." else "شکست معتبر خط گردن هنوز رخ نداده است."}")
                if (confirmed) patternMarkers.add(ChartStructureMarker(right.index, candles.lastIndex, necklineNow, false, "H&S ↓"))
            }
        }
    }

    // Inverse head-and-shoulders mirrors the bearish structure around swing lows.
    if (patternAtr > 0.0 && recentLows.size == 3 && recentHighs.size >= 2) {
        val left = recentLows[0]
        val head = recentLows[1]
        val right = recentLows[2]
        val peaks = recentHighs.filter { it.index in (left.index + 1) until right.index }
        val firstPeak = peaks.firstOrNull { it.index < head.index }
        val secondPeak = peaks.lastOrNull { it.index > head.index }
        if (firstPeak != null && secondPeak != null &&
            left.index < firstPeak.index && firstPeak.index < head.index &&
            head.index < secondPeak.index && secondPeak.index < right.index) {
            val shouldersSimilar = kotlin.math.abs(left.price - right.price) <=
                maxOf(patternAtr * 0.75, maxOf(left.price, right.price) * 0.012)
            val headLower = head.price <= minOf(left.price, right.price) - patternAtr * 0.35
            val necklineSlope = (secondPeak.price - firstPeak.price) /
                (secondPeak.index - firstPeak.index).coerceAtLeast(1)
            val necklineNow = secondPeak.price + necklineSlope * (candles.lastIndex - secondPeak.index)
            val invalidated = lastClose < head.price - breakoutBuffer
            if (shouldersSimilar && headLower && necklineNow > 0.0 && !invalidated) {
                val confirmed = lastClose > necklineNow + breakoutBuffer
                lines.add(ChartTrendLine(left.index, left.price, head.index, head.price))
                lines.add(ChartTrendLine(head.index, head.price, right.index, right.price))
                lines.add(ChartTrendLine(firstPeak.index, firstPeak.price, secondPeak.index, secondPeak.price))
                labels.add("سر و شانه معکوس صعودی ${if (confirmed) "تأییدشده" else "احتمالی"}؛ خط گردن ${"%.5f".format(java.util.Locale.US, necklineNow)}. ${if (confirmed) "بسته‌شدن قیمت بالای خط گردن با حاشیه ATR ثبت شد." else "شکست معتبر خط گردن هنوز رخ نداده است."}")
                if (confirmed) patternMarkers.add(ChartStructureMarker(right.index, candles.lastIndex, necklineNow, true, "IHS ↑"))
            }
        }
    }

    if (recentHighs.size == 3 && recentLows.size == 3 && patternAtr > 0.0) {
        val h0 = recentHighs[0]
        val h1 = recentHighs[1]
        val h2 = recentHighs[2]
        val l0 = recentLows[0]
        val l1 = recentLows[1]
        val l2 = recentLows[2]
        val orderedSwings = h0.index < h1.index && h1.index < h2.index &&
            l0.index < l1.index && l1.index < l2.index &&
            listOf(h1.index - h0.index, h2.index - h1.index, l1.index - l0.index, l2.index - l1.index).all { it >= 2 }
        val highDelta = h2.price - h0.price
        val lowDelta = l2.price - l0.price
        val highFlat = kotlin.math.abs(highDelta) <= patternAtr * 0.30
        val lowFlat = kotlin.math.abs(lowDelta) <= patternAtr * 0.30
        val descendingHighs = highDelta < -patternAtr * 0.35 &&
            h1.price <= h0.price + patternAtr * 0.20 && h2.price <= h1.price + patternAtr * 0.20
        val ascendingLows = lowDelta > patternAtr * 0.35 &&
            l1.price >= l0.price - patternAtr * 0.20 && l2.price >= l1.price - patternAtr * 0.20
        val upperSlope = highDelta / (h2.index - h0.index).coerceAtLeast(1)
        val lowerSlope = lowDelta / (l2.index - l0.index).coerceAtLeast(1)
        val upperAtLast = h2.price + upperSlope * (candles.lastIndex - h2.index)
        val lowerAtLast = l2.price + lowerSlope * (candles.lastIndex - l2.index)
        val initialWidth = h0.price - l0.price
        val currentWidth = upperAtLast - lowerAtLast
        val converging = initialWidth > patternAtr * 1.5 && currentWidth > 0.0 &&
            currentWidth < initialWidth * 0.82 && upperSlope < lowerSlope
        val patternName = when {
            descendingHighs && ascendingLows && converging -> "مثلث متقارن"
            highFlat && ascendingLows && lowerSlope > 0.0 -> "مثلث صعودی"
            lowFlat && descendingHighs && upperSlope < 0.0 -> "مثلث نزولی"
            else -> ""
        }
        if (patternName.isNotBlank() && orderedSwings) {
            val upperSlope = (h2.price - h0.price) / (h2.index - h0.index).coerceAtLeast(1)
            val lowerSlope = (l2.price - l0.price) / (l2.index - l0.index).coerceAtLeast(1)
            val upperNow = h2.price + upperSlope * (candles.lastIndex - h2.index)
            val lowerNow = l2.price + lowerSlope * (candles.lastIndex - l2.index)
            val upperInvalid = lastClose < lowerNow - breakoutBuffer
            val lowerInvalid = lastClose > upperNow + breakoutBuffer
            val bullishBreak = lastClose > upperNow + breakoutBuffer
            val bearishBreak = lastClose < lowerNow - breakoutBuffer
            val invalidated = upperInvalid || lowerInvalid
            if (!invalidated) {
                lines.add(ChartTrendLine(h0.index, h0.price, h2.index, h2.price))
                lines.add(ChartTrendLine(l0.index, l0.price, l2.index, l2.price))
                val status = when {
                    bullishBreak -> "شکست صعودی تأییدشده با بسته‌شدن کندل بالای مرز و حاشیه ATR."
                    bearishBreak -> "شکست نزولی تأییدشده با بسته‌شدن کندل زیر مرز و حاشیه ATR."
                    else -> "در حال تشکیل؛ هنوز بسته‌شدن معتبر بیرون مرز رخ نداده است."
                }
                labels.add("$patternName ${if (bullishBreak || bearishBreak) "تأییدشده" else "احتمالی"}؛ $status")
                if (bullishBreak) patternMarkers.add(ChartStructureMarker(h2.index, candles.lastIndex, upperNow, true, "BREAK ↑"))
                if (bearishBreak) patternMarkers.add(ChartStructureMarker(l2.index, candles.lastIndex, lowerNow, false, "BREAK ↓"))
            }
        }
    }

    // Flag: require a directional pole with meaningful displacement and a
    // compact counter-trend channel; confirmation is a close outside its projection.
    if (candles.size >= 28 && patternAtr > 0.0) {
        val end = candles.lastIndex
        val flagLength = 6
        val flagStart = end - flagLength + 1
        val poleStart = (flagStart - 8).coerceAtLeast(0)
        if (flagStart - poleStart >= 6) {
            val pole = candles.subList(poleStart, flagStart)
            val flag = candles.subList(flagStart, end + 1)
            val poleOpen = pole.first().optDouble("open", Double.NaN)
            val poleClose = pole.last().optDouble("close", Double.NaN)
            val poleHigh = pole.maxOfOrNull { it.optDouble("high", Double.NaN) } ?: Double.NaN
            val poleLow = pole.minOfOrNull { it.optDouble("low", Double.NaN) } ?: Double.NaN
            val poleMove = poleClose - poleOpen
            val poleRangeSum = pole.sumOf {
                val hi = it.optDouble("high", Double.NaN)
                val lo = it.optDouble("low", Double.NaN)
                if (hi.isFinite() && lo.isFinite()) (hi - lo).coerceAtLeast(0.0) else 0.0
            }
            val poleEfficiency = if (poleRangeSum > 0.0) kotlin.math.abs(poleMove) / poleRangeSum else 0.0
            val flagHighs = flag.mapIndexed { idx, bar -> Pivot(flagStart + idx, bar.optDouble("high", Double.NaN)) }
            val flagLows = flag.mapIndexed { idx, bar -> Pivot(flagStart + idx, bar.optDouble("low", Double.NaN)) }
            val validFlagPrices = flagHighs.all { it.price.isFinite() } && flagLows.all { it.price.isFinite() }
            if (validFlagPrices && poleMove.isFinite() && poleHigh.isFinite() && poleLow.isFinite()) {
                val flagHighStart = flagHighs.first().price
                val flagHighEnd = flagHighs.last().price
                val flagLowStart = flagLows.first().price
                val flagLowEnd = flagLows.last().price
                val flagRange = flag.maxOf { it.optDouble("high") } - flag.minOf { it.optDouble("low") }
                val poleSize = poleHigh - poleLow
                val bullishPole = poleMove >= patternAtr * 2.2 && poleEfficiency >= 0.55
                val bearishPole = poleMove <= -patternAtr * 2.2 && poleEfficiency >= 0.55
                val descendingChannel = flagHighEnd < flagHighStart && flagLowEnd < flagLowStart
                val ascendingChannel = flagHighEnd > flagHighStart && flagLowEnd > flagLowStart
                val compactFlag = poleSize >= patternAtr * 2.0 && flagRange <= poleSize * 0.60
                val retracement = if (poleSize > 0.0) {
                    if (bullishPole) (poleHigh - flag.minOf { it.optDouble("low") }) / poleSize
                    else (flag.maxOf { it.optDouble("high") } - poleLow) / poleSize
                } else 1.0
                val highChannelWidth = flagHighs.maxOf { it.price } - flagHighStart
                val lowChannelWidth = flagLowStart - flagLows.minOf { it.price }
                val channelCoherent = kotlin.math.abs(highChannelWidth - lowChannelWidth) <=
                    maxOf(patternAtr * 1.25, poleSize * 0.30)
                val bullishFlag = bullishPole && descendingChannel && compactFlag &&
                    channelCoherent && retracement in 0.0..0.60
                val bearishFlag = bearishPole && ascendingChannel && compactFlag &&
                    channelCoherent && retracement in 0.0..0.60
                if (bullishFlag || bearishFlag) {
                    val upperSlope = (flagHighEnd - flagHighStart) / (flagLength - 1).coerceAtLeast(1)
                    val lowerSlope = (flagLowEnd - flagLowStart) / (flagLength - 1).coerceAtLeast(1)
                    val upperNow = flagHighEnd + upperSlope
                    val lowerNow = flagLowEnd + lowerSlope
                    val invalidated = if (bullishFlag) lastClose < lowerNow - breakoutBuffer else lastClose > upperNow + breakoutBuffer
                    if (!invalidated) {
                        lines.add(ChartTrendLine(flagHighs.first().index, flagHighStart, flagHighs.last().index, flagHighEnd))
                        lines.add(ChartTrendLine(flagLows.first().index, flagLowStart, flagLows.last().index, flagLowEnd))
                        val confirmed = if (bullishFlag) lastClose > upperNow + breakoutBuffer else lastClose < lowerNow - breakoutBuffer
                        val direction = if (bullishFlag) "صعودی" else "نزولی"
                        labels.add("پرچم $direction ${if (confirmed) "تأییدشده" else "احتمالی"}؛ ${if (confirmed) "شکست کانال با بسته‌شدن کندل و حاشیه ATR تأیید شد." else "اصلاح کانالی پس از موج شارپ؛ شکست هنوز تأیید نشده است."}")
                        if (confirmed) patternMarkers.add(ChartStructureMarker(flagStart, end, if (bullishFlag) upperNow else lowerNow, bullishFlag, if (bullishFlag) "FLAG ↑" else "FLAG ↓"))
                    }
                }
            }
        }
    }

    // Market-structure break: compare the latest completed close with the
    // latest confirmed swing and qualify it against the preceding swing sequence.
    val previousBias = when {
        recentHighs.size >= 2 && recentLows.size >= 2 &&
            recentHighs.last().price > recentHighs[recentHighs.lastIndex - 1].price &&
            recentLows.last().price > recentLows[recentLows.lastIndex - 1].price -> "bullish"
        recentHighs.size >= 2 && recentLows.size >= 2 &&
            recentHighs.last().price < recentHighs[recentHighs.lastIndex - 1].price &&
            recentLows.last().price < recentLows[recentLows.lastIndex - 1].price -> "bearish"
        else -> "mixed"
    }
    val lastSwingHigh = highs.lastOrNull()
    val lastSwingLow = lows.lastOrNull()
    val fibonacciLevels = mutableListOf<ChartFibLevel>()
    if (lastSwingHigh != null && lastSwingLow != null && lastSwingHigh.index != lastSwingLow.index) {
        val swingLow = minOf(lastSwingHigh.price, lastSwingLow.price)
        val swingHigh = maxOf(lastSwingHigh.price, lastSwingLow.price)
        val swingRange = swingHigh - swingLow
        if (swingRange.isFinite() && swingRange > 0.0) {
            val upswing = lastSwingLow.index < lastSwingHigh.index
            listOf(0.236, 0.382, 0.5, 0.618, 0.786).forEach { ratio ->
                val price = if (upswing) swingHigh - swingRange * ratio else swingLow + swingRange * ratio
                fibonacciLevels.add(ChartFibLevel(ratio, price, minOf(lastSwingLow.index, lastSwingHigh.index), candles.lastIndex))
            }
        }
    }
    val structureMarkers = patternMarkers.toMutableList()
    if (lastSwingHigh != null && lastClose > lastSwingHigh.price) {
        val isChoch = previousBias == "bearish"
        val label = if (isChoch) "تغییر کاراکتر (CHOCH) صعودی" else "شکست ساختار (BOS) صعودی"
        labels.add("$label: بسته‌شدن قیمت بالای آخرین سقف تأییدشده.")
        structureMarkers.add(ChartStructureMarker(lastSwingHigh.index, candles.lastIndex, lastSwingHigh.price, true, if (isChoch) "CHOCH ↑" else "BOS ↑"))
    } else if (lastSwingLow != null && lastClose < lastSwingLow.price) {
        val isChoch = previousBias == "bullish"
        val label = if (isChoch) "تغییر کاراکتر (CHOCH) نزولی" else "شکست ساختار (BOS) نزولی"
        labels.add("$label: بسته‌شدن قیمت پایین آخرین کف تأییدشده.")
        structureMarkers.add(ChartStructureMarker(lastSwingLow.index, candles.lastIndex, lastSwingLow.price, false, if (isChoch) "CHOCH ↓" else "BOS ↓"))
    }

    // Liquidity sweep is reported only when price trades beyond a confirmed
    // swing but the same completed candle closes back inside that level.
    val lastBar = candles.last()
    if (lastSwingHigh != null && lastBar.optDouble("high", Double.NaN) > lastSwingHigh.price &&
        lastClose < lastSwingHigh.price) {
        labels.add("جمع‌آوری نقدینگی بالای سقف اخیر: نفوذ به بالای سقف و بسته‌شدن دوباره زیر آن.")
        structureMarkers.add(ChartStructureMarker(lastSwingHigh.index, candles.lastIndex, lastSwingHigh.price, false, "SWEEP ↓"))
    }
    if (lastSwingLow != null && lastBar.optDouble("low", Double.NaN) < lastSwingLow.price &&
        lastClose > lastSwingLow.price) {
        labels.add("جمع‌آوری نقدینگی زیر کف اخیر: نفوذ به زیر کف و بسته‌شدن دوباره بالای آن.")
        structureMarkers.add(ChartStructureMarker(lastSwingLow.index, candles.lastIndex, lastSwingLow.price, true, "SWEEP ↑"))
    }

    // ATR-like true-range comparison gives a data-derived volatility regime.
    val trueRanges = (1 until candles.size).mapNotNull { index ->
        val bar = candles[index]
        val high = bar.optDouble("high", Double.NaN)
        val low = bar.optDouble("low", Double.NaN)
        val previousClose = candles[index - 1].optDouble("close", Double.NaN)
        if (!high.isFinite() || !low.isFinite() || !previousClose.isFinite()) null
        else maxOf(high - low, kotlin.math.abs(high - previousClose), kotlin.math.abs(low - previousClose))
    }
    if (trueRanges.size >= 30) {
        val recentAtr = trueRanges.takeLast(14).average()
        val baselineAtr = trueRanges.dropLast(14).takeLast(50).average()
        if (baselineAtr > 0.0) {
            val ratio = recentAtr / baselineAtr
            val regime = when {
                ratio >= 1.5 -> "نوسان بالا"
                ratio <= 0.65 -> "نوسان پایین"
                else -> "نوسان عادی"
            }
            labels.add("$regime بر اساس میانگین دامنه واقعی ۱۴ کندل؛ نسبت به خط مبنای اخیر: ${"%.2f".format(java.util.Locale.US, ratio)} برابر.")
        }
    }

    // Candle-body pressure is an estimate, not exchange buy/sell volume.
    val pressureBars = candles.takeLast(10)
    val pressure = pressureBars.sumOf { bar ->
        val high = bar.optDouble("high", Double.NaN)
        val low = bar.optDouble("low", Double.NaN)
        val open = bar.optDouble("open", Double.NaN)
        val close = bar.optDouble("close", Double.NaN)
        val range = high - low
        if (range > 0.0 && open.isFinite() && close.isFinite()) (close - open) / range else 0.0
    }
    if (pressureBars.size == 10) {
        val pressureLabel = when {
            pressure >= 2.0 -> "غلبه کندلی خریداران"
            pressure <= -2.0 -> "غلبه کندلی فروشندگان"
            else -> "فشار کندلی متعادل"
        }
        labels.add("$pressureLabel در ۱۰ کندل اخیر (تخمین از بدنه کندل؛ نه حجم واقعی سفارش‌ها).")
    }
    // Equal/near-equal confirmed swing points are possible liquidity pools.
    // They are estimates from candle highs/lows, not an order-book heatmap.
    val liquidityZones = mutableListOf<String>()
    val liquidityPrices = mutableListOf<Double>()
    fun addLiquidityCluster(points: List<Pivot>, title: String) {
        val recent = points.takeLast(12)
        for (i in recent.indices) {
            val cluster = recent.filter { point ->
                kotlin.math.abs(point.price - recent[i].price) / recent[i].price.coerceAtLeast(1e-12) <= 0.001
            }
            if (cluster.size >= 2) {
                val price = cluster.map { it.price }.average()
                if (price.isFinite() && price > 0.0) liquidityPrices.add(price)
                val text = "$title حدود ${"%.5f".format(java.util.Locale.US, price)} • ${cluster.size} برخورد"
                if (text !in liquidityZones) liquidityZones.add(text)
            }
        }
    }
    addLiquidityCluster(highs, "نقدینگی احتمالی بالای سقف‌ها")
    addLiquidityCluster(lows, "نقدینگی احتمالی زیر کف‌ها")

    // Supply/demand candidates: compact 1–3 candle base followed by a
    // strong displacement candle. Zones remain active until a later close
    // invalidates the far edge; this is candle-derived, not order-book data.
    val supplyDemandZones = mutableListOf<ChartZone>()
    val recentStart = (candles.size - 60).coerceAtLeast(13)
    for (impulseIndex in recentStart until candles.size) {
        val impulse = candles[impulseIndex]
        val open = impulse.optDouble("open", Double.NaN)
        val close = impulse.optDouble("close", Double.NaN)
        val high = impulse.optDouble("high", Double.NaN)
        val low = impulse.optDouble("low", Double.NaN)
        val impulseRange = high - low
        val body = kotlin.math.abs(close - open)
        if (!open.isFinite() || !close.isFinite() || !high.isFinite() || !low.isFinite() ||
            impulseRange <= 0.0 || body <= 0.0) continue
        val priorBodies = candles.subList((impulseIndex - 12).coerceAtLeast(0), impulseIndex)
            .map { kotlin.math.abs(it.optDouble("close", Double.NaN) - it.optDouble("open", Double.NaN)) }
            .filter { it.isFinite() && it > 0.0 }
        if (priorBodies.size < 8 || body < priorBodies.average() * 1.25) continue
        val bullishImpulse = close > open && (high - close) / impulseRange <= 0.25
        val bearishImpulse = close < open && (close - low) / impulseRange <= 0.25
        if (!bullishImpulse && !bearishImpulse) continue
        for (baseCount in 1..3) {
            val baseStart = impulseIndex - baseCount
            if (baseStart < 0) continue
            val base = candles.subList(baseStart, impulseIndex)
            val baseHigh = base.maxOfOrNull { it.optDouble("high", Double.NaN) } ?: Double.NaN
            val baseLow = base.minOfOrNull { it.optDouble("low", Double.NaN) } ?: Double.NaN
            val baseRange = baseHigh - baseLow
            if (!baseRange.isFinite() || baseRange <= 0.0 || baseRange > impulseRange * 0.85) continue
            val lower = baseLow
            val upper = baseHigh
            val later = candles.drop(impulseIndex + 1)
            val invalidated = if (bullishImpulse) later.any { it.optDouble("close", Double.NaN) < lower }
                              else later.any { it.optDouble("close", Double.NaN) > upper }
            val stillRelevant = if (bullishImpulse) lastClose > upper else lastClose < lower
            if (!invalidated && stillRelevant) {
                val label = if (bullishImpulse) "تقاضا" else "عرضه"
                supplyDemandZones.add(ChartZone(baseStart, candles.lastIndex, lower, upper, bullishImpulse, label))
                break
            }
        }
    }

    // Three-candle Fair Value Gaps; show only the most recent unfilled zones.
    val fairValueGaps = mutableListOf<String>()
    val fairValueGapZones = mutableListOf<ChartZone>()
    val gapStart = (candles.size - 60).coerceAtLeast(2)
    for (i in gapStart until candles.size) {
        val first = candles[i - 2]
        val third = candles[i]
        val firstHigh = first.optDouble("high", Double.NaN)
        val firstLow = first.optDouble("low", Double.NaN)
        val thirdHigh = third.optDouble("high", Double.NaN)
        val thirdLow = third.optDouble("low", Double.NaN)
        if (!firstHigh.isFinite() || !firstLow.isFinite() || !thirdHigh.isFinite() || !thirdLow.isFinite()) continue
        val bullishGap = thirdLow > firstHigh
        val bearishGap = thirdHigh < firstLow
        if (!bullishGap && !bearishGap) continue
        val lower = if (bullishGap) firstHigh else thirdHigh
        val upper = if (bullishGap) thirdLow else firstLow
        val mitigated = if (bullishGap) candles.drop(i + 1).any { it.optDouble("low", Double.NaN) <= lower }
                        else candles.drop(i + 1).any { it.optDouble("high", Double.NaN) >= upper }
        if (!mitigated) {
            val direction = if (bullishGap) "FVG صعودی" else "FVG نزولی"
            fairValueGaps.add("$direction: ${"%.5f".format(java.util.Locale.US, lower)} تا ${"%.5f".format(java.util.Locale.US, upper)} • هنوز کامل پر نشده")
            fairValueGapZones.add(ChartZone(i, candles.lastIndex, lower, upper, bullishGap, direction))
        }
    }

    val marketPressure = if (pressureBars.size == 10) {
        val buyerPct = (((pressure / 10.0) + 1.0) * 50.0).coerceIn(0.0, 100.0)
        val sellerPct = 100.0 - buyerPct
        "فشار کندلی خریدار ${"%.0f".format(java.util.Locale.US, buyerPct)}٪ • فروشنده ${"%.0f".format(java.util.Locale.US, sellerPct)}٪ (برآورد از ۱۰ کندل؛ نه حجم سفارش واقعی)"
    } else "برای برآورد فشار خریدار/فروشنده، ۱۰ کندل معتبر لازم است"

    return ChartStructure(levels.distinct(), lines, labels, support?.price, resistance?.price,
        liquidityZones.distinct().takeLast(4), fairValueGaps.takeLast(3), marketPressure, liquidityPrices.distinct().takeLast(6),
        fairValueGapZones = fairValueGapZones.takeLast(3),
        supplyDemandZones = supplyDemandZones.distinctBy { "${it.startIndex}:${it.bullish}" }.takeLast(3),
        structureMarkers = structureMarkers,
        fibonacciLevels = fibonacciLevels)
}
private data class ChartTrendLine(val startIndex: Int, val startPrice: Double, val endIndex: Int, val endPrice: Double, val style: String = "trend")

@Composable
private fun CandleChart(
    candles: List<JSONObject>,
    levels: List<Double>,
    signal: JSONObject?,
    interactionMode: String,
    selectedCandleIndex: Int?,
    onAddLevel: (Double) -> Unit,
    onSelectCandle: (Int) -> Unit,
    trendLines: List<ChartTrendLine> = emptyList(),
    liquidityLevels: List<Double> = emptyList(),
    zones: List<ChartZone> = emptyList(),
    supportLevel: Double? = null,
    resistanceLevel: Double? = null,
    structureMarkers: List<ChartStructureMarker> = emptyList(),
    fibonacciLevels: List<ChartFibLevel> = emptyList(),
    showIchimoku: Boolean = false,
    emaPeriods: List<Int> = emptyList(),
    onAddTrendPoint: (Int, Double) -> Unit = { _, _ -> },
    onChartTap: (() -> Unit)? = null,
    currentPrice: Double? = null,
    chartHeight: androidx.compose.ui.unit.Dp = 330.dp
) {
    val lows = candles.map { it.optDouble("low") }
    val highs = candles.map { it.optDouble("high") }
    val signalPrices = signal?.let { s ->
        listOf("entry", "stop_loss", "take_profit_1", "take_profit_2", "take_profit_3")
            .filterNot { s.isNull(it) }
            .map { s.optDouble(it) }
            .filter { it.isFinite() && it > 0.0 }
    } ?: emptyList()
    // Base the viewport on candle prices plus the current quote. Distant
    // signal/indicator levels stay excluded, but the live-price line must remain visible.
    val candlePrices = (lows + highs).filter { it.isFinite() && it > 0.0 }
    val liveViewportPrice = currentPrice?.takeIf { it.isFinite() && it > 0.0 }
    val viewportPrices = candlePrices + listOfNotNull(liveViewportPrice)
    val minPrice = viewportPrices.minOrNull() ?: 0.0
    val maxPrice = viewportPrices.maxOrNull() ?: 1.0
    val range = (maxPrice - minPrice).takeIf { it > 0.0 } ?: (maxPrice * 0.002).coerceAtLeast(0.01)
    // Candle count alone is not a dataset identity: switching symbols/timeframes
    // can return the same number of bars and otherwise preserve an invalid viewport.
    val chartDataKey = "${candles.firstOrNull()?.toString().orEmpty()}|${candles.lastOrNull()?.toString().orEmpty()}|${candles.size}"
    var zoomFactor by remember(chartDataKey) { mutableFloatStateOf(1f) }
    var verticalPan by remember(chartDataKey) { mutableFloatStateOf(0f) }
    var visibleCount by remember(chartDataKey) { mutableIntStateOf(candles.size.coerceAtLeast(1)) }
    var visibleStartIndex by remember(chartDataKey) { mutableIntStateOf(0) }
    var horizontalZoomFactor by remember(chartDataKey) { mutableFloatStateOf(1f) }
    val visibleRange = range / zoomFactor.toDouble()
    val midPrice = (minPrice + maxPrice) / 2.0
    val viewMinPrice = midPrice - visibleRange / 2.0 + verticalPan.toDouble()
    val viewMaxPrice = midPrice + visibleRange / 2.0 + verticalPan.toDouble()

    val axisGutterPx = with(androidx.compose.ui.platform.LocalDensity.current) { 72.dp.toPx() }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { zoomFactor = (zoomFactor * 1.25f).coerceAtMost(8f) }) { Text("＋ عمودی") }
        TextButton(onClick = { zoomFactor = (zoomFactor / 1.25f).coerceAtLeast(1f) }) { Text("－ عمودی") }
        TextButton(onClick = {
            val oldCount = visibleCount
            val next = (oldCount / 1.25f).toInt().coerceIn(minOf(20, candles.size.coerceAtLeast(1)), candles.size.coerceAtLeast(1))
            visibleStartIndex = (visibleStartIndex + oldCount - next).coerceIn(0, (candles.size - next).coerceAtLeast(0))
            visibleCount = next
            horizontalZoomFactor = candles.size.toFloat() / next
        }) { Text("＋ افقی") }
        TextButton(onClick = {
            val oldCount = visibleCount
            val next = (oldCount * 1.25f).toInt().coerceIn(minOf(20, candles.size.coerceAtLeast(1)), candles.size.coerceAtLeast(1))
            visibleStartIndex = (visibleStartIndex + oldCount - next).coerceIn(0, (candles.size - next).coerceAtLeast(0))
            visibleCount = next
            horizontalZoomFactor = candles.size.toFloat() / next
        }) { Text("－ افقی") }
        TextButton(onClick = { zoomFactor = 1f; verticalPan = 0f; visibleCount = candles.size.coerceAtLeast(1); visibleStartIndex = 0; horizontalZoomFactor = 1f }) { Text("بازنشانی") }
        Text("${String.format(java.util.Locale.US, "%.1f", horizontalZoomFactor)}× افقی", color = TextMuted, fontSize = 10.sp)
    }
    Canvas(
        modifier = Modifier.fillMaxWidth().height(chartHeight)
            .clip(RoundedCornerShape(14.dp))
            .background(Brush.linearGradient(listOf(orbitThemeColor(Color(0xFF0A1B30)), orbitThemeColor(Color(0xFF183B5B)), orbitThemeColor(Color(0xFF10263F)))))
            .pointerInput(candles, viewMinPrice, viewMaxPrice, interactionMode) {
                detectTapGestures { tap ->
                    if (onChartTap != null) { onChartTap(); return@detectTapGestures }
                    val priceFraction = (tap.y / size.height.toFloat()).coerceIn(0f, 1f).toDouble()
                    val tappedPrice = viewMaxPrice - priceFraction * visibleRange
                    val candleFraction = (tap.x / (size.width.toFloat() - axisGutterPx).coerceAtLeast(size.width.toFloat() * 0.72f)).coerceIn(0f, 0.9999f)
                    val candleIndex = (visibleStartIndex + candleFraction * visibleCount).toInt().coerceIn(0, candles.lastIndex)
                    when (interactionMode) {
                        "draw" -> onAddLevel(tappedPrice)
                        "trendline", "supportline", "resistline", "channel" -> onAddTrendPoint(candleIndex, tappedPrice)
                        else -> onSelectCandle(candleIndex)
                    }
                }
            }
            .pointerInput(chartDataKey) {
                detectTransformGestures { centroid, pan, zoom, _ ->
                    val oldCount = visibleCount.coerceAtLeast(1)
                    val plotWidthForGesture = (size.width - axisGutterPx).coerceAtLeast(size.width * 0.72f)
                    val anchorFraction = (centroid.x / plotWidthForGesture).coerceIn(0f, 1f)
                    val anchorIndex = visibleStartIndex + anchorFraction * oldCount
                    val nextCount = (oldCount.toFloat() / zoom)
                        .toInt().coerceIn(minOf(20, candles.size.coerceAtLeast(1)), candles.size.coerceAtLeast(1))
                    val nextStartFromZoom = (anchorIndex - anchorFraction * nextCount).toInt()
                    val horizontalBars = (pan.x / plotWidthForGesture * nextCount).toInt()
                    visibleCount = nextCount
                    visibleStartIndex = (nextStartFromZoom - horizontalBars)
                        .coerceIn(0, (candles.size - nextCount).coerceAtLeast(0))
                    horizontalZoomFactor = (candles.size.toFloat() / nextCount.coerceAtLeast(1)).coerceAtLeast(1f)
                    val currentRange = range / zoomFactor.toDouble()
                    verticalPan = (verticalPan + (pan.y / size.height.coerceAtLeast(1).toFloat()) * currentRange.toFloat())
                        .coerceIn((-range * 2.0).toFloat(), (range * 2.0).toFloat())
                }
            }
    ) {
        val plotWidth = (size.width - axisGutterPx).coerceAtLeast(size.width * 0.72f)
        val safeVisibleCount = visibleCount.coerceIn(1, candles.size.coerceAtLeast(1))
        val safeStartIndex = visibleStartIndex.coerceIn(0, (candles.size - safeVisibleCount).coerceAtLeast(0))
        val visibleEndIndex = (safeStartIndex + safeVisibleCount - 1).coerceAtMost(candles.lastIndex)
        val step = plotWidth / safeVisibleCount
        fun xForIndex(index: Int): Float = step * (index - safeStartIndex + 0.5f)
        val bodyWidth = (step * 0.58f).coerceAtLeast(2f)
        repeat(9) { index ->
             val yGrid = size.height * index / 8f
             val major = index % 2 == 0
             drawLine(orbitThemeColor(Color(0xFF214268)).copy(alpha = if (major) 0.78f else 0.34f), Offset(0f, yGrid), Offset(plotWidth, yGrid), if (major) 1.15f else 0.65f)
         }
         repeat(13) { index ->
             val xGrid = plotWidth * index / 12f
             drawLine(orbitThemeColor(Color(0xFF1C3C60)).copy(alpha = if (index % 3 == 0) 0.62f else 0.26f), Offset(xGrid, 0f), Offset(xGrid, size.height), if (index % 3 == 0) 1f else 0.6f)
         }
        selectedCandleIndex?.takeIf { it in candles.indices }?.let { index ->
            val selectedX = xForIndex(index)
            drawRect(
                color = orbitThemeColor(Color(0x3327B8FF)),
                topLeft = Offset(selectedX - step * 0.48f, 0f),
                size = Size(step * 0.96f, size.height)
            )
        }
        fun y(price: Double): Float {
            val normalized = ((price - viewMinPrice) / visibleRange).coerceIn(0.0, 1.0)
            return (size.height.toDouble() * (1.0 - normalized)).toFloat()
        }
        fun drawSeries(values: List<Double?>, color: Color, shift: Int = 0, stroke: Float = 1.7f) {
            for (i in 1 until values.size) {
                val a = values[i - 1]; val b = values[i]
                val ai = i - 1 + shift; val bi = i + shift
                if (a != null && b != null && ai in safeStartIndex..visibleEndIndex && bi in safeStartIndex..visibleEndIndex) {
                    drawLine(color, Offset(xForIndex(ai), y(a)), Offset(xForIndex(bi), y(b)), strokeWidth = stroke)
                }
            }
        }
        emaPeriods.distinct().forEach { period ->
            if (period > 1 && candles.size >= period) {
                val alpha = 2.0 / (period + 1.0)
                var ema = candles.first().optDouble("close", Double.NaN)
                val values = candles.mapIndexed { index, candle ->
                    val close = candle.optDouble("close", Double.NaN)
                    if (!close.isFinite()) null else {
                        ema = if (index == 0) close else close * alpha + ema * (1.0 - alpha)
                        ema
                    }
                }
                val color = when (period) {
                    20 -> orbitThemeColor(Color(0xFF42BFFF))
                    50 -> orbitThemeColor(Color(0xFFFFB454))
                    else -> orbitThemeColor(Color(0xFFB58CFF))
                }
                drawSeries(values, color, stroke = 2f)
            }
        }
        if (showIchimoku && candles.size >= 52) {
            fun mid(index: Int, period: Int): Double? {
                if (index + 1 < period) return null
                val sample = candles.subList(index - period + 1, index + 1)
                val high = sample.maxOfOrNull { it.optDouble("high", Double.NaN) } ?: return null
                val low = sample.minOfOrNull { it.optDouble("low", Double.NaN) } ?: return null
                return ((high + low) / 2.0).takeIf { it.isFinite() }
            }
            val tenkan = candles.indices.map { mid(it, 9) }
            val kijun = candles.indices.map { mid(it, 26) }
            val spanA = candles.indices.map { i ->
                if (i >= 26 && tenkan[i - 26] != null && kijun[i - 26] != null)
                    (tenkan[i - 26]!! + kijun[i - 26]!!) / 2.0 else null
            }
            val spanB = candles.indices.map { i -> if (i >= 26) mid(i - 26, 52) else null }
            val chikou = candles.map { it.optDouble("close", Double.NaN).takeIf { v -> v.isFinite() } }
            drawSeries(tenkan, orbitThemeColor(Color(0xFF35B9FF)), stroke = 1.8f)
            drawSeries(kijun, orbitThemeColor(Color(0xFFFFA64D)), stroke = 1.8f)
            drawSeries(spanA, orbitThemeColor(Color(0xFF35D6B0)), shift = 26, stroke = 1.6f)
            drawSeries(spanB, orbitThemeColor(Color(0xFFFF7185)), shift = 26, stroke = 1.6f)
            drawSeries(chikou, orbitThemeColor(Color(0xFFB58CFF)), shift = -26, stroke = 1.3f)
        }
        val axisPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.rgb(190, 211, 231)
            textSize = 23f
            textAlign = android.graphics.Paint.Align.LEFT
            typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.NORMAL)
        }
        repeat(5) { index ->
            val price = viewMaxPrice - visibleRange * index / 4.0
            val label = String.format(java.util.Locale.US, "%.5f", price).trimEnd('0').trimEnd('.')
            val baseline = (size.height * index / 4f + 8f).coerceIn(16f, size.height - 3f)
            drawContext.canvas.nativeCanvas.drawText(label, plotWidth + 5f, baseline, axisPaint)
        }

        // Auto Fibonacci retracements from the latest confirmed swing leg.
        fibonacciLevels.forEach { fib ->
            if (fib.startIndex <= visibleEndIndex && fib.endIndex >= safeStartIndex && fib.price.isFinite()) {
                val fy = y(fib.price)
                drawLine(orbitThemeColor(Color(0xFFFFD166)).copy(alpha = 0.72f), Offset(0f, fy), Offset(plotWidth, fy), strokeWidth = 1.2f)
                val labelPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                    color = android.graphics.Color.rgb(255, 209, 102)
                    textSize = 25f
                    textAlign = android.graphics.Paint.Align.RIGHT
                    typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
                }
                val priceLabel = String.format(java.util.Locale.US, "%.5f", fib.price).trimEnd('0').trimEnd('.')
                drawContext.canvas.nativeCanvas.drawText(
                    "${(fib.ratio * 100).toInt()}%  $priceLabel",
                    plotWidth - 8f,
                    (fy - 5f).coerceAtLeast(18f),
                    labelPaint
                )
            }
        }

        // Draw confirmed BOS/CHOCH levels from the broken swing to the confirming candle.
        structureMarkers.forEach { marker ->
            if (marker.startIndex <= visibleEndIndex && marker.endIndex >= safeStartIndex && marker.price.isFinite()) {
                val markerColor = if (marker.label.startsWith("SWEEP")) orbitThemeColor(Color(0xFFB58CFF)) else orbitThemeColor(Color(0xFF55A7FF))
                val startX = xForIndex(marker.startIndex.coerceIn(safeStartIndex, visibleEndIndex))
                val endX = xForIndex(marker.endIndex.coerceIn(safeStartIndex, visibleEndIndex))
                val markerY = y(marker.price)
                drawLine(markerColor.copy(alpha = 0.82f), Offset(startX, markerY), Offset(endX, markerY), strokeWidth = 2.2f)
                drawCircle(markerColor, radius = 4.5f, center = Offset(endX, markerY))
                drawLine(markerColor.copy(alpha = 0.55f), Offset(endX, markerY), Offset(endX, if (marker.bullish) markerY - 18f else markerY + 18f), strokeWidth = 1.4f)
            }
        }

        // Draw unfilled three-candle FVG zones behind price bars.
        zones.forEach { zone ->
            if (zone.startIndex in candles.indices && zone.endIndex in candles.indices &&
                zone.lowerPrice.isFinite() && zone.upperPrice.isFinite() &&
                zone.upperPrice > zone.lowerPrice) {
                val clippedStart = zone.startIndex.coerceAtLeast(safeStartIndex)
                val clippedEnd = zone.endIndex.coerceAtMost(visibleEndIndex)
                if (clippedEnd < clippedStart) return@forEach
                val left = step * (clippedStart - safeStartIndex)
                val right = step * (clippedEnd - safeStartIndex + 1)
                val top = y(zone.upperPrice)
                val bottom = y(zone.lowerPrice)
                val zoneColor = if (zone.bullish) orbitThemeColor(Color(0xFF25C995)) else orbitThemeColor(Color(0xFFFF647C))
                drawRect(
                    color = zoneColor.copy(alpha = 0.16f),
                    topLeft = Offset(left, minOf(top, bottom)),
                    size = Size((right - left).coerceAtLeast(1f), kotlin.math.abs(bottom - top).coerceAtLeast(1f))
                )
                drawLine(zoneColor.copy(alpha = 0.72f), Offset(left, top), Offset(right, top), 1.2f)
                drawLine(zoneColor.copy(alpha = 0.72f), Offset(left, bottom), Offset(right, bottom), 1.2f)
            }
        }

        candles.forEachIndexed { index, candle ->
            if (index !in safeStartIndex..visibleEndIndex) return@forEachIndexed
            val x = xForIndex(index)
            val open = candle.optDouble("open")
            val close = candle.optDouble("close")
            val high = candle.optDouble("high")
            val low = candle.optDouble("low")
            val rising = close >= open
            val candleColor = if (rising) orbitThemeColor(Color(0xFF27D6A5)) else orbitThemeColor(Color(0xFFFF647C))
             drawLine(candleColor, Offset(x, y(high)), Offset(x, y(low)), strokeWidth = 2.25f)
             val top = minOf(y(open), y(close))
             val height = maxOf(3f, kotlin.math.abs(y(open) - y(close)))
             drawRoundRect(candleColor, Offset(x - bodyWidth / 2f, top), Size(bodyWidth, height), androidx.compose.ui.geometry.CornerRadius(1.8f, 1.8f))
        }
        val livePrice = currentPrice?.takeIf { it.isFinite() && it > 0.0 }
            ?: candles.lastOrNull()?.optDouble("close", Double.NaN)?.takeIf { it.isFinite() && it > 0.0 }
        livePrice?.let { price ->
            val lineY = y(price)
            drawLine(orbitThemeColor(Color(0xFFFFD166)).copy(alpha = 0.95f), Offset(0f,lineY), Offset(plotWidth,lineY),
                strokeWidth = 2f, pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(10f,6f)))
            drawCircle(orbitThemeColor(Color(0xFFFFD166)),4.5f,Offset(plotWidth,lineY))
            val tagPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                 color = android.graphics.Color.WHITE; textSize = 20f; textAlign = android.graphics.Paint.Align.CENTER
                 typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
             }
             val priceText = String.format(java.util.Locale.US, "%.5f", price).trimEnd('0').trimEnd('.')
             val tagTop = (lineY - 15f).coerceIn(2f, size.height - 31f)
             val tagRect = android.graphics.RectF(plotWidth + 2f, tagTop, size.width - 2f, tagTop + 28f)
             drawContext.canvas.nativeCanvas.drawRoundRect(tagRect, 7f, 7f, android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.rgb(184, 135, 35) })
             drawContext.canvas.nativeCanvas.drawText(priceText, tagRect.centerX(), tagTop + 19f, tagPaint)
        }
        levels.forEach { level ->
            val lineY = y(level)
            drawLine(Warning, Offset(0f, lineY), Offset(plotWidth, lineY),
                strokeWidth = 2f)
        }
        supportLevel?.takeIf { it.isFinite() && it > 0.0 }?.let { level ->
            val lineY = y(level)
            drawLine(orbitThemeColor(Color(0xFF35D6B0)), Offset(0f, lineY), Offset(plotWidth, lineY), strokeWidth = 2.4f)
        }
        resistanceLevel?.takeIf { it.isFinite() && it > 0.0 }?.let { level ->
            val lineY = y(level)
            drawLine(orbitThemeColor(Color(0xFFFF9A62)), Offset(0f, lineY), Offset(plotWidth, lineY), strokeWidth = 2.4f)
        }
        // Liquidity is inferred from repeated confirmed swing pivots, not live order-book data.
        liquidityLevels.forEach { level ->
            val lineY = y(level)
            drawLine(orbitThemeColor(Color(0xFFB58CFF)), Offset(0f, lineY), Offset(plotWidth, lineY),
                strokeWidth = 1.8f, pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(9f, 6f)))
        }
        trendLines.forEach { line ->
             val startX = xForIndex(line.startIndex.coerceIn(safeStartIndex, visibleEndIndex))
             val endX = xForIndex(line.endIndex.coerceIn(safeStartIndex, visibleEndIndex))
             val startY = y(line.startPrice); val endY = y(line.endPrice)
             val lineColor = when (line.style) { "support" -> orbitThemeColor(Color(0xFF35D6A4)); "resistance" -> orbitThemeColor(Color(0xFFFF7185)); "channel" -> orbitThemeColor(Color(0xFFB58CFF)); else -> orbitThemeColor(Color(0xFF42BFFF)) }
             drawLine(lineColor, Offset(startX, startY), Offset(endX, endY), strokeWidth = if (line.style == "channel") 2.1f else 2.7f,
                 pathEffect = if (line.style == "channel") androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(12f, 6f)) else null)
             drawCircle(lineColor, 4.2f, Offset(startX, startY)); drawCircle(lineColor, 4.2f, Offset(endX, endY))
         }
        signal?.let { analysis ->
            val overlays = listOf(
                Triple("entry", orbitThemeColor(Color(0xFF1769AA)), 3f),
                Triple("stop_loss", orbitThemeColor(Color(0xFFD9485F)), 2.5f),
                Triple("take_profit_1", orbitThemeColor(Color(0xFF16845B)), 2.5f),
                Triple("take_profit_2", orbitThemeColor(Color(0xFF0D9488)), 2.5f),
                Triple("take_profit_3", orbitThemeColor(Color(0xFF0A7F78)), 2.5f)
            )
            overlays.forEach { (field, color, width) ->
                if (!analysis.isNull(field)) {
                    val price = analysis.optDouble(field)
                    if (price.isFinite() && price > 0.0) {
                        val lineY = y(price)
                        drawLine(color, Offset(0f, lineY), Offset(plotWidth, lineY),
                            strokeWidth = width)
                        val shortLabel = when (field) {
                            "entry" -> "E"
                            "stop_loss" -> "SL"
                            "take_profit_1" -> "TP1"
                            "take_profit_2" -> "TP2"
                            else -> "TP3"
                        }
                        val tagPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                            this.color = when (field) {
                                "entry" -> android.graphics.Color.rgb(23, 105, 170)
                                "stop_loss" -> android.graphics.Color.rgb(217, 72, 95)
                                "take_profit_1" -> android.graphics.Color.rgb(22, 132, 91)
                                "take_profit_2" -> android.graphics.Color.rgb(13, 148, 136)
                                else -> android.graphics.Color.rgb(10, 127, 120)
                            }
                            textSize = 22f
                            textAlign = android.graphics.Paint.Align.LEFT
                            typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
                        }
                        val labelY = lineY.coerceIn(18f, size.height - 4f)
                        drawContext.canvas.nativeCanvas.drawText(shortLabel, plotWidth + 5f, labelY, tagPaint)
                    }
                }
            }
        }
        selectedCandleIndex?.takeIf { it in candles.indices }?.let { index ->
            val candleX = xForIndex(index)
            val closeY = y(candles[index].optDouble("close"))
            drawLine(orbitThemeColor(Color(0xFF8BDFFF)), Offset(candleX, 0f), Offset(candleX, size.height),
                strokeWidth = 1.4f)
            drawLine(orbitThemeColor(Color(0xFF8BDFFF)), Offset(0f, closeY), Offset(plotWidth, closeY),
                strokeWidth = 1.2f)
            drawCircle(orbitThemeColor(Color(0xFF8BDFFF)), radius = 4.5f, center = Offset(candleX, closeY))
            drawCircle(orbitThemeColor(Color(0xFF8BDFFF)).copy(alpha = 0.22f), radius = 9f, center = Offset(candleX, closeY))
        }
        drawRoundRect(
            color = orbitThemeColor(Color(0xFF244568)),
            topLeft = Offset(0f, 0f),
            size = size,
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(14.dp.toPx()),
            style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.dp.toPx())
        )
    }
    }
}


private fun tradingViewSymbol(symbol: String): String = when (symbol.uppercase()) {
    "XAUUSD" -> "OANDA:XAUUSD"
    "US30" -> "CAPITALCOM:US30"
    "NAS100" -> "CAPITALCOM:US100"
    "BTCUSDT" -> "BINANCE:BTCUSDT"
    "ETHUSDT" -> "BINANCE:ETHUSDT"
    "EURUSD" -> "OANDA:EURUSD"
    "GBPUSD" -> "OANDA:GBPUSD"
    "USDJPY" -> "OANDA:USDJPY"
    else -> symbol.uppercase()
}

private fun tradingViewInterval(timeframe: String): String = when (timeframe) {
    "1m" -> "1"
    "5m" -> "5"
    "15m" -> "15"
    "1h" -> "60"
    "4h" -> "240"
    "1d" -> "1D"
    else -> "60"
}

@Composable
private fun TradingViewChart(symbol: String, interval: String) {
    val configKey = "$symbol|$interval"
    AndroidView(
        modifier = Modifier.fillMaxWidth().height(430.dp),
        factory = { context ->
            WebView(context).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.javaScriptCanOpenWindowsAutomatically = false
                settings.setSupportMultipleWindows(false)
                webViewClient = WebViewClient()
                isVerticalScrollBarEnabled = false
                isHorizontalScrollBarEnabled = false
                setBackgroundColor(android.graphics.Color.rgb(16, 27, 45))
                tag = configKey
                loadDataWithBaseURL(
                    "https://www.tradingview.com/",
                    tradingViewHtml(symbol, interval),
                    "text/html",
                    "UTF-8",
                    null
                )
            }
        },
        update = { webView ->
            if (webView.tag != configKey) {
                webView.tag = configKey
                webView.loadDataWithBaseURL(
                    "https://www.tradingview.com/",
                    tradingViewHtml(symbol, interval),
                    "text/html",
                    "UTF-8",
                    null
                )
            }
        }
    )
}

private fun tradingViewHtml(symbol: String, interval: String): String {
    val config = JSONObject()
        .put("autosize", true)
        .put("symbol", symbol)
        .put("interval", interval)
        .put("timezone", "exchange")
        .put("theme", "dark")
        .put("style", "1")
        .put("locale", "en")
        .put("withdateranges", true)
        .put("hide_side_toolbar", false)
        .put("allow_symbol_change", true)
        .put("save_image", false)
        .put("calendar", false)
        .put("details", false)
        .put("hotlist", false)
        .put("support_host", "https://www.tradingview.com")
    return """
        <!doctype html>
        <html>
        <head>
          <meta name="viewport" content="width=device-width, initial-scale=1, maximum-scale=1">
          <style>
            html, body { margin:0; padding:0; width:100%; height:100%; overflow:hidden; background:#101b2d; }
            .tradingview-widget-container { width:100%; height:100%; }
            .tradingview-widget-container__widget { width:100%; height:calc(100% - 28px); }
            .tradingview-widget-copyright { height:24px; padding-top:4px; font:10px Arial,sans-serif; text-align:center; color:#9aa8b8; }
            .tradingview-widget-copyright a { color:#35d0a0; text-decoration:none; }
          </style>
        </head>
        <body>
          <div class="tradingview-widget-container">
            <div class="tradingview-widget-container__widget"></div>
            <div class="tradingview-widget-copyright">
              <a href="https://www.tradingview.com/" target="_blank" rel="noopener">نمودار با TradingView</a>
            </div>
            <script type="text/javascript" src="https://s3.tradingview.com/external-embedding/embed-widget-advanced-chart.js" async>
              $config
            </script>
          </div>
        </body>
        </html>
    """.trimIndent()
}


private data class OrbitMarketPattern(
    val divergence: String, val divergenceDetail: String,
    val trap: String, val trapDetail: String,
    val breakout: String, val breakoutDetail: String
)

private fun analyzeOrbitMarketPatterns(candles: List<JSONObject>): OrbitMarketPattern {
    val bars = candles.mapNotNull { c ->
        val o = c.optDouble("open", Double.NaN); val h = c.optDouble("high", Double.NaN)
        val l = c.optDouble("low", Double.NaN); val close = c.optDouble("close", Double.NaN)
        if (o.isFinite() && h.isFinite() && l.isFinite() && close.isFinite() &&
            close > 0.0 && h >= l && l > 0.0) doubleArrayOf(o, h, l, close) else null
    }
    if (bars.size < 35) return OrbitMarketPattern(
        "داده ناکافی", "برای بررسی واگرایی حداقل ۳۵ کندل معتبر لازم است.",
        "داده ناکافی", "برای تشخیص تله، کندل‌های کافی در دسترس نیست.",
        "داده ناکافی", "برای ارزیابی شکست سطح، حداقل ۳۵ کندل معتبر لازم است."
    )
    val closes = bars.map { it[3] }
    val gains = mutableListOf<Double>(); val losses = mutableListOf<Double>()
    for (i in 1 until closes.size) {
        val d = closes[i] - closes[i - 1]; gains += maxOf(d, 0.0); losses += maxOf(-d, 0.0)
    }
    val rsi = MutableList(closes.size) { Double.NaN }
    var ag = gains.take(14).average(); var al = losses.take(14).average()
    rsi[14] = if (al == 0.0) 100.0 else 100.0 - 100.0 / (1.0 + ag / al)
    for (i in 15 until closes.size) {
        ag = (ag * 13.0 + gains[i - 1]) / 14.0; al = (al * 13.0 + losses[i - 1]) / 14.0
        rsi[i] = if (al == 0.0) 100.0 else 100.0 - 100.0 / (1.0 + ag / al)
    }
    fun ema(values: List<Double>, period: Int): List<Double> {
        val out = MutableList(values.size) { Double.NaN }; if (values.size < period) return out
        var e = values.take(period).average(); out[period - 1] = e
        val alpha = 2.0 / (period + 1.0)
        for (i in period until values.size) { e = values[i] * alpha + e * (1.0 - alpha); out[i] = e }
        return out
    }
    val e12 = ema(closes, 12); val e26 = ema(closes, 26)
    val macd = closes.indices.map { i -> if (e12[i].isFinite() && e26[i].isFinite()) e12[i] - e26[i] else Double.NaN }
    val lows = (2 until bars.lastIndex).filter { i ->
        bars[i][2] <= bars[i-1][2] && bars[i][2] < bars[i-2][2] &&
            bars[i][2] <= bars[i+1][2] && bars[i][2] < bars[i+2][2]
    }.takeLast(2)
    val highs = (2 until bars.lastIndex).filter { i ->
        bars[i][1] >= bars[i-1][1] && bars[i][1] > bars[i-2][1] &&
            bars[i][1] >= bars[i+1][1] && bars[i][1] > bars[i+2][1]
    }.takeLast(2)
    var div = "واگرایی مشخصی تأیید نشد"
    var divDetail = "در دو پیوت اخیر اختلاف روشن قیمت با RSI/MACD دیده نشد."
    if (lows.size == 2) {
        val a = lows[0]; val b = lows[1]
        val pos = bars[b][2] < bars[a][2] &&
            ((rsi[b].isFinite() && rsi[a].isFinite() && rsi[b] > rsi[a] + 2.0) ||
             (macd[b].isFinite() && macd[a].isFinite() && macd[b] > macd[a]))
        val hidden = bars[b][2] > bars[a][2] && rsi[b].isFinite() && rsi[a].isFinite() && rsi[b] < rsi[a] - 2.0
        if (pos) { div = "واگرایی مثبت"; divDetail = "کف قیمت پایین‌تر و کف RSI یا MACD بالاتر است؛ تأیید کندل بعدی لازم است." }
        else if (hidden) { div = "واگرایی مخفی مثبت"; divDetail = "کف قیمت بالاتر و کف RSI پایین‌تر است؛ احتمال ادامه روند، نه سیگنال قطعی." }
    }
    if (div == "واگرایی مشخصی تأیید نشد" && highs.size == 2) {
        val a = highs[0]; val b = highs[1]
        val neg = bars[b][1] > bars[a][1] &&
            ((rsi[b].isFinite() && rsi[a].isFinite() && rsi[b] < rsi[a] - 2.0) ||
             (macd[b].isFinite() && macd[a].isFinite() && macd[b] < macd[a]))
        val hidden = bars[b][1] < bars[a][1] && rsi[b].isFinite() && rsi[a].isFinite() && rsi[b] > rsi[a] + 2.0
        if (neg) { div = "واگرایی منفی"; divDetail = "سقف قیمت بالاتر و سقف RSI یا MACD پایین‌تر است؛ تأیید کندل بعدی لازم است." }
        else if (hidden) { div = "واگرایی مخفی منفی"; divDetail = "سقف قیمت پایین‌تر و سقف RSI بالاتر است؛ احتمال ادامه روند نزولی، نه سیگنال قطعی." }
    }
    val last = bars.lastIndex; val prior = bars.subList((last - 20).coerceAtLeast(0), last)
    val ph = prior.maxOfOrNull { it[1] } ?: Double.NaN; val pl = prior.minOfOrNull { it[2] } ?: Double.NaN
    val x = bars[last]
    val bearTrap = ph.isFinite() && x[1] > ph && x[3] < ph
    val bullTrap = pl.isFinite() && x[2] < pl && x[3] > pl
    val trap = when { bearTrap -> "تله خریداران محتمل (Bull Trap)"; bullTrap -> "تله فروشندگان محتمل (Bear Trap)"; else -> "تله‌ای در آخرین کندل دیده نشد" }
    val trapDetail = when { bearTrap -> "سقف ۲۰ کندل قبلی شکسته شد اما کندل آخر زیر آن بسته شد؛ تأیید بعدی لازم است."
        bullTrap -> "کف ۲۰ کندل قبلی شکسته شد اما کندل آخر بالای آن بسته شد؛ تأیید بعدی لازم است."
        else -> "شکست سطح ۲۰ کندل قبلی و بازگشت قیمت در آخرین کندل ثبت نشد." }
    // Classify the latest candle against the preceding 20-candle range.
    // A wick through a level followed by a close back inside is a rejected (false) breakout.
    val breakout = when {
        bearTrap -> "شکست جعلی صعودی محتمل"
        bullTrap -> "شکست جعلی نزولی محتمل"
        x[3] > ph -> "شکست صعودی؛ هنوز نیازمند تأیید"
        x[3] < pl -> "شکست نزولی؛ هنوز نیازمند تأیید"
        else -> "شکست معتبری تأیید نشد"
    }
    val breakoutDetail = when {
        bearTrap -> "قیمت از سقف ۲۰ کندل قبل عبور کرد اما زیر سطح بسته شد؛ احتمال برگشت به محدوده وجود دارد."
        bullTrap -> "قیمت از کف ۲۰ کندل قبل پایین رفت اما بالای سطح بسته شد؛ احتمال برگشت به محدوده وجود دارد."
        x[3] > ph -> "آخرین بسته‌شدن بالای سقف محدوده ۲۰ کندلی است؛ برای تأیید، بسته‌شدن کندل بعدی و بررسی تایم‌فریم بالاتر لازم است."
        x[3] < pl -> "آخرین بسته‌شدن زیر کف محدوده ۲۰ کندلی است؛ برای تأیید، بسته‌شدن کندل بعدی و بررسی تایم‌فریم بالاتر لازم است."
        else -> "آخرین بسته‌شدن داخل محدوده ۲۰ کندلی است و عبور و بازگشت واضحی در این کندل ثبت نشد."
    }
    return OrbitMarketPattern(div, divDetail, trap, trapDetail, breakout, breakoutDetail)
}

private fun formatPublishedAt(raw: String): String {
    if (raw.isBlank() || raw == "null") return "زمان انتشار نامشخص"
    return runCatching {
        val instant = Instant.parse(raw)
        val formatter = DateTimeFormatter.ofPattern("yyyy/MM/dd HH:mm")
            .withZone(ZoneId.systemDefault())
        formatter.format(instant) + " • زمان محلی"
    }.getOrElse { raw }
}

@Composable
private fun OrbitShortcut(icon: String, title: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Card(
        modifier = modifier.height(92.dp).clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = Color.Transparent),
        shape = RoundedCornerShape(18.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 3.dp)
    ) {
        Box(
            Modifier.fillMaxSize().background(
                Brush.linearGradient(
                    listOf(orbitThemeColor(Color(0xFF15385D)), orbitThemeColor(Color(0xFF102541)), orbitThemeColor(Color(0xFF09172B)))
                )
            ).padding(horizontal = 5.dp, vertical = 9.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                Box(
                    Modifier.size(34.dp).clip(RoundedCornerShape(12.dp))
                        .background(orbitThemeColor(Color(0xFF12365A))),
                    contentAlignment = Alignment.Center
                ) {
                    Text(icon, color = AccentCyan, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                }
                Text(
                    title,
                    color = orbitThemeColor(Color(0xFFEAF4FF)),
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1
                )
            }
        }
    }
}

@Composable
private fun OrbitMenuTile(icon: String, title: String, subtitle: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Card(
        modifier = modifier.height(122.dp).clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = Color.Transparent),
        shape = RoundedCornerShape(19.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 5.dp)
    ) {
        Box(
            Modifier.fillMaxSize().background(
                Brush.linearGradient(listOf(orbitThemeColor(Color(0xFF17416B)), orbitThemeColor(Color(0xFF102541)), orbitThemeColor(Color(0xFF0B1A30))))
            ).padding(13.dp)
        ) {
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.SpaceBetween) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.size(39.dp).clip(RoundedCornerShape(13.dp))
                            .background(orbitThemeColor(Color(0xFF12365A))),
                        contentAlignment = Alignment.Center
                    ) {
                        if (title == "تکنیکال") TechnicalAnalysisIcon(Modifier.size(36.dp))
                        else Text(icon, color = AccentCyan, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                    }
                    Text("↗", color = orbitThemeColor(Color(0xFF78BFEA)), fontSize = 17.sp, fontWeight = FontWeight.Bold)
                }
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(title, color = TextMain, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    Text(subtitle, color = TextMuted, fontSize = 9.sp, maxLines = 1)
                }
            }
        }
    }
}


private data class OrbitCorrelationRow(val symbol: String, val correlation: Double?, val samples: Int)

@Composable
private fun OrbitCorrelationPage(symbol: String, timeframe: String) {
    var rows by remember(symbol, timeframe) { mutableStateOf<List<OrbitCorrelationRow>>(emptyList()) }
    var loading by remember(symbol, timeframe) { mutableStateOf(true) }
    var message by remember(symbol, timeframe) { mutableStateOf("در حال دریافت داده‌ها…") }
    LaunchedEffect(symbol, timeframe) {
        loading = true; rows = emptyList()
        try {
            val result = withContext(Dispatchers.IO) {
                val rawBase = Api.candles(symbol, timeframe, 120)
                val base = (0 until rawBase.length()).mapNotNull { rawBase.optJSONObject(it) }
                val baseCloses = base.mapNotNull { c ->
                    val stamp = c.optString("timestamp").ifBlank { c.optString("time") }
                    val close = c.optDouble("close", Double.NaN)
                    if (stamp.isNotBlank() && close.isFinite() && close > 0) stamp to close else null
                }
                val baseReturns = baseCloses.zipWithNext().associate { (a,b) -> b.first to (b.second/a.second-1.0) }
                listOf("EURUSD","GBPUSD","USDJPY","USOIL","UKOIL","US30","NAS100","BTCUSDT").filter { it != symbol }.map { peer ->
                    try {
                        val raw = Api.candles(peer, timeframe, 120)
                        val closes = (0 until raw.length()).mapNotNull { raw.optJSONObject(it) }.mapNotNull { c ->
                            val stamp = c.optString("timestamp").ifBlank { c.optString("time") }
                            val close = c.optDouble("close", Double.NaN)
                            if (stamp.isNotBlank() && close.isFinite() && close > 0) stamp to close else null
                        }
                        val returns = closes.zipWithNext().associate { (a,b) -> b.first to (b.second/a.second-1.0) }
                        val shared = baseReturns.keys.intersect(returns.keys).sorted()
                        val x = shared.mapNotNull { baseReturns[it] }; val y = shared.mapNotNull { returns[it] }
                        val n = minOf(x.size,y.size)
                        val corr = if (n >= 20) {
                            val mx=x.average(); val my=y.average()
                            val dx=kotlin.math.sqrt(x.sumOf { (it-mx)*(it-mx) })
                            val dy=kotlin.math.sqrt(y.sumOf { (it-my)*(it-my) })
                            val cov=x.indices.sumOf { (x[it]-mx)*(y[it]-my) }
                            if(dx>0 && dy>0) (cov/(dx*dy)).coerceIn(-1.0,1.0) else null
                        } else null
                        OrbitCorrelationRow(peer,corr,n)
                    } catch (_: Exception) { OrbitCorrelationRow(peer,null,0) }
                }.sortedByDescending { kotlin.math.abs(it.correlation ?: 0.0) }
            }
            rows=result
            message=if(result.any { it.correlation != null }) "ضریب پیرسون از بازدهی کندل‌های هم‌زمان • " + timeframe else "داده هم‌زمان کافی برای محاسبه معتبر دریافت نشد."
        } catch(e:Exception) { message="دریافت داده ناموفق بود: " + (e.message ?: "خطای نامشخص") }
        finally { loading=false }
    }
    Card(Modifier.fillMaxWidth(),colors=CardDefaults.cardColors(containerColor=orbitThemeColor(Color(0xFF0D1D34))),shape=RoundedCornerShape(22.dp)) {
        Column(Modifier.fillMaxWidth().padding(16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
            Text("موتور همبستگی نمادها",color=AccentCyan,fontSize=18.sp,fontWeight=FontWeight.ExtraBold)
            Text("نماد مبنا: "+symbol+" • تایم‌فریم: "+timeframe,color=TextMain,fontSize=12.sp,fontWeight=FontWeight.Bold)
            Text("محاسبه مستقل ضریب پیرسون از تغییرات قیمت در زمان‌های مشترک؛ این بخش سیگنال ورود را تغییر نمی‌دهد.",color=TextMuted,fontSize=10.sp)
            if(loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(message,color=TextMuted,fontSize=10.sp)
            rows.forEach { row ->
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(row.symbol,color=TextMain,fontWeight=FontWeight.Bold,fontSize=12.sp)
                        Text(if(row.samples>0) "نمونه مشترک: "+row.samples else "داده هم‌زمان ناکافی",color=TextMuted,fontSize=9.sp)
                    }
                    val c=row.correlation
                    val label=when { c==null -> "—"; c>=0.65 -> "هم‌جهت قوی"; c>=0.30 -> "هم‌جهت"; c<=-0.65 -> "خلاف‌جهت قوی"; c<=-0.30 -> "خلاف‌جهت"; else -> "ضعیف" }
                    Text(if(c==null) label else String.format(java.util.Locale.US,"%.2f",c)+"  "+label,
                        color=when { c==null -> TextMuted; c>=0.30 -> Mint; c<=-0.30 -> Warning; else -> TextMain },fontSize=10.sp,fontWeight=FontWeight.Bold)
                }
                Divider(color=BorderBlue)
            }
            Text("همبستگی رابطه تاریخی است، نه تضمین آینده. EURUSD فقط نماینده غیرمستقیم دلار است؛ DXY رسمی در این نسخه موجود نیست.",color=TextMuted,fontSize=9.sp)
        }
    }
}


private data class OrbitSentimentItem(val title:String,val source:String,val publishedAt:String,val score:Int)

@Composable
private fun OrbitMarketSentimentPage() {
    var items by remember { mutableStateOf<List<OrbitSentimentItem>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var message by remember { mutableStateOf("در حال دریافت تیترهای منابع رسمی…") }
    var updatedAt by remember { mutableStateOf("") }
    var sourceCount by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        loading = true
        try {
            val result = withContext(Dispatchers.IO) { Api.forexNews(limit = 100, refresh = true, topic = "all") }
            val raw = result.optJSONArray("items") ?: org.json.JSONArray()
            val positive = listOf("growth", "strong", "surge", "rise", "higher", "record", "beat", "improve", "resilient", "support", "easing", "cut", "stimulus", "optimism")
            val negative = listOf("recession", "weak", "fall", "drop", "decline", "miss", "crisis", "risk", "uncertainty", "war", "sanction", "shock", "inflation", "hawkish", "tighten")
            val parsed = (0 until raw.length()).mapNotNull { i ->
                val row = raw.optJSONObject(i) ?: return@mapNotNull null
                val title = row.optString("title").trim()
                if (title.isBlank()) return@mapNotNull null
                val normalized = title.lowercase()
                val pos = positive.sumOf { word -> Regex("\\b" + Regex.escape(word) + "\\b").findAll(normalized).count() }
                val neg = negative.sumOf { word -> Regex("\\b" + Regex.escape(word) + "\\b").findAll(normalized).count() }
                OrbitSentimentItem(title, row.optString("source", "منبع رسمی"), row.optString("published_at"), (pos-neg).coerceIn(-3,3))
            }
            items = parsed
            sourceCount = parsed.map { it.source }.distinct().size
            updatedAt = result.optString("updated_at").takeIf { it.isNotBlank() && it != "null" } ?: ""
            message = when {
                result.optBoolean("stale", false) -> "هشدار: داده‌های ذخیره‌شده و قدیمی نمایش داده شده‌اند."
                parsed.size < 5 || sourceCount < 2 -> "تعداد تیترها یا تنوع منابع برای برآورد احساسات کافی نیست."
                else -> "برآورد لحن تیترهای خبری؛ نه سنجش مستقیم سفارش‌ها یا موقعیت معامله‌گران."
            }
        } catch (e: Exception) {
            items = emptyList()
            message = "داده احساسات در دسترس نیست: " + (e.message ?: "خطای نامشخص")
        } finally { loading = false }
    }
    val score = items.sumOf { it.score }
    val sufficient = items.size >= 5 && sourceCount >= 2
    val tone = when {
        !sufficient -> "داده کافی نیست"
        score >= 3 -> "لحن خبری مثبت"
        score <= -3 -> "لحن خبری منفی"
        else -> "لحن خبری خنثی / ترکیبی"
    }
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = orbitThemeColor(Color(0xFF0D1D34))), shape = RoundedCornerShape(22.dp)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("سنجش احساسات بازار", color = AccentCyan, fontSize = 18.sp, fontWeight = FontWeight.ExtraBold)
            Text("تحلیل مستقل لحن تیترهای منابع رسمی بانک‌های مرکزی", color = TextMain, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            Text(tone, color = if (!sufficient) Warning else if (score >= 3) Mint else if (score <= -3) orbitThemeColor(Color(0xFFFF7888)) else TextMain, fontSize = 17.sp, fontWeight = FontWeight.Bold)
            Text("تیترهای بررسی‌شده: " + items.size + "  •  منابع مستقل: " + sourceCount, color = TextMuted, fontSize = 10.sp)
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(message, color = TextMuted, fontSize = 10.sp)
            if (updatedAt.isNotBlank()) Text("آخرین دریافت: " + updatedAt, color = TextMuted, fontSize = 9.sp)
            items.take(12).forEach { item ->
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(item.title, color = TextMain, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                    Text(item.source + if (item.publishedAt.isNotBlank()) " • " + item.publishedAt else "", color = TextMuted, fontSize = 9.sp)
                }
                Divider(color = BorderBlue)
            }
            Text("محدودیت روش: امتیاز از واژگان تیترها به‌دست می‌آید و جهت اثر اقتصادی خبر را نمی‌فهمد؛ این نتیجه احساسات واقعی خریداران/فروشندگان یا درصد احتمال قیمت نیست و در موتور سیگنال‌دهی استفاده نمی‌شود.", color = Warning, fontSize = 9.sp)
        }
    }
}

private data class OrbitHourStat(val hour:Int,val avgMovePct:Double,val samples:Int)

@Composable
private fun OrbitGoldenHoursPage(symbol:String) {
    var stats by remember(symbol) { mutableStateOf<List<OrbitHourStat>>(emptyList()) }
    var loading by remember(symbol) { mutableStateOf(true) }
    var message by remember(symbol) { mutableStateOf("در حال تحلیل تاریخچه یک‌ساعته…") }
    LaunchedEffect(symbol) {
        loading=true; stats=emptyList()
        try {
            val calculated=withContext(Dispatchers.IO) {
                val raw=Api.candles(symbol,"1h",500)
                val candles=(0 until raw.length()).mapNotNull { raw.optJSONObject(it) }
                val groups=mutableMapOf<Int,MutableList<Double>>()
                candles.zipWithNext().forEach { (prev,current) ->
                    val stamp=current.optString("timestamp").ifBlank { current.optString("time") }
                    val close=current.optDouble("close",Double.NaN); val prior=prev.optDouble("close",Double.NaN)
                    if(stamp.isBlank() || !close.isFinite() || !prior.isFinite() || close<=0 || prior<=0) return@forEach
                    val instant=try { java.time.Instant.parse(stamp) } catch(_:Exception) {
                        try { java.time.OffsetDateTime.parse(stamp).toInstant() } catch(_:Exception) { null }
                    } ?: return@forEach
                    val hour=instant.atZone(java.time.ZoneId.systemDefault()).hour
                    groups.getOrPut(hour){mutableListOf()}.add(kotlin.math.abs((close/prior-1.0)*100.0))
                }
                groups.map { (h,m) -> OrbitHourStat(h,m.average(),m.size) }.filter { it.samples>=3 }.sortedByDescending { it.avgMovePct }
            }
            stats=calculated
            message=if(calculated.isEmpty()) "تاریخچه کافی برای رتبه‌بندی ساعت‌ها وجود ندارد." else "نمونه‌های معتبر: "+calculated.sumOf { it.samples }+" • ساعت دستگاه"
        } catch(e:Exception) { message="دریافت تاریخچه ناموفق بود: "+(e.message ?: "خطای نامشخص") }
        finally { loading=false }
    }
    Card(Modifier.fillMaxWidth(),colors=CardDefaults.cardColors(containerColor=orbitThemeColor(Color(0xFF0D1D34))),shape=RoundedCornerShape(22.dp)) {
        Column(Modifier.fillMaxWidth().padding(16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
            Text("تشخیص ساعت‌های طلایی بازار",color=AccentCyan,fontSize=18.sp,fontWeight=FontWeight.ExtraBold)
            Text("نماد: "+symbol+" • کندل یک‌ساعته • منطقه زمانی دستگاه",color=TextMain,fontSize=11.sp,fontWeight=FontWeight.Bold)
            Text("رتبه‌بندی مستقل ساعت‌ها بر اساس میانگین قدرمطلق تغییر قیمت؛ این آمار به معنی سودآوری یا نقدشوندگی قطعی نیست.",color=TextMuted,fontSize=10.sp)
            if(loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(message,color=TextMuted,fontSize=10.sp)
            stats.take(10).forEachIndexed { index,stat ->
                Column(verticalArrangement=Arrangement.spacedBy(4.dp)) {
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                        Text((index+1).toString()+". "+String.format(java.util.Locale.US,"%02d:00",stat.hour),color=TextMain,fontSize=12.sp,fontWeight=FontWeight.Bold)
                        Text(String.format(java.util.Locale.US,"%.3f",stat.avgMovePct)+"٪ میانگین نوسان • "+stat.samples+" نمونه",color=AccentCyan,fontSize=10.sp)
                    }
                    Box(Modifier.fillMaxWidth().height(7.dp).clip(RoundedCornerShape(8.dp)).background(orbitThemeColor(Color(0xFF1B3048)))) {
                        val max=stats.firstOrNull()?.avgMovePct ?: 1.0
                        Box(Modifier.fillMaxWidth((stat.avgMovePct/max).toFloat().coerceIn(0f,1f)).fillMaxHeight().background(if(index<3) Mint else orbitThemeColor(Color(0xFF3B83B9))))
                    }
                }
            }
            Text("ساعات بر اساس منطقه زمانی گوشی نمایش داده می‌شوند. رتبه‌بندی فقط از داده تاریخی همان نماد به‌دست می‌آید.",color=TextMuted,fontSize=9.sp)
        }
    }
}
