package com.aliyusbly.safetube.player

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView

private const val TAG = "SafeTubePlayer"

/**
 * Sound + subtitles but NO picture means the video frames are not being drawn.
 * Software rendering (LAYER_TYPE_SOFTWARE) is the usual cause, so it is OFF by default.
 * Only turn it on if the page itself crashes on your phone.
 */
private const val SOFTWARE_LAYER = false

/**
 * false = load the video page directly (single-video look, what you wanted).
 * true  = fallback: load the video inside a tiny wrapper page. This is the layout that
 *         is known to show the picture on your phone. Flip it only if you still get no picture.
 */
private const val USE_WRAPPER_PAGE = false

/** The page can never scroll or rubber-band, but touches still reach the player (seek bar works). */
private class LockedWebView(context: Context) : WebView(context) {
    override fun scrollTo(x: Int, y: Int) {}

    override fun overScrollBy(
        deltaX: Int, deltaY: Int, scrollX: Int, scrollY: Int,
        scrollRangeX: Int, scrollRangeY: Int, maxOverScrollX: Int, maxOverScrollY: Int,
        isTouchEvent: Boolean
    ): Boolean = false
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun YouTubePlayer(
    videoId: String,
    modifier: Modifier = Modifier,
    autoplay: Boolean = false,
    fullscreen: Boolean = false // kept so existing call sites compile; the app resizes the player itself
) {
    key(videoId, autoplay) {
        AndroidView(
            modifier = modifier,
            factory = { context ->
                LockedWebView(context).apply {
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                    setBackgroundColor(Color.BLACK)
                    if (SOFTWARE_LAYER) setLayerType(View.LAYER_TYPE_SOFTWARE, null)

                    isVerticalScrollBarEnabled = false
                    isHorizontalScrollBarEnabled = false
                    overScrollMode = View.OVER_SCROLL_NEVER

                    settings.apply {
                        javaScriptEnabled = true
                        domStorageEnabled = true
                        mediaPlaybackRequiresUserGesture = !autoplay
                        cacheMode = WebSettings.LOAD_DEFAULT
                        setSupportMultipleWindows(false)
                        allowFileAccess = false
                    }

                    webChromeClient = WebChromeClient()
                    webViewClient = object : WebViewClient() {
                        // true = blocked. Logo, title, Subscribe, Sign in, "Watch on YouTube"
                        // all try to navigate somewhere else, so they do nothing.
                        override fun shouldOverrideUrlLoading(
                            view: WebView?,
                            request: WebResourceRequest?
                        ): Boolean {
                            val uri = request?.url ?: return true
                            val host = uri.host.orEmpty()
                            val isThisEmbed = (host == "www.youtube.com" || host == "youtube.com") &&
                                (uri.path ?: "").startsWith("/embed/")
                            return !isThisEmbed
                        }

                        // If the phone's GPU renderer dies, don't take the whole app down with it
                        override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                            Log.e(TAG, "WebView renderer gone, crashed=${detail?.didCrash()}")
                            return true
                        }
                    }

                    val safeId = videoId.replace(Regex("[^A-Za-z0-9_-]"), "")
                    val loop = if (autoplay) "&loop=1&playlist=$safeId" else ""
                    val autoParam = if (autoplay) "&autoplay=1" else ""

                    if (USE_WRAPPER_PAGE) {
                        val src = "https://www.youtube.com/embed/$safeId?playsinline=1$autoParam$loop"
                        val html = """
                            <!doctype html><html><head><meta name="viewport" content="width=device-width, initial-scale=1.0"></head>
                            <body style="margin:0;background:#000">
                            <iframe style="display:block;width:100%;height:100vh;min-height:200px;border:0"
                              src="$src" title="YouTube video player" frameborder="0"
                              allow="accelerometer; autoplay; clipboard-write; encrypted-media; gyroscope; picture-in-picture; web-share"
                              referrerpolicy="strict-origin-when-cross-origin" allowfullscreen></iframe>
                            </body></html>
                        """.trimIndent()
                        loadDataWithBaseURL("https://www.youtube.com", html, "text/html", "UTF-8", null)
                    } else {
                        val embedUrl = "https://www.youtube.com/embed/$safeId" +
                            "?playsinline=1&rel=0&fs=0&modestbranding=1&iv_load_policy=3$autoParam$loop"
                        // YouTube refuses embeds that arrive with no Referer (error 152/153)
                        loadUrl(embedUrl, mapOf("Referer" to "https://${context.packageName}"))
                    }
                }
            },
            onRelease = { webView ->
                webView.stopLoading()
                webView.loadUrl("about:blank")
                webView.destroy()
            }
        )
    }
}
