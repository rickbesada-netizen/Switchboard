// Signs a new server in from the phone app, so nobody has to type into a server's terminal.
// The server waits on a channel named after its link code. The code is the fingerprint of the server's
// public key, so the app can check it is talking to that very server, and the sign-in details travel
// encrypted with that key: the messages pass through Supabase, but only this server can open them.
const fs = require('fs');
const crypto = require('crypto');
const WS = require('ws');
const { createClient } = require('@supabase/supabase-js');
const U = require('./util');
const C = require('./cloud-config');

const ALPHABET = 'ABCDEFGHIJKLMNOPQRSTUVWXYZ234567';
function linkCode(spki) {
  const hash = crypto.createHash('sha256').update(spki).digest();
  let bits = '';
  for (const b of hash.subarray(0, 10)) bits += b.toString(2).padStart(8, '0');
  return bits.match(/.{5}/g).map((x) => ALPHABET[parseInt(x, 2)]).join('');
}

class Link {
  constructor({ cloud, log, onLinked }) {
    this.cloud = cloud;
    this.log = log;
    this.onLinked = onLinked;
    this.challenges = new Set();
    this.tries = [];
    this.busy = false;
  }

  start() {
    const file = U.p('link-key.pem');
    let pem = null;
    try { pem = fs.readFileSync(file, 'utf8'); } catch {}
    if (!pem) {
      pem = crypto.generateKeyPairSync('rsa', { modulusLength: 3072, privateKeyEncoding: { type: 'pkcs8', format: 'pem' }, publicKeyEncoding: { type: 'spki', format: 'pem' } }).privateKey;
      fs.writeFileSync(file, pem, { mode: 0o600 });
    }
    this.key = crypto.createPrivateKey(pem);
    this.spki = crypto.createPublicKey(this.key).export({ type: 'spki', format: 'der' });
    this.code = linkCode(this.spki);
    fs.writeFileSync(U.p('link-code.txt'), this.code.match(/.{4}/g).join('-') + '\n', { mode: 0o600 });
    this.log('Not signed in yet. In the Switchboard app on your phone choose "Connect my server" and enter this code: ' + this.code.match(/.{4}/g).join('-'));
    this.sb = createClient(C.url, C.key, { auth: { persistSession: false, autoRefreshToken: false }, realtime: { transport: WS } });
    this.listen();
  }

  listen() {
    const ch = this.sb.channel('sb-link:' + this.code);
    this.ch = ch;
    ch.on('broadcast', { event: 'hello' }, ({ payload }) => this.hello(payload || {}));
    ch.on('broadcast', { event: 'login' }, ({ payload }) => this.login(payload || {}).catch((e) => this.log('Link: ' + e.message)));
    ch.subscribe((status) => {
      if (this.ch !== ch || status === 'SUBSCRIBED') return;
      // start over with a fresh connection after any problem
      this.ch = null;
      setTimeout(async () => {
        await Promise.race([this.sb.removeChannel(ch).catch(() => {}), U.sleep(5000)]);
        if (!this.done) this.listen();
      }, 3000);
    });
  }

  send(event, payload) { if (this.ch) this.ch.send({ type: 'broadcast', event, payload }); }

  hello({ n }) {
    if (typeof n !== 'string' || n.length > 64 || this.done) return;
    const c = crypto.randomBytes(16).toString('hex');
    this.challenges.add(c);
    if (this.challenges.size > 20) this.challenges.delete(this.challenges.values().next().value);
    this.send('key', { n, c, key: this.spki.toString('base64') });
  }

  async login({ n, data }) {
    if (typeof n !== 'string' || typeof data !== 'string' || this.busy || this.done) return;
    let m;
    try { m = JSON.parse(crypto.privateDecrypt({ key: this.key, padding: crypto.constants.RSA_PKCS1_OAEP_PADDING, oaepHash: 'sha256' }, Buffer.from(data, 'base64')).toString('utf8')); } catch { return; }
    if (!this.challenges.delete(m.c)) return; // each request works once
    const now = Date.now();
    this.tries = this.tries.filter((t) => now - t < 10 * 60000);
    if (this.tries.length >= 10) { this.send('result', { n, ok: false, error: 'Too many tries. Wait 10 minutes and try again.' }); return; }
    this.tries.push(now);
    this.busy = true;
    try {
      await this.cloud.signIn(m.email, m.password, { start: false });
      this.done = true;
      this.log('Signed in from the phone app.');
      this.send('result', { n, ok: true });
      for (const f of ['link-key.pem', 'link-code.txt']) { try { fs.unlinkSync(U.p(f)); } catch {} }
      setTimeout(this.onLinked, 1500); // let the answer reach the phone first
    } catch (e) {
      this.send('result', { n, ok: false, error: e.message });
    } finally { this.busy = false; }
  }
}

module.exports = { Link, linkCode };
