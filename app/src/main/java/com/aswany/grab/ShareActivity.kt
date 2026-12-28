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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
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
    private var url by mutableStateOf<String?>(null)
    private var nonce by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (open(intent)) show()
    }

    /** Another link was shared while the sheet of the last one is still open behind: the new one takes its place. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        open(intent)
    }

    /** Takes the link out of what was shared. False if there's nothing to show for it. */
    private fun open(intent: Intent): Boolean {
        val text = intent.getStringExtra(Intent.EXTRA_TEXT)
            ?: (if (Build.VERSION.SDK_INT >= 23) intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString() else null)
            ?: intent.dataString
        val link = extractUrl(text)
        if (link == null) {
            Toast.makeText(this, "مالقيتش لينك في اللي اتشارك", Toast.LENGTH_SHORT).show()
            finish()
            return false
        }
        val quick = Prefs(this).shareAction
        if (quick != "ask") {
            // "Download right away": the download finds the details itself, so there's nothing to wait for here
            quickStart(link, if (quick == "audio") Kind.AUDIO else Kind.VIDEO)
            return false
        }
        url = link
        nonce++
        return true
    }

    @OptIn(ExperimentalMaterial3Api::class)
    private fun show() {
        setContent {
            GrabTheme {
                val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
                val analysis = rememberAnalysis(url, nonce)

                fun start(job: Job) {
                    Downloads.enqueue(applicationContext, job)
                    Toast.makeText(applicationContext, "بدأ التحميل: ${job.label()}", Toast.LENGTH_SHORT).show()
                    finish()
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
                            Text("Aswany Downloader", fontWeight = FontWeight.Black, fontSize = 18.sp)
                        }
                        AnalysisView(analysis, onRetry = { nonce++ }, onQuick = { kind -> url?.let { quickStart(it, kind) } }) { start(it) }
                        Spacer(Modifier.height(8.dp))
                    }
                }
            }
        }
    }

    private fun quickStart(url: String, kind: Kind) {
        Downloads.enqueue(applicationContext, quickJob(this, url, kind))
        Toast.makeText(applicationContext, "بدأ التحميل، تابعه من الإشعارات", Toast.LENGTH_SHORT).show()
        finish()
    }
}
