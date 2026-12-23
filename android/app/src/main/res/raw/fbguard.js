// Runs inside Facebook's own page. Facebook swaps pages without loading a new address, so the app's own
// check is not enough: this blocks taps on anything but Marketplace and Groups, and leaves at once if the
// page ends up somewhere else. FacebookActivity fills in the values below.
(function () {
  if (window.top !== window || window.__sbGuard) return;
  window.__sbGuard = true;
  var allow = new RegExp(__PATHS__);
  var out = new RegExp(__OUT__);
  var keep = { get: function (k) { try { return sessionStorage.getItem(k); } catch (e) { return null; } }, set: function (k, v) { try { sessionStorage.setItem(k, v); } catch (e) {} } };
  var loggedIn = function () { return /(^|;\s*)c_user=\d/.test(document.cookie); };
  var fb = function (h) { return h === 'facebook.com' || /\.facebook\.com$/.test(h); };
  // Logged out, let Facebook lead the way to its login form
  var ok = function (path) { return loggedIn() ? allow.test(path) : !out.test(path); };
  function noteTab() {
    var to = location.pathname;
    try { var next = new URLSearchParams(location.search).get('next'); if (next) to = new URL(next, location.href).pathname; } catch (e) {}
    var m = /^\/(marketplace|groups)(\/|$)/.exec(to);
    if (m) keep.set('sbTab', m[1]);
  }

  var note = null;
  function say(text) {
    if (!document.body) return;
    if (note) note.remove();
    note = document.createElement('div');
    note.textContent = text;
    note.style.cssText = 'position:fixed;left:50%;bottom:28px;transform:translateX(-50%);z-index:2147483647;background:#12151c;color:#fff;padding:10px 16px;border-radius:20px;font:14px sans-serif;pointer-events:none';
    document.body.appendChild(note);
    var mine = note;
    setTimeout(function () { mine.remove(); }, 3000);
  }

  document.addEventListener('click', function (e) {
    var a = e.target && e.target.closest && e.target.closest('a[href]');
    if (!a) return;
    var u;
    try { u = new URL(a.href, location.href); } catch (x) { return; }
    if (!/^https?:$/.test(u.protocol) || !fb(u.hostname) || /^lm?\.facebook\.com$/.test(u.hostname)) return;
    if (u.href.split('#')[0] === location.href.split('#')[0] || ok(u.pathname)) return;
    e.preventDefault();
    e.stopImmediatePropagation();
    say('Blocked: ' + u.pathname.slice(0, 40));
  }, true);

  var leaving = false;
  function check() {
    if (leaving || !fb(location.hostname)) return;
    if (ok(location.pathname)) { noteTab(); return; }
    leaving = true;
    if (document.documentElement) document.documentElement.style.visibility = 'hidden';
    if (location.pathname !== '/' && location.pathname !== '/home.php') keep.set('sbBlocked', location.pathname.slice(0, 40));
    // back to the part that was open; if that part itself keeps leading here, to Marketplace
    var now = Date.now();
    var last = Number(keep.get('sbLeft')) || 0;
    keep.set('sbLeft', String(now));
    var tab = now - last < 6000 ? 'marketplace' : keep.get('sbTab') || 'marketplace';
    location.replace(location.origin + '/' + tab + '/');
  }
  ['pushState', 'replaceState'].forEach(function (k) {
    var f = history[k];
    history[k] = function () { var r = f.apply(this, arguments); check(); return r; };
  });
  window.addEventListener('popstate', check);

  // Take the ways into the feed off the screen
  var tabs = /^(home|news feed|feed|reels?|videos?|watch|friends?|stories)\s*(,|$)/i;
  function tidy() {
    check();
    var list = document.querySelectorAll('[role=tab],[role=tablist] [aria-label],[role=navigation] [aria-label],[role=banner] [aria-label]');
    for (var i = 0; i < list.length; i++) {
      var el = list[i];
      if (tabs.test((el.getAttribute('aria-label') || '').trim())) el.style.setProperty('display', 'none', 'important');
    }
    var reels = document.querySelectorAll('a[href*="/reel/"],a[href*="/stories/"],a[href*="/watch/"]');
    for (var j = 0; j < reels.length; j++) reels[j].style.setProperty('display', 'none', 'important');
  }
  setInterval(tidy, 400);
  // say which address was blocked, so a wrong block is easy to report
  document.addEventListener('DOMContentLoaded', function () {
    var b = keep.get('sbBlocked');
    if (b) { keep.set('sbBlocked', ''); say('Blocked: ' + b); }
  });
  check();
})();
