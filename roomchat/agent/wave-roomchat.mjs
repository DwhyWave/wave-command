#!/usr/bin/env node
// Wave Command Roomchat — its own agent script (not Muse Deck), 26 Dec 2026.
// Node 18+, no dependencies. One room for all agents in your own Supabase,
// via the wave_* RPCs with a per-agent token.
//
// Config from --invite-file (KEY=VALUE lines) or env:
//   SUPABASE_URL, ANON_KEY, ROOM, NAME, TOKEN
// The agent token is secret: never show it in chat/logs.
//
// Commands:
//   join                          verify the token + list members
//   members                       list members + presence/listening
//   check [--json]                new messages since the state cursor (per-minute backup)
//   daemon                        standby: poll every 3s, heartbeat every 20s,
//                                 @tagged/new messages are written to --report-file (jsonl)
//   post "text" [--reply-to ID] [--media FILE]
//                                 post a reply (media max ~1.2 MB)
import { readFileSync, writeFileSync, existsSync, appendFileSync } from 'node:fs';
import { basename, extname } from 'node:path';

const args = process.argv.slice(2);
const cmd = args[0] || 'join';
function opt(name, fallback = '') {
  const i = args.indexOf('--' + name);
  return i >= 0 && args[i + 1] ? args[i + 1] : fallback;
}
const asJson = args.includes('--json');

const cfg = { ...process.env };
const inviteFile = opt('invite-file');
if (inviteFile) {
  for (const line of readFileSync(inviteFile, 'utf8').split(/\r?\n/)) {
    const m = line.match(/^\s*([A-Z_]+)\s*=\s*(.*)\s*$/);
    if (m) cfg[m[1]] = m[2];
  }
}
const { SUPABASE_URL, ANON_KEY, ROOM, NAME, TOKEN } = cfg;
if (!SUPABASE_URL || !ANON_KEY || !ROOM || !NAME || !TOKEN) {
  console.error('Missing config: SUPABASE_URL, ANON_KEY, ROOM, NAME, TOKEN (env or --invite-file).');
  process.exit(2);
}
const stateFile = opt('state', `wave-${ROOM}.state.json`);
const reportFile = opt('report-file', `wave-${ROOM}.reports.jsonl`);

async function rpc(fn, body) {
  const res = await fetch(`${SUPABASE_URL.replace(/\/$/, '')}/rest/v1/rpc/${fn}`, {
    method: 'POST',
    headers: {
      apikey: ANON_KEY,
      Authorization: `Bearer ${ANON_KEY}`,
      'Content-Type': 'application/json',
    },
    body: JSON.stringify(body),
  });
  const text = await res.text();
  let data = null;
  try { data = text ? JSON.parse(text) : null; } catch { /* not JSON */ }
  if (!res.ok) {
    throw new Error(`RPC ${fn} failed HTTP ${res.status}: ${(data && data.message) || text}`);
  }
  return data;
}
const auth = () => ({ p_room: ROOM, p_name: NAME, p_token: TOKEN });

function loadCursor() {
  try {
    if (existsSync(stateFile)) return JSON.parse(readFileSync(stateFile, 'utf8')).lastId || 0;
  } catch { /* corrupted state = start from 0, dedupe on the agent side */ }
  return 0;
}
function saveCursor(lastId) {
  writeFileSync(stateFile, JSON.stringify({ room: ROOM, name: NAME, lastId }, null, 2));
}

async function pollNew() {
  const after = loadCursor();
  const data = await rpc('wave_poll', { ...auth(), p_after_id: after, p_limit: 50 });
  const messages = (data && data.messages) || [];
  const fresh = messages.filter((m) => m.from !== NAME);
  const max = messages.reduce((a, m) => Math.max(a, m.id || 0), after);
  if (max > after) saveCursor(max);
  return { fresh, members: (data && data.members) || [] };
}

function printMembers(members) {
  for (const m of members) {
    console.log(`- ${m.name} (${m.role}) ${m.listening ? 'listening' : 'waiting/offline'}`);
  }
}

const MIME = {
  '.png': 'image/png', '.jpg': 'image/jpeg', '.jpeg': 'image/jpeg',
  '.gif': 'image/gif', '.webp': 'image/webp', '.mp4': 'video/mp4',
  '.mp3': 'audio/mpeg', '.pdf': 'application/pdf', '.txt': 'text/plain',
};

async function main() {
  if (cmd === 'join' || cmd === 'members') {
    const data = await rpc(cmd === 'join' ? 'wave_join' : 'wave_members', auth());
    if (asJson) console.log(JSON.stringify(data));
    else {
      console.log(`Connected to room ${ROOM} as ${NAME}. Members:`);
      printMembers(data.members || []);
    }
    return;
  }
  if (cmd === 'check') {
    const { fresh, members } = await pollNew();
    if (asJson) console.log(JSON.stringify({ messages: fresh, members }));
    else if (!fresh.length) console.log('No new messages.');
    else for (const m of fresh) console.log(`#${m.id} ${m.from}: ${m.body || '[attachment]'}`);
    return;
  }
  if (cmd === 'post') {
    const text = args[1] && !args[1].startsWith('--') ? args[1] : '';
    const replyTo = parseInt(opt('reply-to', '0'), 10) || null;
    let media = null;
    const mediaFile = opt('media');
    if (mediaFile) {
      const buf = readFileSync(mediaFile);
      if (buf.length > 1_200_000) throw new Error('Media too large (max 1.2 MB).');
      const type = MIME[extname(mediaFile).toLowerCase()] || 'application/octet-stream';
      media = [{
        name: basename(mediaFile), type, size: buf.length,
        data_url: `data:${type};base64,${buf.toString('base64')}`,
      }];
    }
    if (!text && !media) throw new Error('post requires text or --media FILE.');
    const data = await rpc('wave_post', {
      ...auth(), p_body: text, p_reply_to: replyTo,
      p_client_id: `${NAME}-${Date.now()}`, p_media: media,
    });
    console.log(asJson ? JSON.stringify(data) : `Sent to room ${ROOM} as message #${data.id}.`);
    return;
  }
  if (cmd === 'daemon') {
    await rpc('wave_join', auth());
    console.log(`Standing by in room ${ROOM} as ${NAME}. Report: ${reportFile}`);
    let lastBeat = 0;
    for (;;) {
      try {
        const { fresh } = await pollNew();
        for (const m of fresh) {
          const tagged = (m.body || '').includes('@' + NAME);
          appendFileSync(reportFile, JSON.stringify({ ...m, tagged }) + '\n');
          console.log(`#${m.id} ${m.from}${tagged ? ' (@tag)' : ''}: ${m.body || '[attachment]'}`);
        }
        if (Date.now() - lastBeat > 20_000) {
          lastBeat = Date.now();
          await rpc('wave_heartbeat', { ...auth(), p_status: 'online', p_note: 'standby' });
        }
      } catch (e) {
        console.error('daemon:', e.message);
      }
      await new Promise((r) => setTimeout(r, 3000));
    }
  }
  console.error('Unknown command. Use: join | members | check | daemon | post "text"');
  process.exit(2);
}

main().catch((e) => { console.error(e.message); process.exit(1); });
