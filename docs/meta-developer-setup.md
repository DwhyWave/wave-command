# Meta developer setup (Facebook, Instagram, Threads)

The app code is ready: official OAuth login per platform, tokens stored
encrypted in the Android Keystore on the phone, connected username shown,
sign-out per platform. Login opens only after the developer apps below exist
and their IDs are filled into `oauth-config.json`. App secrets never go in
the APK or this repo; they live only in the backend token-exchange endpoint
(`tokenExchangeUrl`).

## Steps for the account owner

1. Go to developers.facebook.com, sign in, register as a developer.
2. Create one Meta app (type: Business) for Facebook + Instagram.
   - Add Facebook Login; permission set: `pages_show_list`,
     `pages_read_engagement`, `pages_manage_posts`. Publishing targets a
     Facebook Page you manage, not a personal profile.
   - Add Instagram API with Instagram Login; permissions
     `instagram_business_basic`, `instagram_business_content_publish`.
     The Instagram account must be professional (Creator/Business).
3. Create the Threads use case/app; it has its own Threads App ID.
   Permissions: `threads_basic`, `threads_content_publish`. Add your own
   account as a Threads Tester to publish before App Review.
4. Register the exact HTTPS redirect URI in each app and put the same value
   in `oauth-config.json` (`redirectUri`). Add a privacy policy URL on your
   own domain.
5. Deploy the backend token-exchange endpoint holding the app secrets and
   set `tokenExchangeUrl`. The APK only receives tokens.
6. Fill `instagramAppId`, `threadsAppId`, `facebookAppId` in
   `oauth-config.json`, rebuild, then sign in from each platform sheet.

Own-account use works under Standard Access / Tester roles. Publishing for
other people's accounts needs Meta App Review and Business Verification.
