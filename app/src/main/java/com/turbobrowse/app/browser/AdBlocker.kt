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
                var style = document.createElement('style');
                style.textContent = '.adsbox, .ad-banner, .pub_300x250 { min-height: 1px !important; opacity: 0.01 !important; pointer-events: none !important; }';
                (document.head || document.documentElement).appendChild(style);
            } catch(e) {}
        })();
    """

    // YouTube Ad-Blocker & Auto-Skipper JS (blocks pre-roll/mid-roll/banner ads on m.youtube.com)
    const val YOUTUBE_ADBLOCK_JS = """
        (function() {
            if (window.__tbYtAdBlock) return;
            window.__tbYtAdBlock = true;
            try {
                var style = document.createElement('style');
                style.textContent = [
                    'ytm-promoted-sparkles-web-renderer',
                    'ytm-promoted-video-renderer',
                    'ytm-companion-slot-renderer',
                    'ytd-ad-slot-renderer',
                    'ytd-promoted-sparkles-web-renderer',
                    'ytd-display-ad-renderer',
                    '.ytp-ad-module',
                    '.ytp-ad-overlay-container',
                    '.ytp-ad-image-overlay',
                    'ytm-mealbar-promo-renderer',
                    '.ad-interrupting .video-ads'
                ].join(',') + '{ display: none !important; }';
                (document.head || document.documentElement).appendChild(style);

                // Strip adPlacements & playerAds from YouTube player JSON responses
                var origParse = JSON.parse;
                JSON.parse = function(text, reviver) {
                    var data = origParse.call(this, text, reviver);
                    if (data && typeof data === 'object') {
                        if (data.adPlacements) data.adPlacements = [];
                        if (data.playerAds) data.playerAds = [];
                        if (data.adSlots) data.adSlots = [];
                    }
                    return data;
                };

                // Fast-forward & auto-skip any video ad that still appears
                setInterval(function() {
                    var player = document.querySelector('.html5-video-player');
                    var video = document.querySelector('video');
                    if (player && (player.classList.contains('ad-showing') || player.classList.contains('ad-interrupting'))) {
                        if (video) {
                            video.muted = true;
                            if (isFinite(video.duration) && video.duration > 0) {
                                video.currentTime = video.duration;
                            } else {
                                video.playbackRate = 16.0;
                            }
                        }
                    }
                    var skipSelectors = [
                        '.ytp-ad-skip-button',
                        '.ytp-ad-skip-button-modern',
                        '.ytp-skip-ad-button',
                        '.ytp-ad-overlay-close-button'
                    ];
                    for (var i = 0; i < skipSelectors.length; i++) {
                        var btn = document.querySelector(skipSelectors[i]);
                        if (btn) btn.click();
                    }
                }, 300);
            } catch(e) {}
        })();
    """

    fun isAdRequest(url: String): Boolean {
        val lower = url.lowercase()
        // YouTube specific ad endpoints
        if (lower.contains("youtube.com/api/stats/ads") ||
            lower.contains("youtube.com/pagead/") ||
            lower.contains("youtube.com/ptracking") ||
            lower.contains("youtube.com/get_midroll_") ||
            (lower.contains("googlevideo.com") && (lower.contains("&oad=") || lower.contains("adformat=")))
        ) {
            return true
        }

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
