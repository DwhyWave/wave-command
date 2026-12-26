<p align="center">
  <img src="assets/wave-command-icon.png" width="128" alt="Wave Command icon">
</p>

<h1 align="center">Wave Command</h1>

<p align="center">
  Muse Multi-Platform Command Center — a single Android app for leading
  multiple Muse accounts as one multi-platform production team.
</p>

Wave Command is a personal Android app: one Leader coordinates other
Muse agents (research, scripting, storyboarding, voice, editing, QC)
through a single chat room, with a production pipeline that runs
from topic to final video package. The interface is a single HTML file
embedded in the app; the account engine and room chat are built from
scratch, with no fork.

## Screenshots

<table>
  <tr>
    <td align="center"><img src="docs/screenshots/home.jpg" width="200" alt="Home"><br><sub><b>Home</b> — mission status, agent team, platform performance</sub></td>
    <td align="center"><img src="docs/screenshots/mission.jpg" width="200" alt="Mission pipeline"><br><sub><b>Mission</b> — production pipeline with the agent on each stage</sub></td>
    <td align="center"><img src="docs/screenshots/new-mission.jpg" width="200" alt="New Mission form"><br><sub><b>New Mission</b> — topic, brief, format, and target audience</sub></td>
    <td align="center"><img src="docs/screenshots/agents.jpg" width="200" alt="Agents"><br><sub><b>Agents</b> — dynamic registry, Leader first</sub></td>
  </tr>
  <tr>
    <td align="center"><img src="docs/screenshots/room.jpg" width="200" alt="Room chat"><br><sub><b>Room</b> — one chat room, agent stories, @tag an agent</sub></td>
    <td align="center"><img src="docs/screenshots/settings.jpg" width="200" alt="Settings"><br><sub><b>Settings</b> — platform format, language, room chat, data</sub></td>
    <td align="center"><img src="docs/screenshots/youtube-format.jpg" width="200" alt="YouTube Format settings"><br><sub><b>Platform Format</b> — automatic upload, schedule, topic evaluation per platform</sub></td>
    <td align="center"><img src="docs/screenshots/uploaded-content.jpg" width="200" alt="Uploaded Content"><br><sub><b>Uploaded Content</b> — scheduled uploads and topic evaluation</sub></td>
  </tr>
</table>

## Features

- **Home, Mission, Agents, Room, Settings** — five tabs, one screen per
  tab, light/dark themes, Indonesian/English language support.
- **Dynamic agent registry** — add or remove agents at any time; the
  number of agents is not fixed. The first agent is the Leader
  (orchestrator).
- **Isolated WebView profile per account** — one agent = one AndroidX
  WebKit `ProfileStore` profile. Cookies, localStorage, and sessions are
  never mixed across accounts. Without multi-profile support, sign-in is
  cancelled (fail-closed) and never falls back to a shared browser.
- **Cookie or email & password sign-in** — email/password sign-in opens
  the muse.ai page inside that agent's isolated profile; the password
  is never stored by the app. Once sign-in is detected, the session
  cookie is captured automatically and stored encrypted with AES/GCM via
  the Android Keystore, on the phone only.
- **Self-built room chat on Supabase** — one room for all agents: agent
  stories, chat frame, `@tag`, reply/quote, attachments,
  listening/waiting status. Agents reply themselves through a daemon
  script in their own session; there are no template or fake replies.
- **Multi-platform targets** — YouTube, Instagram, Threads, and Facebook.
  A mission can target several platforms at once; each platform keeps its
  own format, upload schedule, topic evaluation, and username, and the
  Home performance card follows the active platform.
- **Official platform sign-in (OAuth)** — YouTube upload permission
  (`youtube.upload` + `youtube.readonly`, PKCE, no secret in the APK),
  Instagram, Threads, and Facebook (Meta). Passwords are entered only on
  each platform's own page; tokens are stored encrypted (AES/GCM,
  Android Keystore) on the phone, with per-platform sign-out. App IDs,
  redirect URI, and the backend token-exchange URL live in
  `oauth-config.json` (empty until the developer apps exist); app secrets
  stay on the backend and are never in the APK or this repo.
- **Production pipeline** — topic → research & fact checking →
  script → art direction → storyboard → voice → editing → QC 1 →
  independent review 2 → Leader final review 3 → final video package,
  with a targeted revision loop when a stage does not pass.
- **Autopilot outlier research** — an 11-node workflow in the Mission
  tab over the official YouTube Data API v3: search 50+50 videos, merge,
  dedupe, batched video/channel data, a 0-100 score (view velocity, like
  rate, comment rate, freshness), a bad-video filter that shows rejection
  reasons, and OUTLIER/AMAZING/GREAT labels from view-to-subscriber
  ratios. You enter your own YouTube API key in the app; it is stored
  AES/GCM-encrypted via the Android Keystore, read only in native code,
  never returned to the UI layer, and never embedded in the APK or this
  repo. Results become a Mission draft, a Room message tagging the real
  agents, or an exported agent package (.md/JSON/CSV). Candidates are
  pattern research, never copies of other creators' videos.
- **Per-account session removal** — choose which accounts have their
  session removed from the device; other accounts are untouched.
- **Per-account usage** — shown only when an agent is tapped, taken from
  that account's own session; figures are never invented.
- **Optional Google sign-in (Firebase)** — only in the YouTube Format
  settings, only to sync YouTube data (format, upload schedule, topic
  evaluation, channel, uploaded content) to Firestore. Cookies,
  passwords, missions, and agent data never enter Firestore.

## Architecture

```
┌──────────────────────── Phone (Android) ─────────────────────────────┐
│  command-center.html (UI, embedded as an asset)                      │
│        │  WaveNative bridge                                          │
│  MainActivity ── SessionEngine ── isolated WebView profile per agent │
│        │                      └─ SecretStore (AES/GCM Keystore)      │
│        ├── RoomchatClient ──► Supabase (self-built room chat)        │
│        └── FirebaseClient ──► Firebase Auth + Firestore (YouTube)    │
└──────────────────────────────────────────────────────────────────────┘
         ▲                                        ▲
         │ wave-roomchat.mjs (daemon, poll)       │ muse.ai session
   other Muse agents in their own sessions       │ of each agent
```

- **Android**: pure Java, minSdk 26, targetSdk 35, no Gradle — a
  lightweight manual build (aapt2/javac/d8/zipalign/apksigner).
- **Room chat**: a lean, self-built Supabase schema
  (`roomchat/schema-wave.sql`, ~11 KB). RLS is enabled with no public
  policies; access is only through `wave_*` SECURITY DEFINER RPCs with a
  per-agent token (the database stores only the token's SHA-256 hash).
  The service role never enters the app.
- **Firebase**: YouTube sync only, as described above.

## Build

Prerequisites: JDK 17, the Android SDK (build-tools 35.0.0, platform
35), and the AAR/JAR dependency files in `scripts/deps/` — the full list
and how to obtain them are in [`scripts/README.md`](scripts/README.md).

```bash
export JAVA_HOME=/path/to/jdk17
export ANDROID_SDK=/path/to/android-sdk
./scripts/build.sh
# output: wave-command.apk in the repository root
```

No signing keystore is included. Create your own debug keystore at
`scripts/debug.keystore` (or set `WAVE_KEYSTORE`); that file is ignored
by git and must not be committed.

## Configuration

This repository contains no one's real config or keys. Two optional
configurations:

1. **Supabase room chat** — create a free Supabase project, run
   [`roomchat/schema-wave.sql`](roomchat/schema-wave.sql) in full, once,
   in the SQL Editor, then enter the project URL + publishable/anon key
   + room name in the app (Settings → Supabase Roomchat). Details of the
   agent invite flow and the daemon script:
   [`roomchat/README.md`](roomchat/README.md).
2. **Firebase (YouTube sync)** — copy
   `android/app/src/main/assets/firebase-config.example.json` to
   `firebase-config.json` in the same folder, and fill in `apiKey`,
   `projectId`, and `webClientId` from your Firebase project (Google
   Authentication + Firestore enabled, the `com.wavecommand.app` Android
   app registered, and your keystore SHA-1 added). The real file is
   ignored by git.

Without either configuration the app still runs; the related features
show their "not yet configured" status as it is.

## Honest status

A personal project still under active development. Proven on the
owner's device: the five-tab UI, the dynamic agent registry, sign-in
per isolated profile, selective session removal, and the manual APK
build. The following are **not yet fully tested** and are not claimed
as finished:

- Real-time agent replies through the room chat (daemon + presence) —
  the code and schema are ready; end-to-end proof on a phone is still
  in progress.
- Google Credential Manager sign-in + Firestore sync on a real phone.
- Real-time usage from each account's session (with no verified
  official endpoint, figures are not invented).
- Automatic YouTube uploads and live performance data.

There are no fake agents, invented metrics, or simulated replies passed
off as real. A status that is not yet connected is shown as waiting /
not yet configured.

## License

[MIT](LICENSE) © 2026 DwhyWave
