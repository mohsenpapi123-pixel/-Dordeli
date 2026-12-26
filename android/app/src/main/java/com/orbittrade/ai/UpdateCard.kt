package com.orbittrade.ai

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import java.io.File

@Composable
fun UpdateCard() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var release by remember { mutableStateOf<OrbitRelease?>(null) }
    var downloadedApk by remember { mutableStateOf<File?>(null) }
    var status by remember { mutableStateOf("برای دریافت آخرین نسخه آماده است.") }
    var busy by remember { mutableStateOf(false) }

    suspend fun check() {
        busy = true
        status = "در حال بررسی نسخه جدید…"
        try {
            release = UpdateManager.checkForUpdate(context)
            downloadedApk = null
            status = if (release == null) "برنامه به‌روز است؛ نسخه جدیدی منتشر نشده." else "نسخه ${release!!.versionName} آماده دریافت است."
        } catch (error: Exception) {
            status = error.message ?: "بررسی بروزرسانی انجام نشد."
        } finally {
            busy = false
        }
    }

    LaunchedEffect(Unit) { check() }
    Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Color.White)) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("بروزرسانی ORBIT", color = Color(0xFF1769AA), fontWeight = FontWeight.Bold)
            Text(status, color = Color(0xFF172F4B))
            release?.let { available ->
                Text("نسخه فعلی: ${BuildConfig.VERSION_NAME}  •  نسخه جدید: ${available.versionName}", color = Color(0xFF61758D))
                if (available.notes.isNotBlank()) Text(available.notes.take(500), color = Color(0xFF61758D))
            }
            if (release != null && downloadedApk == null) {
                Button(onClick = {
                    val target = release ?: return@Button
                    scope.launch {
                        busy = true
                        status = "در حال دانلود نسخه جدید…"
                        try {
                            downloadedApk = UpdateManager.downloadUpdate(context, target)
                            status = "دانلود کامل شد. برای نصب، دکمه زیر را بزنید."
                        } catch (error: Exception) {
                            status = error.message ?: "دانلود ناموفق بود."
                        } finally { busy = false }
                    }
                }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                    Text(if (busy) "لطفاً صبر کنید…" else "دانلود بروزرسانی")
                }
            }
            downloadedApk?.let { apk ->
                Button(onClick = {
                    try {
                        val opened = UpdateManager.installDownloaded(context, apk)
                        status = if (opened) "پنجره نصب اندروید باز شد؛ نصب را تأیید کن." else "اجازه نصب از این منبع را فعال کن و دوباره روی نصب بزن."
                    } catch (error: Exception) {
                        status = error.message ?: "باز کردن نصب‌کننده ناموفق بود."
                    }
                }, modifier = Modifier.fillMaxWidth()) { Text("نصب نسخه جدید") }
            }
            OutlinedButton(onClick = { scope.launch { check() } }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                Text("بررسی دوباره")
            }
            Text("اطلاعات و تنظیمات برنامه با نصب بروزرسانی پاک نمی‌شوند.", color = Color(0xFF61758D))
        }
    }
}
