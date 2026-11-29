package com.aswany.grab

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Opens as a bottom sheet over Instagram / YouTube / any app that shares a link. */
class ShareActivity : ComponentActivity() {

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val text = intent.getStringExtra(Intent.EXTRA_TEXT)
            ?: (if (Build.VERSION.SDK_INT >= 23) intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString() else null)
            ?: intent.dataString
        val url = extractUrl(text)
        if (url == null) {
            Toast.makeText(this, "مالقيتش لينك في اللي اتشارك", Toast.LENGTH_SHORT).show()
            finish(); return
        }
        val prefs = Prefs(this)
        val quick = prefs.shareAction

        setContent {
            GrabTheme {
                val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
                var nonce by remember { mutableIntStateOf(0) }
                val analysis = rememberAnalysis(url, nonce)

                fun start(job: Job) {
                    Downloads.enqueue(applicationContext, job)
                    Toast.makeText(applicationContext, "بدأ التحميل: ${job.label()}", Toast.LENGTH_SHORT).show()
                    finish()
                }

                LaunchedEffect(analysis) {
                    val a = analysis
                    if (quick != "ask" && a is Analysis.Ready) {
                        val info = a.info
                        val base = Job(Downloads.newId(), info.url, info.title, info.thumbnail, Kind.VIDEO)
                        when {
                            quick == "audio" && info.hasAudio -> start(base.copy(kind = Kind.AUDIO, audioFormat = prefs.audioFormat))
                            quick == "video" && info.hasVideo -> start(base.copy(height = prefs.defaultHeight))
                            !info.hasVideo && info.images.isNotEmpty() -> start(base.copy(kind = Kind.IMAGE, images = info.images))
                        }
                    }
                }

                ModalBottomSheet(
                    onDismissRequest = { finish() },
                    sheetState = sheet,
                    containerColor = Bg,
                    dragHandle = {
                        Box(
                            Modifier
                                .padding(top = 10.dp)
                                .size(width = 40.dp, height = 4.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(Surface2)
                        )
                    },
                ) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 18.dp)
                            .padding(bottom = 16.dp)
                            .navigationBarsPadding(),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 12.dp)) {
                            Box(
                                Modifier
                                    .size(28.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(Brand),
                                contentAlignment = Alignment.Center,
                            ) { Icon(Icons.Rounded.Download, null, tint = Color.White, modifier = Modifier.size(16.dp)) }
                            Spacer(Modifier.width(8.dp))
                            Text("Aswany Grab", fontWeight = FontWeight.Black, fontSize = 18.sp)
                        }
                        AnalysisView(analysis, onRetry = { nonce++ }) { start(it) }
                        Spacer(Modifier.height(8.dp))
                    }
                }
            }
        }
    }
}
