// Finding posts and messages by words, by a time mentioned in them ("7pm", "6-9pm") and by when they were
// posted. Shared by the chat search (phone, PC and server) and the filter on Facebook Groups.
(function (root) {
  const HOUR = 3600000;
  const DAY = 24 * HOUR;
  const fold = (s) => String(s || '').toLowerCase().normalize('NFD').replace(/[\u0300-\u036f]/g, '');
  const CLOCK = '(\\d{1,2})(?:([:.])(\\d{2}))?\\s*(am|pm|a\\.m\\.?|p\\.m\\.?)?';
  const RANGE = new RegExp(`(^|[^\\d:.$€£/-])${CLOCK}(?:\\s*(?:-|–|—|to|till|til|until)\\s*${CLOCK})?(?![\\d:/%])(?!\\.\\d)(?![a-z])`, 'g');

  function minutes(h, m, half) {
    h = Number(h); m = Number(m || 0);
    if (m > 59 || h > 24) return [];
    if (half) return h < 1 || h > 12 ? [] : [(h % 12) * 60 + m + (half === 'p' ? 720 : 0)];
    return h >= 1 && h < 12 ? [h * 60 + m, h * 60 + m + 720] : [(h % 24) * 60 + m]; // "7:30" may be morning or evening
  }
  // every time of day in a text, as [from, to] in minutes; a single time has from = to
  function times(text) {
    const out = [];
    for (const x of fold(text).matchAll(RANGE)) {
      const [, , h1, sep1, m1, ap1, h2, sep2, m2, ap2] = x;
      const half2 = ap2 && ap2[0];
      const half1 = (ap1 && ap1[0]) || null;
      const sure1 = half1 || sep1 === ':';
      const sure2 = half2 || sep2 === ':';
      if (h2 !== undefined && (sure2 || sure1)) {
        const ends = minutes(h2, m2, half2 || (sep2 === ':' ? null : half1));
        for (const e of ends) {
          // "6-8pm": the first one takes the half of the day that puts it just before the second
          const starts = minutes(h1, m1, half1).filter((s) => (e - s + 1440) % 1440 <= 720).sort((a, b) => ((e - a + 1440) % 1440) - ((e - b + 1440) % 1440));
          if (starts.length) { if (e >= starts[0]) out.push([starts[0], e]); else out.push([starts[0], 1439], [0, e]); }
        }
      } else if (sure1) for (const s of minutes(h1, m1, half1)) out.push([s, s]);
    }
    return out;
  }
  const meets = (q, t) => (t[0] === t[1] ? t[0] >= q[0] && t[0] <= q[1] : q[0] < t[1] && q[1] >= t[0]);

  function terms(s) {
    s = fold(s).replace(/(\d)\s+(am|pm)\b/g, '$1$2').replace(/(\d(?:am|pm)?)\s*(?:-|–|—|\bto\b)\s*(?=\d)/g, '$1-');
    return s.split(/[,;\n]/.test(s) ? /[,;\n]+/ : /\s+/).map((x) => x.trim().replace(/\s+/g, ' ')).filter(Boolean).slice(0, 30).map((word) => {
      const clock = /^[\d:.]+(am|pm)?(-[\d:.]+(am|pm)?)?$/.test(word) ? times(word) : [];
      if (clock.length) return { word, clock };
      const w = word.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
      return { word, re: new RegExp(`(^|[^\\p{L}\\p{N}])${w}`, 'u') }; // from the start of a word: "men" is not in "women"
    });
  }

  // spec: { words, any, hide } -> function(text) -> true when it should be shown
  function matcher(spec) {
    const want = terms(spec.words);
    const not = terms(spec.hide);
    if (!want.length && !not.length) return () => true;
    return (text) => {
      const t = fold(text);
      let clocks = null;
      const has = (x) => (x.clock ? (clocks || (clocks = times(t))).some((c) => x.clock.some((q) => meets(q, c))) : x.re.test(t));
      if (not.some(has)) return false;
      return !want.length || (spec.any ? want.some(has) : want.every(has));
    };
  }

  const MONTHS = 'jan feb mar apr may jun jul aug sep oct nov dec'.split(' ');
  const UNIT = { s: 1000, m: 60000, h: HOUR, d: DAY, w: 7 * DAY, mo: 30 * DAY, y: 365 * DAY };
  // "3h", "Yesterday at 5:00 pm", "20 December at 19:15": when that was, or null when it is not a time of posting
  function postedAt(label, now) {
    const s = fold(label).replace(/[^\x20-\x7e]/g, ' ').replace(/\s+/g, ' ').trim();
    if (!s || s.length > 40) return null;
    if (/^(just now|now)$/.test(s)) return now;
    let x = /^(\d{1,3}|an?) ?(s|secs?|seconds?|m|mins?|minutes?|h|hrs?|hours?|d|days?|w|wks?|weeks?|mos?|months?|y|yrs?|years?)( ago)?$/.exec(s);
    if (x) {
      const u = /^mo/.test(x[2]) ? 'mo' : x[2][0];
      return now - (Number(x[1]) || 1) * UNIT[u];
    }
    const clock = /(?:^| at |,? )(\d{1,2}):(\d{2}) ?(am|pm)?$/.exec(s);
    const day = clock ? s.slice(0, clock.index).trim() : s;
    const d = new Date(now);
    if (clock) d.setHours(clock[3] ? (Number(clock[1]) % 12) + (clock[3] === 'pm' ? 12 : 0) : Number(clock[1]), Number(clock[2]), 0, 0);
    else d.setHours(12, 0, 0, 0);
    if (day === 'today' && clock) return d.getTime();
    if (day === 'yesterday') return d.setDate(d.getDate() - 1);
    const wd = ['sunday', 'monday', 'tuesday', 'wednesday', 'thursday', 'friday', 'saturday'].indexOf(day);
    if (wd >= 0 && clock) return d.setDate(d.getDate() - (((d.getDay() - wd + 7) % 7) || 7));
    x = /^(?:(\d{1,2}) ([a-z]{3,9})|([a-z]{3,9}) (\d{1,2}))(?:,? (\d{4}))?$/.exec(day);
    if (!x) return null;
    const name = x[2] || x[3];
    const mon = MONTHS.indexOf(name.slice(0, 3));
    if (mon < 0 || !/^(jan(uary)?|feb(ruary)?|mar(ch)?|apr(il)?|may|june?|july?|aug(ust)?|sept?(ember)?|oct(ober)?|nov(ember)?|dec(ember)?)$/.test(name)) return null;
    d.setFullYear(Number(x[5]) || d.getFullYear(), mon, Number(x[1] || x[4]));
    if (!x[5] && d.getTime() > now + DAY) d.setFullYear(d.getFullYear() - 1);
    return d.getTime();
  }

  // The same as [earliest, latest]: "2d" only says it was between two and three days ago
  function postedSpan(label, now) {
    const at = postedAt(label, now);
    if (at === null) return null;
    const s = fold(label).replace(/[^\x20-\x7e]/g, ' ').trim();
    const x = /^(?:\d{1,3}|an?) ?([a-z]+)( ago)?$/.exec(s);
    if (x && !/^(jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)/.test(x[1])) return [at - UNIT[/^mo/.test(x[1]) ? 'mo' : x[1][0]], at];
    if (/:\d{2}/.test(s) || /now$/.test(s)) return [at, at + 59999];
    return [new Date(at).setHours(0, 0, 0, 0), new Date(at).setHours(23, 59, 59, 999)]; // only a date
  }

  const api = { matcher, postedAt, postedSpan, times, terms };
  if (typeof module !== 'undefined' && module.exports) module.exports = api;
  else root.SBFilter = api;
})(typeof window !== 'undefined' ? window : globalThis);
