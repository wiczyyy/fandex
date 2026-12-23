package app.fandex

import android.annotation.SuppressLint
import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient

// Some download pages (MediaFire, at times) only show their download link to
// a real browser: they check with JavaScript first. This opens the page in a
// hidden browser view, waits for the link and hands it back with the
// browser's cookies and name, so the download itself can go on as usual.
object WebResolve {
    class Found(val url: String, val agent: String, val cookie: String?, val referer: String)

    private const val FIND = "(function(){var a=document.querySelector('#downloadButton')||" +
        "document.querySelector('a[href*=\"download\"][href*=\"mediafire.com\"]');if(!a)return '';" +
        "var s=a.getAttribute('data-scrambled-url');if(s){try{return atob(s)}catch(e){}}return a.href||''})()"

    @SuppressLint("SetJavaScriptEnabled")
    fun find(a: Activity, page: String, timeoutMs: Long = 40_000, done: (Found?) -> Unit) {
        val ui = Handler(Looper.getMainLooper())
        ui.post {
            var finished = false
            val web = WebView(a)
            fun finish(f: Found?) {
                if (finished) return
                finished = true
                ui.post { runCatching { (web.parent as? ViewGroup)?.removeView(web); web.stopLoading(); web.destroy() } }
                done(f)
            }
            fun found(link: String) {
                if (!link.startsWith("http")) return
                runCatching { CookieManager.getInstance().flush() }
                finish(Found(link, web.settings.userAgentString, CookieManager.getInstance().getCookie(link), page))
            }
            web.settings.javaScriptEnabled = true
            web.settings.domStorageEnabled = true
            CookieManager.getInstance().setAcceptCookie(true)
            web.setDownloadListener { url, _, _, _, _ -> found(url) }
            web.webViewClient = object : WebViewClient() {}
            // A tiny, see-through view: it has to be in the window for some
            // pages' scripts to run.
            (a.window.decorView as? ViewGroup)?.addView(web, ViewGroup.LayoutParams(2, 2))
            web.alpha = 0f
            web.loadUrl(page)
            val start = System.currentTimeMillis()
            val look = object : Runnable {
                override fun run() {
                    if (finished) return
                    if (System.currentTimeMillis() - start > timeoutMs) { android.util.Log.w("FanDex", "download failed: class=BROWSER_TIMEOUT status=0 host=${runCatching { java.net.URL(page).host }.getOrDefault("?")}"); finish(null); return }
                    runCatching {
                        web.evaluateJavascript(FIND) { v ->
                            val link = v?.trim('"')?.replace("\\u0026", "&")?.replace("\\/", "/").orEmpty()
                            if (link.contains("download") && link.startsWith("http")) found(link)
                        }
                    }
                    ui.postDelayed(this, 1500)
                }
            }
            ui.postDelayed(look, 2500)
        }
    }
}
