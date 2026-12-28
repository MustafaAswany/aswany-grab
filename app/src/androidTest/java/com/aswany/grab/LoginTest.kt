package com.aswany.grab

import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import org.junit.Test
import org.junit.runner.RunWith

/** Opens one site's login page (-e site Facebook) and keeps it on the screen, for scripts/emu-links.sh to take a picture. */
@RunWith(AndroidJUnit4::class)
class LoginTest {
    private fun webIn(v: View): WebView? = v as? WebView
        ?: (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { webIn(g.getChildAt(it)) } }

    private fun onWeb(f: (WebView) -> Unit) = Handler(Looper.getMainLooper()).post {
        ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
            .filterIsInstance<LoginActivity>().firstNotNullOfOrNull { webIn(it.window.decorView) }?.let(f)
    }

    @Test
    fun page() {
        val args = InstrumentationRegistry.getArguments()
        val site = args.getString("site") ?: return
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        ctx.startActivity(LoginActivity.intent(ctx, site).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        Thread.sleep(3_000)
        // Another address for the same page, to compare
        args.getString("page")?.let { p ->
            onWeb { w -> args.getString("agent")?.let { w.settings.userAgentString = it.replace('_', ' ') }; w.loadUrl(p) }
        }
        Thread.sleep(27_000)
        onWeb { Log.i("GRABTEST", "LOGINPAGE $site ${it.url?.take(100)} webview=${WebView.getCurrentWebViewPackage()?.versionName}") }
        Thread.sleep(6_000)
    }
}
