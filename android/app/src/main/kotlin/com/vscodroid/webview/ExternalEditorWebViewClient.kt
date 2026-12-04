package com.vscodroid.webview

import android.annotation.SuppressLint
import android.net.Uri
import android.net.http.SslError
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import com.vscodroid.util.CrashReporter

/**
 * The client for an editor this app does not run.
 *
 * [VSCodroidWebViewClient] exists to guard the bundled server: it decides which
 * of that server's paths may become the page, rewrites CDN hosts onto it so the
 * editor works offline, and holds a folder behind a trust question. None of that
 * applies to somebody else's server. Its assets are its own, its folders are its
 * own, and there is nothing to rewrite, applying those rules here would refuse
 * its pages and point its resources at a port that is not serving them.
 *
 * What is left is the part a browser does: stay on the editor's origin, hand
 * everything else away, and say so when the connection fails instead of leaving
 * a blank window.
 */
/*
 * [onRenderProcessGone] is below, for the reason the sibling client's annotation
 * gives: the renderer death is handled and the detector does not read the
 * override. `VSCodroidWebViewClient` carries the same suppression.
 */
@SuppressLint("MissingOnRenderProcessGone")
class ExternalEditorWebViewClient(
    /** Scheme, host and port of the editor. Read per navigation, so a changed address takes effect. */
    private val editorOrigin: () -> Uri?,
    /** AURL to open outside this app. */
    private val onHandOff: (Uri) -> Unit,
    /** One of [CONTROL_RETRY] or [CONTROL_CHANGE], from the failure page's own links. */
    private val onControl: (String) -> Unit,
    /** Why the page could not be loaded; the text the failure page shows. */
    private val onMainFrameError: (String) -> Unit,
    /** The renderer died. Answered true, because the alternative is this app dying with it. */
    private val onRendererDied: () -> Unit,
) : WebViewClient() {

    /**
     * A renderer that dies takes every WebView in the process with it, and the
     * platform's answer when nobody handles this is to kill the app. The bundled
     * client handles it by rebuilding the view; this one hands the same event to
     * the same place, so a crash in the editor costs a reload rather than the
     * session.
     */
    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
        CrashReporter.recordRendererDeath(view.context, detail)
        onRendererDied()
        return true
    }

    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
        val url = request.url
        // The failure page's controls. A navigation rather than a script because
        // the page carries no bridge, which is the same reason the bundled
        // error pages use links.
        if (url.scheme == "vscodroid") {
            onControl(url.host.orEmpty())
            return true
        }
        if (isEditorOrigin(url)) return false
        // Everything else leaves: another host, or a scheme this WebView cannot
        // render (mailto:, ssh:, intent:). The tap did something, so it is worth
        // a browser rather than a dead link.
        onHandOff(url)
        return true
    }

    override fun onReceivedError(
        view: WebView,
        request: WebResourceRequest,
        error: WebResourceError,
    ) {
        // A subresource that fails is the page's business: the editor loads
        // extension resources from several places and copes with a miss itself.
        if (!request.isForMainFrame) return
        onMainFrameError(error.description?.toString().orEmpty())
    }

    override fun onReceivedSslError(
        view: WebView,
        handler: SslErrorHandler,
        error: SslError,
    ) {
        // Refused, as the platform would, but said out loud: a silent cancel left
        // a white window and nothing else to go on. A certificate this device
        // does not accept is a decision for the person, not for this class.
        handler.cancel()
        onMainFrameError("TLS: ${error.primaryError}")
    }

    private fun isEditorOrigin(url: Uri): Boolean {
        val origin = editorOrigin() ?: return false
        if (!url.scheme.equals(origin.scheme, ignoreCase = true)) return false
        if (!url.host.equals(origin.host, ignoreCase = true)) return false
        return effectivePort(url) == effectivePort(origin)
    }

    private fun effectivePort(uri: Uri): Int = when {
        uri.port > 0 -> uri.port
        uri.scheme.equals("https", ignoreCase = true) -> 443
        else -> 80
    }

    companion object {
        const val CONTROL_RETRY = "retry"
        const val CONTROL_CHANGE = "change"
    }
}
