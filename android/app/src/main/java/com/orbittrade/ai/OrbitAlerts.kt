package com.orbittrade.ai
import android.Manifest
import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.CoroutineWorker
import androidx.work.Constraints
import androidx.work.NetworkType
import androidx.work.OutOfQuotaPolicy
import androidx.work.BackoffPolicy
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.orbittrade.ai.data.Api
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
private const val ALERT_PREFS = "orbit_price_alerts"
private const val ALERTS_KEY = "items"
private const val ALERT_CHANNEL = "orbit_market_alerts"
private val ALERT_EVENT_LOCK = Any()
private fun prefs(c: Context) = c.getSharedPreferences(ALERT_PREFS, Context.MODE_PRIVATE)
private fun readAlerts(c: Context): MutableList<JSONObject> {
 val a = runCatching { JSONArray(prefs(c).getString(ALERTS_KEY,"[]") ?: "[]") }.getOrElse { JSONArray() }
 return MutableList(a.length()) { a.optJSONObject(it) ?: JSONObject() }
}
private fun saveAlerts(c: Context, items: List<JSONObject>) {
 val a=JSONArray(); items.forEach { a.put(it) }; prefs(c).edit().putString(ALERTS_KEY,a.toString()).apply()
}
private fun notifyOrbit(c: Context,title:String,body:String,id:Int): Boolean {
 val soundEnabled = prefs(c).getBoolean("sound_enabled",true)
 val channelId = if(soundEnabled) "${ALERT_CHANNEL}_sound" else "${ALERT_CHANNEL}_silent"
 if(Build.VERSION.SDK_INT>=26) {
  val m=c.getSystemService(NotificationManager::class.java)
  val soundChannel=NotificationChannel("${ALERT_CHANNEL}_sound","هشدارهای بازار ORBIT • با صدا",NotificationManager.IMPORTANCE_HIGH)
  val silentChannel=NotificationChannel("${ALERT_CHANNEL}_silent","هشدارهای بازار ORBIT • بی‌صدا",NotificationManager.IMPORTANCE_HIGH)
  silentChannel.setSound(null,null)
  m.createNotificationChannel(soundChannel)
  m.createNotificationChannel(silentChannel)
 }
 if(Build.VERSION.SDK_INT>=33 && c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED) return false
 if(!NotificationManagerCompat.from(c).areNotificationsEnabled()) return false
 val builder=NotificationCompat.Builder(c,channelId).setSmallIcon(android.R.drawable.ic_dialog_info)
  .setContentTitle(title).setContentText(body).setStyle(NotificationCompat.BigTextStyle().bigText(body))
  .setPriority(NotificationCompat.PRIORITY_HIGH).setAutoCancel(true)
 if(Build.VERSION.SDK_INT<26) builder.setDefaults(if(soundEnabled) NotificationCompat.DEFAULT_ALL
  else (NotificationCompat.DEFAULT_LIGHTS or NotificationCompat.DEFAULT_VIBRATE))
 NotificationManagerCompat.from(c).notify(id,builder.build())
 return true
}
fun requestOrbitImmediateScan(c:Context) {
 val constraints=Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
 val immediate=OneTimeWorkRequestBuilder<OrbitPriceAlertWorker>()
  .setConstraints(constraints)
  .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
  .setBackoffCriteria(BackoffPolicy.EXPONENTIAL,30,TimeUnit.SECONDS)
  .addTag("orbit-price-alerts").addTag("orbit-price-alerts-immediate").build()
 WorkManager.getInstance(c).enqueueUniqueWork("orbit-price-alerts-immediate",ExistingWorkPolicy.KEEP,immediate)
}
fun scheduleOrbitPriceAlerts(c:Context) {
 val manager=WorkManager.getInstance(c)
 requestOrbitImmediateScan(c)
 val constraints=Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
 val req=PeriodicWorkRequestBuilder<OrbitPriceAlertWorker>(15,TimeUnit.MINUTES)
  .setConstraints(constraints).setBackoffCriteria(BackoffPolicy.EXPONENTIAL,30,TimeUnit.SECONDS)
  .addTag("orbit-price-alerts").build()
 manager.enqueueUniquePeriodicWork("orbit-price-alerts",ExistingPeriodicWorkPolicy.UPDATE,req)
}
private const val ALERT_FOREGROUND_CHANNEL = "orbit_market_scan_foreground"
private const val ALERT_FOREGROUND_NOTIFICATION_ID = 7302

class OrbitPriceAlertWorker(c:Context,p:WorkerParameters):CoroutineWorker(c,p) {
  // Expedited WorkManager jobs must provide a real foreground notification.
  // Without this override CoroutineWorker throws IllegalStateException("Not implemented")
  // when WorkManager promotes the immediate scan to a foreground service.
  override suspend fun getForegroundInfo(): ForegroundInfo {
   val context = applicationContext
   if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
    val manager = context.getSystemService(NotificationManager::class.java)
    val channel = NotificationChannel(
     ALERT_FOREGROUND_CHANNEL,
     "پایش پس‌زمینه ORBIT",
     NotificationManager.IMPORTANCE_LOW
    ).apply {
     description = "اعلان فعال‌بودن پایش بازار و بررسی هشدارهای قیمت"
     setShowBadge(false)
    }
    manager.createNotificationChannel(channel)
   }
   val notification = NotificationCompat.Builder(context, ALERT_FOREGROUND_CHANNEL)
    .setSmallIcon(android.R.drawable.stat_notify_sync_noanim)
    .setContentTitle("پایش بازار ORBIT فعال است")
    .setContentText("بررسی قیمت‌ها و سیگنال‌ها در پس‌زمینه ادامه دارد.")
    .setCategory(NotificationCompat.CATEGORY_SERVICE)
    .setPriority(NotificationCompat.PRIORITY_LOW)
    .setOngoing(true)
    .setOnlyAlertOnce(true)
    .build()
   return ForegroundInfo(ALERT_FOREGROUND_NOTIFICATION_ID, notification)
  }
 override suspend fun doWork():Result {
  val items=readAlerts(applicationContext)
  val watched = prefs(applicationContext).getString("watched_symbol", "")?.uppercase().orEmpty()
  val watchedTimeframe = prefs(applicationContext).getString("watched_timeframe", "1h")?.lowercase()?.takeIf { it in setOf("1m", "5m", "15m", "1h", "4h", "1d") } ?: "1h"
  // The three-market scanner must run even when no custom price alert or
  // manually selected symbol exists; monitoring is enabled by app startup.
  Api.initialize(applicationContext)
  // Retry notifications that could not be delivered earlier (permission disabled/offline).

  val pendingPrefs = prefs(applicationContext)
  // Serialize pending-event delivery across immediate and periodic workers.
  synchronized(ALERT_EVENT_LOCK) {
   val pendingStored = runCatching { JSONArray(pendingPrefs.getString("multi_watch_pending_notifications", "[]") ?: "[]") }.getOrElse { JSONArray() }
   val stillPending = JSONArray()
   for (i in 0 until pendingStored.length()) {
    val event = pendingStored.optJSONObject(i) ?: continue
    val sent = notifyOrbit(applicationContext, event.optString("title"), event.optString("body"), event.optInt("notification_id"))
    if (sent) {
     val watchKey = event.optString("watch_key")
     val fingerprint = event.optString("fingerprint")
     val eventId = event.optString("event_id")
     if (watchKey.isNotBlank() && fingerprint.isNotBlank()) {
      pendingPrefs.edit().putString("signal_fingerprint_$watchKey", fingerprint).apply()
     }
     if (eventId.isNotBlank()) {
      val history = runCatching {
       JSONArray(pendingPrefs.getString("multi_watch_event_history", "[]") ?: "[]")
      }.getOrElse { JSONArray() }
      for (historyIndex in 0 until history.length()) {
       val saved = history.optJSONObject(historyIndex) ?: continue
       if (saved.optString("event_id") == eventId) {
        saved.put("notification_delivered", true)
         .put("notification_delivered_at", System.currentTimeMillis())
        break
       }
      }
      pendingPrefs.edit().putString("multi_watch_event_history", history.toString()).apply()
     }
    } else stillPending.put(event)
   }
   pendingPrefs.edit().putString("multi_watch_pending_notifications", stillPending.toString()).apply()
  }

  // Queue custom price alerts before disabling them. If notification permission
  // is denied, the pending event is retried on the next worker run.
  for (alert in items) {
   if (!alert.optBoolean("enabled", true)) continue
   val symbol = alert.optString("symbol").uppercase().trim()
   val target = alert.optDouble("target", Double.NaN)
   if (symbol.isBlank() || !target.isFinite() || target <= 0) continue
   try {
    val candles = Api.candles(symbol, "1m", 50)
    if (candles.length() == 0) continue
    val price = candles.optJSONObject(candles.length() - 1)?.optDouble("close", Double.NaN) ?: Double.NaN
    if (!price.isFinite() || price <= 0) continue

    val queuedEvent = synchronized(ALERT_EVENT_LOCK) {
     val latestItems = readAlerts(applicationContext)
     val alertId = alert.optInt("id", symbol.hashCode())
     val current = latestItems.firstOrNull {
      it.optInt("id", it.optString("symbol").hashCode()) == alertId &&
       it.optString("symbol").equals(symbol, ignoreCase = true) &&
       it.optDouble("target", Double.NaN) == target &&
       it.optString("direction") == alert.optString("direction")
     } ?: return@synchronized null
     if (!current.optBoolean("enabled", true)) return@synchronized null

     val previousPrice = current.optDouble("last_price", Double.NaN)
     val reached = if (current.optString("direction") == "below") {
      price <= target && (!previousPrice.isFinite() || previousPrice > target)
     } else {
      price >= target && (!previousPrice.isFinite() || previousPrice < target)
     }
     current.put("last_price", price)
     if (!reached) {
      saveAlerts(applicationContext, latestItems)
      return@synchronized null
     }

     val eventId = "custom-price-alert-$alertId-${target.toString()}-${current.optString("direction")}"
     val title = "هشدار قیمت $symbol"
     val body = "قیمت به سطح $target رسید. قیمت فعلی: $price"
     val queue = runCatching {
      JSONArray(pendingPrefs.getString("multi_watch_pending_notifications", "[]") ?: "[]")
     }.getOrElse { JSONArray() }
     if ((0 until queue.length()).none { queue.optJSONObject(it)?.optString("event_id") == eventId }) {
      queue.put(JSONObject().put("event_id", eventId).put("title", title).put("body", body)
       .put("notification_id", alertId))
     }
     while (queue.length() > 100) queue.remove(0)
     current.put("enabled", false)
     saveAlerts(applicationContext, latestItems)
     pendingPrefs.edit().putString("multi_watch_pending_notifications", queue.toString()).apply()
     JSONObject().put("event_id", eventId).put("title", title).put("body", body).put("notification_id", alertId)
    }

    if (queuedEvent != null && notifyOrbit(applicationContext, queuedEvent.optString("title"),
      queuedEvent.optString("body"), queuedEvent.optInt("notification_id"))) {
     synchronized(ALERT_EVENT_LOCK) {
      val queue = runCatching {
       JSONArray(pendingPrefs.getString("multi_watch_pending_notifications", "[]") ?: "[]")
      }.getOrElse { JSONArray() }
      val remaining = JSONArray()
      for (i in 0 until queue.length()) {
       val event = queue.optJSONObject(i) ?: continue
       if (event.optString("event_id") != queuedEvent.optString("event_id")) remaining.put(event)
      }
      pendingPrefs.edit().putString("multi_watch_pending_notifications", remaining.toString()).apply()
     }
    }
   } catch (_: Exception) { }
  }
  // Keep the last known valid signals visible if a temporary request fails.
  // Scan the three instruments concurrently, with their six supported frames in order.
  val watchSymbols = listOf("NAS100", "US30", "XAUUSD")
  val watchFrames = listOf("1m", "5m", "15m", "1h", "4h", "1d")
  val signalPrefs = prefs(applicationContext)
  val stored = runCatching { JSONArray(signalPrefs.getString("multi_watch_signals", "[]") ?: "[]") }
   .getOrElse { JSONArray() }
  val signalMap = LinkedHashMap<String, JSONObject>()
  for (i in 0 until stored.length()) {
   val item = stored.optJSONObject(i) ?: continue
   signalMap["${item.optString("symbol")}_${item.optString("timeframe")}"] = JSONObject(item.toString()).put("stale", true)
  }
  val scanResults = coroutineScope {
   // Check every symbol/timeframe pair in parallel, but cap network concurrency
   // to protect provider quotas and avoid overwhelming the free cloud instance.
   val scanLimit = Semaphore(6)
   val scanTasks = watchSymbols.flatMap { watchSymbol ->
    watchFrames.map { watchFrame ->
     async(Dispatchers.IO) {
      scanLimit.withPermit {
       val watchKey = "${watchSymbol}_$watchFrame"
       try {
        val signal = Api.signalForMonitoring(watchSymbol, watchFrame)
       val action = signal.optString("action", "hold").lowercase()
       // A completed HTTP request is not enough to call this market scan healthy:
       // only recent, non-demo market data counts toward the 18-pair coverage.
       val freshData = !signal.optBoolean("demo_data", true) &&
        signal.optString("freshness_status") == "recent"
       val eligible = signal.optBoolean("signal_eligible", false) && freshData
       val entry = signal.optDouble("entry", Double.NaN)
       val sl = signal.optDouble("stop_loss", Double.NaN)
       val tp1 = signal.optDouble("take_profit_1", Double.NaN)
       val tp2 = signal.optDouble("take_profit_2", Double.NaN)
       val tp3 = signal.optDouble("take_profit_3", Double.NaN)
       val fingerprint = listOf(action, entry, sl, tp1, tp2, tp3).joinToString("|") { value -> if (value is Number && value.toDouble().isFinite()) String.format(java.util.Locale.US, "%.1f", value.toDouble()) else value.toString() }
       val result = if (action in listOf("buy", "sell") && eligible) {
        val item = JSONObject().put("symbol", watchSymbol).put("timeframe", watchFrame)
         .put("action", action).put("entry", entry).put("stop_loss", sl)
         .put("take_profit_1", tp1).put("take_profit_2", tp2).put("take_profit_3", tp3)
         .put("score", signal.optInt("score", 0)).put("checked_at", System.currentTimeMillis())
         .put("stale", false)
        // Immediate and periodic WorkManager jobs can overlap. Serialize the
        // fingerprint check and notification so the same new signal is not sent twice.
        synchronized(ALERT_EVENT_LOCK) {
         val old = signalPrefs.getString("signal_fingerprint_$watchKey", "")
         if (fingerprint != old) {
         val eventId = "$watchKey|$fingerprint"
         val title = "سیگنال جدید $watchSymbol"
         val body = "${action.uppercase()} • تایم‌فریم $watchFrame • ورود: $entry • حد ضرر: $sl • TP1: $tp1"
         val notificationId = eventId.hashCode()
         // Persist the signal event and its notification before attempting delivery.
         // This survives app closure, network loss, and notification permission denial.
         synchronized(ALERT_EVENT_LOCK) {
          val queue = runCatching { JSONArray(signalPrefs.getString("multi_watch_pending_notifications", "[]") ?: "[]") }.getOrElse { JSONArray() }
          if ((0 until queue.length()).none { queue.optJSONObject(it)?.optString("event_id") == eventId }) {
           queue.put(JSONObject().put("event_id", eventId).put("watch_key", watchKey).put("fingerprint", fingerprint)
            .put("title", title).put("body", body).put("notification_id", notificationId))
          }
          while (queue.length() > 100) queue.remove(0)
          signalPrefs.edit().putString("multi_watch_pending_notifications", queue.toString()).apply()
          val history = runCatching { JSONArray(signalPrefs.getString("multi_watch_event_history", "[]") ?: "[]") }.getOrElse { JSONArray() }
          if ((0 until history.length()).none { history.optJSONObject(it)?.optString("event_id") == eventId }) {
           history.put(JSONObject().put("event_id", eventId).put("symbol", watchSymbol).put("timeframe", watchFrame)
            .put("action", action).put("entry", entry).put("stop_loss", sl)
            .put("take_profit_1", tp1).put("take_profit_2", tp2).put("take_profit_3", tp3)
            .put("detected_at", System.currentTimeMillis()).put("notification_delivered", false))
          }
          while (history.length() > 200) history.remove(0)
          signalPrefs.edit().putString("multi_watch_event_history", history.toString()).apply()
         }
         val sent = notifyOrbit(applicationContext, title, body, notificationId)
         synchronized(ALERT_EVENT_LOCK) {
          if (sent) {
           val history = runCatching { JSONArray(signalPrefs.getString("multi_watch_event_history", "[]") ?: "[]") }.getOrElse { JSONArray() }
           for (historyIndex in 0 until history.length()) {
            val saved = history.optJSONObject(historyIndex) ?: continue
            if (saved.optString("event_id") == eventId) {
             saved.put("notification_delivered", true).put("notification_delivered_at", System.currentTimeMillis())
             break
            }
           }
           signalPrefs.edit().putString("multi_watch_event_history", history.toString()).apply()
           val queue = runCatching { JSONArray(signalPrefs.getString("multi_watch_pending_notifications", "[]") ?: "[]") }.getOrElse { JSONArray() }
           val remaining = JSONArray()
           for (i in 0 until queue.length()) {
            val queued = queue.optJSONObject(i) ?: continue
            if (queued.optString("event_id") != eventId) remaining.put(queued)
           }
           signalPrefs.edit().putString("multi_watch_pending_notifications", remaining.toString())
            .putString("signal_fingerprint_$watchKey", fingerprint)
            .putBoolean("near_entry_$watchKey", false).putBoolean("entry_touched_$watchKey", false).putBoolean("near_sl_$watchKey", false)
            .putBoolean("near_tp1_$watchKey", false).putBoolean("near_tp2_$watchKey", false)
            .putBoolean("near_tp3_$watchKey", false).apply()
          }
         }
         }
        }
        item
       } else {
        // Keep the last delivered fingerprint through temporary HOLD/ineligible scans.
        null
       }
        Triple(watchKey, result, freshData)
       } catch (_: Exception) {
        Triple(watchKey, null, false)
       }
      }
     }
    }
   }
   scanTasks.awaitAll()
  }
  // Count only scans backed by recent, non-demo data; stale responses must not
  // turn the overall monitor green just because the HTTP endpoint answered.
  var successfulScans = 0
  for ((watchKey, result, freshData) in scanResults) {
   if (freshData) {
    successfulScans++
    if (result == null) signalMap.remove(watchKey) else signalMap[watchKey] = result
   }
  }
  val allSignalScansFailed = successfulScans == 0
  if (allSignalScansFailed) {
   signalPrefs.edit().putLong("multi_watch_attempt_at", System.currentTimeMillis())
    .putInt("multi_watch_success_count", 0)
    .putString("multi_watch_status", "offline").apply()
  }
  // Evaluate active signal levels against the latest one-minute candle.
  // Notifications are edge-triggered and reset only when a genuinely new signal fingerprint arrives.
  val completedSignals = runCatching { JSONArray(signalPrefs.getString("multi_watch_history", "[]") ?: "[]") }
   .getOrElse { JSONArray() }
  val latestPriceCandles = mutableMapOf<String, JSONObject>()
  for ((watchKey, item) in signalMap.toMap()) {
   if (item.optBoolean("stale", false)) continue
   val symbol = item.optString("symbol")
   // Do not silently close a signal when Android blocks its terminal notification.
   // Keep the event pending and retry delivery on the next worker execution.
   val pendingTerminal = item.optString("pending_terminal")
   if (pendingTerminal.isNotBlank()) {
    val pendingTitle = when (pendingTerminal) {
     "stop_loss" -> "حد ضرر فعال شد • $symbol"
     "take_profit_3" -> "هدف سوم محقق شد؛ سیگنال تکمیل شد • $symbol"
     else -> "برخورد مبهم SL و اهداف • $symbol"
    }
    val pendingBody = "سیگنال ${item.optString("action").uppercase()} • ${item.optString("timeframe")} • بازه کندل یک‌دقیقه‌ای: ${item.optString("pending_low")} تا ${item.optString("pending_high")}"
    if (notifyOrbit(applicationContext, pendingTitle, pendingBody, (watchKey.hashCode() xor pendingTerminal.hashCode()))) {
     item.put("status", pendingTerminal).put("closed_at", System.currentTimeMillis())
     completedSignals.put(item)
     signalMap.remove(watchKey)
    }
    continue
   }
   val action = item.optString("action").lowercase()
   val entry = item.optDouble("entry", Double.NaN)
   val sl = item.optDouble("stop_loss", Double.NaN)
   val tp1 = item.optDouble("take_profit_1", Double.NaN)
   val tp2 = item.optDouble("take_profit_2", Double.NaN)
   val tp3 = item.optDouble("take_profit_3", Double.NaN)
   if (action !in listOf("buy", "sell") || !entry.isFinite() || !sl.isFinite() ||
       !tp1.isFinite() || entry <= 0 || sl <= 0 || tp1 <= 0) continue
   val priceCandles = latestPriceCandles[symbol] ?: runCatching {
    val candles = Api.candles(symbol, "1m", 50)
    val recent = (maxOf(0, candles.length() - 15) until candles.length())
     .mapNotNull { candles.optJSONObject(it) }
    if (recent.isEmpty()) null else JSONObject()
     .put("close", recent.last().optDouble("close", Double.NaN))
     .put("high", recent.maxOf { it.optDouble("high", Double.NaN) })
     .put("low", recent.minOf { it.optDouble("low", Double.NaN) })
     .put("bars_checked", recent.size)
   }.getOrNull()?.also { latestPriceCandles[symbol] = it } ?: continue
   val price = priceCandles.optDouble("close", Double.NaN)
   val high = priceCandles.optDouble("high", price)
   val low = priceCandles.optDouble("low", price)
   if (!price.isFinite() || price <= 0 || !high.isFinite() || !low.isFinite()) continue
   val buy = action == "buy"
   // Use the last 15 one-minute bars so a brief touch is less likely to be
   // missed between background executions.
   val entryTouched = low <= entry && high >= entry
   val nearEntry = kotlin.math.abs(price - entry) <= entry * 0.001
   val opportunityStatus = when {
    entryTouched || nearEntry -> "entry_ready"
    buy && price > entry * 1.001 -> "entry_missed"
    !buy && price < entry * 0.999 -> "entry_missed"
    else -> "waiting_for_entry"
   }
   item.put("opportunity_status", opportunityStatus)
   val nearSl = kotlin.math.abs(price - sl) <= sl * 0.001
   val nearTp1 = kotlin.math.abs(price - tp1) <= tp1 * 0.001
   val nearTp2 = tp2.isFinite() && tp2 > 0 && kotlin.math.abs(price - tp2) <= tp2 * 0.001
   val nearTp3 = tp3.isFinite() && tp3 > 0 && kotlin.math.abs(price - tp3) <= tp3 * 0.001
   fun alertOnce(key: String, title: String, body: String) {
    val prefKey = "${key}_$watchKey"
    if (!signalPrefs.getBoolean(prefKey, false)) {
     if (notifyOrbit(applicationContext, title, body, prefKey.hashCode())) {
      signalPrefs.edit().putBoolean(prefKey, true).apply()
     }
    }
   }
   if (entryTouched) alertOnce("entry_touched", "قیمت به محدوده ورود رسید • $symbol", "${action.uppercase()} • ${item.optString("timeframe")} • Entry: $entry • قیمت فعلی: $price")
   else if (nearEntry) alertOnce("near_entry", "قیمت به ورود نزدیک شد • $symbol", "قیمت فعلی: $price • Entry: $entry • ${action.uppercase()} • ${item.optString("timeframe")}")
   if (nearSl) alertOnce("near_sl", "هشدار نزدیک‌شدن به حد ضرر • $symbol", "قیمت فعلی: $price • SL: $sl")
   if (nearTp1) alertOnce("near_tp1", "قیمت به هدف اول نزدیک شد • $symbol", "قیمت فعلی: $price • TP1: $tp1")
   if (nearTp2) alertOnce("near_tp2", "قیمت به هدف دوم نزدیک شد • $symbol", "قیمت فعلی: $price • TP2: $tp2")
   if (nearTp3) alertOnce("near_tp3", "قیمت به هدف سوم نزدیک شد • $symbol", "قیمت فعلی: $price • TP3: $tp3")
   val slHit = if (buy) low <= sl else high >= sl
   val tp1Hit = if (buy) high >= tp1 else low <= tp1
   val tp2Hit = tp2.isFinite() && tp2 > 0 && if (buy) high >= tp2 else low <= tp2
   val tp3Hit = tp3.isFinite() && tp3 > 0 && if (buy) high >= tp3 else low <= tp3
   val anyTargetHit = tp1Hit || tp2Hit || tp3Hit
   if (tp1Hit) alertOnce("hit_tp1", "هدف اول محقق شد • $symbol", "قیمت: $price • TP1: $tp1")
   if (tp2Hit) alertOnce("hit_tp2", "هدف دوم محقق شد • $symbol", "قیمت: $price • TP2: $tp2")
   if (tp3Hit) alertOnce("hit_tp3", "هدف سوم محقق شد • $symbol", "قیمت: $price • TP3: $tp3")
   val terminal = when {
    slHit && anyTargetHit -> "ambiguous" // Both stop and a target were inside the same 1m candle; do not guess order.
    slHit -> "stop_loss"
    tp3Hit -> "take_profit_3"
    else -> ""
   }
   if (terminal.isNotEmpty()) {
    val title = when (terminal) {
     "stop_loss" -> "حد ضرر فعال شد • $symbol"
     "take_profit_3" -> "هدف سوم محقق شد؛ سیگنال تکمیل شد • $symbol"
     else -> "برخورد مبهم SL و اهداف • $symbol"
    }
    val terminalSent = notifyOrbit(applicationContext, title, "سیگنال ${action.uppercase()} • ${item.optString("timeframe")} • بازه کندل یک‌دقیقه‌ای: $low تا $high", (watchKey.hashCode() xor terminal.hashCode()))
    if (terminalSent) {
     item.put("status", terminal).put("closed_at", System.currentTimeMillis()).put("last_price", price)
     completedSignals.put(item)
     signalMap.remove(watchKey)
    } else {
     item.put("pending_terminal", terminal).put("pending_low", low).put("pending_high", high)
    }
   } else {
    item.put("last_price", price)
   }
  }
  while (completedSignals.length() > 100) completedSignals.remove(0)
  signalPrefs.edit().putString("multi_watch_history", completedSignals.toString()).apply()
  val dashboardSignals = JSONArray()
  signalMap.values.forEach { dashboardSignals.put(it) }
  val statusEdit = signalPrefs.edit().putString("multi_watch_signals", dashboardSignals.toString())
   .putLong("multi_watch_attempt_at", System.currentTimeMillis())
   .putInt("multi_watch_success_count", successfulScans)
  if (!allSignalScansFailed) statusEdit.putLong("multi_watch_checked_at", System.currentTimeMillis())
   .putString("multi_watch_status", if (successfulScans == 18) "ok" else "partial")
  statusEdit.apply()
  // Finish each scan attempt even when some pairs fail. The foreground scheduler
  // requests another deduplicated scan every 30 seconds; WorkManager retry backoff
  // here would keep the unique work chain occupied and suppress those fresh attempts.
  // The periodic background request remains as a fallback when the app is closed.
  return Result.success()
 }
}
@Composable
fun OrbitPriceAlertsPanel(currentSymbol:String, currentTimeframe:String) {
 val c=LocalContext.current
 var symbol by remember { mutableStateOf(currentSymbol) }
 var target by remember { mutableStateOf("") }
 var direction by remember { mutableStateOf("above") }
 var soundEnabled by remember { mutableStateOf(prefs(c).getBoolean("sound_enabled",true)) }
 var revision by remember { mutableIntStateOf(0) }
 val items=remember(revision) { readAlerts(c).toList() }
 LaunchedEffect(currentSymbol,currentTimeframe) {
  prefs(c).edit().putString("watched_symbol",currentSymbol).putString("watched_timeframe",currentTimeframe).apply()
  scheduleOrbitPriceAlerts(c)
  if(Build.VERSION.SDK_INT>=33 && c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED && c is Activity) {
   ActivityCompat.requestPermissions(c,arrayOf(Manifest.permission.POST_NOTIFICATIONS),7301)
  }
 }
 Card(Modifier.fillMaxWidth(),colors=CardDefaults.cardColors(containerColor=Color(0xFF132946))) {
  Column(Modifier.fillMaxWidth().padding(15.dp),verticalArrangement=Arrangement.spacedBy(9.dp)) {
   Text("هشدارهای هوشمند قیمت",color=Color(0xFF62D9FF),style=MaterialTheme.typography.titleMedium)
   Text("برای هر نماد، سطح قیمت دلخواه ثبت کن تا حتی در پس‌زمینه بررسی شود.",color=Color(0xFFC7D8E9),style=MaterialTheme.typography.bodySmall)
   Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
    Text("صدای اعلان‌ها",color=Color(0xFFF0F6FF))
    Switch(checked=soundEnabled,onCheckedChange={ enabled ->
     soundEnabled=enabled
     prefs(c).edit().putBoolean("sound_enabled",enabled).apply()
    })
   }
   OutlinedTextField(symbol,{symbol=it.uppercase().filter { ch -> ch.isLetterOrDigit() || ch in "._-" }.take(20)},label={Text("نماد، مانند XAUUSD یا EURUSD")},singleLine=true,modifier=Modifier.fillMaxWidth())
   OutlinedTextField(target,{target=it.filter { ch -> ch.isDigit() || ch=='.' }},label={Text("قیمت هدف")},singleLine=true,modifier=Modifier.fillMaxWidth())
   Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
    FilterChip(direction=="above",{direction="above"},label={Text("برابر یا بالاتر")})
    FilterChip(direction=="below",{direction="below"},label={Text("برابر یا پایین‌تر")})
   }
   Button(onClick={
    val v=target.toDoubleOrNull()
    if(symbol.isNotBlank() && v!=null && v>0) {
     val list=readAlerts(c); val id=(System.currentTimeMillis()%Int.MAX_VALUE).toInt()
     list.add(JSONObject().put("id",id).put("symbol",symbol).put("target",v).put("direction",direction).put("enabled",true))
     saveAlerts(c,list); target=""; revision++; scheduleOrbitPriceAlerts(c)
     if(Build.VERSION.SDK_INT>=33 && c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED && c is Activity)
      ActivityCompat.requestPermissions(c,arrayOf(Manifest.permission.POST_NOTIFICATIONS),7301)
    }
   },modifier=Modifier.fillMaxWidth()){Text("ثبت هشدار قیمت")}
   items.forEach { a ->
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
     Column(Modifier.weight(1f)) {
      Text("${a.optString("symbol")} • ${a.optString("target")}",color=Color(0xFFF0F6FF))
      Text(if(a.optBoolean("enabled",true)) "فعال" else "اعلان ارسال شد / غیرفعال",color=Color(0xFFC7D8E9),style=MaterialTheme.typography.bodySmall)
     }
     TextButton(onClick={saveAlerts(c,readAlerts(c).filterNot { it.optInt("id")==a.optInt("id") });revision++}){Text("حذف")}
    }
   }
   Text("محدودیت اندروید: بررسی پس‌زمینه حداقل هر ۱۵ دقیقه و با تأخیر احتمالی باتری انجام می‌شود؛ هشدار لحظه‌ای تضمین نمی‌شود.",color=Color(0xFFC7D8E9),style=MaterialTheme.typography.bodySmall)
  }
 }
}
