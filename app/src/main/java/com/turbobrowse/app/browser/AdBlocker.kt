package com.turbobrowse.app.browser

import android.net.Uri
import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream

object AdBlocker {

    private val blockedHosts = hashSetOf(
        "doubleclick.net",
        "googleadservices.com",
        "googlesyndication.com",
        "googletagmanager.com",
        "googletagservices.com",
        "adservice.google.com",
        "pagead2.googlesyndication.com",
        "analytics.google.com",
        "facebook.net",
        "connect.facebook.net",
        "pixel.facebook.com",
        "ads.twitter.com",
        "analytics.twitter.com",
        "adnxs.com",
        "adsrvr.org",
        "rubiconproject.com",
        "pubmatic.com",
        "openx.net",
        "criteo.com",
        "taboola.com",
        "outbrain.com",
        "mgid.com",
        "popads.net",
        "popcash.net",
        "propellerads.com",
        "exoclick.com",
        "juicyads.com",
        "trafficjunky.net",
        "scorecardresearch.com",
        "quantserve.com",
        "moatads.com",
        "amazon-adsystem.com",
        "media.net",
        "monetag.com",
        "alwingulla.com",
        "acscdn.com",
        "adsterra.com",
        "highperformanceformat.com"
    )

    // Stealth JS injected into pages so adblock-detectors on link shorteners think ads loaded normally
    const val STEALTH_JS = """
        (function() {
            try {
                window.canRunAds = true;
                window.isAdBlockActive = false;
                window.adBlockEnabled = false;
                window.adblock = false;
                window.hasAdblock = false;
                if (!window.adsbygoogle) {
                    window.adsbygoogle = { loaded: true, push: function(){} };
                }
                // Keep bait elements non-zero height so offsetHeight checks pass
                var style = document.createElement('style');
                style.textContent = '.adsbox, .ad-banner, .pub_300x250 { min-height: 1px !important; opacity: 0.01 !important; pointer-events: none !important; }';
                (document.head || document.documentElement).appendChild(style);
            } catch(e) {}
        })();
    """

    fun isAdRequest(url: String): Boolean {
        val host = Uri.parse(url).host?.lowercase() ?: return false
        if (blockedHosts.contains(host)) return true
        var dotIndex = host.indexOf('.')
        while (dotIndex != -1) {
            val parent = host.substring(dotIndex + 1)
            if (blockedHosts.contains(parent)) return true
            dotIndex = host.indexOf('.', dotIndex + 1)
        }
        return false
    }

    fun isSpamPopupDomain(url: String, currentPageHost: String?): Boolean {
        val host = Uri.parse(url).host?.lowercase() ?: return false
        if (currentPageHost != null && (host == currentPageHost || host.endsWith(".$currentPageHost"))) {
            return false
        }
        return isAdRequest(url)
    }

    fun stealthResponse(url: String): WebResourceResponse {
        val cleanPath = url.substringBefore('?').lowercase()
        return if (cleanPath.endsWith(".js") || cleanPath.contains("ad") || cleanPath.contains("script")) {
            WebResourceResponse(
                "application/javascript",
                "utf-8",
                ByteArrayInputStream("/* ok */".toByteArray())
            )
        } else {
            WebResourceResponse(
                "text/plain",
                "utf-8",
                ByteArrayInputStream(ByteArray(0))
            )
        }
    }
}
