package com.alad.nova

import android.Manifest
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.IntentFilter
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.content.Intent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.provider.Settings
import android.graphics.PixelFormat
import android.view.Gravity
import android.view.WindowManager
import android.widget.TextView
import android.app.Service
import android.os.IBinder
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import java.util.Locale
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import org.json.JSONObject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val Ink = Color(0xFF101827)
private val Panel = Color(0xFF192538)
private val Mint = Color(0xFF63E6BE)
private val Muted = Color(0xFF9AA9BC)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = android.graphics.Color.rgb(16, 24, 39)
        window.navigationBarColor = android.graphics.Color.rgb(16, 24, 39)
        setContent { MaterialTheme(colorScheme = darkColorScheme(primary = Mint, background = Ink, surface = Panel)) { NovaHome() } }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NovaHome() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { context.getSharedPreferences("alad_nova", 0) }
    var source by remember { mutableStateOf(prefs.getString("source", "en-US") ?: "en-US") }
    var dialect by remember { mutableStateOf(prefs.getString("dialect", "ar") ?: "ar") }
    var mode by remember { mutableStateOf(prefs.getString("mode", "Balanced") ?: "Balanced") }
    var sensitivity by remember { mutableFloatStateOf(prefs.getFloat("sensitivity", 0.65f)) }
    var noise by remember { mutableFloatStateOf(prefs.getFloat("noise", 0.35f)) }
    var speechRate by remember { mutableFloatStateOf(prefs.getFloat("rate", 1f)) }
    var provider by remember { mutableStateOf(prefs.getString("provider", "MyMemory") ?: "MyMemory") }
    var geminiKey by remember { mutableStateOf(ApiKeyVault.load(prefs)) }
    var storedGeminiKey by remember { mutableStateOf(geminiKey) }
    var history by remember { mutableStateOf(prefs.getString("history", "")?.split("\u001E")?.filter { it.isNotBlank() } ?: emptyList()) }
    var expandedProvider by remember { mutableStateOf(false) }
    var overlayEnabled by remember { mutableStateOf(false) }
    var liveText by remember { mutableStateOf("اضغط بدء الاستماع لالتقاط الكلام من الميكروفون.") }
    var translated by remember { mutableStateOf("ستظهر الترجمة هنا") }
    var listening by remember { mutableStateOf(false) }
    var systemAudioListening by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("جاهز") }
    var expandedLang by remember { mutableStateOf(false) }
    var expandedDialect by remember { mutableStateOf(false) }
    var expandedMode by remember { mutableStateOf(false) }
    var tts by remember { mutableStateOf<TextToSpeech?>(null) }
    val recognizer = remember { if (SpeechRecognizer.isRecognitionAvailable(context)) SpeechRecognizer.createSpeechRecognizer(context) else null }
    DisposableEffect(Unit) {
        lateinit var engine: TextToSpeech
        engine = TextToSpeech(context) { code ->
            if (code == TextToSpeech.SUCCESS) {
                val femaleArabic = engine.voices?.firstOrNull { voice ->
                    voice.locale.language == "ar" && (voice.features.any { it.contains("female", ignoreCase = true) } || voice.name.contains("female", ignoreCase = true))
                }
                if (femaleArabic != null) engine.voice = femaleArabic
                else status = "لا يوجد صوت عربي نسائي مثبت في محرك النطق على هذا الجهاز"
            }
        }
        tts = engine
        onDispose { recognizer?.destroy(); engine.shutdown() }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) { status = "جاهز لبدء الاستماع" } else status = "يلزم السماح بالميكروفون لاستخدام التعرف الصوتي"
    }
    val playbackCaptureLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val serviceIntent = Intent(context, AudioPlaybackCaptureService::class.java).apply {
                putExtra(AudioPlaybackCaptureService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(AudioPlaybackCaptureService.EXTRA_RESULT_DATA, result.data)
                putExtra(AudioPlaybackCaptureService.EXTRA_API_KEY, geminiKey)
                putExtra(AudioPlaybackCaptureService.EXTRA_DIALECT, dialect)
                putExtra(AudioPlaybackCaptureService.EXTRA_SOURCE_LANGUAGE, source)
                putExtra(AudioPlaybackCaptureService.EXTRA_MODE, mode)
                putExtra(AudioPlaybackCaptureService.EXTRA_SENSITIVITY, sensitivity)
                putExtra(AudioPlaybackCaptureService.EXTRA_NOISE, noise)
            }
            ContextCompat.startForegroundService(context, serviceIntent)
            systemAudioListening = true
            status = "بدأ التقاط صوت التطبيقات"
        } else status = "تم إلغاء إذن التقاط صوت التطبيقات"
    }
    fun save() {
        prefs.edit().putString("source", source).putString("dialect", dialect).putString("mode", mode)
            .putFloat("sensitivity", sensitivity).putFloat("noise", noise).putFloat("rate", speechRate)
            .putString("provider", provider).putString("history", history.joinToString("\u001E")).apply()
        if (geminiKey != storedGeminiKey) {
            ApiKeyVault.save(prefs, geminiKey)
            storedGeminiKey = geminiKey
        }
    }
    DisposableEffect(context, overlayEnabled) {
        val filter = IntentFilter().apply {
            addAction(AudioPlaybackCaptureService.ACTION_UPDATE)
            addAction(AudioPlaybackCaptureService.ACTION_STATUS)
            addAction(FloatingTranslationService.ACTION_CLOSED)
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                when (intent?.action) {
                    AudioPlaybackCaptureService.ACTION_UPDATE -> {
                        val original = intent.getStringExtra(AudioPlaybackCaptureService.EXTRA_TRANSCRIPT).orEmpty()
                        val arabic = intent.getStringExtra(AudioPlaybackCaptureService.EXTRA_TRANSLATION).orEmpty()
                        if (original.isNotBlank() || arabic.isNotBlank()) {
                            liveText = original
                            translated = arabic
                            history = (listOf("$original\n→ $arabic") + history).take(100)
                            save()
                            if (overlayEnabled && Settings.canDrawOverlays(context)) {
                                context.startService(Intent(context, FloatingTranslationService::class.java).putExtra("text", arabic))
                            }
                        }
                    }
                    AudioPlaybackCaptureService.ACTION_STATUS -> {
                        status = intent.getStringExtra(AudioPlaybackCaptureService.EXTRA_STATUS) ?: status
                        if (status.startsWith("توقف التقاط") || status.startsWith("تعذر") || status.startsWith("التقاط صوت") || status.startsWith("تم إيقاف إذن التقاط")) systemAudioListening = false
                    }
                    FloatingTranslationService.ACTION_CLOSED -> overlayEnabled = false
                }
            }
        }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        onDispose { try { context.unregisterReceiver(receiver) } catch (_: Exception) { } }
    }
    fun startSystemAudioCapture() {
        if (Build.VERSION.SDK_INT < 29) { status = "يلزم Android 10 أو أحدث لالتقاط صوت التطبيقات"; return }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            status = "اسمح بإذن الصوت أولاً، ثم اضغط زر صوت التطبيقات مرة ثانية"
            permission.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        if (provider != "Gemini" || geminiKey.isBlank()) { status = "اختر Gemini وأدخل مفتاح API أولاً لالتقاط وترجمة صوت التطبيقات"; return }
        val manager = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        playbackCaptureLauncher.launch(manager.createScreenCaptureIntent())
    }
    fun stopSystemAudioCapture() {
        context.stopService(Intent(context, AudioPlaybackCaptureService::class.java))
        systemAudioListening = false
        status = "تم إيقاف التقاط صوت التطبيقات"
    }

    fun startListening() {
        if (recognizer == null) { status = "خدمة التعرف على الكلام غير متاحة على هذا الجهاز"; return }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            permission.launch(Manifest.permission.RECORD_AUDIO); return
        }
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, source)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
        }
        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) { status = "أستمع الآن…"; listening = true }
            override fun onBeginningOfSpeech() { status = "تم التقاط الكلام" }
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() { listening = false; status = "انتهى الاستماع" }
            override fun onError(error: Int) { listening = false; status = "تعذر التعرف على الكلام (رمز $error)" }
            override fun onResults(results: Bundle?) {
                listening = false
                val value = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                if (value.isNotBlank()) {
                    liveText = value
                    translated = "جارٍ ترجمة الكلام…"
                    scope.launch {
                        val result = withContext(Dispatchers.IO) { if (provider == "Gemini" && geminiKey.isNotBlank()) translateWithGemini(value, dialect, geminiKey) else translateWithMyMemory(value, source.substringBefore('-'), "ar") }
                        translated = result ?: "تعذرت الترجمة حالياً. تحقق من الاتصال أو مفتاح Gemini."
                        history = (listOf("$value\n→ $translated") + history).take(100)
                        save()
                    }
                }
                status = "اكتمل التعرف على الكلام"
            }
            override fun onPartialResults(partialResults: Bundle?) { liveText = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull() ?: liveText }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        recognizer.startListening(intent)
        listening = true
        save()
    }

    LazyColumn(Modifier.fillMaxSize().background(Ink).padding(horizontal = 18.dp), contentPadding = PaddingValues(top = 22.dp, bottom = 30.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                Column { Text("ALAD", color = Color.White, fontSize = 29.sp, fontWeight = FontWeight.Black); Text("NOVA  •  LIVE TRANSLATOR", color = Mint, fontSize = 10.sp, letterSpacing = 2.sp) }
                Surface(shape = CircleShape, color = Color(0xFF203C3A)) { Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) { Box(Modifier.size(7.dp).background(Mint, CircleShape)); Spacer(Modifier.width(7.dp)); Text(status, color = Mint, fontSize = 11.sp) } }
            }
        }
        item {
            Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(24.dp)) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("جلسة الترجمة المباشرة", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Box(Modifier.weight(1f)) {
                            OutlinedButton(onClick = { expandedLang = true }, modifier = Modifier.fillMaxWidth()) { Text(if (source == "en-US") "English (US)" else if (source == "en-GB") "English (UK)" else source, maxLines = 1) }
                            DropdownMenu(expanded = expandedLang, onDismissRequest = { expandedLang = false }) { listOf("en-US" to "English (US)", "en-GB" to "English (UK)", "tr-TR" to "Turkish", "fr-FR" to "French", "de-DE" to "German", "es-ES" to "Spanish").forEach { (id, name) -> DropdownMenuItem(text = { Text(name) }, onClick = { source = id; expandedLang = false; save() }) } }
                        }
                        Box(Modifier.weight(1f)) {
                            OutlinedButton(onClick = { expandedDialect = true }, modifier = Modifier.fillMaxWidth()) { Text(dialectLabel(dialect), maxLines = 1) }
                            DropdownMenu(expanded = expandedDialect, onDismissRequest = { expandedDialect = false }) { dialects.forEach { (id, name) -> DropdownMenuItem(text = { Text(name) }, onClick = { dialect = id; expandedDialect = false; save() }) } }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Button(onClick = { if (!listening) startListening() else { recognizer?.stopListening(); listening = false; status = "تم إيقاف الميكروفون" } }, modifier = Modifier.weight(1f), colors = ButtonDefaults.buttonColors(containerColor = Mint, contentColor = Ink), shape = RoundedCornerShape(14.dp)) {
                            Icon(if (listening) Icons.Default.Stop else Icons.Default.Mic, null); Spacer(Modifier.width(5.dp)); Text(if (listening) "إيقاف المايك" else "الميكروفون", fontWeight = FontWeight.Bold)
                        }
                        OutlinedButton(onClick = { if (systemAudioListening) stopSystemAudioCapture() else startSystemAudioCapture() }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(14.dp)) {
                            Icon(if (systemAudioListening) Icons.Default.Stop else Icons.Default.Speaker, null); Spacer(Modifier.width(5.dp)); Text(if (systemAudioListening) "إيقاف صوت التطبيقات" else "صوت التطبيقات")
                        }
                    }
                    OutlinedButton(onClick = { liveText = ""; translated = "ستظهر الترجمة هنا"; save() }, modifier = Modifier.fillMaxWidth()) { Icon(Icons.Default.DeleteOutline, "مسح"); Spacer(Modifier.width(5.dp)); Text("مسح النص") }
                    Text("التقاط صوت التطبيقات يعمل على Android 10+ بعد موافقة نافذة النظام، ويتطلب مفتاح Gemini. بعض التطبيقات تمنع تسجيل صوتها.", color = Muted, fontSize = 11.sp)
                }
            }
        }
        item { Text("النص الأصلي", color = Muted, fontSize = 12.sp, fontWeight = FontWeight.SemiBold); Text(liveText, color = Color.White, fontSize = 17.sp, modifier = Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(16.dp)).padding(16.dp), textAlign = TextAlign.Start) }
        item {
            Column(Modifier.fillMaxWidth().background(Color(0xFF17352F), RoundedCornerShape(16.dp)).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) { Text("الترجمة العربية", color = Mint, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f)); IconButton(onClick = {
                    val engine = tts
                    if (engine == null || (engine.voice?.features?.none { it.contains("female", ignoreCase = true) } != false && engine.voice?.name?.contains("female", ignoreCase = true) != true)) {
                        status = "ثبت صوتاً عربياً نسائياً من إعدادات تحويل النص إلى كلام في جهازك أولاً"
                    } else if (translated.isNotBlank()) {
                        engine.setSpeechRate(speechRate.coerceIn(0.5f, 2f))
                        engine.speak(translated, TextToSpeech.QUEUE_FLUSH, null, "alad-translation")
                    }
                }) { Icon(Icons.Default.VolumeUp, null, tint = Mint) } }
                Text(translated, color = Color.White, fontSize = 18.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        if (!Settings.canDrawOverlays(context)) {
                            context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")))
                            status = "فعّل صلاحية الظهور فوق التطبيقات ثم اضغط الزر مرة ثانية"
                        } else {
                            context.startService(Intent(context, FloatingTranslationService::class.java).putExtra("text", translated))
                            overlayEnabled = true; status = "تم إظهار نافذة الترجمة العائمة"
                        }
                    }) { Icon(Icons.Default.PictureInPictureAlt, null); Spacer(Modifier.width(4.dp)); Text("نافذة عائمة") }
                    OutlinedButton(onClick = { val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager; cm.setPrimaryClip(ClipData.newPlainText("ALAD translation", translated)); status = "تم نسخ الترجمة" }) { Icon(Icons.Default.ContentCopy, null); Spacer(Modifier.width(4.dp)); Text("نسخ") }
                    OutlinedButton(onClick = { history = (listOf("$liveText\n→ $translated") + history).distinct().take(100); save(); status = "تم حفظ الترجمة" }) { Icon(Icons.Default.BookmarkAdd, null); Spacer(Modifier.width(4.dp)); Text("حفظ") }
                    OutlinedButton(onClick = { val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "$liveText\n\n$translated"); context.startActivity(Intent.createChooser(send, "مشاركة الترجمة")) }) { Icon(Icons.Default.Share, null); Spacer(Modifier.width(4.dp)); Text("مشاركة") }
                }
                Text("المحرك: $provider • يتطلب الإنترنت", color = Color(0xFFFFD180), fontSize = 10.sp)
            }
        }
        item {
            Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(22.dp)) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("مركز التحكم بالصوت والأداء", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                    Text("وضع المعالجة: $mode", color = Muted, fontSize = 12.sp)
                    Box { OutlinedButton(onClick = { expandedMode = true }) { Text("تغيير وضع المعالجة") }; DropdownMenu(expanded = expandedMode, onDismissRequest = { expandedMode = false }) { listOf("Fast", "Balanced", "Accurate").forEach { DropdownMenuItem(text = { Text(it) }, onClick = { mode = it; expandedMode = false; save() }) } } }
                    SliderSetting("حساسية الصوت الملتقط", sensitivity, { sensitivity = it; save() }, "منخفضة", "عالية")
                    SliderSetting("بوابة خفض الأصوات الهادئة جداً", noise, { noise = it; save() }, "أقل فلترة", "أعلى فلترة")
                    SliderSetting("سرعة الدبلجة", speechRate, { speechRate = it; save() }, "0.7×", "1.5×")
                    Text("الحساسية والبوابة تطبّقان ككسب صوتي وعتبة بسيطة على صوت التطبيقات الملتقط. لا تمثلان إزالة ضوضاء ذكية، ولا تتحكمان بمحرك الميكروفون القياسي.", color = Muted, fontSize = 10.sp)
                }
            }
        }
        item {
            Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(22.dp)) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("محرك الترجمة", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                    Box {
                        OutlinedButton(onClick = { expandedProvider = true }) { Text("المحرك الحالي: $provider") }
                        DropdownMenu(expanded = expandedProvider, onDismissRequest = { expandedProvider = false }) {
                            listOf("MyMemory", "Gemini").forEach { item -> DropdownMenuItem(text = { Text(item) }, onClick = { provider = item; expandedProvider = false; save() }) }
                        }
                    }
                    if (provider == "Gemini") {
                        OutlinedTextField(value = geminiKey, onValueChange = { geminiKey = it; save() }, modifier = Modifier.fillMaxWidth(), label = { Text("Gemini API Key") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                        Text("يُشفّر المفتاح محلياً باستخدام Android Keystore. لا تشاركه مع أحد.", color = Muted, fontSize = 10.sp)
                    } else Text("MyMemory لا يحتاج مفتاحاً، لكن له حدود استخدام وجودة تختلف حسب اللغة.", color = Muted, fontSize = 11.sp)
                }
            }
        }
        item {
            Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(22.dp)) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("سجل الترجمات", color = Color.White, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                        TextButton(onClick = { history = emptyList(); save() }) { Text("مسح السجل") }
                    }
                    if (history.isEmpty()) Text("لا توجد ترجمات محفوظة بعد.", color = Muted, fontSize = 12.sp)
                    else history.take(12).forEach { entry -> Text(entry, color = Color.White, fontSize = 12.sp, modifier = Modifier.fillMaxWidth().background(Ink, RoundedCornerShape(10.dp)).padding(10.dp)) }
                }
            }
        }
        item {
            Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(22.dp)) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("ميزات الاتصال والتشغيل", color = Color.White, fontWeight = FontWeight.Bold)
                    FeatureLine("نافذة ترجمة عائمة", "تعمل بعد منح إذن الظهور فوق التطبيقات")
                    FeatureLine("التقاط صوت التطبيقات", "مفعّل عبر MediaProjection على Android 10+، مع تفريغ وترجمة Gemini على دفعات صوتية")
                    FeatureLine("نماذج Whisper / Parakeet / Zipformer", "ليست مدمجة بعد؛ تحتاج ملفات نماذج ومحركات متوافقة")
                }
            }
        }
        item {
            Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(22.dp)) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("خدمات تحتاج دمجاً مستقلاً", color = Color.White, fontWeight = FontWeight.Bold)
                    FeatureLine("ترجمة Gemini", "متاحة عند اختيار Gemini وإضافة مفتاح API")
                    FeatureLine("ترجمة محلية دون إنترنت", "تحتاج تنزيل نموذج متوافق مع الجهاز")
                    FeatureLine("معالجة صوت أساسية", "بوابة مستوى وكسب رقميان على صوت التطبيقات؛ لا يوجد عزل ضوضاء متقدم")
                }
            }
        }
        item { Text("ALAD Nova 1.2.0 • إصدار تجريبي", color = Muted, fontSize = 10.sp, modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center) }
    }
}

private suspend fun translateWithMyMemory(text: String, from: String, to: String): String? {
    return try {
        val query = URLEncoder.encode(text, "UTF-8")
        val lang = URLEncoder.encode("$from|$to", "UTF-8")
        val connection = (URL("https://api.mymemory.translated.net/get?q=$query&langpair=$lang").openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 10000
            readTimeout = 15000
        }
        try {
            val body = connection.inputStream.bufferedReader().use { it.readText() }
            JSONObject(body).optJSONObject("responseData")?.optString("translatedText")?.takeIf { it.isNotBlank() }
        } finally { connection.disconnect() }
    } catch (_: Exception) { null }
}

private suspend fun translateWithGemini(text: String, dialect: String, apiKey: String): String? {
    return try {
        val escaped = JSONObject().put("contents", org.json.JSONArray().put(JSONObject().put("parts", org.json.JSONArray().put(JSONObject().put("text", "Translate the following speech into natural ${dialectLabel(dialect)} Arabic. Preserve meaning and names. Output only the translation.\n\n$text"))))).toString()
        val url = URL("https://generativelanguage.googleapis.com/v1beta/models/gemini-3.8-flash:generateContent")
        val connection = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"; doOutput = true; connectTimeout = 15000; readTimeout = 30000
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("x-goog-api-key", apiKey)
        }
        try {
            connection.outputStream.use { it.write(escaped.toByteArray(Charsets.UTF_8)) }
            val stream = if (connection.responseCode in 200..299) connection.inputStream else connection.errorStream
            val body = stream.bufferedReader().use { it.readText() }
            val root = JSONObject(body)
            root.optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts")?.optJSONObject(0)?.optString("text")?.trim()?.takeIf { it.isNotBlank() }
        } finally { connection.disconnect() }
    } catch (_: Exception) { null }
}

private val dialects = listOf(
    "ar" to "العربية الفصحى", "ar-IQ" to "العراقية", "ar-SA" to "السعودية", "ar-AE" to "الإماراتية", "ar-KW" to "الكويتية", "ar-QA" to "القطرية", "ar-BH" to "البحرينية", "ar-OM" to "العُمانية",
    "ar-EG" to "المصرية", "ar-SY" to "السورية", "ar-LB" to "اللبنانية", "ar-JO" to "الأردنية", "ar-PS" to "الفلسطينية", "ar-YE" to "اليمنية", "ar-SD" to "السودانية", "ar-MA" to "المغربية", "ar-DZ" to "الجزائرية", "ar-TN" to "التونسية", "ar-LY" to "الليبية", "ar-MR" to "الموريتانية", "ar-DJ" to "الجيبوتية", "ar-SO" to "الصومالية العربية", "ar-KM" to "القمرية", "ar-ER" to "الإريترية العربية"
)
private fun dialectLabel(id: String) = dialects.firstOrNull { it.first == id }?.second ?: "العربية"

@Composable private fun SliderSetting(title: String, value: Float, onChange: (Float) -> Unit, low: String, high: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(title, color = Color.White, fontSize = 13.sp)
        Slider(value = value, onValueChange = onChange, valueRange = 0f..1.5f)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { Text(low, color = Muted, fontSize = 10.sp); Text(high, color = Muted, fontSize = 10.sp) }
    }
}

@Composable private fun FeatureLine(title: String, detail: String) {
    Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(Icons.Default.CheckCircleOutline, null, tint = Mint, modifier = Modifier.size(18.dp))
        Column { Text(title, color = Color.White, fontSize = 12.sp); Text(detail, color = Muted, fontSize = 10.sp) }
    }
}


class FloatingTranslationService : Service() {
    private var windowManager: WindowManager? = null
    private var bubble: TextView? = null
    private var windowParams: WindowManager.LayoutParams? = null
    private var downX = 0f
    private var downY = 0f
    private var startX = 0
    private var startY = 0
    private var touchStartedAt = 0L
    private var touchMoved = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val text = intent?.getStringExtra("text") ?: "ALAD Nova"
        if (bubble == null) {
            windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
            bubble = TextView(this).apply {
                setTextColor(android.graphics.Color.WHITE)
                textSize = 17f
                setPadding(28, 20, 28, 20)
                setBackgroundColor(android.graphics.Color.rgb(24, 53, 48))
                textDirection = android.view.View.TEXT_DIRECTION_RTL
                setOnTouchListener { view, event ->
                    val params = windowParams ?: return@setOnTouchListener false
                    when (event.action) {
                        android.view.MotionEvent.ACTION_DOWN -> {
                            downX = event.rawX; downY = event.rawY
                            startX = params.x; startY = params.y
                            touchStartedAt = System.currentTimeMillis()
                            touchMoved = false
                            true
                        }
                        android.view.MotionEvent.ACTION_MOVE -> {
                            val dx = event.rawX - downX
                            val dy = event.rawY - downY
                            if (kotlin.math.abs(dx) > 8 || kotlin.math.abs(dy) > 8) touchMoved = true
                            params.x = startX + dx.toInt()
                            params.y = startY + dy.toInt()
                            try { windowManager?.updateViewLayout(view, params) } catch (_: Exception) { }
                            true
                        }
                        android.view.MotionEvent.ACTION_UP -> {
                            if (!touchMoved && System.currentTimeMillis() - touchStartedAt > 700) stopSelf()
                            true
                        }
                        else -> true
                    }
                }
            }
            val type = if (android.os.Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else WindowManager.LayoutParams.TYPE_PHONE
            windowParams = WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, type, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN, PixelFormat.TRANSLUCENT).apply {
                gravity = Gravity.TOP or Gravity.START
                x = 30; y = 120
            }
            try { windowManager?.addView(bubble, windowParams) } catch (_: Exception) { stopSelf(); return START_NOT_STICKY }
        }
        bubble?.text = "$text\n\nاسحب لتحريك النافذة • اضغط مطولاً للإغلاق"
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        try { if (bubble != null) windowManager?.removeView(bubble) } catch (_: Exception) { }
        bubble = null
        windowParams = null
        sendBroadcast(Intent(ACTION_CLOSED).setPackage(packageName))
        super.onDestroy()
    }

    companion object { const val ACTION_CLOSED = "com.alad.nova.FLOATING_WINDOW_CLOSED" }
}
