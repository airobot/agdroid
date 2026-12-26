package dev.agdroid.core

import java.net.URI

/**
 * Normalized web origin (`agtermCore/HtmlOverlay.swift` `HtmlOrigin`): lowercase `http`/`https` scheme,
 * lowercase host, and effective port (`http -> 80`, `https -> 443`).
 */
data class HtmlOrigin(val scheme: String, val host: String, val port: Int) {
    val display: String
        get() {
            val name = if (':' in host) "[$host]" else host
            val defaultPort = if (scheme == "https") 443 else 80
            return if (port == defaultPort) "$scheme://$name" else "$scheme://$name:$port"
        }

    companion object {
        fun parse(url: String): HtmlOrigin? {
            val sep = url.indexOf("://")
            if (sep <= 0) return null
            val authStart = sep + 3
            var authEnd = url.length
            for (i in authStart until url.length) {
                val c = url[i]
                if (c == '/' || c == '?' || c == '#') { authEnd = i; break }
            }
            val uri = runCatching { URI(url.substring(0, authEnd)) }.getOrNull() ?: return null
            val scheme = uri.scheme?.lowercase() ?: return null
            if (scheme != "http" && scheme != "https") return null
            val rawHost = uri.host?.lowercase()?.removePrefix("[")?.removeSuffix("]") ?: return null
            if (rawHost.isEmpty()) return null
            val defaultPort = if (scheme == "https") 443 else 80
            val port = if (uri.port == -1) defaultPort else uri.port
            if (port !in 1..65535) return null
            return HtmlOrigin(scheme, rawHost, port)
        }
    }
}

enum class PageNavigationTarget { MAIN_FRAME, SUBFRAME, NEW_WINDOW }

data class PageNavigationAction(
    val url: String,
    val target: PageNavigationTarget,
    val userActivated: Boolean,
)

enum class PageNavigationDecision { ALLOW, OPEN_EXTERNAL, CANCEL }

/**
 * Security-relevant WebView configuration identity: changing any field rebuilds the WebView along with
 * its profile, origin, JS settings, guards, bridge, and prompt gate; a token-only rejoin keeps it.
 */
data class PageWebConfigKey(
    val page: String,
    val source: PageSource,
    val javascript: Boolean,
    val persistent: Boolean,
    val chromeless: Boolean,
    val browse: Boolean,
    val markdownLinks: MarkdownLinks?,
    val refusesText: Boolean,
    val bridged: Boolean,
    val ownSession: Boolean,
)

/**
 * Navigation policy matching `agtermCore/HtmlOverlay.swift` (`HtmlNavigationPolicy.decide`):
 * pins non-browse URL/Forwarded pages to their initial origin, separates top-level/subframe/new-window,
 * and requires user activation before offering an external browser handoff.
 */
object PageNavigationPolicy {
    private val FRAME_DESTINATIONS = setOf("iframe", "frame", "fencedframe", "document", "object", "embed")
    private val SUBRESOURCE_DESTINATIONS = setOf(
        "image", "style", "script", "font", "audio", "video", "empty", "manifest", "track", "worker", "sharedworker", "xslt",
    )

    fun decide(
        action: PageNavigationAction,
        page: PresentationPage,
        initialUrl: String? = null,
    ): PageNavigationDecision {
        if (page.source is PageSource.Text) {
            return if (action.target == PageNavigationTarget.MAIN_FRAME && action.url == "about:blank") {
                PageNavigationDecision.ALLOW
            } else {
                PageNavigationDecision.CANCEL
            }
        }
        if (page.source is PageSource.Image) return PageNavigationDecision.CANCEL

        val scheme = action.url.indexOf(':').takeIf { it > 0 }?.let { action.url.substring(0, it).lowercase() }
        val origin = HtmlOrigin.parse(action.url)
        val ownHost = PageOrigin.host(page.page)
        val ownOrigin = HtmlOrigin("https", ownHost, 443)
        val isOwnOrigin = origin != null && origin == ownOrigin
        val isSyntheticHost = origin != null && (origin.host == ownHost || origin.host.endsWith(".agterm-page.invalid"))
        val isExternalWeb = origin != null && !isSyntheticHost

        if (action.target == PageNavigationTarget.NEW_WINDOW) {
            return if (isExternalWeb && action.userActivated) PageNavigationDecision.OPEN_EXTERNAL else PageNavigationDecision.CANCEL
        }
        if (scheme == "about" && page.source !is PageSource.Pdf) return PageNavigationDecision.ALLOW

        return when (val src = page.source) {
            is PageSource.File -> when {
                isOwnOrigin -> PageNavigationDecision.ALLOW
                isExternalWeb -> if (action.userActivated) PageNavigationDecision.OPEN_EXTERNAL else PageNavigationDecision.CANCEL
                else -> PageNavigationDecision.CANCEL
            }
            is PageSource.Markdown -> when {
                isOwnOrigin -> {
                    val links = page.markdownLinks
                    if (links != null && action.target == PageNavigationTarget.MAIN_FRAME) {
                        val path = runCatching { URI(action.url.substringBefore('?').substringBefore('#')).path }.getOrNull().orEmpty()
                        val allowed = MarkdownPage.normalize(path) == MarkdownPage.normalize(src.path) ||
                            MarkdownPage.linkedDocument(path, links.root) != null
                        if (allowed) PageNavigationDecision.ALLOW else PageNavigationDecision.CANCEL
                    } else {
                        PageNavigationDecision.CANCEL
                    }
                }
                isExternalWeb -> if (action.userActivated) PageNavigationDecision.OPEN_EXTERNAL else PageNavigationDecision.CANCEL
                else -> PageNavigationDecision.CANCEL
            }
            is PageSource.Document, is PageSource.Pdf -> {
                if (isExternalWeb && action.userActivated) PageNavigationDecision.OPEN_EXTERNAL else PageNavigationDecision.CANCEL
            }
            is PageSource.Url, is PageSource.Forwarded -> {
                if (!isExternalWeb) return PageNavigationDecision.CANCEL
                val baseUrl = initialUrl ?: when (src) {
                    is PageSource.Url -> src.url
                    is PageSource.Forwarded -> src.url
                }
                val initial = HtmlOrigin.parse(baseUrl)
                if ((initial != null && origin == initial) || page.browse) return PageNavigationDecision.ALLOW
                if (action.target == PageNavigationTarget.SUBFRAME && !page.chromeless) return PageNavigationDecision.ALLOW
                if (action.userActivated) PageNavigationDecision.OPEN_EXTERNAL else PageNavigationDecision.CANCEL
            }
            is PageSource.Text, is PageSource.Image, is PageSource.Other -> PageNavigationDecision.CANCEL
        }
    }

    /**
     * Confinement for non-synthetic requests reaching `shouldInterceptRequest` (POST main-frame loads and
     * initial iframe/frame loads where `shouldOverrideUrlLoading` does not run). Note WebView interception
     * only sees the initial URL of a server redirect; GET redirects are checked in `shouldOverrideUrlLoading`.
     */
    fun shouldBlockIntercepted(
        url: String,
        isForMainFrame: Boolean,
        headers: Map<String, String>,
        page: PresentationPage,
        initialUrl: String? = null,
    ): Boolean {
        if (page.source is PageSource.Document) return true
        if (isForMainFrame) {
            return decide(PageNavigationAction(url, PageNavigationTarget.MAIN_FRAME, userActivated = false), page, initialUrl) != PageNavigationDecision.ALLOW
        }
        val subframeDecision = decide(PageNavigationAction(url, PageNavigationTarget.SUBFRAME, userActivated = false), page, initialUrl)
        if (subframeDecision == PageNavigationDecision.ALLOW) return false
        val dest = headers.entries.firstOrNull { it.key.equals("Sec-Fetch-Dest", ignoreCase = true) }?.value?.lowercase()
        val accept = headers.entries.firstOrNull { it.key.equals("Accept", ignoreCase = true) }?.value?.lowercase().orEmpty()
        if (dest != null && dest in FRAME_DESTINATIONS) return true
        if (dest != null && dest !in SUBRESOURCE_DESTINATIONS) return true
        if (dest == null && ("text/html" in accept || "application/xhtml+xml" in accept || page.chromeless || page.source is PageSource.Image || page.source is PageSource.Text)) {
            return true
        }
        return false
    }
}

/**
 * External-link confirmation gate (`HtmlPageWebView.swift` `askToOpen` / `PageLayer.swift` `promptsSilenced`):
 * one prompt at a time, none off-screen; declining silences repeat prompts until a fresh physical touch on the WebView.
 */
class ExternalPromptGate {
    var pending: String? = null
        private set
    var silenced: Boolean = false
        private set
    var onScreen: Boolean = true
        private set

    fun request(url: String): Boolean {
        if (!onScreen || pending != null || silenced) return false
        pending = url
        return true
    }

    fun answer(approved: Boolean): String? {
        val url = pending ?: return null
        pending = null
        if (!approved) silenced = true
        return if (approved) url else null
    }

    fun onTouch() {
        silenced = false
    }

    fun setOnScreen(visible: Boolean) {
        onScreen = visible
        if (!visible) pending = null
    }
}
