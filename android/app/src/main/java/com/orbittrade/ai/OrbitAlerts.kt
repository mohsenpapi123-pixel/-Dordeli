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
import androidx.work.ExistingPeriodicWorkPolicy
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
private const val ALERT_PREFS = "orbit_price_alerts"
private const val ALERTS_KEY = "items"
private const val ALERT_CHANNEL = "orbit_market_alerts"
private fun prefs(c: Context) = c.getSharedPreferences(ALERT_PREFS, Context.MODE_PRIVATE)
private fun readAlerts(c: Context): MutableList<JSONObject> {
 val a = runCatching { JSONArray(prefs(c).getString(ALERTS_KEY,"[]") ?: "[]") }.getOrElse { JSONArray() }
 return MutableList(a.length()) { a.optJSONObject(it) ?: JSONObject() }
}
private fun saveAlerts(c: Context, items: List<JSONObject>) {
 val a=JSONArray(); items.forEach { a.put(it) }; prefs(c).edit().putString(ALERTS_KEY,a.toString()).apply()
}
private fun notifyOrbit(c: Context,title:String,body:String,id:Int) {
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
 if(Build.VERSION.SDK_INT>=33 && c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED) return
 val builder=NotificationCompat.Builder(c,channelId).setSmallIcon(android.R.drawable.ic_dialog_info)
  .setContentTitle(title).setContentText(body).setStyle(NotificationCompat.BigTextStyle().bigText(body))
  .setPriority(NotificationCompat.PRIORITY_HIGH).setAutoCancel(true)
 if(Build.VERSION.SDK_INT<26) builder.setDefaults(if(soundEnabled) NotificationCompat.DEFAULT_ALL
  else (NotificationCompat.DEFAULT_LIGHTS or NotificationCompat.DEFAULT_VIBRATE))
 NotificationManagerCompat.from(c).notify(id,builder.build())
}
fun scheduleOrbitPriceAlerts(c:Context) {
 val req=PeriodicWorkRequestBuilder<OrbitPriceAlertWorker>(15,TimeUnit.MINUTES).addTag("orbit-price-alerts").build()
 WorkManager.getInstance(c).enqueueUniquePeriodicWork("orbit-price-alerts",ExistingPeriodicWorkPolicy.UPDATE,req)
}
class OrbitPriceAlertWorker(c:Context,p:WorkerParameters):CoroutineWorker(c,p) {
 override suspend fun doWork():Result {
  val items=readAlerts(applicationContext)
  val watched = prefs(applicationContext).getString("watched_symbol", "")?.uppercase().orEmpty()
  val watchedTimeframe = prefs(applicationContext).getString("watched_timeframe", "1h")?.lowercase()?.takeIf { it in setOf("1m", "5m", "15m", "1h", "4h", "1d") } ?: "1h"
  if(items.none { it.optBoolean("enabled",true) } && watched.isBlank()) return Result.success()
  Api.initialize(applicationContext)
  var changed=false
  for(a in items) {
   if(!a.optBoolean("enabled",true)) continue
   val s=a.optString("symbol").uppercase().trim(); val target=a.optDouble("target",Double.NaN)
   if(s.isBlank() || !target.isFinite() || target<=0) continue
   try {
    val cs=Api.candles(s,"1m",50); if(cs.length()==0) continue
    val p=cs.optJSONObject(cs.length()-1)?.optDouble("close",Double.NaN) ?: Double.NaN
    if(!p.isFinite() || p<=0) continue
    val prev=a.optDouble("last_price",Double.NaN)
    val reached=if(a.optString("direction")=="below") p<=target && (!prev.isFinite() || prev>target)
      else p>=target && (!prev.isFinite() || prev<target)
    a.put("last_price",p); changed=true
    if(reached) {
     notifyOrbit(applicationContext,"هشدار قیمت $s","قیمت به سطح $target رسید. قیمت فعلی: $p",a.optInt("id",s.hashCode()))
     a.put("enabled",false)
    }
   } catch(_:Exception) { }
  }
  if(changed) saveAlerts(applicationContext,items)
  if(watched.isNotBlank()) {
   try {
    val signal=Api.signal(watched,watchedTimeframe)
    val action=signal.optString("action","hold").lowercase()
    val entry=signal.optDouble("entry",Double.NaN)
    val sl=signal.optDouble("stop_loss",Double.NaN)
    val tp1=signal.optDouble("take_profit_1",Double.NaN)
    val tp2=signal.optDouble("take_profit_2",Double.NaN)
    val tp3=signal.optDouble("take_profit_3",Double.NaN)
    val fingerprint=listOf(action,entry,sl,tp1,tp2,tp3).joinToString("|")
    val watchKey="${watched}_$watchedTimeframe"
    val signalPrefs=prefs(applicationContext)
    val old=signalPrefs.getString("signal_fingerprint_$watchKey","")
    if(action in listOf("buy","sell") && signal.optBoolean("signal_eligible",false) && fingerprint!=old) {
     notifyOrbit(applicationContext,"سیگنال جدید $watched", "سیگنال ${action.uppercase()} صادر شد. ورود: $entry • حد ضرر: $sl • TP1: $tp1 • TP2: $tp2 • TP3: $tp3", (watchKey.hashCode() xor 101))
     signalPrefs.edit().putString("signal_fingerprint_$watchKey",fingerprint)
      .putBoolean("near_entry_$watchKey",false).putBoolean("near_sl_$watchKey",false)
      .putBoolean("near_tp1_$watchKey",false).putBoolean("near_tp2_$watchKey",false)
      .putBoolean("near_tp3_$watchKey",false).apply()
    } else if(action !in listOf("buy","sell") || !signal.optBoolean("signal_eligible",false)) {
     // A HOLD/stale/ineligible interval breaks the previous signal lifecycle.
     // The same BUY/SELL setup must alert again if it becomes valid later.
     signalPrefs.edit().remove("signal_fingerprint_$watchKey").apply()
    }
    val cs=Api.candles(watched,"1m",50)
    val price=cs.optJSONObject(cs.length()-1)?.optDouble("close",Double.NaN) ?: Double.NaN
    if(price.isFinite() && price>0 && action in listOf("buy","sell") && fingerprint==signalPrefs.getString("signal_fingerprint_$watchKey","")) {
     val threshold=price*0.0015
     fun near(key:String,level:Double,label:String) {
      if(level.isFinite() && level>0 && kotlin.math.abs(price-level)<=threshold && !signalPrefs.getBoolean("$key$watchKey",false)) {
       notifyOrbit(applicationContext,"نزدیک‌شدن قیمت $watched","قیمت به محدوده $label نزدیک شد. قیمت فعلی: $price • سطح: $level", watchKey.hashCode() xor key.hashCode())
       signalPrefs.edit().putBoolean("$key$watchKey",true).apply()
      }
     }
     near("near_entry_",entry,"ورود")
     near("near_sl_",sl,"حد ضرر")
     near("near_tp1_",tp1,"هدف اول")
     near("near_tp2_",tp2,"هدف دوم")
     near("near_tp3_",tp3,"هدف سوم")
    }
   } catch(_:Exception) { }
  }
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
