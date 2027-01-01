package com.orbittrade.ai

import android.content.Context
import android.content.Intent
import org.json.JSONArray
import org.json.JSONObject
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.orbittrade.ai.data.Api
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.WeekFields
import java.util.Locale
import kotlin.math.max
import kotlin.math.min


private val JournalPanel = Color(0xFF0D1B32)
private val JournalPanelRaised = Color(0xFF132946)
private val JournalMint = Color(0xFF42D6A4)
private val JournalWarning = Color(0xFFFFC15A)
private val JournalAccent = Color(0xFF62D9FF)
private val JournalText = Color(0xFFF0F6FF)
private val JournalMuted = Color(0xFFC7D8E9)

internal data class OrbitJournalSignal(
    val id: String, val symbol: String, val timeframe: String, val strategy: String,
    val action: String, val createdAt: Long, val entry: Double, val stop: Double,
    val tp1: Double, val tp2: Double, val tp3: Double, val status: String = "PENDING",
    val exitPrice: Double = 0.0, val closedAt: Long = 0L, val resultR: Double = 0.0
) {
    fun json() = JSONObject().put("id",id).put("symbol",symbol).put("timeframe",timeframe)
        .put("strategy",strategy).put("action",action).put("createdAt",createdAt)
        .put("entry",entry).put("stop",stop).put("tp1",tp1).put("tp2",tp2).put("tp3",tp3)
        .put("status",status).put("exitPrice",exitPrice).put("closedAt",closedAt).put("resultR",resultR)
}

internal object OrbitSignalJournal {
    private const val PREFS = "orbit_signal_journal"
    private const val KEY = "records"
    private fun load(context: Context): MutableList<OrbitJournalSignal> {
        val raw=context.getSharedPreferences(PREFS,Context.MODE_PRIVATE).getString(KEY,"[]") ?: "[]"
        val a=runCatching { JSONArray(raw) }.getOrDefault(JSONArray())
        return (0 until a.length()).mapNotNull { i -> runCatching {
            val o=a.getJSONObject(i)
            OrbitJournalSignal(o.optString("id"),o.optString("symbol"),o.optString("timeframe"),
                o.optString("strategy"),o.optString("action"),o.optLong("createdAt"),
                o.optDouble("entry"),o.optDouble("stop"),o.optDouble("tp1"),o.optDouble("tp2"),
                o.optDouble("tp3"),o.optString("status","PENDING"),o.optDouble("exitPrice"),
                o.optLong("closedAt"),o.optDouble("resultR"))
        }.getOrNull() }.toMutableList()
    }
    private fun save(context: Context, rows: List<OrbitJournalSignal>) {
        val a=JSONArray(); rows.forEach { a.put(it.json()) }
        context.getSharedPreferences(PREFS,Context.MODE_PRIVATE).edit().putString(KEY,a.toString()).apply()
    }
    fun all(context: Context)=load(context).sortedByDescending { it.createdAt }
    fun record(context: Context, symbol: String, timeframe: String, signal: JSONObject) {
        val action=signal.optString("action",signal.optString("directional_action")).uppercase()
        if (action !in setOf("BUY","SELL") || !signal.optBoolean("signal_eligible",true)) return
        val entry=number(signal,"entry_price","entry","entryPrice")
        val stop=number(signal,"stop_loss","stop_loss_price","sl")
        val targets=signal.optJSONArray("take_profit")
            ?: signal.optJSONArray("take_profits") ?: signal.optJSONArray("targets")
        val tp1=if(targets!=null && targets.length()>0) targets.optDouble(0) else number(signal,"tp1","take_profit_1")
        val tp2=if(targets!=null && targets.length()>1) targets.optDouble(1) else number(signal,"tp2","take_profit_2")
        val tp3=if(targets!=null && targets.length()>2) targets.optDouble(2) else number(signal,"tp3","take_profit_3")
        if(listOf(entry,stop,tp1).any { !it.isFinite() || it<=0.0 }) return
        val stamp=signal.optString("generated_at",signal.optString("timestamp"))
        val created=runCatching { Instant.parse(stamp).toEpochMilli() }.getOrDefault(System.currentTimeMillis())
        val strategy=signal.optString("strategy",signal.optString("strategy_name","default"))
        val id="$symbol|$timeframe|$action|$created|$entry"
        val rows=load(context)
        if(rows.none { it.id==id || (it.status=="PENDING" && it.symbol==symbol && it.timeframe==timeframe && it.action==action && it.entry==entry && it.stop==stop && it.tp1==tp1 && it.tp2==tp2 && it.tp3==tp3) }) {
            rows.add(0,OrbitJournalSignal(id,symbol,timeframe,strategy,action,created,entry,stop,tp1,tp2,tp3))
            save(context,rows.take(3000))
        }
    }
    private fun number(o:JSONObject,vararg keys:String):Double {
        keys.forEach { k -> if(o.has(k)) { val v=o.optDouble(k,Double.NaN); if(v.isFinite() && v>0) return v } }
        return Double.NaN
    }
    fun evaluate(context: Context, candles: List<JSONObject>, symbol:String, timeframe:String) {
        if(candles.isEmpty()) return
        val rows=load(context); var changed=false
        val updated=rows.map { row ->
            if(row.symbol!=symbol || row.timeframe!=timeframe || row.status!="PENDING") return@map row
            val future=candles.filter { candle ->
                val t=epoch(candle); t>row.createdAt && t>0
            }.sortedBy { epoch(it) }
            var outcome=row
            for(c in future) {
                val high=c.optDouble("high",Double.NaN); val low=c.optDouble("low",Double.NaN)
                if(!high.isFinite() || !low.isFinite()) continue
                val hitStop=if(row.action=="BUY") low<=row.stop else high>=row.stop
                val hitTp3=if(row.action=="BUY") high>=row.tp3 else low<=row.tp3
                if(hitStop || hitTp3) {
                    // If both levels occur inside one OHLC candle, assume the adverse stop happened first.
                    val win=hitTp3 && !hitStop
                    val risk=kotlin.math.abs(row.entry-row.stop)
                    val reward=kotlin.math.abs(row.tp3-row.entry)
                    outcome=row.copy(status=if(win) "WIN" else "LOSS",
                        exitPrice=if(win) row.tp3 else row.stop,closedAt=epoch(c),
                        resultR=if(risk>0) (if(win) reward/risk else -1.0) else 0.0)
                    changed=true; break
                }
            }
            outcome
        }
        if(changed) save(context,updated)
    }
    private fun epoch(o:JSONObject):Long {
        val raw=o.optString("timestamp",o.optString("time"))
        return runCatching { Instant.parse(raw).toEpochMilli() }.getOrElse {
            runCatching { java.time.OffsetDateTime.parse(raw).toInstant().toEpochMilli() }.getOrDefault(0L)
        }
    }
    fun delete(context:Context, ids:Set<String>)=save(context,load(context).filterNot { it.id in ids })
    fun clear(context:Context)=save(context, emptyList())
    fun csv(context:Context):String {
        val header="id,symbol,timeframe,strategy,action,created_at,entry,stop,tp1,tp2,tp3,status,exit_price,closed_at,result_r"
        return (listOf(header)+all(context).map { r ->
            listOf(r.id,r.symbol,r.timeframe,r.strategy,r.action,r.createdAt,r.entry,r.stop,r.tp1,r.tp2,r.tp3,r.status,r.exitPrice,r.closedAt,r.resultR)
                .joinToString(",") { "\""+it.toString().replace("\"","'\"'")+"\"" }
        }).joinToString("\n")
    }
}

@Composable
private fun JournalCard(row:OrbitJournalSignal, selected:Boolean=false, onSelect:(()->Unit)?=null, onDelete:(()->Unit)?=null) {
    Card(Modifier.fillMaxWidth().then(if(onSelect!=null) Modifier.clickable { onSelect() } else Modifier),
        colors=CardDefaults.cardColors(containerColor=JournalPanel),shape=RoundedCornerShape(16.dp)) {
        Column(Modifier.fillMaxWidth().padding(13.dp),verticalArrangement=Arrangement.spacedBy(5.dp)) {
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically) {
                Text("${row.symbol} • ${row.timeframe.uppercase()} • ${row.action}",color=if(row.action=="BUY") JournalMint else Color(0xFFFF7C8D),fontWeight=FontWeight.Bold,fontSize=12.sp)
                Text(row.status,color=when(row.status){"WIN"->JournalMint;"LOSS"->Color(0xFFFF7C8D);else->JournalWarning},fontSize=10.sp,fontWeight=FontWeight.Bold)
            }
            Text("ورود ${row.entry}  |  حدضرر ${row.stop}",color=JournalText,fontSize=10.sp)
            Text("TP1 ${row.tp1}  •  TP2 ${row.tp2}  •  TP3 ${row.tp3}",color=JournalMuted,fontSize=10.sp)
            Text("استراتژی: ${row.strategy} • ${java.text.SimpleDateFormat("yyyy/MM/dd HH:mm",Locale.getDefault()).format(java.util.Date(row.createdAt))}",color=JournalMuted,fontSize=9.sp)
            if(row.status!="PENDING") Text("نتیجه: ${row.resultR}R • خروج ${row.exitPrice}",color=if(row.status=="WIN") JournalMint else JournalWarning,fontSize=10.sp)
            if(onDelete!=null || onSelect!=null) Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.End) {
                if(onSelect!=null) Text(if(selected) "✓ انتخاب شد" else "انتخاب",Modifier.clickable { onSelect() }.padding(6.dp),color=JournalAccent,fontSize=10.sp)
                if(onDelete!=null) Text("حذف",Modifier.clickable { onDelete() }.padding(6.dp),color=JournalWarning,fontSize=10.sp)
            }
        }
    }
}

@Composable
fun OrbitSignalHistoryPage() {
    val context=LocalContext.current
    var rows by remember { mutableStateOf(OrbitSignalJournal.all(context)) }
    var symbolFilter by remember { mutableStateOf("همه") }
    var strategyFilter by remember { mutableStateOf("همه") }
    var dateFilter by remember { mutableStateOf("همه") }
    var dateQuery by remember { mutableStateOf("") }
    var selectedIds by remember { mutableStateOf(setOf<String>()) }
    var confirmClear by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    fun reload(){ rows=OrbitSignalJournal.all(context) }
    val symbols=listOf("همه")+rows.map{it.symbol}.distinct()
    val strategies=listOf("همه")+rows.map{it.strategy}.distinct()
    val visible=rows.filter {
        (symbolFilter=="همه"||it.symbol==symbolFilter) &&
        (strategyFilter=="همه"||it.strategy==strategyFilter) &&
        (dateFilter=="همه" || (dateFilter=="امروز" && Instant.ofEpochMilli(it.createdAt).atZone(ZoneId.systemDefault()).toLocalDate()==LocalDate.now())) &&
        (dateQuery.isBlank() || Instant.ofEpochMilli(it.createdAt).atZone(ZoneId.systemDefault()).toLocalDate().toString().contains(dateQuery.trim()))
    }
    Column(modifier=Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(10.dp)) {
        Card(colors=CardDefaults.cardColors(containerColor=JournalPanelRaised),shape=RoundedCornerShape(18.dp)) {
            Column(Modifier.fillMaxWidth().padding(14.dp),verticalArrangement=Arrangement.spacedBy(9.dp)) {
                Text("تاریخچه سیگنال‌ها",color=JournalAccent,fontSize=18.sp,fontWeight=FontWeight.ExtraBold)
                Text("${rows.size} رکورد ذخیره‌شده روی همین دستگاه",color=JournalMuted,fontSize=10.sp)
                Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                    symbols.forEach { v->FilterChip(selected=symbolFilter==v,onClick={symbolFilter=v},label={Text(v,fontSize=9.sp)}) }
                }
                Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                    strategies.forEach { v->FilterChip(selected=strategyFilter==v,onClick={strategyFilter=v},label={Text(v,fontSize=9.sp)}) }
                    listOf("همه","امروز").forEach { v->FilterChip(selected=dateFilter==v,onClick={dateFilter=v},label={Text(v,fontSize=9.sp)}) }
                }
                OutlinedTextField(value=dateQuery,onValueChange={dateQuery=it.take(10)},label={Text("فیلتر تاریخ (YYYY-MM-DD)")},singleLine=true,modifier=Modifier.fillMaxWidth())
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick={
                        val csv=OrbitSignalJournal.csv(context)
                        val intent=Intent(Intent.ACTION_SEND).apply { type="text/csv"; putExtra(Intent.EXTRA_SUBJECT,"ORBIT Signal History"); putExtra(Intent.EXTRA_TEXT,csv) }
                        context.startActivity(Intent.createChooser(intent,"خروجی تاریخچه"))
                    },modifier=Modifier.weight(1f)){Text("خروجی CSV")}
                    OutlinedButton(onClick={selectedIds=selectedIds.ifEmpty{visible.map{it.id}.toSet()};confirmDelete=true},modifier=Modifier.weight(1f)){Text("حذف انتخابی")}
                    OutlinedButton(onClick={confirmClear=true},modifier=Modifier.weight(1f)){Text("پاک‌کردن همه")}
                }
            }
        }
        if(visible.isEmpty()) Text("هنوز سیگنالی در تاریخچه ثبت نشده است.",color=JournalMuted,fontSize=12.sp)
        visible.forEach { row ->
            JournalCard(row, row.id in selectedIds,
                onSelect={selectedIds=if(row.id in selectedIds) selectedIds-row.id else selectedIds+row.id},
                onDelete={OrbitSignalJournal.delete(context,setOf(row.id));selectedIds=selectedIds-row.id;reload()})
        }
    }
    if(confirmClear) AlertDialog(onDismissRequest={confirmClear=false},title={Text("پاک‌کردن کل تاریخچه؟")},text={Text("این کار همه رکوردهای ذخیره‌شده را برای همیشه حذف می‌کند.")},
        confirmButton={TextButton(onClick={OrbitSignalJournal.clear(context);selectedIds= emptySet();reload();confirmClear=false}){Text("پاک‌کردن همه")}},
        dismissButton={TextButton(onClick={confirmClear=false}){Text("انصراف")}})
    if(confirmDelete) AlertDialog(onDismissRequest={confirmDelete=false},title={Text("حذف رکوردهای انتخاب‌شده؟")},text={Text("${selectedIds.size} رکورد حذف می‌شود.")},
        confirmButton={TextButton(onClick={OrbitSignalJournal.delete(context,selectedIds);selectedIds= emptySet();reload();confirmDelete=false}){Text("حذف")}},
        dismissButton={TextButton(onClick={confirmDelete=false}){Text("انصراف")}})
}

@Composable
fun OrbitSignalPerformancePage() {
    val context=LocalContext.current
    var rows by remember { mutableStateOf(OrbitSignalJournal.all(context)) }
    var period by remember { mutableStateOf("روزانه") }
    val closed=rows.filter { it.status=="WIN"||it.status=="LOSS" }
    val wins=closed.count{it.status=="WIN"}; val losses=closed.size-wins
    val winRate=if(closed.isEmpty()) 0.0 else wins*100.0/closed.size
    val avg=if(closed.isEmpty()) 0.0 else closed.map{it.resultR}.average()
    val grouped=closed.groupBy { r ->
        val d=Instant.ofEpochMilli(r.closedAt).atZone(ZoneId.systemDefault()).toLocalDate()
        when(period){"روزانه"->d.toString();"هفتگی"->"${d.get(WeekFields.ISO.weekBasedYear())}-W${d.get(WeekFields.ISO.weekOfWeekBasedYear())}";else->"${d.year}-${d.monthValue.toString().padStart(2,'0')}"}
    }.toSortedMap()
    var cumulativeR=0.0
    val series=grouped.values.map { list->cumulativeR+=list.sumOf{it.resultR};cumulativeR }
    LaunchedEffect(Unit) { rows=OrbitSignalJournal.all(context) }
    Column(verticalArrangement=Arrangement.spacedBy(12.dp),modifier=Modifier.fillMaxWidth()) {
        Card(colors=CardDefaults.cardColors(containerColor=JournalPanelRaised),shape=RoundedCornerShape(18.dp)) {
            Column(Modifier.fillMaxWidth().padding(15.dp),verticalArrangement=Arrangement.spacedBy(9.dp)) {
                Text("ارزیابی عملکرد",color=JournalAccent,fontSize=18.sp,fontWeight=FontWeight.ExtraBold)
                Text("فقط سیگنال‌های بسته‌شده در نرخ برد/باخت محاسبه می‌شوند؛ موارد باز جدا هستند.",color=JournalMuted,fontSize=10.sp)
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                    StatCell("نرخ برد","%.1f%%".format(Locale.US,winRate))
                    StatCell("برد / باخت","$wins / $losses")
                    StatCell("باز",rows.count{it.status=="PENDING"}.toString())
                }
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                    StatCell("میانگین نتیجه","%.2fR".format(Locale.US,avg))
                    StatCell("تعداد بسته"," ${closed.size}")
                    StatCell("نمونه کل",rows.size.toString())
                }
            }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
            listOf("روزانه","هفتگی","ماهانه").forEach { p->FilterChip(selected=period==p,onClick={period=p},label={Text(p)}) }
        }
        Card(colors=CardDefaults.cardColors(containerColor=JournalPanel),shape=RoundedCornerShape(18.dp)) {
            Column(Modifier.fillMaxWidth().padding(14.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Text("سود/زیان تجمعی بر حسب R",color=JournalText,fontWeight=FontWeight.Bold,fontSize=12.sp)
                if(series.isEmpty()) Text("برای رسم نمودار هنوز نتیجه بسته‌شده‌ای وجود ندارد.",color=JournalMuted,fontSize=10.sp)
                else Canvas(Modifier.fillMaxWidth().height(145.dp)) {
                    val minV=min(0.0,series.minOrNull()?:0.0); val maxV=max(0.0,series.maxOrNull()?:1.0)
                    val range=(maxV-minV).takeIf{it>0}?:1.0
                    val path=Path()
                    series.forEachIndexed { i,v ->
                        val x=if(series.size==1) size.width/2 else i.toFloat()/(series.size-1)*size.width
                        val y=size.height-((v-minV)/range*size.height).toFloat()
                        if(i==0)path.moveTo(x,y) else path.lineTo(x,y)
                    }
                    drawLine(JournalMuted.copy(alpha=.5f),Offset(0f,size.height/2),Offset(size.width,size.height/2),1.dp.toPx())
                    drawPath(path,JournalAccent,style=Stroke(width=3.dp.toPx()))
                }
                grouped.forEach { (label,list)->Text("$label • ${"%.2f".format(Locale.US,list.sumOf{it.resultR})}R • ${list.size} سیگنال",color=JournalMuted,fontSize=10.sp) }
            }
        }
        val strategies=closed.groupBy{it.strategy}
        Text("عملکرد جداگانه استراتژی‌ها",color=JournalText,fontWeight=FontWeight.Bold)
        strategies.forEach { (name,list)->
            val count=list.size; val rate=list.count{it.status=="WIN"}*100.0/count
            Card(colors=CardDefaults.cardColors(containerColor=JournalPanel),shape=RoundedCornerShape(14.dp)) {
                Row(Modifier.fillMaxWidth().padding(12.dp),horizontalArrangement=Arrangement.SpaceBetween) {
                    Column { Text(name,color=JournalText,fontWeight=FontWeight.Bold,fontSize=11.sp);Text("$count نتیجه بسته‌شده",color=JournalMuted,fontSize=9.sp) }
                    Text("%.1f%% برد • %.2fR".format(Locale.US,rate,list.map{it.resultR}.average()),color=JournalAccent,fontWeight=FontWeight.Bold,fontSize=10.sp)
                }
            }
        }
        Text("محاسبه از OHLC واقعیِ دریافت‌شده و بدون هزینه‌های اسپرد/کمیسیون/لغزش انجام می‌شود. چون این هزینه‌ها در منبع کندل موجود نیستند، نتایج ناخالص و فرضی‌اند. برخورد SL و TP3 در یک کندل با فرض SL-first زیان ثبت می‌شود.",color=JournalWarning,fontSize=9.sp)
    }
}

@Composable
private fun StatCell(label:String,value:String) {
    Column(horizontalAlignment=Alignment.CenterHorizontally) { Text(value,color=JournalAccent,fontWeight=FontWeight.ExtraBold,fontSize=15.sp);Text(label,color=JournalMuted,fontSize=9.sp) }
}

@Composable
fun OrbitMarketReplayPage(symbol:String,timeframe:String) {
    val context=LocalContext.current
    var candles by remember(symbol,timeframe) { mutableStateOf(listOf<JSONObject>()) }
    var index by remember(symbol,timeframe) { mutableIntStateOf(0) }
    var playing by remember { mutableStateOf(false) }
    var speed by remember { mutableIntStateOf(1) }
    var status by remember { mutableStateOf("در حال دریافت کندل‌های تاریخی…") }
    var history by remember { mutableStateOf(emptyList<OrbitJournalSignal>()) }
    LaunchedEffect(symbol,timeframe) {
        playing=false;status="در حال دریافت کندل‌های تاریخی…"
        try {
            val raw=withContext(Dispatchers.IO){Api.candles(symbol,timeframe,500)}
            candles=(0 until raw.length()).mapNotNull{raw.optJSONObject(it)}
            index=0
            status=if(candles.isEmpty()) "منبع داده کندلی برنگرداند." else "${candles.size} کندل دریافت شد؛ بازپخش از قدیمی‌ترین کندل."
            history=OrbitSignalJournal.all(context).filter{it.symbol==symbol&&it.timeframe==timeframe}
        } catch(e:Exception){status="دریافت تاریخچه ناموفق بود: ${e.message}"}
    }
    LaunchedEffect(playing,speed,candles.size) {
        while(playing && candles.isNotEmpty() && index<candles.lastIndex) { delay((1000L/speed).coerceAtLeast(100L));index++ }
        if(candles.isNotEmpty()&&index>=candles.lastIndex) playing=false
    }
    val current=candles.getOrNull(index)
    Column(verticalArrangement=Arrangement.spacedBy(12.dp),modifier=Modifier.fillMaxWidth()) {
        Card(colors=CardDefaults.cardColors(containerColor=JournalPanelRaised),shape=RoundedCornerShape(18.dp)) {
            Column(Modifier.fillMaxWidth().padding(14.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Text("بازپخش بازار",color=JournalAccent,fontSize=18.sp,fontWeight=FontWeight.ExtraBold)
                Text("$symbol • ${timeframe.uppercase()} • فقط کندل‌های گذشته تا موقعیت انتخاب‌شده نمایش داده می‌شوند.",color=JournalMuted,fontSize=10.sp)
                Text(status,color=if(candles.isEmpty()) JournalWarning else JournalMint,fontSize=10.sp)
                if(current!=null) {
                    val stamp=current.optString("timestamp",current.optString("time"))
                    Text(stamp,color=JournalText,fontWeight=FontWeight.Bold,fontSize=11.sp)
                    Text("O ${current.optDouble("open")}   H ${current.optDouble("high")}   L ${current.optDouble("low")}   C ${current.optDouble("close")}",color=JournalAccent,fontSize=11.sp)
                    Text("کندل ${index+1} از ${candles.size}",color=JournalMuted,fontSize=10.sp)
                }
                Slider(value=index.toFloat(),onValueChange={playing=false;index=it.toInt().coerceIn(0,max(0,candles.lastIndex))},valueRange=0f..max(1,candles.lastIndex).toFloat(),enabled=candles.size>1)
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                    TextButton(onClick={playing=false;index=(index-1).coerceAtLeast(0)},enabled=index>0){Text("قبلی")}
                    Button(onClick={playing=!playing},enabled=candles.size>1){Text(if(playing)"توقف" else "پخش")}
                    TextButton(onClick={playing=false;index=(index+1).coerceAtMost(candles.lastIndex)},enabled=index<candles.lastIndex){Text("بعدی")}
                }
                Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                    listOf(1,2,4,8).forEach{v->FilterChip(selected=speed==v,onClick={speed=v},label={Text("$v×")})}
                    TextButton(onClick={playing=false;index=0}){Text("شروع مجدد")}
                    TextButton(onClick={playing=false;index=max(0,candles.lastIndex)}){Text("آخرین کندل")}
                }
            }
        }
        Text("سیگنال‌های تاریخی این نماد",color=JournalText,fontWeight=FontWeight.Bold)
        val visible=history.filter { row ->
            val candle=current
            if(candle==null) false else {
                val stamp=candle.optString("timestamp",candle.optString("time"))
                val ms=runCatching{Instant.parse(stamp).toEpochMilli()}.getOrDefault(0L)
                row.createdAt<=ms
            }
        }
        if(visible.isEmpty()) Text("تا این نقطه از بازپخش سیگنالی ثبت نشده است.",color=JournalMuted,fontSize=10.sp)
        visible.takeLast(20).forEach{JournalCard(it)}
        Text("Replay محدود به ۵۰۰ کندل اخیرِ قابل دریافت از API است. این بخش داده آینده را در موقعیت فعلی نشان نمی‌دهد؛ برای سیگنال‌های قدیمی‌تر به آرشیو تاریخی گسترده‌تر نیاز است.",color=JournalWarning,fontSize=9.sp)
    }
}
