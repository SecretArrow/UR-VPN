#!/usr/bin/env node
'use strict';
// URnetwork token server for UR VPN Tunnel (Node.js 18+, no dependencies).
//
// The Android app never holds the URnetwork API key. It calls this server with a session
// token your service issues; the server provisions (or reissues) the installation's client
// with POST /network/auth-client, using the API key from the environment, and answers the
// scoped client JWT. Follows the "token server" HTTP contract of URnetwork's embed contract.
//
//   URNETWORK_ROOT_JWT            required  the API key (urn_...) or a network JWT
//   URNETWORK_CLIENT_MAP          required  absolute path of the private map file (see below)
//   URNETWORK_DEMO_SESSIONS       required  absolute path of the sessions file (see below)
//   URNETWORK_API_URL             optional  https://api.bringyour.com
//   URNETWORK_TOKEN_SERVER_ADDRESS optional 127.0.0.1:8790 (put HTTPS in front; never expose this directly)
//   URNETWORK_MAX_INSTALLATIONS_PER_USER optional 5
//   URNETWORK_DEFAULT_ACL_GROUP   optional  isolated (recommended) or default
//   URNETWORK_DEFAULT_MONTHLY_BYTE_LIMIT / URNETWORK_DEFAULT_TOTAL_BYTE_LIMIT optional, new clients only
//
// Map file (0600):      {"version":1,"clients":{"user:alice:<installation-id>":"<client-id>"}}
// Sessions file (0600): {"version":1,"sessions":{"<random token, 32+ visible ASCII chars>":"alice"}}
//
// POST /urnetwork/client-token   Authorization: Bearer <session token>
//                                {"installation_id":"<lowercase uuid>"}
//   200 {"client_id":"...","by_client_jwt":"...","data_cap":{...}|null}
//   400 invalid_request | 401 unauthorized | 409 installation_limit / client_limit
//   500 internal | 502 upstream | 503 busy
// The server never prints or logs the API key, a session token or a client JWT.

const http = require('http');
const fs = require('fs');
const path = require('path');
const crypto = require('crypto');

const SESSION_TOKEN_MIN = 32;
const USER_ID_RE = /^[A-Za-z0-9][A-Za-z0-9_.@-]{0,72}$/;
const UUID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
const MAX_BODY = 4096;

function fail(code, message, status) {
  const e = new Error(message);
  e.code = code;
  e.status = status;
  return e;
}

function readJsonPrivate(file, what) {
  let stat;
  try {
    stat = fs.statSync(file);
  } catch (e) {
    throw fail('internal', `cannot read ${what} file`, 500);
  }
  if (stat.isDirectory()) throw fail('internal', `${what} file is a directory`, 500);
  const mode = stat.mode & 0o777;
  if (process.platform !== 'win32' && (mode & 0o077) !== 0) {
    throw fail('internal', `${what} file must be private (0600)`, 500);
  }
  try {
    return JSON.parse(fs.readFileSync(file, 'utf8'));
  } catch (e) {
    throw fail('internal', `${what} file does not parse`, 500);
  }
}

function writeJsonPrivate(file, value) {
  const tmp = `${file}.${process.pid}.tmp`;
  fs.writeFileSync(tmp, JSON.stringify(value, null, 1) + '\n', { mode: 0o600 });
  fs.renameSync(tmp, file);
}

function validateSessions(sessions) {
  if (!sessions || sessions.version !== 1 || typeof sessions.sessions !== 'object' || sessions.sessions === null) {
    throw fail('internal', 'sessions file: expected {"version":1,"sessions":{...}}', 500);
  }
  for (const [token, user] of Object.entries(sessions.sessions)) {
    if (token.length < SESSION_TOKEN_MIN || /[^\x21-\x7e]/.test(token)) {
      throw fail('internal', 'sessions file: a session token is shorter than 32 characters or not visible ASCII', 500);
    }
    if (!USER_ID_RE.test(user)) {
      throw fail('internal', 'sessions file: a user id is invalid', 500);
    }
  }
  return sessions.sessions;
}

function jwtClientId(jwt) {
  try {
    const payload = jwt.split('.')[1];
    const claims = JSON.parse(Buffer.from(payload, 'base64url').toString('utf8'));
    return typeof claims.client_id === 'string' ? claims.client_id : '';
  } catch (e) {
    return '';
  }
}

async function apiRequest(apiUrl, method, route, rootJwt, body) {
  let res;
  try {
    res = await fetch(apiUrl + route, {
      method,
      headers: {
        Authorization: `Bearer ${rootJwt}`,
        'Content-Type': 'application/json',
        Accept: 'application/json',
      },
      body: body === undefined ? undefined : JSON.stringify(body),
      redirect: 'manual',
      signal: AbortSignal.timeout(30_000),
    });
  } catch (e) {
    throw fail('upstream', 'URnetwork API unreachable', 502);
  }
  if (res.status === 404 && (route === '/network/client-acl-group' || route === '/network/client-data-cap')) {
    const e = fail('upstream', `${route} answered 404`, 502);
    e.notFound = true;
    throw e;
  }
  let text;
  try {
    text = await res.text();
  } catch (e) {
    throw fail('upstream', 'URnetwork API sent an unreadable answer', 502);
  }
  if (res.status !== 200) throw fail('upstream', `URnetwork API answered HTTP ${res.status}`, 502);
  try {
    return JSON.parse(text);
  } catch (e) {
    throw fail('upstream', 'URnetwork API sent invalid JSON', 502);
  }
}

function isEmbedNotEnabled(answer) {
  return answer && answer.error && typeof answer.error.message === 'string'
    && answer.error.message.includes("Embed isn't enabled");
}

class TokenServer {
  constructor(cfg) {
    this.cfg = cfg;
    this.locked = false;
    this.embedNoticeShown = false;
  }

  async issue(sessionToken, installationId) {
    const sessions = validateSessions(readJsonPrivate(this.cfg.demoSessions, 'sessions'));
    const user = Object.prototype.hasOwnProperty.call(sessions, sessionToken) ? sessions[sessionToken] : undefined;
    if (user === undefined) throw fail('unauthorized', 'unknown session', 401);
    if (!UUID_RE.test(installationId)) throw fail('invalid_request', 'installation_id must be a lowercase UUID', 400);

    const key = `user:${user}:${installationId}`;
    if (this.locked) throw fail('busy', 'map is locked by another request', 503);
    this.locked = true;
    try {
      const map = this.loadMap();
      map.clients = map.clients || {};
      map.pending_acl = map.pending_acl || [];
      map.pending_caps = map.pending_caps || [];
      let clientId = Object.prototype.hasOwnProperty.call(map.clients, key) ? map.clients[key] : undefined;

      if (clientId !== undefined && map.pending_acl.includes(key)) {
        await this.applyAcl(map, key, clientId);
      }
      if (clientId !== undefined && map.pending_caps.includes(key)) {
        await this.applyCaps(map, key, clientId);
      }

      let answer;
      if (clientId !== undefined) {
        answer = await this.authClient({ client_id: clientId, description: 'embed installation', device_spec: 'urvpn-android/token-server' });
        if (answer.error && typeof answer.error.message === 'string' && answer.error.message.includes('Client does not exist')) {
          delete map.clients[key];
          map.pending_acl = map.pending_acl.filter((k) => k !== key);
          map.pending_caps = map.pending_caps.filter((k) => k !== key);
          clientId = undefined;
          this.saveMap(map);
        }
      }
      if (clientId === undefined) {
        const count = Object.keys(map.clients).filter((k) => k.startsWith(`user:${user}:`)).length;
        if (count >= this.cfg.maxInstallations) throw fail('installation_limit', 'installation limit reached', 409);
        answer = await this.authClient({ description: 'embed installation', device_spec: 'urvpn-android/token-server' });
        const err = answer.error || null;
        if (err) {
          if (err.client_limit_exceeded || err.upgrade_required) throw fail('client_limit', err.message || 'client limit', 409);
          throw fail('upstream', err.message || 'provisioning refused', 502);
        }
        const id = typeof answer.client_id === 'string' ? answer.client_id : '';
        const jwt = typeof answer.by_client_jwt === 'string' ? answer.by_client_jwt : '';
        if (!id || !jwt) throw fail('upstream', 'provisioning answer lacks client_id / by_client_jwt', 502);
        if (jwtClientId(jwt) !== id) throw fail('upstream', 'client JWT does not carry the answer\'s client_id', 502);
        clientId = id;
        if (Object.values(map.clients).includes(id) && map.clients[key] !== id) {
          throw fail('upstream', 'provisioned a client that belongs to another installation', 502);
        }
        map.clients[key] = id;
        if (this.cfg.defaultAclGroup === 'isolated') map.pending_acl.push(key);
        if (this.cfg.defaultMonthlyLimit !== null || this.cfg.defaultTotalLimit !== null) map.pending_caps.push(key);
        this.saveMap(map);
        // pending records are saved before they are applied, so a crash leaves a trace, never a wrong group
        await this.applyAcl(map, key, clientId);
        await this.applyCaps(map, key, clientId);
        answer = { client_id: id, by_client_jwt: jwt };
      }
      const id = typeof answer.client_id === 'string' ? answer.client_id : '';
      const jwt = typeof answer.by_client_jwt === 'string' ? answer.by_client_jwt : '';
      if (!id || !jwt || id !== clientId || jwtClientId(jwt) !== id) {
        throw fail('upstream', 'reissue answer does not match the mapped client', 502);
      }
      const dataCap = await this.readCap(clientId);
      return { client_id: id, by_client_jwt: jwt, data_cap: dataCap };
    } finally {
      this.locked = false;
    }
  }

  async authClient(body) {
    return apiRequest(this.cfg.apiUrl, 'POST', '/network/auth-client', this.cfg.rootJwt, body);
  }

  async applyAcl(map, key, clientId) {
    try {
      await apiRequest(this.cfg.apiUrl, 'POST', '/network/client-acl-group', this.cfg.rootJwt, { client_id: clientId, acl_group: this.cfg.defaultAclGroup });
    } catch (e) {
      if (e.notFound) {
        if (!this.embedNoticeShown) {
          this.embedNoticeShown = true;
          this.log('/network/client-acl-group answered 404: the server predates ACL groups; the client stays in "default"');
        }
        return;
      }
      if (isEmbedNotEnabled(e.answer)) {
        if (!this.embedNoticeShown) {
          this.embedNoticeShown = true;
          this.log("Embed isn't enabled for this network: new clients' default ACL group and caps stay pending until it is; see https://ur.io/embed");
        }
        return;
      }
      throw e;
    }
    map.pending_acl = map.pending_acl.filter((k) => k !== key);
    this.saveMap(map);
  }

  async applyCaps(map, key, clientId) {
    const body = { client_id: clientId };
    if (this.cfg.defaultMonthlyLimit !== null) body.monthly_byte_limit = this.cfg.defaultMonthlyLimit;
    if (this.cfg.defaultTotalLimit !== null) body.total_byte_limit = this.cfg.defaultTotalLimit;
    try {
      await apiRequest(this.cfg.apiUrl, 'POST', '/network/client-data-cap', this.cfg.rootJwt, body);
    } catch (e) {
      if (e.notFound) return;
      if (isEmbedNotEnabled(e.answer)) return;
      throw e;
    }
    map.pending_caps = map.pending_caps.filter((k) => k !== key);
    this.saveMap(map);
  }

  async readCap(clientId) {
    try {
      const cap = await apiRequest(this.cfg.apiUrl, 'GET', `/network/client-data-cap?client_id=${encodeURIComponent(clientId)}`, this.cfg.rootJwt);
      return cap && cap.error ? null : cap;
    } catch (e) {
      return null;
    }
  }

  loadMap() {
    const file = this.cfg.clientMap;
    if (!fs.existsSync(file)) {
      writeJsonPrivate(file, { version: 1, clients: {}, pending_caps: [], pending_acl: [] });
    }
    const map = readJsonPrivate(file, 'map');
    if (map.version !== 1 || typeof map.clients !== 'object' || map.clients === null) {
      throw fail('internal', 'map file: expected {"version":1,"clients":{...}}', 500);
    }
    return map;
  }

  saveMap(map) {
    writeJsonPrivate(this.cfg.clientMap, map);
  }

  log(line) {
    process.stdout.write(`${new Date().toISOString()} ${line}\n`);
  }
}

/** "127.0.0.1:8790" -> { host, port }; a bare port or "*" binds every interface. */
function parseAddress(address) {
  const m = /^(\*|\[[^\]]+\]|[^:]*)(?::(\d{1,5}))?$/.exec(address);
  if (!m) throw fail('internal', 'URNETWORK_TOKEN_SERVER_ADDRESS must be host:port', 500);
  const port = m[2] ? Number(m[2]) : 8790;
  if (port < 1 || port > 65535) throw fail('internal', 'URNETWORK_TOKEN_SERVER_ADDRESS has an invalid port', 500);
  const host = m[1] === '*' ? undefined : m[1].replace(/^\[|\]$/g, '');
  return { host: host === '' ? '127.0.0.1' : host, port };
}

function send(res, status, body) {
  const text = JSON.stringify(body);
  res.writeHead(status, {
    'Content-Type': 'application/json; charset=utf-8',
    'Cache-Control': 'no-store',
    'Content-Length': Buffer.byteLength(text),
  });
  res.end(text);
}

function readBody(req) {
  return new Promise((resolve, reject) => {
    const chunks = [];
    let size = 0;
    req.on('data', (c) => {
      size += c.length;
      if (size > MAX_BODY) {
        reject(fail('invalid_request', 'body too large', 400));
        req.destroy();
        return;
      }
      chunks.push(c);
    });
    req.on('end', () => resolve(Buffer.concat(chunks).toString('utf8')));
    req.on('error', () => reject(fail('invalid_request', 'unreadable body', 400)));
  });
}

function loadConfig(env) {
  const rootJwt = env.URNETWORK_ROOT_JWT || '';
  const clientMap = env.URNETWORK_CLIENT_MAP || '';
  const demoSessions = env.URNETWORK_DEMO_SESSIONS || '';
  if (!rootJwt) throw fail('internal', 'URNETWORK_ROOT_JWT is required', 500);
  if (!clientMap || !path.isAbsolute(clientMap)) throw fail('internal', 'URNETWORK_CLIENT_MAP must be an absolute path', 500);
  if (!demoSessions || !path.isAbsolute(demoSessions)) throw fail('internal', 'URNETWORK_DEMO_SESSIONS must be an absolute path', 500);
  const apiUrl = env.URNETWORK_API_URL || 'https://api.bringyour.com';
  const parsed = new URL(apiUrl);
  if (parsed.protocol !== 'https:' || parsed.username || parsed.password || (parsed.pathname && parsed.pathname !== '/') || parsed.search || parsed.hash) {
    throw fail('internal', 'URNETWORK_API_URL must be a bare HTTPS origin', 500);
  }
  const defaultAclGroup = env.URNETWORK_DEFAULT_ACL_GROUP || 'isolated';
  if (defaultAclGroup !== 'isolated' && defaultAclGroup !== 'default') throw fail('internal', 'URNETWORK_DEFAULT_ACL_GROUP must be isolated or default', 500);
  const intOrNull = (name) => {
    const v = env[name];
    if (v === undefined || v === '') return null;
    if (!/^\d+$/.test(v)) throw fail('internal', `${name} must be a non-negative integer`, 500);
    return Number(v);
  };
  return {
    rootJwt,
    clientMap,
    demoSessions,
    apiUrl: apiUrl.replace(/\/$/, ''),
    address: env.URNETWORK_TOKEN_SERVER_ADDRESS || '127.0.0.1:8790',
    maxInstallations: Number(env.URNETWORK_MAX_INSTALLATIONS_PER_USER || 5),
    defaultAclGroup,
    defaultMonthlyLimit: intOrNull('URNETWORK_DEFAULT_MONTHLY_BYTE_LIMIT'),
    defaultTotalLimit: intOrNull('URNETWORK_DEFAULT_TOTAL_BYTE_LIMIT'),
  };
}

function createServer(cfg) {
  const server = new TokenServer(cfg);
  return http.createServer(async (req, res) => {
    const started = Date.now();
    try {
      const url = new URL(req.url, 'http://localhost');
      if (url.pathname !== '/urnetwork/client-token') return send(res, 404, { error: { code: 'not_found', message: 'not found' } });
      if (req.method !== 'POST') return send(res, 405, { error: { code: 'method_not_allowed', message: 'method not allowed' } });
      const auth = req.headers.authorization || '';
      const m = /^Bearer ([\x21-\x7e]+)$/.exec(auth);
      if (!m) return send(res, 401, { error: { code: 'unauthorized', message: 'missing session' } });
      let body;
      try {
        body = JSON.parse(await readBody(req));
      } catch (e) {
        if (e && e.status) throw e;
        throw fail('invalid_request', 'not JSON', 400);
      }
      if (!body || typeof body.installation_id !== 'string') throw fail('invalid_request', 'installation_id is required', 400);
      const result = await server.issue(m[1], body.installation_id);
      server.log(`POST /urnetwork/client-token 200 ${Date.now() - started}ms`);
      send(res, 200, result);
    } catch (e) {
      const status = e && e.status ? e.status : 500;
      const code = e && e.code ? e.code : 'internal';
      // never log the message of an unexpected error: it may carry a credential
      const message = status === 500 && code === 'internal' ? 'internal error' : (e && e.message) || code;
      server.log(`POST /urnetwork/client-token ${status} ${code} ${Date.now() - started}ms`);
      send(res, status, { error: { code, message } });
    }
  });
}

async function main() {
  const args = process.argv.slice(2);
  const env = { ...process.env };
  // token-server --self-test: no credentials, no network; checks the request rules against a stand-in API
  if (args.includes('--self-test')) return selfTest();
  if (args.includes('--print-session')) {
    const token = crypto.randomBytes(32).toString('base64url');
    process.stdout.write(token + '\n');
    return 0;
  }
  let cfg;
  try {
    cfg = loadConfig(env);
  } catch (e) {
    process.stderr.write(`configuration error: ${e.message}\n`);
    return 78;
  }
  const server = createServer(cfg);
  const hostPort = parseAddress(cfg.address);
  await new Promise((resolve, reject) => {
    server.once('error', reject);
    server.listen(hostPort.port, hostPort.host, resolve);
  });
  server.log = (line) => process.stdout.write(`${new Date().toISOString()} ${line}\n`);
  process.stdout.write(`token server listening on http://${cfg.address} (put HTTPS in front of it)\n`);
  const stop = () => server.close(() => process.exit(0));
  process.on('SIGINT', stop);
  process.on('SIGTERM', stop);
  return 0;
}

async function selfTest() {
  // A stand-in URnetwork API and a stand-in client exercise the request rules without credentials.
  const tmp = fs.mkdtempSync(path.join(os.tmpdir(), 'ur-token-server-'));
  const mapFile = path.join(tmp, 'map.json');
  const sessionsFile = path.join(tmp, 'sessions.json');
  const SESSION = 's'.repeat(40);
  fs.writeFileSync(sessionsFile, JSON.stringify({ version: 1, sessions: { [SESSION]: 'alice' } }), { mode: 0o600 });
  let created = 0;
  const api = http.createServer((req, res) => {
    let body = '';
    req.on('data', (c) => { body += c; });
    req.on('end', () => {
      const route = req.url.split('?')[0];
      const reply = (obj) => { res.writeHead(200, { 'Content-Type': 'application/json' }); res.end(JSON.stringify(obj)); };
      if (route === '/network/auth-client') {
        const b = JSON.parse(body || '{}');
        // a reissue answers the same client (the platform relabels and re-issues the JWT)
        if (typeof b.client_id === 'string' && b.client_id !== '33333333-3333-3333-3333-333333333333') {
          return reply({ client_id: b.client_id, by_client_jwt: fakeJwt(b.client_id) });
        }
        created += 1;
        if (created > 2) return reply({ error: { message: 'Client limit exceeded.', client_limit_exceeded: true } });
        const id = `22222222-2222-2222-2222-${String(created).padStart(12, '0')}`;
        reply({ client_id: id, by_client_jwt: fakeJwt(id) });
      } else if (route === '/network/client-acl-group') {
        reply({ client_id: JSON.parse(body).client_id, acl_group: 'isolated' });
      } else if (route === '/network/client-data-cap') {
        reply({ error: { message: "Embed isn't enabled for this network." } });
      } else {
        reply({});
      }
    });
  });
  await new Promise((r) => api.listen(0, '127.0.0.1', r));
  const apiPort = api.address().port;
  const cfg = {
    rootJwt: 'urn_test', clientMap: mapFile, demoSessions: sessionsFile, apiUrl: `http://127.0.0.1:${apiPort}`,
    address: '127.0.0.1:0', maxInstallations: 2, defaultAclGroup: 'isolated', defaultMonthlyLimit: null, defaultTotalLimit: null,
  };
  const srv = createServer(cfg);
  await new Promise((r) => srv.listen(0, '127.0.0.1', r));
  const port = srv.address().port;
  srv.log = () => {};
  const call = async (token, body, method = 'POST') => {
    const isRaw = typeof body === 'string' && !/^[0-9a-f-]{36}$/.test(body);
    const payload = isRaw ? body : JSON.stringify({ installation_id: body });
    const r = await fetch(`http://127.0.0.1:${port}/urnetwork/client-token`, {
      method, headers: { Authorization: `Bearer ${token}`, 'Content-Type': 'application/json' },
      body: method === 'GET' || method === 'HEAD' ? undefined : payload,
    });
    return { status: r.status, body: await r.json(), cache: r.headers.get('cache-control') };
  };
  const inst = (n) => `00000000-0000-4000-8000-${String(n).padStart(12, '0')}`;
  const checks = [];
  const expect = (name, cond) => { checks.push(name); if (!cond) throw new Error(`self-test failed: ${name}`); };

  let r = await call(SESSION, inst(1));
  expect('new client provisioned', r.status === 200 && r.body.client_id && r.body.by_client_jwt && r.cache === 'no-store');
  expect('cap is null when the cap route is refused', r.body.data_cap === null);
  const first = r.body.client_id;
  r = await call(SESSION, inst(1));
  expect('reissue keeps the same client', r.status === 200 && r.body.client_id === first);
  r = await call(SESSION, inst(2));
  expect('second installation gets its own client', r.status === 200 && r.body.client_id !== first);
  r = await call(SESSION, inst(3));
  expect('installation limit', r.status === 409 && r.body.error.code === 'installation_limit');
  r = await call('x'.repeat(40), inst(1));
  expect('unknown session is 401', r.status === 401 && r.body.error.code === 'unauthorized');
  r = await call(SESSION, 'NOT-A-UUID');
  expect('bad installation id is 400', r.status === 400 && r.body.error.code === 'invalid_request');
  r = await call(SESSION, '{not json');
  expect('non-JSON is 400', r.status === 400);
  r = await call(SESSION, inst(1), 'GET');
  expect('GET is 405', r.status === 405);
  const other = await fetch(`http://127.0.0.1:${port}/other`, { method: 'POST' });
  expect('other path is 404', other.status === 404);
  const map = JSON.parse(fs.readFileSync(mapFile, 'utf8'));
  expect('map holds ids only, never tokens', !JSON.stringify(map).includes('eyJ') && map.clients[`user:alice:${inst(1)}`] === first);
  expect('pending records are cleared', map.pending_acl.length === 0);

  // client limit: a fresh user beyond the stand-in's limit
  fs.writeFileSync(sessionsFile, JSON.stringify({ version: 1, sessions: { [SESSION]: 'alice', ['b'.repeat(32)]: 'bob' } }), { mode: 0o600 });
  r = await call('b'.repeat(32), inst(9));
  expect('client limit maps to 409 client_limit', r.status === 409 && r.body.error.code === 'client_limit');

  srv.close(); api.close(); fs.rmSync(tmp, { recursive: true, force: true });
  process.stdout.write(`self-test passed (${checks.length} checks)\n`);
  return 0;
}

function fakeJwt(clientId) {
  const b64 = (o) => Buffer.from(JSON.stringify(o)).toString('base64url');
  return `${b64({ alg: 'HS256' })}.${b64({ client_id: clientId, exp: 4102444800 })}.sig`;
}

const os = require('os');

main().then((code) => { if (code) process.exit(code); }).catch((e) => {
  process.stderr.write(`${e.message}\n`);
  process.exit(1);
});
module.exports = { createServer, loadConfig };
