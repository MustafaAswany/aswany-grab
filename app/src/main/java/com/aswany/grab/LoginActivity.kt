package com.aswany.grab

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView

/**
 * Log in to a site inside a WebView, then export its cookies for yt-dlp. Closes by itself once the site has logged
 * the user in, and answers RESULT_OK if there's a login to use.
 */
class LoginActivity : ComponentActivity() {
    private var web: WebView? = null
    private var name = ""
    private var before: String? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        name = intent.getStringExtra("name") ?: "Instagram"
        val url = Cookies.sites.firstOrNull { it.first == name }?.second ?: run { finish(); return }
        before = Cookies.session(name)

        setContent {
            GrabTheme {
                var progress by remember { mutableIntStateOf(0) }
                BackHandler {
                    val w = web
                    if (w != null && w.canGoBack()) w.goBack() else done()
                }
                Surface(Modifier.fillMaxSize(), color = Bg) { Column(
                    Modifier
                        .fillMaxSize()
                        .statusBarsPadding()
                        .navigationBarsPadding()
                ) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton({ done() }) { Icon(Icons.Rounded.Close, null) }
                        Text("سجّل دخول $name", Modifier.weight(1f), fontWeight = FontWeight.Bold)
                        Button(
                            onClick = { done() },
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Brand),
                        ) { Text("خلصت") }
                    }
                    if (progress in 1..99) LinearProgressIndicator(
                        progress = { progress / 100f }, modifier = Modifier.fillMaxWidth(),
                        color = BrandLight, trackColor = Surface2,
                    )
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { ctx ->
                            WebView(ctx).apply {
                                // Without a definite size, pages that fill the screen (Facebook, Instagram) come out empty
                                layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = true
                                settings.userAgentString = settings.userAgentString.replace("; wv", "")
                                CookieManager.getInstance().setAcceptCookie(true)
                                CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                                webViewClient = object : WebViewClient() {
                                    /** Some sites try to open their own app from here, which only breaks the page. */
                                    override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean =
                                        request?.url?.scheme?.startsWith("http") != true

                                    override fun onPageFinished(view: WebView?, url: String?) {
                                        val now = Cookies.session(name)
                                        if (now != null && now != before) done()
                                    }
                                }
                                webChromeClient = object : WebChromeClient() {
                                    override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                        progress = newProgress
                                        Log.i("GRABTEST", "LOGIN progress $newProgress ${view?.url}")
                                    }

                                    override fun onConsoleMessage(m: ConsoleMessage?): Boolean {
                                        Log.i("GRABTEST", "LOGIN console ${m?.message()?.take(200)}")
                                        return true
                                    }
                                }
                                loadUrl(url)
                                web = this
                            }
                        },
                    )
                } }
            }
        }
    }

    private fun done() {
        if (isFinishing) return
        val logged = Cookies.session(name) != null
        if (logged) {
            Cookies.export(this)
            setResult(Activity.RESULT_OK)
        }
        Toast.makeText(this, if (logged) "اتحفظ تسجيل الدخول ✓" else "ماسجّلتش دخول", Toast.LENGTH_SHORT).show()
        finish()
    }

    override fun onDestroy() {
        web?.destroy()
        web = null
        super.onDestroy()
    }

    companion object {
        fun intent(ctx: Context, site: String) = Intent(ctx, LoginActivity::class.java).putExtra("name", site)
    }
}
