// The info page of a chat: members, admins, description and rules, as the network's own app shows them.
// Uses what the engine just fetched; without it (engine off or older) only what was saved with the chat.
const LINK = /https?:\/\/[^\s<]+[^\s<.,;:!?)\]'"]/g;

function shared(messages) {
  const media = [];
  const files = [];
  const links = [];
  for (let i = messages.length - 1; i >= 0; i--) {
    const m = messages[i];
    if (m.deleted) continue;
    if (m.url && (m.type === 'm.image' || m.type === 'm.video')) { if (media.length < 12) media.push({ id: m.id, type: m.type, url: m.url }); }
    else if (m.url && m.type === 'm.file') { if (files.length < 6) files.push({ id: m.id, name: m.filename || m.body || 'File', ts: m.ts }); }
    else if (!m.url && links.length < 6) {
      for (const l of String(m.body || '').match(LINK) || []) if (links.length < 6 && !links.some((x) => x.url === l)) links.push({ id: m.id, url: l.slice(0, 500), ts: m.ts });
    }
  }
  return { media, files, links };
}

// ctx: { isMe, others, memberName, rooms (chats of the same account, not hidden) }
function build(r, fetched, messages, ctx) {
  const info = fetched || {
    group: ctx.others(r).length > 1, live: false, note: 'offline', name: r.explicitName || '',
    members: Object.entries(r.members || {}).filter(([uid, m]) => m.membership === 'join' && (ctx.isMe(uid) || ctx.others(r).includes(uid)))
      .map(([uid, m]) => ({ user_id: uid, name: m.name, avatar: m.avatar, role: '', me: ctx.isMe(uid) })),
  };
  const dms = new Map();
  for (const x of ctx.rooms) {
    if (x.id === r.id) continue;
    const o = ctx.others(x);
    if (o.length === 1 && !dms.has(o[0])) dms.set(o[0], x.id);
  }
  let mine = null;
  const members = [];
  for (const m of info.members || []) {
    const ids = [m.user_id, ...(m.also || [])];
    const saved = ids.map((u) => (r.members || {})[u]).find(Boolean) || {};
    const me = !!m.me || ids.some((u) => ctx.isMe(u));
    const out = {
      id: m.user_id, me, role: m.role || '', phone: m.phone || '',
      name: m.name || saved.name || m.phone || ctx.memberName(r, m.user_id),
      avatar: m.avatar || saved.avatar || null,
      dm: me ? null : ids.map((u) => dms.get(u)).find(Boolean) || null,
    };
    if (me && mine) { // the same account can be in the list twice, under its number and its hidden ID
      if (['owner', 'admin'].includes(out.role) && !['owner', 'admin'].includes(mine.role)) mine.role = out.role;
      continue;
    }
    if (me) mine = out;
    members.push(out);
  }
  members.sort((a, b) => (b.me ? 1 : 0) - (a.me ? 1 : 0)); // stable: the engine already put admins first
  const dropped = (info.members || []).length - members.length;
  return {
    group: !!info.group, channel: !!info.channel, live: !!info.live, topic: info.topic || '', about: info.about || '',
    created: info.created || 0, creator: info.creator || '', rules: info.rules || null,
    count: Math.max(members.length, (info.count || 0) - dropped), members, shared: shared(messages),
  };
}

module.exports = { build, shared };
