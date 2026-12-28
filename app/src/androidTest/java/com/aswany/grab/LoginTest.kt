package com.aswany.grab

import android.app.Activity
import android.content.Intent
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

/** Opens every site's login page and takes a picture of it: a page that doesn't open makes the login useless. */
@RunWith(AndroidJUnit4::class)
class LoginTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx = inst.targetContext.applicationContext

    private fun shot(name: String) {
        inst.uiAutomation.executeShellCommand("screencap -p /sdcard/login-$name.png").close()
        Thread.sleep(2000)
    }

    private fun webIn(v: View): WebView? = v as? WebView
        ?: (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { webIn(g.getChildAt(it)) } }

    private fun onWeb(f: (WebView) -> Unit) = inst.runOnMainSync {
        ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
            .filterIsInstance<LoginActivity>().firstNotNullOfOrNull { a: Activity -> webIn(a.window.decorView) }?.let(f)
    }

    private fun open(site: String) {
        ctx.startActivity(LoginActivity.intent(ctx, site).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        Thread.sleep(16_000)
        onWeb { Log.i("GRABTEST", "LOGINPAGE $site ${it.url?.take(90)} webview=${WebView.getCurrentWebViewPackage()?.versionName}") }
    }

    @Test
    fun pages() {
        for ((n, site) in Cookies.sites.map { it.first }.withIndex()) {
            open(site)
            shot("$n-$site")
        }
        open("Facebook")
        val desktop = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/143.0.0.0 Safari/537.36"
        for ((n, w) in listOf("https://m.facebook.com/login.php" to null, "https://www.facebook.com/login/" to desktop).withIndex()) {
            onWeb { v -> w.second?.let { v.settings.userAgentString = it }; v.loadUrl(w.first) }
            Thread.sleep(14_000)
            onWeb { Log.i("GRABTEST", "LOGINPAGE fb$n ${it.url?.take(90)}") }
            shot("8$n-Facebook")
        }
    }
}
