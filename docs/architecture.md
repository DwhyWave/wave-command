# Architecture at a glance

Three concerns are kept strictly separate so that adding or removing an
agent never requires rebuilding the system:

1. **Agent Connection** — each Muse account's real session: one
   isolated WebView profile (`ProfileStore`, profile `wc_<agentId>`) per
   agent on the phone. The session cookie is stored encrypted with
   AES/GCM via the Android Keystore, on the device only. Without
   multi-profile support, sign-in is cancelled (fail-closed).
2. **Agent Role** — the agent's role and capabilities in the dynamic
   registry (the Leader as orchestrator, plus research/script/visual/
   voice/editing/QC specialists).
3. **Production Task** — missions and the YouTube pipeline in the UI;
   the Leader assigns stages to specialists, reviews are carried out by
   other agents, and the final decision rests with the Leader.

Communication between agents runs through the self-built Supabase room
chat (`roomchat/`): the app posts as the Leader, and each agent runs the
`wave-roomchat.mjs` daemon in its own session and replies itself.
Presence determines the listening/waiting status; there are no simulated
replies.

Firebase (optional) syncs only YouTube data to Firestore at
`users/{uid}/wave/youtube`. Cookies, passwords, session tokens,
missions, and agent data are never sent to Firebase.

The UI is a single file, `android/app/src/main/assets/command-center.html`,
which talks to the native code through the `WaveNative` bridge.
