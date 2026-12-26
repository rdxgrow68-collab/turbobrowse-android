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

    // Makes WebView pass "Google Chrome only" client checks (window.chrome & userAgentData.brands)
    const val CHROME_COMPAT_JS = """
        (function() {
            try {
                if (!window.chrome) {
                    window.chrome = { app: { isInstalled: false }, runtime: {} };
                }
                if (navigator.userAgentData && navigator.userAgentData.brands) {
                    var origUAData = navigator.userAgentData;
                    var fixedBrands = origUAData.brands.map(function(b) {
                        return b.brand === 'Android WebView' ? { brand: 'Google Chrome', version: b.version } : b;
                    });
                    Object.defineProperty(navigator, 'userAgentData', {
                        get: function() {
                            return {
                                brands: fixedBrands,
                                mobile: origUAData.mobile,
                                platform: origUAData.platform,
                                getHighEntropyValues: function(hints) {
                                    return origUAData.getHighEntropyValues(hints).then(function(res) {
                                        if (res.brands) {
                                            res.brands = res.brands.map(function(b) {
                                                return b.brand === 'Android WebView' ? { brand: 'Google Chrome', version: b.version } : b;
                                            });
                                        }
                                        if (res.fullVersionList) {
                                            res.fullVersionList = res.fullVersionList.map(function(b) {
                                                return b.brand === 'Android WebView' ? { brand: 'Google Chrome', version: b.version } : b;
                                            });
                                        }
                                        return res;
                                    });
                                },
                                toJSON: function() {
                                    return { brands: fixedBrands, mobile: origUAData.mobile, platform: origUAData.platform };
                                }
                            };
                        },
                        configurable: true
                    });
                }
            } catch(e) {}
        })();
    """

    // Stealth JS injected into pages so adblock-detectors on link shorteners think ads loaded normally
    const val STEALTH_JS = """
        (function() {
            try {
                window.canRunAds = true;
                window.isAdBlockActive = false;
                window.adBlockEnabled = false;
                window.adblock = false;
                window.hasAdblock = false;
                window.google_ad_status = 1;
                if (!window.adsbygoogle) {
                    window.adsbygoogle = { loaded: true, push: function(){} };
                }
                var style = document.createElement('style');
                style.textContent = '.adsbox, .ad-banner, .pub_300x250, .ad-slot, .adsbygoogle { min-height: 2px !important; min-width: 2px !important; opacity: 0.01 !important; pointer-events: none !important; position: absolute !important; left: -9999px !important; }';
                (document.head || document.documentElement).appendChild(style);
            } catch(e) {}
        })();
    """

    // YouTube Premium-style Enhancer: Ad-Free + Background Play + 4x Speed + Jump Ahead + Queue + Continue Watching + Miniplayer
    const val YOUTUBE_ADBLOCK_JS = """
        (function() {
            if (window.__tbYtAdBlock) return;
            window.__tbYtAdBlock = true;
            try {
                // 1. Background Playback: keep visibilityState = 'visible' when switching tabs, minimizing, or locking screen
                try {
                    Object.defineProperty(document, 'hidden', { get: function() { return false; }, configurable: true });
                    Object.defineProperty(document, 'visibilityState', { get: function() { return 'visible'; }, configurable: true });
                    document.addEventListener('visibilitychange', function(e) { e.stopImmediatePropagation(); }, true);
                } catch(e) {}

                // 2. Hide all ad banners, promoted cards, and "Open App" / Premium nags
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
                    'ytm-upsell-dialog-renderer',
                    'ytmusic-mealbar-promo-renderer',
                    '.ad-interrupting .video-ads'
                ].join(',') + '{ display: none !important; }' +
                '.tb-miniplayer { position: fixed !important; bottom: 16px !important; right: 12px !important; width: 176px !important; height: 99px !important; z-index: 999999 !important; border-radius: 12px !important; overflow: hidden !important; box-shadow: 0 8px 28px rgba(0,0,0,0.85) !important; border: 1.5px solid #3C4043 !important; background: #000 !important; }' +
                '#tb-yt-bar { display: flex; gap: 6px; padding: 6px 10px; background: #181818; border-bottom: 1px solid #272727; overflow-x: auto; align-items: center; font-family: sans-serif; }' +
                '#tb-yt-bar button { background: #272727; color: #f1f1f1; border: none; border-radius: 16px; padding: 5px 11px; font-size: 12px; font-weight: 600; white-space: nowrap; }';
                (document.head || document.documentElement).appendChild(style);

                // 3. Strip adPlacements & playerAds from YouTube player JSON responses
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

                function getVideoId() {
                    try { return new URLSearchParams(location.search).get('v') || ''; } catch(e) { return ''; }
                }

                // 4. Inject Premium Control Bar (4x Speed, Jump +30s, Queue, Loop, Miniplayer)
                var speeds = [1, 1.5, 2, 3, 4];
                var speedIdx = 0;
                var restoredForId = '';

                function ensureControlBar() {
                    if (location.pathname.indexOf('/watch') !== 0) {
                        var old = document.getElementById('tb-yt-bar');
                        if (old) old.remove();
                        return;
                    }
                    if (document.getElementById('tb-yt-bar')) return;
                    var anchor = document.querySelector('#player-container-id, #player');
                    if (!anchor || !anchor.parentNode) return;

                    var bar = document.createElement('div');
                    bar.id = 'tb-yt-bar';

                    var btnSpeed = document.createElement('button');
                    btnSpeed.textContent = '⚡ 1x';
                    btnSpeed.onclick = function() {
                        speedIdx = (speedIdx + 1) % speeds.length;
                        var v = document.querySelector('video');
                        if (v) v.playbackRate = speeds[speedIdx];
                        btnSpeed.textContent = '⚡ ' + speeds[speedIdx] + 'x';
                    };

                    var btnJump = document.createElement('button');
                    btnJump.textContent = '⏭ +30s';
                    btnJump.onclick = function() {
                        var v = document.querySelector('video');
                        if (v && isFinite(v.duration)) v.currentTime = Math.min(v.duration - 1, v.currentTime + 30);
                    };

                    var btnLoop = document.createElement('button');
                    btnLoop.textContent = '🔁 Loop: OFF';
                    btnLoop.onclick = function() {
                        var v = document.querySelector('video');
                        if (v) {
                            v.loop = !v.loop;
                            btnLoop.textContent = v.loop ? '🔁 Loop: ON' : '🔁 Loop: OFF';
                        }
                    };

                    var btnQueue = document.createElement('button');
                    function updateQueueText() {
                        var q = JSON.parse(localStorage.getItem('tb_yt_queue') || '[]');
                        btnQueue.textContent = '📋 Queue (' + q.length + ')';
                    }
                    updateQueueText();
                    btnQueue.onclick = function() {
                        var u = prompt('Paste next YouTube video URL to add to Queue:');
                        if (u && u.indexOf('http') === 0) {
                            var q = JSON.parse(localStorage.getItem('tb_yt_queue') || '[]');
                            q.push(u.trim());
                            localStorage.setItem('tb_yt_queue', JSON.stringify(q));
                            updateQueueText();
                        }
                    };

                    var btnMini = document.createElement('button');
                    btnMini.textContent = '📺 Mini';
                    btnMini.onclick = function() {
                        var p = document.querySelector('#player-container-id, #movie_player');
                        if (p) p.classList.toggle('tb-miniplayer');
                    };

                    bar.appendChild(btnSpeed);
                    bar.appendChild(btnJump);
                    bar.appendChild(btnLoop);
                    bar.appendChild(btnQueue);
                    bar.appendChild(btnMini);
                    anchor.parentNode.insertBefore(bar, anchor.nextSibling);
                }

                // 5. Floating Miniplayer on scroll
                window.addEventListener('scroll', function() {
                    var player = document.querySelector('#player-container-id, #movie_player');
                    var video = document.querySelector('video');
                    if (!player || !video) return;
                    if (location.pathname.indexOf('/watch') === 0 && window.scrollY > 260 && !video.paused) {
                        player.classList.add('tb-miniplayer');
                    } else {
                        player.classList.remove('tb-miniplayer');
                    }
                }, { passive: true });

                // 6. Main Loop: Ad-Skip + Continue Watching + Queue Auto-Next + Control Bar
                setInterval(function() {
                    ensureControlBar();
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

                    // Continue Watching save/restore & Queue auto-next
                    var vid = getVideoId();
                    if (video && vid) {
                        if (restoredForId !== vid && isFinite(video.duration) && video.duration > 20) {
                            restoredForId = vid;
                            var saved = parseFloat(localStorage.getItem('tb_cw_' + vid) || '0');
                            if (saved > 10 && saved < video.duration - 15) {
                                video.currentTime = saved;
                            }
                        }
                        if (!video.paused && video.currentTime > 5) {
                            localStorage.setItem('tb_cw_' + vid, String(Math.floor(video.currentTime)));
                        }
                        if (video.ended) {
                            var q = JSON.parse(localStorage.getItem('tb_yt_queue') || '[]');
                            if (q.length > 0) {
                                var nextUrl = q.shift();
                                localStorage.setItem('tb_yt_queue', JSON.stringify(q));
                                if (nextUrl) location.href = nextUrl;
                            }
                        }
                    }
                }, 500);
            } catch(e) {}
        })();
    """

    fun isAdRequest(url: String): Boolean {
        val lower = url.lowercase()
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
        val headers = mapOf(
            "Access-Control-Allow-Origin" to "*",
            "Cache-Control" to "public, max-age=3600"
        )
        return if (cleanPath.endsWith(".js") || cleanPath.contains("ad") || cleanPath.contains("script")) {
            WebResourceResponse(
                "application/javascript",
                "utf-8",
                200,
                "OK",
                headers,
                ByteArrayInputStream("window.adsbygoogle = window.adsbygoogle || []; window.canRunAds = true;".toByteArray())
            )
        } else {
            WebResourceResponse(
                "text/plain",
                "utf-8",
                200,
                "OK",
                headers,
                ByteArrayInputStream("/* ok */".toByteArray())
            )
        }
    }
}
