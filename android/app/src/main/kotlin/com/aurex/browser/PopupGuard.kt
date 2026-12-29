package com.aurex.browser

import java.util.concurrent.ConcurrentHashMap

/**
 * Smart popup, click-hijack & redirect-chain guard.
 *
 * Combines list hits with live behavioral intelligence:
 *   - User intent tracking (did a real tap land on this link, or did a script hijack it?)
 *   - Rapid cross-domain bounce-chain detection (ad rotators jumping A -> B -> C within 3.5s)
 *   - Session repeat-offender memory (domains already caught as popups are auto-penalized)
 *   - Scam / fake-virus / cloaked nested-URL / Base64 redirect detection
 *   - Brand/Auth/Payment/Trusted-site awareness so logins, UPI/3DS payments & normal links never break
 */
class PopupGuard {

    enum class Kind { NAVIGATION, WINDOW }

    class Verdict(val block: Boolean, val score: Int, val why: String)

    // ── Per-tab memory ──────────────────────────────────────────────────────────────
    private class Trail {
        val sites = ArrayDeque<String>()
        val recentHops = ArrayDeque<Pair<Long, String>>()
        @Volatile var clickHref = ""
        @Volatile var clickHost = ""
        @Volatile var clickAt = 0L
        @Volatile var interactiveAt = 0L
    }

    private val trails = ConcurrentHashMap<Int, Trail>()
    /** Session memory of registrable domains already caught as popup/redirect offenders. */
    private val sessionOffenders = ConcurrentHashMap.newKeySet<String>()
    /** Session memory of domains explicitly allowed by the user via the one-tap Open button. */
    private val sessionAllowed = ConcurrentHashMap.newKeySet<String>()
    /** Per-page aggression counter: sites spawning repeated popups get tighter cross-site thresholds. */
    private val pageBlocks = ConcurrentHashMap<String, Int>()
    private fun trail(tab: Int): Trail = trails.getOrPut(tab) { Trail() }
    private fun notePageBlock(pageHost: String) {
        val r = registrable(pageHost)
        if (r.isEmpty()) return
        if (pageBlocks.size >= 128) pageBlocks.clear()
        pageBlocks[r] = (pageBlocks[r] ?: 0) + 1
    }
    private fun pageBlockCount(pageHost: String): Int {
        val r = registrable(pageHost)
        return if (r.isEmpty()) 0 else (pageBlocks[r] ?: 0)
    }

    /** The tab just started loading a page on [host]: remember its site (a later jump BACK to it is a round-trip). */
    fun visit(tab: Int, host: String) {
        val r = registrable(host)
        if (r.isEmpty()) return
        val t = trail(tab)
        synchronized(t.sites) {
            t.sites.remove(r)
            t.sites.addLast(r)
            while (t.sites.size > 10) t.sites.removeFirst()
        }
    }

    private fun visited(tab: Int, host: String): Boolean {
        val t = trails[tab] ?: return false
        val r = registrable(host)
        return synchronized(t.sites) { r in t.sites }
    }

    /** Records a cross-domain navigation hop and returns distinct domains crossed in the last 3.5 s. */
    private fun recordHop(tab: Int, targetReg: String): Int {
        if (targetReg.isEmpty()) return 0
        val now = System.currentTimeMillis()
        val t = trail(tab)
        synchronized(t.recentHops) {
            while (t.recentHops.isNotEmpty() && now - t.recentHops.first().first > 3_500L) {
                t.recentHops.removeFirst()
            }
            if (t.recentHops.lastOrNull()?.second != targetReg) {
                t.recentHops.addLast(now to targetReg)
                while (t.recentHops.size > 8) t.recentHops.removeFirst()
            }
            return t.recentHops.map { it.second }.distinct().size
        }
    }

    /** A real tap landed on a link: remembered for a few seconds so the navigation it causes is recognised as intended. */
    fun click(tab: Int, href: String) {
        val t = trail(tab)
        val now = System.currentTimeMillis()
        t.clickHref = norm(href)
        t.clickHost = registrable(hostOf(href))
        t.clickAt = now
        t.interactiveAt = now
    }

    /** A real tap landed on a visible button/control (not an invisible overlay). */
    fun interactiveTap(tab: Int) {
        trail(tab).interactiveAt = System.currentTimeMillis()
    }

    fun hasRecentInteractiveTap(tab: Int): Boolean {
        val t = trails[tab] ?: return false
        return (System.currentTimeMillis() - t.interactiveAt) <= 4_500L
    }

    /** Allows a domain for the current session after the user taps "Open" on a blocked toast. */
    fun allowForSession(urlOrHost: String) {
        val h = if (urlOrHost.contains("://")) hostOf(urlOrHost) else urlOrHost
        val r = registrable(h)
        if (r.isNotEmpty()) {
            sessionOffenders.remove(r)
            pageBlocks.remove(r)
            if (sessionAllowed.size >= 128) sessionAllowed.clear()
            sessionAllowed.add(r)
        }
    }

    fun isSessionAllowed(urlOrHost: String): Boolean {
        val h = if (urlOrHost.contains("://")) hostOf(urlOrHost) else urlOrHost
        val r = registrable(h)
        return r.isNotEmpty() && r in sessionAllowed
    }

    /** Returns the link URL most recently tapped in [tab] within the last 4 s (used by onCreateWindow). */
    fun lastClickUrl(tab: Int): String? {
        val t = trails[tab] ?: return null
        if (System.currentTimeMillis() - t.clickAt > 4000) return null
        return t.clickHref.takeIf { it.isNotEmpty() }
    }

    fun clickMatches(tab: Int, url: String): Boolean {
        val t = trails[tab] ?: return false
        if (System.currentTimeMillis() - t.clickAt > 4000) return false
        return t.clickHref.isNotEmpty() && t.clickHref == norm(url)
    }

    /** True when the user recently tapped a visible link targeting the same registrable host or scheme. */
    fun clickMatchesSchemeOrHost(tab: Int, url: String): Boolean {
        val t = trails[tab] ?: return false
        if (System.currentTimeMillis() - t.clickAt > 4000) return false
        if (t.clickHref.isEmpty()) return false
        val n = norm(url)
        if (t.clickHref == n) return true
        val h = registrable(hostOf(url))
        if (h.isNotEmpty() && h == t.clickHost) return true
        val sc = url.substringBefore(':', "").lowercase()
        return sc.isNotEmpty() && t.clickHref.startsWith("$sc:")
    }

    fun forget(tab: Int) {
        trails.remove(tab)
    }

    private fun noteOffender(host: String) {
        val r = registrable(host)
        if (r.isNotEmpty() && r !in TRUSTED && r !in SHORTENERS && sessionOffenders.size < 256) {
            sessionOffenders.add(r)
        }
    }

    // ── Sites the user trusted (thread safe copy; the UI keeps its own observable list) ──
    private val userTrusted = ConcurrentHashMap.newKeySet<String>()

    fun setUserTrusted(sites: Collection<String>) {
        userTrusted.clear()
        sites.forEach { val r = registrable(it); if (r.isNotEmpty()) userTrusted.add(r) }
    }

    fun isUserTrusted(host: String): Boolean {
        if (host.isEmpty()) return false
        return registrable(host) in userTrusted
    }

    // ── The verdicts ────────────────────────────────────────────────────────────────

    /**
     * [kind] NAVIGATION: the tab is about to load [url] on its own. WINDOW: first address of a window a page opened.
     * [listHit]: the filter lists / host list say this address is an ad or tracker.
     * [strict]: lower threshold, blocks every cross-site jump that did not come from a plain link tap.
     */
    fun assess(
        kind: Kind, tab: Int, url: String, pageHost: String,
        gesture: Boolean, redirect: Boolean, listHit: Boolean, strict: Boolean,
        adult: Boolean = false
    ): Verdict {
        val host = hostOf(url)
        if (host.isEmpty()) return ALLOW
        val targetReg = registrable(host)
        if (targetReg.isNotEmpty() && targetReg in sessionAllowed) return ALLOW
        val matches = clickMatches(tab, url)
        val interactive = hasRecentInteractiveTap(tab)
        // Known pop-under networks are NEVER legitimate navigation targets, even after a hijacked click.
        if (knownPopNetwork(url) && !isUserTrusted(host)) {
            noteOffender(host)
            notePageBlock(pageHost)
            return Verdict(true, 100, "pop-network")
        }
        // Organic links tapped on search engines (Google, Bing, DuckDuckGo, Brave) must always open freely.
        val fromSearch = isSearchEngine(pageHost)
        if (fromSearch && (gesture || matches)) return ALLOW
        // The user tapped exactly this link: only a listed address is still stopped, and only if it is a redirect hop.
        if (listHit && !(gesture && !redirect && matches)) {
            noteOffender(host)
            notePageBlock(pageHost)
            return Verdict(true, 100, "filter list")
        }
        if (isUserTrusted(pageHost) || isUserTrusted(host)) return ALLOW
        val page = registrable(pageHost)
        val target = registrable(host)
        if (page.isNotEmpty() && page == target) return ALLOW
        if (isTrusted(host) || isTrusted(pageHost)) return ALLOW
        if (kind == Kind.NAVIGATION && visited(tab, host)) return ALLOW
        // amazon.in -> amazon.com, hdfcbank.com -> hdfcbank.net: same brand, not an ad.
        if (sameBrand(page, target)) return ALLOW
        // Login / payment / return-to-app hops carry their own parameters: never an ad.
        if (AUTH_FLOW.containsMatchIn(url.lowercase())) return ALLOW
        // Honest link shorteners (t.co, bit.ly ...) only ever follow a tap.
        if (target in SHORTENERS && (gesture || matches)) return ALLOW

        var s = 0
        val why = StringBuilder()
        fun add(n: Int, w: String) { s += n; why.append(w).append(' ') }

        val t = trails[tab]
        val recentClickHost = if (t != null && (System.currentTimeMillis() - t.clickAt) <= 4000L) t.clickHost else ""
        val linkHijack = !matches && recentClickHost.isNotEmpty() && target != recentClickHost && !sameBrand(recentClickHost, target)
        val effGesture = gesture || interactive
        if (kind == Kind.NAVIGATION) {
            when {
                matches -> add(-40, "tapped-link")
                page.isEmpty() -> add(0, "no-source")
                linkHijack -> add(40, "link-hijack")
                interactive && redirect -> add(-12, "button-redirect")
                interactive -> add(-20, "button-tap")
                redirect && !effGesture -> add(40, "redirect")
                redirect -> add(22, "redirect-after-tap")
                !effGesture -> add(55, "no-tap")
                else -> add(25, "tap-mismatch")
            }
        } else {
            when {
                matches -> add(-40, "tapped-link")
                linkHijack -> add(45, "window-link-hijack")
                interactive && !redirect -> add(-16, "button-window")
                interactive && redirect -> add(-6, "button-window-redir")
                redirect -> add(30, "redirect-in-window")
                else -> add(40, "script-window")
            }
        }

        // Rapid cross-domain bounce chain (A -> B -> C in <3.5s) = ad rotator!
        val hops = recordHop(tab, target)
        if (hops >= 3 && !matches) add(50, "redirect-chain($hops)")
        else if (hops == 2 && redirect && !matches && !interactive) add(22, "double-hop")

        // Repeat offender domain already caught as a hard ad/scam during this session
        if (target in sessionOffenders && !matches) add(50, "repeat-offender")
        // Aggressive host already caught spawning multiple popups/redirects in this session
        if (pageBlockCount(pageHost) >= 2 && !matches) add(20, "aggressive-page")

        val sig = signals(host, url, why)
        s += sig
        // A normal page that sends you to an adult site on its own is an adult ad, whatever the address looks like.
        if (adult) add(60, "adult-target")
        if (kind == Kind.NAVIGATION && pageHost.isNotEmpty() && TRUST_WORDS.any { it in host }) add(-20, "auth-pay-name")
        // Clean-looking address (no ad signal at all) right after a real interactive tap = a normal link.
        if (kind == Kind.NAVIGATION && effGesture && !redirect && !linkHijack && sig == 0 && hops < 2) add(-15, "clean-after-tap")
        val limit = if (strict) 20 else 45
        val blocked = s >= limit
        if (blocked) {
            notePageBlock(pageHost)
            if (s >= 50 || !effGesture || linkHijack || adult) noteOffender(host)
        }
        return Verdict(blocked, s, why.toString().trim())
    }

    /** Flag bits the page script sends with [assessOpen]. */
    companion object {
        const val F_INTERACTIVE = 1   // the tap landed on a link / button / form control
        const val F_OVERLAY = 2       // the tap landed on an invisible full-screen layer
        const val F_ACTIVE = 4        // a real tap happened a moment ago
        const val F_REUSED = 8        // this tap already opened one window
        const val F_ANCHOR = 16       // the tap landed on a visible link whose address is this URL
        const val F_DETACHED = 32     // script-created detached or hidden 0x0 <a>.click()
        const val F_HREF_MUTATED = 64 // anchor href was swapped between pointerdown and click

        private val ALLOW = Verdict(false, 0, "")
    }

    /** window.open() / script-made link click, asked BEFORE it happens. Returns block = true to stop it. */
    fun assessOpen(url: String, pageHost: String, flags: Int, listHit: Boolean, strict: Boolean, adult: Boolean = false): Verdict {
        val host = hostOf(url)
        val targetReg = registrable(host)
        if (targetReg.isNotEmpty() && targetReg in sessionAllowed) return ALLOW
        val overlay = flags and F_OVERLAY != 0
        val anchor = flags and F_ANCHOR != 0
        val detached = flags and F_DETACHED != 0
        val hrefMutated = flags and F_HREF_MUTATED != 0
        if (knownPopNetwork(url)) {
            noteOffender(host)
            notePageBlock(pageHost)
            return Verdict(true, 100, "pop-network")
        }
        if (anchor && isSearchEngine(pageHost)) return ALLOW
        if (listHit) {
            noteOffender(host)
            notePageBlock(pageHost)
            return Verdict(true, 100, "filter list")
        }
        if (overlay) {
            noteOffender(host)
            notePageBlock(pageHost)
            return Verdict(true, 90, "invisible overlay")
        }
        if (isUserTrusted(pageHost)) return ALLOW
        if (flags and F_REUSED != 0) {
            noteOffender(host)
            notePageBlock(pageHost)
            return Verdict(true, 85, "second window for one tap")
        }
        if (flags and F_ACTIVE == 0) {
            noteOffender(host)
            notePageBlock(pageHost)
            return Verdict(true, 85, "no tap")
        }
        val page = registrable(pageHost)
        val target = registrable(host)
        val safeTarget = (page.isNotEmpty() && page == target) ||
            isTrusted(host) || isUserTrusted(host) ||
            sameBrand(page, target) || AUTH_FLOW.containsMatchIn(url.lowercase())
        if (hrefMutated && !safeTarget) {
            noteOffender(host)
            notePageBlock(pageHost)
            return Verdict(true, 92, "mutated link hijack")
        }
        if (detached && !safeTarget) {
            noteOffender(host)
            notePageBlock(pageHost)
            return Verdict(true, 90, "detached link hijack")
        }
        // A plain visible link the user tapped is theirs to follow (unless it's a hijacked repeat offender or strong ad/scam target).
        if (anchor) {
            if (target.isNotEmpty() && !safeTarget && (target in sessionOffenders || signals(host, url, StringBuilder()) >= 50)) {
                noteOffender(host)
                notePageBlock(pageHost)
                return Verdict(true, 88, "hijacked ad link")
            }
            return ALLOW
        }
        if (adult) {
            noteOffender(host)
            notePageBlock(pageHost)
            return Verdict(true, 85, "adult window")
        }
        if (host.isEmpty()) {
            val allowBlank = (flags and F_INTERACTIVE != 0) && (isTrusted(pageHost) || isUserTrusted(pageHost))
            if (!allowBlank) notePageBlock(pageHost)
            return if (allowBlank) ALLOW else Verdict(true, 65, "blank window")
        }
        if (isUserTrusted(host)) return ALLOW
        if (page.isNotEmpty() && page == target) return ALLOW
        if (isTrusted(host) || isTrusted(pageHost)) return ALLOW
        if (sameBrand(page, target) || AUTH_FLOW.containsMatchIn(url.lowercase())) return ALLOW
        // Cross-site window after a tap on empty page area = classic click-anywhere pop-under.
        if (flags and F_INTERACTIVE == 0) {
            noteOffender(host)
            notePageBlock(pageHost)
            return Verdict(true, 75, "click-anywhere")
        }
        if (strict) {
            noteOffender(host)
            notePageBlock(pageHost)
            return Verdict(true, 50, "script window (strict)")
        }
        val why = StringBuilder()
        var s = signals(host, url, why)
        if (target in sessionOffenders) { s += 45; why.append("repeat-offender ") }
        if (pageBlockCount(pageHost) >= 2) { s += 18; why.append("aggressive-page ") }
        if (TRUST_WORDS.any { it in host }) s -= 20
        val blocked = s >= 35
        if (blocked) {
            noteOffender(host)
            notePageBlock(pageHost)
        }
        return Verdict(blocked, s, why.toString().trim())
    }

    /** Blocks predatory intent:// redirects (forced Play Store, betting/cleaner apps, or ad fallback URLs). */
    fun isBlockedIntent(pkg: String?, fallbackUrl: String?, pageHost: String, tab: Int): Boolean {
        if (isUserTrusted(pageHost) || isTrusted(pageHost)) return false
        val p = pkg.orEmpty().lowercase()
        if (p == "com.android.vending") {
            if (!clickMatchesSchemeOrHost(tab, "market:") && !clickMatchesSchemeOrHost(tab, "https://play.google.com")) {
                notePageBlock(pageHost)
                return true
            }
        }
        if (p.isNotEmpty() && BLOCKED_INTENT_PKGS.any { p.contains(it) }) {
            notePageBlock(pageHost)
            return true
        }
        val fb = fallbackUrl.orEmpty().trim()
        if (fb.isNotEmpty() && (knownPopNetwork(fb) || SCAM_URL.containsMatchIn(fb))) {
            noteOffender(hostOf(fb))
            notePageBlock(pageHost)
            return true
        }
        return false
    }

    /** Ad / pop-under networks that are never worth a window, whatever the lists say. */
    fun knownPopNetwork(url: String): Boolean {
        val r = registrable(hostOf(url))
        return r.isNotEmpty() && r in POP_NETWORKS
    }

    /** True for trusted UPI / payment / messaging deep-links that should always be allowed on a real tap. */
    fun isTrustedExternalScheme(scheme: String): Boolean = scheme.lowercase() in SAFE_APP_SCHEMES

    // ── Address heuristics ──────────────────────────────────────────────────────────

    private fun signals(host: String, url: String, why: StringBuilder): Int {
        var s = 0
        if (isIp(host)) { s += 25; why.append("ip ") }
        val tld = tldOf(host)
        if (tld in HIGH_RISK_TLD) { s += 22; why.append("risk-tld ") }
        else if (tld in MEDIUM_RISK_TLD) { s += 12; why.append("mid-tld ") }
        if (AD_SUBDOMAIN.containsMatchIn(host)) { s += 24; why.append("ad-sub ") }
        if (looksRandom(host)) { s += 20; why.append("random-name ") }
        val tail = url.substringAfter(host, "").lowercase()
        if (STRONG_PATH.containsMatchIn(tail)) { s += 50; why.append("ad-params ") }
        else if (WEAK_PATH.containsMatchIn(tail)) { s += 18; why.append("redirect-path ") }
        if (CLOAKED_REDIR.containsMatchIn(tail)) { s += 36; why.append("cloaked-redir ") }
        if (SCAM_URL.containsMatchIn(url.lowercase())) { s += 60; why.append("scam-url ") }
        return s
    }

    private fun sameBrand(a: String, b: String): Boolean {
        if (a.isEmpty() || b.isEmpty() || isIp(a) || isIp(b)) return false
        val x = a.substringBefore('.'); val y = b.substringBefore('.')
        return x.length >= 4 && x == y
    }

    private fun looksRandom(host: String): Boolean {
        val label = registrable(host).substringBefore('.')
        if (label.length < 9) return label.count { it == '-' } >= 3
        val digits = label.count { it.isDigit() }
        if (digits * 100 / label.length >= 38) return true
        if (label.count { it == '-' } >= 3) return true
        val vowels = label.count { it in "aeiou" }
        // Consonant clusters / DGA names like "glizauvo", "thaudray", "xk9q2m4p7r"
        return label.length >= 14 && vowels * 100 / label.length < 22
    }

    private fun isIp(host: String): Boolean =
        host.contains(':') || (host.isNotEmpty() && host.all { it.isDigit() || it == '.' })

    private fun tldOf(host: String): String = host.substringAfterLast('.', "").lowercase()

    // ── Helpers ─────────────────────────────────────────────────────────────────────

    fun hostOf(url: String): String {
        val rest = url.substringAfter("://", "")
        if (rest.isEmpty()) return ""
        val auth = rest.substringBefore('/').substringBefore('?').substringBefore('#').substringAfterLast('@')
        val h = if (auth.startsWith("[")) auth.substringBefore(']').trimStart('[') else auth.substringBefore(':')
        return h.lowercase().trim('.')
    }

    private fun norm(u: String): String = u.substringBefore('#').trimEnd('/').lowercase()

    /** eTLD+1 without a full public-suffix list: common two-level suffixes and hosting platforms are listed. */
    fun registrable(host: String): String {
        val h = host.lowercase().trim('.')
        if (h.isEmpty() || isIp(h)) return h
        val p = h.split('.')
        if (p.size <= 2) return h
        val last2 = p[p.size - 2] + "." + p.last()
        return if (last2 in SUFFIX2) p.takeLast(3).joinToString(".") else last2
    }

    fun isSearchEngine(host: String): Boolean {
        if (host.isEmpty()) return false
        val h = host.lowercase().removePrefix("www.")
        return (h.startsWith("google.") && h.length <= 14) ||
            h == "bing.com" || h.endsWith(".bing.com") ||
            h == "duckduckgo.com" || h.endsWith(".duckduckgo.com") ||
            h == "search.brave.com" || h == "ecosia.org" || h == "qwant.com" ||
            h == "search.yahoo.com" || h == "startpage.com"
    }

    fun isTrusted(host: String): Boolean {
        if (host.isEmpty()) return false
        val h = host.lowercase()
        if (h.endsWith(".gov.in") || h.endsWith(".nic.in") || h.endsWith(".gov") || h.endsWith(".edu") || h.endsWith(".ac.in")) return true
        return registrable(h) in TRUSTED
    }

    private val SAFE_APP_SCHEMES = setOf(
        "upi", "tez", "gpay", "phonepe", "paytmmp", "paytm", "bhim", "credpay", "amazonpay",
        "whatsapp", "tg", "telegram", "mailto", "tel", "sms", "smsto", "mms", "geo", "google.navigation",
        "market", "vnd.youtube", "youtube", "spotify", "discord", "zoomus", "zoommtg", "slack",
        "instagram", "fb", "twitter", "reddit", "linkedin", "snapchat", "swiggy", "zomato",
        "flipkart", "amzn", "myntra", "ola", "uber", "rapido", "truecaller", "digilocker",
        "irctc", "jiocinema", "hotstar", "netflix", "primevideo", "magnet"
    )

    private val TRUST_WORDS = listOf("pay", "bank", "secure", "login", "auth", "sso", "oauth", "account", "3ds", "gateway", "checkout")

    private val HIGH_RISK_TLD = setOf(
        "xyz", "top", "click", "icu", "buzz", "cyou", "monster", "rest", "cfd", "sbs", "gq", "tk", "ml", "ga", "cf",
        "loan", "bid", "men", "party", "racing", "accountant", "cricket", "zip", "mov", "quest", "bond", "beauty",
        "hair", "skin", "lol", "work", "date", "win", "cam", "lat", "bar", "autos", "boats", "homes", "yachts", "mom", "uno"
    )

    private val MEDIUM_RISK_TLD = setOf("vip", "club", "site", "online", "fun", "stream", "download", "space", "pw", "cc", "pro", "live", "world")

    private val AD_SUBDOMAIN = Regex(
        "^(ads?|pop|popunder|clk|click|trk|track|redir|redirect|rotator|promo|offer|go|out|push|notif|serve|deliver|syndication)\\d*\\.",
        RegexOption.IGNORE_CASE
    )

    private val AUTH_FLOW = Regex(
        "([?&](redirect_uri|redirecturi|return_url|returnurl|returnto|continue|callback|saml(request|response)?|oauth_token|" +
            "id_token|access_token|client_id|response_type|txnid|txn_id|order_id|orderid|payment_id|paymentid|merchant|sessionid)=)" +
            "|(/(oauth2?|authorize|sso|saml|login|signin|checkout|payment|pay)([/?.]|\\z))"
    )

    private val SHORTENERS = setOf("t.co", "bit.ly", "goo.gl", "lnkd.in", "amzn.to", "fb.me", "youtu.be", "wa.me", "tinyurl.com", "rb.gy", "g.co")

    private val STRONG_PATH = Regex(
        "([?&](clickid|click_id|subid|sub_id|zoneid|zone_id|campaignid|campaign_id|aff_sub|pubid|pub_id|adid|ad_id|trk_id|tracking_id|bannerid|pop_id|offer_id|s1|s2|click_hash|imp_id)=)" +
            "|(/(popunder|pop|adserve|adserver|ads|in-?page-?push|vignette|afu\\.php|out\\.php|go\\.php|clk\\.php|400/\\d+|p/\\d+|r/\\d+)([/?.]|\\z))"
    )
    private val WEAK_PATH = Regex("/(click|clk|redirect|redir|jump|prize|winner|survey|lucky|offer|promo|bonus|spin|out|track|visit)([/?.]|\\z)")

    private val CLOAKED_REDIR = Regex(
        "([?&](u|r|url|dest|target|redir|goto|out|link|next|to)=(https?%3a%2f%2f|https?://|ahr0ch))",
        RegexOption.IGNORE_CASE
    )

    private val SCAM_URL = Regex(
        "(virus[-_.]?detect|system[-_.]?warn|phone[-_.]?infect|cleaner[-_.]?app|update[-_.]?chrome|claim[-_.]?prize|" +
            "spin[-_.]?(the[-_.]?)?wheel|free[-_.]?iphone|congratulations[-_.]?winner|you[-_.]?won|bet[-_.]?bonus|" +
            "1xbet|melbet|parimatch|1win|mostbet|4rabet|dafabet|betway|aviator[-_.]?game|vpn[-_.]?required|android[-_.]?cleaner|" +
            "kixo9|chicken[-_.]?road|jili[-_.]?slot|fairplay|lotus365|reddy[-_.]?anna|91[-_.]?club|daman[-_.]?game|" +
            "tiranga[-_.]?game|bdg[-_.]?game|ok[-_.]?win|jalwa[-_.]?game|51[-_.]?game|bharat[-_.]?club|tashan[-_.]?win|" +
            "free[-_.]?spins|upi[-_.]?approved|color[-_.]?prediction)",
        RegexOption.IGNORE_CASE
    )

    private val SUFFIX2 = setOf(
        "co.in", "net.in", "org.in", "ac.in", "gov.in", "nic.in", "res.in", "firm.in", "gen.in", "ind.in",
        "co.uk", "org.uk", "ac.uk", "gov.uk", "com.au", "net.au", "org.au", "edu.au", "co.nz", "co.jp", "co.kr",
        "co.za", "co.id", "com.br", "com.cn", "com.mx", "com.ar", "com.tr", "com.sg", "com.my", "com.hk", "com.tw",
        "com.pk", "com.bd", "com.ng", "com.eg", "com.sa",
        "github.io", "blogspot.com", "vercel.app", "netlify.app", "pages.dev", "herokuapp.com", "web.app",
        "firebaseapp.com", "workers.dev", "onrender.com", "appspot.com", "azurewebsites.net", "cloudfront.net",
        "amazonaws.com", "wordpress.com", "weebly.com", "wixsite.com"
    )

    private val TRUSTED = setOf(
        "google.com", "gstatic.com", "googleapis.com", "googleusercontent.com", "google.co.in", "youtube.com", "youtu.be", "duckduckgo.com", "brave.com", "ecosia.org", "qwant.com", "startpage.com", "chatgpt.com", "openai.com", "claude.ai",
        "apple.com", "icloud.com", "microsoft.com", "live.com", "microsoftonline.com", "office.com", "bing.com",
        "facebook.com", "instagram.com", "threads.net", "threads.com", "messenger.com", "meta.com",
        "whatsapp.com", "wa.me", "t.me", "telegram.org", "x.com", "twitter.com", "tiktok.com", "snapchat.com",
        "linkedin.com", "pinterest.com", "reddit.com", "discord.com", "discordapp.com", "github.com", "gitlab.com", "wikipedia.org",
        "paypal.com", "stripe.com", "razorpay.com", "paytm.com", "payu.in", "payumoney.com", "ccavenue.com",
        "billdesk.com", "cashfree.com", "phonepe.com", "juspay.in", "instamojo.com", "pinelabs.com", "npci.org.in",
        "bhimupi.org.in", "visa.com", "mastercard.com", "amazon.in", "amazon.com", "flipkart.com",
        "okta.com", "auth0.com", "cloudflare.com", "hcaptcha.com", "recaptcha.net", "arkoselabs.com", "funcaptcha.com", "geetest.com", "sharepoint.com", "dropbox.com", "zoom.us",
        "slack.com", "notion.so", "irctc.co.in", "bookmyshow.com", "swiggy.com", "zomato.com", "myntra.com", "netflix.com", "spotify.com",
        "hotstar.com", "twitch.tv", "telegram.me", "digilocker.gov.in", "sbi.co.in", "onlinesbi.sbi", "hdfcbank.com", "icicibank.com", "axisbank.com", "kotak.com"
    )

    private val POP_NETWORKS = setOf(
        "popads.net", "popcash.net", "propellerads.com", "propellerclick.com", "exoclick.com", "exosrv.com", "exdynsrv.com",
        "juicyads.com", "trafficjunky.net", "trafficjunky.com", "adsterra.com", "onclickads.net", "clickadu.com", "hilltopads.net",
        "adcash.com", "popmyads.com", "tsyndicate.com", "clickaine.com", "galaksion.com", "evadav.com", "monetag.com",
        "admaven.com", "bidvertiser.com", "revenuehits.com", "adk2.com", "a-ads.com", "richads.com", "pushhouse.io",
        "ad-maven.com", "adspyglass.com", "popunderjs.com", "trafficstars.com", "mondiad.com", "profitablecpmrate.com",
        "highperformanceformat.com", "effectivegatecpm.com", "pubfuture.com", "clickadilla.com", "adxpansion.com",
        "acscdn.com", "realsrv.com", "magsrv.com", "pemsrv.com", "adtng.com", "trafficfactory.biz", "plugrush.com",
        "ero-advertising.com", "popunder.net", "dolohen.com", "o333o.com", "whourq.com", "onclckmn.com", "onclckds.com",
        "onclckin.com", "alwingulla.com", "glizauvo.net", "thaudray.com", "my.rtmark.net", "rtmark.net", "lospollos.com",
        "crakrevenue.com", "bongacash.com", "stripcash.com", "pushame.com", "notifpush.com", "in-page-push.com",
        "highrevenuegate.com", "topcreativeformat.com", "profitablegatecpm.com", "betteradsystem.com",
        "onclickperformance.com", "onclkds.com", "popunderzone.com", "propush.me", "pushub.net", "notix.io",
        "pushground.com", "adsco.re", "xlirdr.com", "mnaspm.com", "reebr.com", "rmhfrtnd.com", "jads.co",
        "wayfarerorthodox.com", "tsyndicate.com", "adskeeper.co.uk", "adskeeper.com", "mgid.com",
        "effectiveperformanceformat.com", "highcpmgate.com", "otieu.com", "luglawhaulsano.net", "tzegilo.com",
        "hilltopads.com", "1xbet.com", "melbet.com", "parimatch.com", "mostbet.com", "1win.pro", "4rabet.com",
        "bc.game", "bongacams.com", "stripchat.com", "chaturbate.com", "cam4.com", "livejasmin.com"
    )

    private val BLOCKED_INTENT_PKGS = listOf(
        "1xbet", "melbet", "parimatch", "mostbet", "1win", "4rabet", "kixo9", "fairplay", "lotus365",
        "daman", "91club", "tiranga", "cleaner", "booster", "antivirus"
    )
}
