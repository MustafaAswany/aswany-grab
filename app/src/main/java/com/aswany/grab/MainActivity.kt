package com.aswany.grab

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCut
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import coil.compose.AsyncImage
import com.aswany.grab.editor.EditorActivity
import com.aswany.grab.editor.EditorTab
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private var tabRequest by mutableIntStateOf(-1)
    private var incomingUrl by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        // The app is always dark, so the status bar icons must be light even when the phone is in light mode
        enableEdgeToEdge(SystemBarStyle.dark(0), SystemBarStyle.dark(0))
        super.onCreate(savedInstanceState)
        handle(intent)
        setContent {
            GrabTheme {
                MainScreen(
                    tabRequest = tabRequest, onTabHandled = { tabRequest = -1 },
                    incomingUrl = incomingUrl, onUrlHandled = { incomingUrl = null },
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        Downloads.resume(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun handle(i: Intent?) {
        if (i == null) return
        val tab = i.getIntExtra("tab", -1)
        if (tab >= 0) tabRequest = tab
        extractUrl(i.getStringExtra("url") ?: i.dataString)?.let { incomingUrl = it; tabRequest = 0 }
    }
}

@Composable
fun MainScreen(tabRequest: Int, onTabHandled: () -> Unit, incomingUrl: String?, onUrlHandled: () -> Unit) {
    var tab by remember { mutableIntStateOf(0) }
    val jobs by Downloads.jobs.collectAsState()
    val active = jobs.count { it.status == Status.RUNNING || it.status == Status.QUEUED }

    LaunchedEffect(tabRequest) { if (tabRequest >= 0) { tab = tabRequest; onTabHandled() } }

    // Check GitHub for a newer version every time the app opens
    val ctx = LocalContext.current
    var appUpdate by remember { mutableStateOf<AppUpdater.Update?>(null) }
    LaunchedEffect(Unit) { appUpdate = runCatching { AppUpdater.check(ctx) }.getOrNull() }
    appUpdate?.let { UpdateDialog(it) { appUpdate = null } }

    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val storageLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33) notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        if (Build.VERSION.SDK_INT <= 28) storageLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
    }

    Scaffold(
        containerColor = Bg,
        bottomBar = {
            NavigationBar(containerColor = Surface1) {
                val colors = NavigationBarItemDefaults.colors(
                    selectedIconColor = Color.White, selectedTextColor = Color.White,
                    indicatorColor = Brand, unselectedIconColor = Muted, unselectedTextColor = Muted,
                )
                NavigationBarItem(tab == 0, { tab = 0 }, { Icon(Icons.Rounded.Home, null) }, label = { Text("الرئيسية") }, colors = colors)
                NavigationBarItem(tab == 1, { tab = 1 }, {
                    Box {
                        Icon(Icons.Rounded.Download, null)
                        if (active > 0) Box(
                            Modifier
                                .align(Alignment.TopEnd)
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(BrandLight)
                        )
                    }
                }, label = { Text("التحميلات") }, colors = colors)
                NavigationBarItem(tab == 3, { tab = 3 }, { Icon(Icons.Rounded.ContentCut, null) }, label = { Text("المحرر") }, colors = colors)
                NavigationBarItem(tab == 2, { tab = 2 }, { Icon(Icons.Rounded.Settings, null) }, label = { Text("الإعدادات") }, colors = colors)
            }
        },
    ) { pad ->
        Box(
            Modifier
                .padding(pad)
                .fillMaxSize()
        ) {
            when (tab) {
                0 -> HomeScreen(incomingUrl, onUrlHandled) { tab = 1 }
                1 -> DownloadsScreen(jobs)
                3 -> EditorTab()
                else -> SettingsScreen()
            }
        }
    }
}

@Composable
fun Header(title: String, subtitle: String? = null) {
    Column(Modifier.padding(top = 18.dp, bottom = 14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(34.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Brand),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Rounded.Download, null, tint = Color.White, modifier = Modifier.size(20.dp)) }
            Spacer(Modifier.width(10.dp))
            Text(title, fontSize = 24.sp, fontWeight = FontWeight.Black)
        }
        if (subtitle != null) Text(subtitle, color = Muted, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
    }
}

@Composable
fun HomeScreen(incomingUrl: String?, onUrlHandled: () -> Unit, goDownloads: () -> Unit) {
    val ctx = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var input by remember { mutableStateOf("") }
    var target by remember { mutableStateOf<String?>(null) }
    var nonce by remember { mutableIntStateOf(0) }
    var clipSuggestion by remember { mutableStateOf<String?>(null) }
    val engine by Engine.state.collectAsState()
    val lifecycle = LocalLifecycleOwner.current.lifecycle

    LaunchedEffect(incomingUrl) {
        if (incomingUrl != null) { input = incomingUrl; target = incomingUrl; nonce++; onUrlHandled() }
    }
    LaunchedEffect(Unit) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            delay(350)
            val clip = extractUrl(clipboard.getText()?.text)
            clipSuggestion = if (clip != null && clip != input && clip != target) clip else null
        }
    }

    fun go(url: String?) {
        val u = extractUrl(url) ?: return
        input = u; target = u; nonce++; clipSuggestion = null
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp)
            .padding(bottom = 24.dp),
    ) {
        Header("Aswany Downloader", "يوتيوب · إنستجرام · فيسبوك · بنترست · تيك توك وغيرهم")

        when (val e = engine) {
            Engine.State.Loading -> EngineBanner("بيجهّز محرك التحميل لأول مرة…", true)
            is Engine.State.Updating -> EngineBanner(e.msg, true)
            is Engine.State.Error -> EngineBanner("المحرك فيه مشكلة: ${e.msg}", false)
            Engine.State.Ready -> Unit
        }

        OutlinedTextField(
            value = input,
            onValueChange = { input = it },
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text("الزق اللينك هنا", color = Muted) },
            leadingIcon = { Icon(Icons.Rounded.Link, null, tint = Muted) },
            trailingIcon = {
                if (input.isNotEmpty()) IconButton({ input = ""; target = null }) { Icon(Icons.Rounded.Close, null) }
                else IconButton({ go(clipboard.getText()?.text) }) { Icon(Icons.Rounded.ContentPaste, null, tint = BrandLight) }
            },
            singleLine = true,
            shape = RoundedCornerShape(16.dp),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
            keyboardActions = KeyboardActions(onGo = { go(input) }),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = Brand, unfocusedBorderColor = Surface2,
                focusedContainerColor = Surface1, unfocusedContainerColor = Surface1,
                cursorColor = BrandLight,
            ),
        )
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(
                onClick = { go(input.ifBlank { clipboard.getText()?.text }) },
                modifier = Modifier
                    .weight(1f)
                    .height(50.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Brand),
            ) { Text(if (input.isBlank()) "الزق وحلّل" else "حلّل اللينك", fontWeight = FontWeight.Bold) }
        }

        clipSuggestion?.let { clip ->
            Spacer(Modifier.height(12.dp))
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(Surface2)
                    .clickable { go(clip) }
                    .padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.ContentPaste, null, tint = BrandLight)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text("لقيت لينك في الحافظة", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                    Text(clip, color = Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Text("استخدمه", color = BrandLight, fontWeight = FontWeight.Bold)
            }
        }

        Spacer(Modifier.height(18.dp))
        val analysis = rememberAnalysis(target, nonce)
        AnalysisView(analysis, onRetry = { nonce++ }, onQuick = { kind ->
            target?.let { Downloads.enqueue(ctx, quickJob(ctx, it, kind)) }
            input = ""; target = null
            goDownloads()
        }) { job ->
            Downloads.enqueue(ctx, job)
            input = ""; target = null
            goDownloads()
        }

        if (analysis is Analysis.Idle) {
            Spacer(Modifier.height(8.dp))
            TipCard()
        }
    }
}

@Composable
fun EngineBanner(text: String, loading: Boolean) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(bottom = 12.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Surface2)
            .padding(12.dp)
    ) {
        Text(text, fontSize = 13.sp, color = Muted)
        if (loading) {
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(Modifier.fillMaxWidth(), color = BrandLight, trackColor = Surface1)
        }
    }
}

@Composable
fun TipCard() {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Surface1)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("أسرع طريقة", fontWeight = FontWeight.Bold)
        Text("من أي تطبيق (إنستجرام، يوتيوب، فيسبوك…) دوس مشاركة ← اختار Aswany Downloader، وهيطلعلك اختيار فيديو أو صوت أو صورة على طول.", color = Muted, fontSize = 14.sp)
        Text("لو المحتوى خاص أو محتاج تسجيل دخول، سجّل حسابك مرة واحدة من الإعدادات.", color = Muted, fontSize = 14.sp)
    }
}

@Composable
fun DownloadsScreen(jobs: List<Job>) {
    val ctx = LocalContext.current
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.padding(horizontal = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.weight(1f)) { Header("التحميلات") }
            if (jobs.any { it.status != Status.RUNNING && it.status != Status.QUEUED }) {
                TextButton({ Downloads.clearFinished(ctx) }) { Text("مسح الخالص", color = Muted) }
            }
        }
        if (jobs.isEmpty()) {
            Column(
                Modifier
                    .fillMaxSize()
                    .padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Icon(Icons.Rounded.Download, null, tint = Surface2, modifier = Modifier.size(72.dp))
                Text("لسه مفيش تحميلات", color = Muted)
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(jobs, key = { it.id }) { JobCard(it) }
            }
        }
    }
}

@Composable
fun JobCard(job: Job) {
    val ctx = LocalContext.current
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Surface1)
            .clickable(enabled = job.status == Status.DONE && job.savedUris.isNotEmpty()) {
                Downloads.open(ctx, job.savedUris.first())
            }
            .padding(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(width = 92.dp, height = 58.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Surface2),
                contentAlignment = Alignment.Center,
            ) {
                if (job.thumb != null) AsyncImage(job.thumb, null, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize())
                if (job.status == Status.DONE && job.kind == Kind.VIDEO) {
                    Icon(Icons.Rounded.PlayArrow, null, tint = Color.White,
                        modifier = Modifier
                            .size(28.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(.5f)))
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(job.title, Modifier.fillMaxWidth(), maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, style = AnyLanguage)
                Spacer(Modifier.height(2.dp))
                val status = when (job.status) {
                    Status.QUEUED -> "مستني دوره"
                    Status.RUNNING -> job.stage ?: listOfNotNull(
                        "${job.progress.toInt()}%",
                        if (job.speed > 0) formatSize(job.speed) + "/s" else null,
                        if (job.eta > 0) "فاضل ${formatDuration(job.eta.toInt())}" else null,
                    ).joinToString(" · ")
                    Status.DONE -> if (job.kind == Kind.AUDIO) "في الموسيقى" else "في الاستوديو"
                    Status.FAILED -> "فشل"
                    Status.CANCELED -> "اتلغى"
                }
                Text("${isolate(job.label())}  ·  ${isolate(status)}", color = if (job.status == Status.FAILED) MaterialTheme3Error else Muted, fontSize = 12.sp)
            }
            when (job.status) {
                Status.QUEUED, Status.RUNNING -> IconButton({ Downloads.cancel(ctx, job.id) }) { Icon(Icons.Rounded.Close, null, tint = Muted) }
                Status.DONE -> {
                    if (job.kind == Kind.VIDEO) IconButton({ EditorActivity.create(ctx, job.savedUris) }) { Icon(Icons.Rounded.ContentCut, "عدّل", tint = BrandLight) }
                    IconButton({ Downloads.share(ctx, job.savedUris) }) { Icon(Icons.Rounded.Share, null, tint = Muted) }
                }
                Status.FAILED, Status.CANCELED -> {
                    IconButton({ Downloads.retry(ctx, job) }) { Icon(Icons.Rounded.Refresh, null, tint = BrandLight) }
                    IconButton({ Downloads.remove(ctx, job.id) }) { Icon(Icons.Rounded.Delete, null, tint = Muted) }
                }
            }
        }
        if (job.status == Status.RUNNING || job.status == Status.QUEUED) {
            Spacer(Modifier.height(8.dp))
            if (job.progress > 0f) LinearProgressIndicator(
                progress = { job.progress / 100f },
                modifier = Modifier.fillMaxWidth(), color = BrandLight, trackColor = Surface2,
            ) else LinearProgressIndicator(Modifier.fillMaxWidth(), color = BrandLight, trackColor = Surface2)
        }
        if (job.status == Status.FAILED && job.error != null) {
            Spacer(Modifier.height(6.dp))
            Text(job.error, color = Muted, fontSize = 12.sp, maxLines = 4, overflow = TextOverflow.Ellipsis)
            job.login?.let { LoginButton(it) { Downloads.retry(ctx, job) } }
            job.detail?.let { CopyDetail(it) }
        }
    }
}

val MaterialTheme3Error = Color(0xFFFF6B6B)

@Composable
fun SettingsScreen() {
    val ctx = LocalContext.current
    val prefs = remember { Prefs(ctx) }
    val scope = rememberCoroutineScope()
    var defaultHeight by remember { mutableIntStateOf(prefs.defaultHeight) }
    var audioFormat by remember { mutableStateOf(prefs.audioFormat) }
    var shareAction by remember { mutableStateOf(prefs.shareAction) }
    var compat by remember { mutableStateOf(prefs.compatibleVideo) }
    var autoUpd by remember { mutableStateOf(prefs.autoUpdateEngine) }
    var nightly by remember { mutableStateOf(prefs.nightlyEngine) }
    var message by remember { mutableStateOf<String?>(null) }
    var update by remember { mutableStateOf<AppUpdater.Update?>(null) }
    var logged by remember { mutableStateOf(Cookies.loggedInSites(ctx)) }
    var engineVersion by remember { mutableStateOf("") }
    val engine by Engine.state.collectAsState()

    LaunchedEffect(engine) { if (engine is Engine.State.Ready) engineVersion = runCatching { Engine.version(ctx) }.getOrDefault("") }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(Unit) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { logged = Cookies.loggedInSites(ctx) }
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp)
            .padding(bottom = 30.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Header("الإعدادات")

        Section("الجودة الافتراضية للفيديو") {
            Choices(
                listOf(0 to "أعلى جودة", 2160 to "4K", 1080 to "1080p", 720 to "720p", 480 to "480p", 360 to "360p")
            ) { (h, l) -> Pill(l, defaultHeight == h) { defaultHeight = h; prefs.defaultHeight = h } }
        }
        Section("صيغة الصوت") {
            Choices(listOf("mp3" to "MP3", "m4a" to "M4A")) { (f, l) ->
                Pill(l, audioFormat == f) { audioFormat = f; prefs.audioFormat = f }
            }
        }
        Section("لما أشارك لينك للتطبيق") {
            Choices(
                listOf("ask" to "اسألني كل مرة", "video" to "فيديو على طول", "audio" to "صوت على طول")
            ) { (a, l) -> Pill(l, shareAction == a) { shareAction = a; prefs.shareAction = a } }
        }
        Section(null) {
            ToggleRow("فيديو متوافق (H.264)", "يشتغل على أي موبايل أو برنامج مونتاج. اقفله لو عايز أعلى ضغط.", compat) {
                compat = it; prefs.compatibleVideo = it
            }
        }

        Section("تسجيل الدخول للمواقع") {
            Text("للمحتوى الخاص أو اللي محتاج حساب. الدخول بيفضل على الموبايل بس.", color = Muted, fontSize = 13.sp)
            Spacer(Modifier.height(8.dp))
            Cookies.sites.forEach { (name, _) ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .clickable {
                            ctx.startActivity(LoginActivity.intent(ctx, name))
                        }
                        .padding(vertical = 10.dp, horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(name, Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                    if (name in logged) {
                        Icon(Icons.Rounded.CheckCircle, null, tint = Color(0xFF5BD68A), modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("متسجّل", color = Color(0xFF5BD68A), fontSize = 13.sp)
                    } else Text("سجّل دخول", color = BrandLight, fontSize = 13.sp)
                }
            }
            if (logged.isNotEmpty()) TextButton({ Cookies.clear(ctx); logged = emptySet() }) {
                Text("تسجيل الخروج من كل المواقع", color = Muted)
            }
        }

        Section("محرك التحميل (yt-dlp)") {
            Text("الإصدار: ${engineVersion.ifBlank { "—" }}", color = Muted, fontSize = 13.sp)
            Text("المواقع بتغيّر طريقتها كتير، فالتحديث بيحل أغلب المشاكل.", color = Muted, fontSize = 13.sp)
            Spacer(Modifier.height(8.dp))
            Button(
                onClick = {
                    scope.launch {
                        message = runCatching { Engine.update(ctx.applicationContext, nightly) }
                            .getOrElse { "التحديث ماكملش: ${it.message}" }
                        engineVersion = runCatching { Engine.version(ctx) }.getOrDefault("")
                    }
                },
                enabled = engine is Engine.State.Ready,
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Surface2),
            ) { Text(if (engine is Engine.State.Updating) "بيحدّث…" else "حدّث المحرك دلوقتي") }
            ToggleRow("تحديث تلقائي كل يوم", null, autoUpd) { autoUpd = it; prefs.autoUpdateEngine = it }
            ToggleRow("نسخة Nightly", "أحدث إصلاحات يومية، استخدمها لو موقع معيّن واقف.", nightly) { nightly = it; prefs.nightlyEngine = it }
        }

        Section("التطبيق") {
            Text("Aswany Downloader ${BuildConfig.VERSION_NAME}", color = Muted, fontSize = 13.sp)
            Spacer(Modifier.height(8.dp))
            Button(
                onClick = {
                    scope.launch {
                        val u = runCatching { AppUpdater.check(ctx) }.getOrNull()
                        if (u == null) message = "عندك آخر إصدار ✓" else update = u
                    }
                },
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Surface2),
            ) { Text("دوّر على تحديث للتطبيق") }
            Spacer(Modifier.height(6.dp))
            Text("by Mustafa Alaswany · mustafaalaswany.com", color = Muted, fontSize = 12.sp)
        }
    }

    message?.let { m ->
        AlertDialog(
            onDismissRequest = { message = null },
            confirmButton = { TextButton({ message = null }) { Text("تمام", color = BrandLight) } },
            text = { Text(m) },
            containerColor = Surface1,
        )
    }
    update?.let { u -> UpdateDialog(u) { update = null } }
}

/** "New version" dialog: downloads the APK in-app, then opens the installer. */
@Composable
fun UpdateDialog(u: AppUpdater.Update, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var progress by remember { mutableStateOf<Float?>(null) }
    var file by remember { mutableStateOf<java.io.File?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var needPermission by remember { mutableStateOf(false) }
    val downloading = progress != null && file == null

    fun installNow(f: java.io.File) {
        if (AppUpdater.canInstall(ctx)) { needPermission = false; AppUpdater.install(ctx, f) }
        else { needPermission = true; AppUpdater.openInstallPermission(ctx) }
    }

    AlertDialog(
        onDismissRequest = { if (!downloading) onDismiss() },
        title = { Text("فيه إصدار جديد ${u.version}") },
        text = {
            Column {
                Text(u.notes.ifBlank { "التحديث هيتثبت فوق القديم، وتحميلاتك وإعداداتك هتفضل زي ما هي." }, maxLines = 10, color = Muted, fontSize = 14.sp)
                if (downloading) {
                    Spacer(Modifier.height(14.dp))
                    LinearProgressIndicator(
                        progress = { progress ?: 0f }, modifier = Modifier.fillMaxWidth(),
                        color = BrandLight, trackColor = Surface2,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text("بينزّل… ${((progress ?: 0f) * 100).toInt()}%", fontSize = 12.sp, color = Muted)
                }
                if (needPermission) {
                    Spacer(Modifier.height(10.dp))
                    Text("مرة واحدة بس: فعّل \"السماح من هذا المصدر\" للتطبيق وارجع دوس ثبّت.", fontSize = 13.sp)
                }
                error?.let {
                    Spacer(Modifier.height(10.dp))
                    Text(it, fontSize = 13.sp, color = MaterialTheme3Error)
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !downloading,
                onClick = {
                    val f = file
                    when {
                        f != null -> installNow(f)
                        !u.apkUrl.endsWith(".apk") -> {
                            ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u.apkUrl)))
                            onDismiss()
                        }
                        else -> scope.launch {
                            error = null
                            progress = 0f
                            runCatching { AppUpdater.download(ctx.applicationContext, u) { p -> progress = p } }
                                .onSuccess { file = it; installNow(it) }
                                .onFailure { error = "التنزيل فشل، اتأكد من النت وجرّب تاني."; progress = null }
                        }
                    }
                },
            ) {
                Text(
                    when { file != null -> "ثبّت"; downloading -> "بينزّل…"; else -> "حدّث دلوقتي" },
                    color = BrandLight, fontWeight = FontWeight.Bold,
                )
            }
        },
        dismissButton = {
            if (!downloading) TextButton(onDismiss) { Text("بعدين", color = Muted) }
        },
        containerColor = Surface1,
    )
}

@Composable
fun Section(title: String?, content: @Composable () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(Surface1)
            .padding(16.dp),
    ) {
        if (title != null) {
            Text(title, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            Spacer(Modifier.height(10.dp))
        }
        content()
    }
}

@Composable
fun ToggleRow(title: String, sub: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            if (sub != null) Text(sub, color = Muted, fontSize = 12.sp)
        }
        Switch(
            checked, onChange,
            colors = SwitchDefaults.colors(checkedTrackColor = Brand, checkedThumbColor = Color.White),
        )
    }
}
