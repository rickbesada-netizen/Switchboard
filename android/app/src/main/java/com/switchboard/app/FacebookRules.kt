package com.switchboard.app

import java.net.URI

/**
 * What the Facebook screen may show: Marketplace and Groups, plus the pages needed to log in and to open
 * an item or a post from them. Everything else (feed, Reels, Stories, Watch, profiles) is refused.
 * PATHS is also handed to fbguard.js, so it must stay valid as a JavaScript regular expression.
 */
object FacebookRules {
    const val PATHS =
        "^/(marketplace|groups|commerce)(/|$)" +
            "|^/(photo|photos|photo\\.php|story\\.php|permalink\\.php|composer|media/set|search/groups|share/g|messages/t)(/|$)" +
            "|^/(login|login\\.php|logout\\.php|checkpoint|recover|two_step_verification|two_factor|auth_platform|confirmemail\\.php|cookie|privacy/consent|privacy/policy|consent|help)(/|$)"
    private val allowed = Regex(PATHS)

    enum class Verdict { SHOW, HOME, OUTSIDE, BLOCK }

    fun check(url: String?, loggedIn: Boolean): Verdict {
        if (url == null || url == "about:blank") return Verdict.SHOW
        val u = try { URI(url.substringBefore('?').substringBefore('#')) } catch (_: Exception) { return Verdict.BLOCK }
        val host = (u.host ?: "").lowercase()
        if (u.scheme != "https") return Verdict.BLOCK // fb://, intent:// and so on would open the Facebook app
        if (host == "l.facebook.com" || host == "lm.facebook.com") return Verdict.OUTSIDE
        if (host != "facebook.com" && !host.endsWith(".facebook.com")) {
            return if (host.endsWith("messenger.com") || host == "m.me" || host.endsWith("instagram.com")) Verdict.BLOCK else Verdict.OUTSIDE
        }
        val path = (u.path ?: "").ifEmpty { "/" }
        if (allowed.containsMatchIn(path)) return Verdict.SHOW
        // the front page is the login form while logged out, and the feed afterwards
        if (path == "/" || path == "/home.php") return if (loggedIn) Verdict.HOME else Verdict.SHOW
        return Verdict.BLOCK
    }
}
