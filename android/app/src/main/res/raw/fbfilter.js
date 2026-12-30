// Hides the posts of a Facebook group that don't fit the filter. Only the posts Facebook has loaded can be
// checked, so while few fit it asks for some more, slowly and a limited number of times.
(function () {
  if (window.top !== window || window.__sbFilter) return;
  var spec = null, test = null, seen = null, shown = 0, checked = 0, undated = 0, oldest = 0, asked = 0, lastAsk = 0, page = '';
  var hidden = new Set();
  var LISTS = /^\/groups(\/feed|\/[^\/]+(\/search|\/buy_sell_discussion)?)?\/?$/;
  var NOT = /^\/groups\/(discover|create|joins|notifications|you)\b/;

  function dateLeaf(el, now) { // a small piece of text that is only a time, possibly followed by "· Public" and icons
    var w = document.createTreeWalker(el, NodeFilter.SHOW_TEXT), n;
    while ((n = w.nextNode())) {
      var v = n.nodeValue;
      if (!v || v.length > 80) continue;
      var parts = v.split(/[·•\u2022]/);
      for (var i = 0; i < parts.length; i++) {
        var at = SBFilter.postedSpan(parts[i], now);
        if (at) return { node: n, at: at };
      }
    }
    var a = el.querySelectorAll('a[aria-label],abbr[aria-label]');
    for (var j = 0; j < a.length && j < 12; j++) {
      var t = SBFilter.postedSpan(a[j].getAttribute('aria-label'), now);
      if (t) return { node: a[j], at: t };
    }
    return null;
  }
  function words(els, skip) {
    var out = [];
    els.forEach(function (el) {
      var w = document.createTreeWalker(el, NodeFilter.SHOW_TEXT), n;
      while ((n = w.nextNode())) {
        var own = n.parentNode.closest('[role=article]'); // comments under a post are articles inside it
        if (n !== skip && (!own || own === el || !el.contains(own)) && !/^(SCRIPT|STYLE)$/.test(n.parentNode.nodeName)) out.push(n.nodeValue);
      }
    });
    return out.join(' ');
  }
  function outer(list) {
    return Array.prototype.filter.call(list, function (el) { return !Array.prototype.some.call(list, function (o) { return o !== el && o.contains(el); }); });
  }
  // Each post as the elements it is made of. Facebook marks posts in one of several ways; in the last one a
  // post is spread over several elements in a row, the first of which has the time.
  function posts(now) {
    var units = outer(document.querySelectorAll('[data-tracking-duration-id]'));
    if (!units.length) units = outer(document.querySelectorAll('[role=article],article'));
    var found = [];
    units.forEach(function (el) {
      var d = dateLeaf(el, now);
      if (d || el.matches('[role=article],article') || el.querySelector('[aria-label*="omment"]')) found.push({ els: [el], date: d });
    });
    if (found.length) return found;
    var best = null, most = 1;
    var boxes = document.querySelectorAll('[data-type=vscroller],[role=feed],[data-status-bar-color] > [data-mcomponent=MContainer]');
    for (var i = 0; i < boxes.length; i++) {
      var heads = Array.prototype.filter.call(boxes[i].children, function (c) { return dateLeaf(c, now); }).length;
      if (heads >= most) { best = boxes[i]; most = heads + 1; }
    }
    if (!best) return found;
    Array.prototype.forEach.call(best.children, function (c) {
      var d = dateLeaf(c, now);
      if (d) found.push({ els: [c], date: d });
      else if (found.length) found[found.length - 1].els.push(c);
    });
    return found;
  }
  function reveal(el) { el.style.removeProperty('display'); hidden.delete(el); }
  function clear() { hidden.forEach(reveal); }

  function run() {
    if (!spec) return;
    if (page !== location.pathname) { page = location.pathname; asked = 0; oldest = 0; seen = new Set(); }
    if (!LISTS.test(page) || NOT.test(page)) { clear(); shown = checked = 0; return; }
    var now = Date.now(), list = posts(now), keep = new Set(), hide = new Set();
    var searching = /\/search\/?$/.test(page); // Facebook already matched the words, and shows only part of the text
    shown = 0; undated = 0;
    var from = spec.within > 0 ? now - spec.within + 1 : spec.from || 0, to = spec.to || Infinity, timed = from > 0 || to < Infinity;
    list.forEach(function (p) {
      var text = words(p.els, p.date && p.date.node);
      seen.add(text.slice(0, 160));
      var ok = (searching ? test.hide : test.all)(text);
      if (p.date && (!oldest || p.date.at[1] < oldest)) oldest = p.date.at[1];
      if (ok && timed) {
        if (!p.date) undated++;
        else ok = p.date.at[1] >= from && p.date.at[0] <= to;
      }
      if (ok) shown++;
      p.els.forEach(function (el) { (ok ? keep : hide).add(el); });
    });
    checked = seen.size;
    Array.from(hidden).forEach(function (el) { if (!hide.has(el)) reveal(el); });
    hide.forEach(function (el) {
      if (keep.has(el)) return;
      if (el.style.display !== 'none') el.style.setProperty('display', 'none', 'important');
      hidden.add(el);
    });
    var doc = document.scrollingElement || document.documentElement;
    if (list.length && shown < 5 && asked < (spec.to ? 40 : 15) && now - lastAsk > 2500 && doc.scrollHeight < window.innerHeight * 2.5) {
      asked++; lastAsk = now;
      window.scrollTo(0, doc.scrollHeight);
      window.dispatchEvent(new Event('scroll'));
    }
  }
  window.__sbFilter = function (s) {
    var same = JSON.stringify(s) === JSON.stringify(spec);
    if (same) return;
    clear();
    spec = s; page = '';
    if (!s) return;
    test = { all: SBFilter.matcher(s), hide: SBFilter.matcher({ hide: s.hide }) };
    run();
  };
  window.__sbCount = function () {
    if (!spec || !LISTS.test(location.pathname) || NOT.test(location.pathname)) return '';
    if (!checked) return 'no posts found on this page yet';
    var back = oldest ? ' back to ' + new Date(oldest).toLocaleDateString([], { day: 'numeric', month: 'short' }) : '';
    return 'showing ' + shown + ', checked ' + checked + back + (undated ? ' (' + undated + ' without a readable date)' : '');
  };
  // What a post says: the text after its time (so not the writer's name) and before its buttons.
  var UI = /^(like|comment|share|send|reply|react|save|follow|join|see more|see less|see translation|public|private group|public group|author|admin|moderator|top contributor|all reactions:?|write a.*comment.*|\d+ ?(comments?|shares?|likes?|reactions?)?)$/i;
  var END = /^(like|comment|share|send|all reactions:?|write a.*comment.*|\d+ (comments?|shares?))$/i;
  function said(p, most) {
    var out = [], done = false, date = p.date.node;
    p.els.forEach(function (el) {
      var w = document.createTreeWalker(el, NodeFilter.SHOW_TEXT), n;
      while (!done && (n = w.nextNode())) {
        var own = n.parentNode.closest('[role=article]');
        if (own && own !== el && el.contains(own)) continue; // comments
        if (n === date || date.contains(n) || !(date.compareDocumentPosition(n) & 4) || /^(SCRIPT|STYLE)$/.test(n.parentNode.nodeName)) continue;
        var t = n.nodeValue.replace(/[\uE000-\uF8FF]|[\uDB80-\uDBFF][\uDC00-\uDFFF]/g, '').replace(/\s+/g, ' ').trim();
        if (END.test(t) && out.length) done = true;
        else if (t && !UI.test(t) && /[a-z0-9]/i.test(t)) out.push(t);
      }
    });
    return out.join(' ').replace(/[\s.\u2026]*see (more|less)$/i, '').slice(0, most || 500);
  }
  // The post's first photo: the address of the picture and Facebook's own description of it.
  function photo(p) {
    var date = p.date.node, hit = null;
    p.els.forEach(function (el) {
      if (hit) return;
      Array.prototype.some.call(el.querySelectorAll('img'), function (i) {
        var src = i.currentSrc || i.src || '', own = i.closest('[role=article]');
        if (!/^https:/.test(src) || i.getBoundingClientRect().width < 160 || (own && own !== el && el.contains(own)) || !(date.compareDocumentPosition(i) & 4)) return false;
        var box = i.closest('[aria-label]'), said = i.alt || (box && el.contains(box) && box.getAttribute('aria-label')) || '';
        hit = { img: src }; if (/text/i.test(said)) hit.alt = said.slice(0, 400);
        return true;
      });
    });
    return hit;
  }
  function withPhoto(o, ph) { if (ph) for (var k in ph) o[k] = ph[k]; return o; }
  // The posts already loaded on this page since a moment, for the "Radar" button. Never loads more.
  window.__sbPosts = function (since) {
    var now = Date.now(), out = [];
    posts(now).forEach(function (p) {
      if (!p.date) return;
      var a = p.date.at[0], b = p.date.at[1], rough = b - a > 120000;
      if (b - a > 3700000 || b < since) return; // only a date, or too old
      var text = said(p);
      if (text) out.push(withPhoto({ text: text, time: Math.min(now, Math.round(rough ? Math.max(since, (a + b) / 2) : b)), rough: rough }, photo(p)));
    });
    return out.slice(0, 100);
  };
  // Collecting older posts: notes each post that the person scrolls past. It never scrolls or loads anything itself.
  var bag = null, noted = {};
  function note() {
    if (!bag) return;
    var now = Date.now();
    posts(now).forEach(function (p) {
      if (!p.date) return;
      var a = p.date.at[0], b = p.date.at[1], wide = b - a;
      if (wide > 605000000) return; // "2mo" says too little; "2w" at least gives the week
      var text = said(p, 3000), key = text + '|' + wide + '|' + Math.floor(b / (wide > 3700000 ? 86400000 : 3600000));
      if (!text || noted[key] === 2) return;
      var ph = photo(p); if (noted[key] && !ph) return; // again only once its photo has loaded
      noted[key] = ph ? 2 : 1;
      var day = wide > 86500000 ? 'week' : wide > 3700000 ? (new Date(a).getHours() === 0 && new Date(a).getMinutes() === 0 ? 'exact' : 'about') : '';
      bag.push(withPhoto({ text: text, time: Math.min(now, Math.round(day === 'exact' ? b : wide > 120000 ? (a + b) / 2 : b)), rough: wide > 120000, day: day }, ph));
    });
  }
  window.__sbCollect = function (on) { if (on && !bag) { bag = []; noted = {}; } if (!on) bag = null; };
  window.__sbDrain = function () { note(); var out = bag || []; if (bag) bag = []; return JSON.stringify(out); };
  setInterval(note, 400);
  setInterval(run, 600);
})();
