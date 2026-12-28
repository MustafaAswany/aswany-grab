package com.aswany.grab

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage

val Brand = Color(0xFF9E3E39)
val BrandLight = Color(0xFFD7655E)
val Bg = Color(0xFF0E0E10)
val Surface1 = Color(0xFF18181B)
val Surface2 = Color(0xFF232327)
val Muted = Color(0xFF9A9AA2)

@Composable
fun GrabTheme(content: @Composable () -> Unit) {
    val scheme = darkColorScheme(
        primary = Brand,
        onPrimary = Color.White,
        secondary = BrandLight,
        background = Bg,
        surface = Surface1,
        surfaceVariant = Surface2,
        surfaceContainer = Surface1,
        surfaceContainerHigh = Surface2,
        surfaceContainerLow = Surface1,
        onSurface = Color(0xFFF2F2F4),
        onSurfaceVariant = Muted,
        outline = Color(0xFF3A3A40),
        error = Color(0xFFFF6B6B),
    )
    MaterialTheme(colorScheme = scheme) {
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
            content()
        }
    }
}

fun extractUrl(text: String?): String? {
    if (text.isNullOrBlank()) return null
    val m = Regex("""https?://[^\s<>"']+""").find(text) ?: return null
    return m.value.trimEnd(')', ']', '.', ',', '!', '؟', '،')
}

/**
 * For text that may be English inside the Arabic screens: laid out in its own direction (otherwise the end of a cut
 * line is lost), and still starting from the right.
 */
val AnyLanguage = TextStyle(textDirection = TextDirection.Content, textAlign = TextAlign.Right)

/** Keeps the pieces of a mixed Arabic and English line in their order. */
fun isolate(s: String) = "\u2068$s\u2069"

fun formatSize(bytes: Long): String = when {
    bytes <= 0 -> ""
    bytes < 1024 * 1024 -> "${bytes / 1024} KB"
    bytes < 1024L * 1024 * 1024 -> String.format(java.util.Locale.US, "%.1f MB", bytes / 1048576.0)
    else -> String.format(java.util.Locale.US, "%.2f GB", bytes / 1073741824.0)
}

fun formatDuration(sec: Int): String {
    if (sec <= 0) return ""
    val h = sec / 3600; val m = (sec % 3600) / 60; val s = sec % 60
    return if (h > 0) String.format(java.util.Locale.US, "%d:%02d:%02d", h, m, s)
    else String.format(java.util.Locale.US, "%d:%02d", m, s)
}

fun heightLabel(h: Int) = when {
    h >= 4320 -> "8K"
    h >= 2160 -> "4K"
    h >= 1440 -> "2K"
    else -> "${h}p"
}

@Composable
fun Pill(text: String, selected: Boolean, enabled: Boolean = true, sub: String? = null, onClick: () -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    Column(
        Modifier
            .clip(shape)
            .background(if (selected) Brand else Surface2)
            .border(1.dp, if (selected) BrandLight else Color.Transparent, shape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text, fontWeight = FontWeight.SemiBold, fontSize = 15.sp,
            color = if (!enabled) Muted.copy(alpha = .5f) else Color.White,
        )
        if (!sub.isNullOrBlank()) Text(sub, fontSize = 11.sp, color = if (selected) Color.White.copy(.8f) else Muted)
    }
}

@Composable
private fun KindTab(icon: ImageVector, text: String, selected: Boolean, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Row(
        modifier
            .clip(RoundedCornerShape(12.dp))
            .background(if (selected) Brand else Color.Transparent)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 10.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val c = when { !enabled -> Muted.copy(.4f); selected -> Color.White; else -> Muted }
        Icon(icon, null, tint = c, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text(text, color = c, fontWeight = FontWeight.SemiBold)
    }
}

/** Preview of the analyzed link + choose video / audio / image + download. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PickerContent(info: MediaInfo, onAgain: () -> Unit, onDownload: (Job) -> Unit) {
    val ctx = LocalContext.current
    val prefs = remember { Prefs(ctx) }
    val imageChoices = remember(info) {
        buildList {
            if (info.images.isNotEmpty()) add("all" to if (info.images.size > 1) "كل الصور (${info.images.size})" else "الصورة")
            if (info.thumbnail != null && info.hasVideo) add("thumb" to "صورة الغلاف")
        }
    }
    var kind by remember(info) {
        mutableStateOf(
            when {
                info.hasVideo -> Kind.VIDEO
                info.images.isNotEmpty() -> Kind.IMAGE
                info.hasAudio -> Kind.AUDIO
                else -> Kind.IMAGE
            }
        )
    }
    val heights = remember(info) { info.heights.filter { it >= 144 }.distinct() }
    var height by remember(info) {
        val d = prefs.defaultHeight
        mutableIntStateOf(if (d == 0) 0 else heights.firstOrNull { it <= d } ?: 0)
    }
    var audio by remember { mutableStateOf(prefs.audioFormat) }
    var image by remember(info) { mutableStateOf(imageChoices.firstOrNull()?.first ?: "thumb") }

    Column(Modifier.fillMaxWidth()) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(16 / 9f)
                .clip(RoundedCornerShape(18.dp))
                .background(Surface2),
        ) {
            if (info.thumbnail != null) {
                AsyncImage(
                    model = info.thumbnail, contentDescription = null,
                    contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize(),
                )
            }
            val d = formatDuration(info.duration)
            if (d.isNotEmpty()) {
                Text(
                    d, color = Color.White, fontSize = 12.sp,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(10.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color.Black.copy(.7f))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        Text(info.title, Modifier.fillMaxWidth(), fontWeight = FontWeight.Bold, fontSize = 17.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, style = AnyLanguage)
        val meta = listOfNotNull(
            info.site, info.uploader,
            if (info.isPlaylist) "قايمة تشغيل" + (if (info.itemCount > 1) " (${info.itemCount} فيديو)" else "")
            else if (info.itemCount > 1) "${info.itemCount} عناصر" else null,
        ).joinToString("  ·  ") { isolate(it) }
        Text(meta, color = Muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (info.total > info.itemCount) {
            val logged = remember(info) { info.site in Cookies.loggedInSites(ctx) }
            Spacer(Modifier.height(10.dp))
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(Surface2)
                    .padding(12.dp),
            ) {
                Text(
                    "دول ${info.itemCount} بس من ${info.total}." + if (logged) "" else " ${info.site} مش بيعرض الباقي غير بتسجيل دخول.",
                    color = Muted, fontSize = 13.sp,
                )
                if (!logged) LoginButton(info.site, onAgain)
            }
        }

        Spacer(Modifier.height(16.dp))
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(Surface2)
                .padding(4.dp),
        ) {
            KindTab(Icons.Rounded.Movie, "فيديو", kind == Kind.VIDEO, info.hasVideo, Modifier.weight(1f)) { kind = Kind.VIDEO }
            KindTab(Icons.Rounded.MusicNote, "صوت", kind == Kind.AUDIO, info.hasAudio, Modifier.weight(1f)) { kind = Kind.AUDIO }
            KindTab(Icons.Rounded.Image, "صور", kind == Kind.IMAGE, imageChoices.isNotEmpty(), Modifier.weight(1f)) { kind = Kind.IMAGE }
        }
        Spacer(Modifier.height(14.dp))

        AnimatedContent(targetState = kind, label = "kind") { k ->
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when (k) {
                    Kind.VIDEO -> {
                        Pill("أعلى جودة", height == 0, sub = heights.firstOrNull()?.let { h ->
                            listOf(heightLabel(h), formatSize(info.sizeByHeight[h] ?: 0)).filter { it.isNotBlank() }.joinToString(" · ")
                        }) { height = 0 }
                        heights.forEach { h ->
                            Pill(heightLabel(h), height == h, sub = formatSize(info.sizeByHeight[h] ?: 0)) { height = h }
                        }
                    }
                    Kind.AUDIO -> {
                        Pill("MP3", audio == "mp3", sub = "يشتغل على أي حاجة") { audio = "mp3" }
                        Pill("M4A", audio == "m4a", sub = "أسرع في التجهيز") { audio = "m4a" }
                    }
                    Kind.IMAGE -> imageChoices.forEach { (id, label) ->
                        Pill(label, image == id) { image = id }
                    }
                }
            }
        }

        Spacer(Modifier.height(18.dp))
        Button(
            onClick = {
                val base = Job(
                    id = Downloads.newId(), url = info.url, title = info.title,
                    thumb = info.thumbnail, kind = kind,
                    infoPath = info.infoPath.takeIf { !info.isPlaylist }, strategy = info.strategy,
                )
                val job = when (kind) {
                    Kind.VIDEO -> base.copy(height = height)
                    Kind.AUDIO -> base.copy(audioFormat = audio)
                    Kind.IMAGE -> base.copy(
                        images = if (image == "all" && info.images.isNotEmpty()) info.images
                        else listOfNotNull(info.thumbnail?.let { ImageItem(it, "jpg", info.thumbHeaders) }),
                    )
                }
                onDownload(job)
            },
            modifier = Modifier
                .fillMaxWidth()
                .height(54.dp),
            shape = RoundedCornerShape(16.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Brand),
        ) {
            Icon(Icons.Rounded.Download, null)
            Spacer(Modifier.width(8.dp))
            Text("حمّل", fontSize = 17.sp, fontWeight = FontWeight.Bold)
        }
    }
}

sealed interface Analysis {
    data object Idle : Analysis
    data class Loading(val stage: String = "بيجيب التفاصيل…") : Analysis
    data class Failed(val msg: String, val detail: String? = null, val login: String? = null) : Analysis
    data class Ready(val info: MediaInfo) : Analysis
}

@Composable
fun AnalysisView(state: Analysis, onRetry: () -> Unit, onQuick: (Kind) -> Unit, onDownload: (Job) -> Unit) {
    when (state) {
        Analysis.Idle -> Unit
        is Analysis.Loading -> Column(
            Modifier
                .fillMaxWidth()
                .padding(vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            CircularProgressIndicator(color = BrandLight)
            Spacer(Modifier.height(12.dp))
            Text(state.stage, color = Muted)
            Spacer(Modifier.height(20.dp))
            Text("مش عايز تستنى؟ ابدأ على طول:", color = Muted, fontSize = 13.sp)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Pill("فيديو", false) { onQuick(Kind.VIDEO) }
                Pill("صوت", false) { onQuick(Kind.AUDIO) }
            }
        }
        is Analysis.Failed -> Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(Surface2)
                .padding(16.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.ErrorOutline, null, tint = MaterialTheme.colorScheme.error)
                Spacer(Modifier.width(8.dp))
                Text("حصلت مشكلة", fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.height(6.dp))
            Text(state.msg, color = Muted, fontSize = 14.sp)
            state.login?.let {
                Spacer(Modifier.height(10.dp))
                LoginButton(it, onRetry)
            }
            Row {
                TextButton(onClick = onRetry) { Text("جرّب تاني", color = BrandLight) }
                state.detail?.let { CopyDetail(it) }
            }
        }
        is Analysis.Ready -> PickerContent(state.info, onRetry, onDownload)
    }
}

/** Runs analysis whenever [url] changes (non-null). */
@Composable
fun rememberAnalysis(url: String?, nonce: Int): Analysis {
    val ctx = LocalContext.current
    var state by remember { mutableStateOf<Analysis>(Analysis.Idle) }
    LaunchedEffect(url, nonce) {
        if (url == null) { state = Analysis.Idle; return@LaunchedEffect }
        state = Analysis.Loading()
        state = try {
            Analysis.Ready(Engine.analyze(ctx.applicationContext, url) { state = Analysis.Loading(it) })
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            Analysis.Failed(e.message ?: "خطأ غير معروف", (e as? GrabException)?.detail, (e as? GrabException)?.login)
        }
    }
    return state
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun <T> Choices(items: List<T>, item: @Composable (T) -> Unit) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) { items.forEach { item(it) } }
}

/** Opens the login page of [site]; [onDone] runs when the user comes back logged in. */
@Composable
fun LoginButton(site: String, onDone: () -> Unit) {
    val ctx = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == android.app.Activity.RESULT_OK) onDone()
    }
    Button(
        onClick = { launcher.launch(LoginActivity.intent(ctx, site)) },
        shape = RoundedCornerShape(12.dp),
        colors = ButtonDefaults.buttonColors(containerColor = Brand),
    ) {
        Icon(Icons.Rounded.Lock, null, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(8.dp))
        Text("سجّل دخول $site", fontWeight = FontWeight.Bold)
    }
}

/** Copies the raw reason of a failure, so it can be sent to whoever fixes the app. */
@Composable
fun CopyDetail(detail: String) {
    val clipboard = LocalClipboardManager.current
    val ctx = LocalContext.current
    TextButton({
        clipboard.setText(AnnotatedString(detail))
        android.widget.Toast.makeText(ctx, "اتنسخت", android.widget.Toast.LENGTH_SHORT).show()
    }) { Text("انسخ تفاصيل المشكلة", color = Muted) }
}

/** A download that starts right away, before we know anything about the link. */
fun quickJob(ctx: android.content.Context, url: String, kind: Kind): Job {
    val prefs = Prefs(ctx)
    return Job(
        id = Downloads.newId(), url = url, title = "من ${Engine.siteOf(url)}", thumb = null, kind = kind,
        height = prefs.defaultHeight, audioFormat = prefs.audioFormat, quick = true,
    )
}
