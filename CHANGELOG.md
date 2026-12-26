# Changelog

## 1.6.0 - 2026-12-26

- Autopilot: 11-node outlier video research in the Mission tab, real
  YouTube Data API v3 data (search 50+50, merge, dedupe, batched video
  and channel data, scoring, bad-video filter with rejection reasons,
  OUTLIER/AMAZING/GREAT labels). The user's own YouTube API key is stored
  AES/GCM-encrypted via the Android Keystore, read only in native code,
  and never returned to the UI layer or embedded in the APK. Results can
  become a Mission draft, be sent to the Room with agent @tags, or be
  exported as an agent package (.md), JSON, or CSV. Run history is kept
  locally without the key.

## 1.5.4 - 2026-12-26

- Chat frame background removed, messages sit directly on the page.

## 1.5.3 - 2026-12-26

- Wave Command header only on Home, more room on Mission, Agents, Room and Settings.

## 1.5.2 - 2026-12-26

- Static splash screen, no animation, enters home.

## 1.5.1 - 2026-12-26

- Render count and caller logging for performance measurement.

## 1.5.0 - 2026-12-26

- Solid iOS-style surfaces instead of blur, animations off, for low-end performance.

## 1.4.9 - 2026-12-26

- Heavy effects removed, remaining blur capped at 5px for low-end phones.

## 1.4.8 - 2026-12-26

- Room story strip removed, heavy effects off for low-end phones, chat stays on newest.

## 1.4.7 - 2026-12-26

- Room stays focused on the newest chat, mention dock shows agent profiles to tap.

## 1.4.6 - 2026-12-26

- Soft Premium Liquid Glass: glass only on floating elements, solid cards, light shadows for low-end Android.

## 1.4.5 - 2026-12-26

- Mention dock fixed above the composer, room no longer auto-scrolls when returning from Agents.

## 1.4.4 - 2026-12-26

- Settings bottom padding so the version row is never cut off by the tab bar.

## 1.4.3 - 2026-12-26

- Settings frames merged: platform with language, export and import behind one row, danger with audit, honesty label, license and version.

## 1.4.2 - 2026-12-26

- Default numbered agent avatars, grouped settings frames for platform, export and import, and other items.

## 1.4.1 - 2026-12-26

- Design system tokens for radius and spacing, 44dp touch targets, reduced-motion support, following UI UX Pro Max guidelines.

## 1.4.0 - 2026-12-26

- UI cleanup pass: removed stacked settings label hack, consistent spacing, agent profile photos, room and settings cleaned up.

## 1.3.9 - 2026-12-26

- Settings groups get clear labels and spacing: Platform, Agents and Room, Other, About.

## 1.3.8 - 2026-12-26

- New profile photos for all eight agents including Leader, tab bar stays visible while typing, mention dock above the composer, sheet black frame removed, warning spacing fixed.

## 1.3.7 - 2026-12-26

- Cleaner settings groups with clear spacing, sheets without the black frame, roomier invite rows.

## 1.3.6 - 2026-12-26

- Smoother typing: renders pause while typing so text and scroll stay put, blur and animations pause. Leader card without a custom background follows the app theme; dark settings borders are dark.

## 1.3.5 - 2026-12-26

- Fix blank screen from an unescaped quote in the composer focus handler; all scripts syntax-checked.

## 1.3.4 - 2026-12-26

- Room chat gets more space: compact member strip, header and tab bar hide while typing, mention picker is a smooth floating dock that follows the app theme.

## 1.3.3 - 2026-12-26

- Agent rows use circular profiles and the Awake (green) / Idle (gray) segmented switch; profiles sync per agent and show in the room too.

## 1.3.2 - 2026-12-26

- App renamed to Wave. Profile sync probes are silent now, no repeated cookie-active toast freezing the UI.

## 1.3.1 - 2026-12-26

- Agent list is now landscape rows with an Awake/Idle mode switch per agent. Session probes run one at a time to stop lag and force closes.

## 1.3.0 - 2026-12-26

- Agent cards sync profile photo and account name from each agent own session; status badge no longer clips.

## 1.2.9 - 2026-12-26

- Export Cookie in each agent menu: saves that agent session cookie header to Downloads as a backup file, with a warning that the file is secret like a password.

## 1.2.8 - 2026-12-26

- Roomchat invite setup now includes the download command for the agent script, so invited agents can actually join and listen.

## 1.2.7 - 2026-12-26

- Cookie sign-in now runs profile access on the Android UI thread, fixing "cookie rejected, session not created" from the JavaScript bridge thread.

## 1.2.6 - 2026-12-26

- Cookie sign-in imports the full cookie header with a persistent Max-Age, so Android WebView no longer ignores the imported session cookie.

## 1.2.5 - 2026-12-26

- Cookie sign-in installs the pasted session value under the real hatch_sess cookie name, so a valid cookie copied from Chrome is no longer rejected as the wrong cookie.

## 1.2.4 - 2026-12-26

- Direct sign-in clears login browser data first; Add Agent offers Cookie or Direct Sign-In in its own isolated browser.

## 1.2.3 - 2026-12-26

- Direct sign-in fix: clear back button on the login browser, phone back/gesture always returns to the app, session detection reads the real hatch_sess cookie so the agent is detected after sign-in, and login browser cache/history/form data is cleared before leaving while the agent session is kept.

## 1.2.0 - 2026-12-26

- Direct sign-in per agent: sign in inside the isolated profile, session cookie captured automatically and encrypted, login browser cache/history/form cleared, agent session kept.

## 1.1.9 - 2026-12-26

- Cookie parser accepts a full URL-encoded hatch value and drops other cookie pairs such as wd, in the Leader form, per-agent cookie entry, and the 8-slot template.

## 1.1.8 - 2026-12-26

- Strict cookie validation: a short or malformed cookie is rejected with a clear notice and never signs in.
- Session proof like Muse Deck: the agent session page is checked on muse.ai; a login page means inactive, a chat composer means active. Status only rises after verification.
- Usage numbers no longer show before a verified real session; old seeded numbers removed.

## 1.1.7 - 2026-12-26

- Add all 8 agents in one form: name, preset role, and cookie per slot; empty slots are skipped with per-slot errors.
- Cookie parser accepts a raw hatch value or a hatch= header without guessing from '='.

## 1.1.1 - 2026-12-26

- Fix cookie sign-in: cookie is sent to the native session engine before the form clears it.

## 1.1.0 - 2026-12-26

- Cookie-only agent sign-in; no login screen on open; agent session bar removed.
- Realtime public YouTube data by handle; platform analytics; Guest before sign-in.
- Leader must sign in to social media and uploads after QC.

- Per-platform icons, Leader profile strip, honest per-platform sign-in sheet.
- Multi-platform targets: YouTube, Instagram, Threads, Facebook.
- Official OAuth sign-in for YouTube/Instagram/Threads/Facebook; Leader profile background removal fix.
- Own roomchat (Supabase), auto cookie capture, Google sign-in crash fix.
- Performance pass: floating-only blur, partial room renders.
