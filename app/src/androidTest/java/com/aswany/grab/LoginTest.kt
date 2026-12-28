package com.aswany.grab

import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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

    /** What happens after the site lets the user in, with made-up cookies: it closes by itself and the engine gets the login. */
    @Test
    fun closesAfterLogin() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        assertFalse("Facebook" in Cookies.loggedInSites(ctx))
        ctx.startActivity(LoginActivity.intent(ctx, "Facebook").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        Thread.sleep(8_000)
        assertTrue("the page closed before the login", isOpen())
        // Off the internet from here: the real site would throw the made-up login away
        onWeb { it.settings.blockNetworkLoads = true; it.loadUrl("about:blank") }
        Thread.sleep(1_500)
        val cm = CookieManager.getInstance()
        listOf("c_user=100", "xs=made-up").forEach { cm.setCookie("https://www.facebook.com", "$it; domain=.facebook.com; path=/; secure") }
        Thread.sleep(6_000)
        val open = isOpen()
        val sites = Cookies.loggedInSites(ctx)
        val lines = Cookies.copyFor(ctx, "Facebook", "test")?.readLines().orEmpty()
        val left = Cookies.copyFor(ctx, "Instagram", "test")
        Cookies.clear(ctx)
        Log.i("GRABTEST", "LOGIN open=$open sites=$sites lines=${lines.size} agent=${Cookies.facebookAgent(ctx)}")
        assertFalse("it stayed open", open)
        assertEquals(setOf("Facebook"), sites)
        assertTrue(lines.any { it.startsWith(".facebook.com\t") && it.endsWith("\txs\tmade-up") })
        assertNull(left)
        assertTrue(Cookies.loggedInSites(ctx).isEmpty())
    }

    private fun isOpen(): Boolean {
        var open = false
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            open = Stage.values().filter { it != Stage.DESTROYED && it != Stage.STOPPED }
                .any { s -> ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(s).any { it is LoginActivity } }
        }
        return open
    }

    @Test
    fun page() {
        val args = InstrumentationRegistry.getArguments()
        val site = args.getString("site") ?: return
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        ctx.startActivity(LoginActivity.intent(ctx, site).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        Thread.sleep(30_000)
        onWeb { Log.i("GRABTEST", "LOGINPAGE $site ${it.url?.take(100)} webview=${WebView.getCurrentWebViewPackage()?.versionName}") }
        Thread.sleep(6_000)
    }
}
