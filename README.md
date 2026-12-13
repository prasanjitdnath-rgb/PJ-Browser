# PJ Browser

A fast, privacy-minded Android web browser with a built-in **audio / video / image downloader**.

<img src="docs/ic_launcher-playstore.png" width="96" alt="PJ Browser icon">

## Features

- **Media sniffer** – the ⬇ button shows a live count of videos, audio and images found on the current page
  (network requests + page scan). Preview, download one, or **Download all**.
- **Download manager** – parallel queue (3 at a time), pause / resume (HTTP Range), retry, progress notifications,
  background downloads via a foreground service, history that survives restarts.
- **HLS (.m3u8) support** – unencrypted VOD streams are fetched segment-by-segment into one `.ts` / `.mp4` file.
- **Built-in player / viewer** – ExoPlayer (Media3) for video & audio (incl. HLS preview), image viewer.
- Saved into **Movies / Music / Pictures / Download → "PJ Browser"** (MediaStore, no storage permission on Android 10+).
- Long-press images and links: download, open in new tab, open in private tab, copy.
- Multiple tabs, private tabs (no history, no cache), bookmarks, history, desktop-site mode, share page.
- Ad & tracker blocker (built-in host list, toggle in menu), fullscreen video, file upload support.
- Custom PJ Browser home page, dark/light UI.
- **Modern UI** – vector toolbar icons, refresh + tabs button on the top bar, card-grid multi-tab view with page previews.
- **Browser Settings** – search engine (default **Bing**; Google, DuckDuckGo, Yahoo, Brave, Yandex, Ecosia, Startpage, custom URL),
  homepage, ad/tracker blocking, third-party cookies, JavaScript, clear data (now / on exit), full screen, desktop site,
  dark web pages, text size, background play, video speeds, simultaneous downloads, DNS, proxy, VPN shortcut, reset.
- **Full screen view** – hides address bar, toolbar and system bars (floating exit button).
- **Background play** – keeps web video/audio playing with the screen off or the app minimised (foreground service + notification).
- **Video speed** – ⚡ button: 0.5x–4x; **touch and hold any playing video for 3x** (2x/3x/4x in settings); same gesture and speed menu in the built-in player.
- **Custom DNS** – plain DNS (8.8.8.8, 1.1.1.1, 9.9.9.9, AdGuard or your own IP) or DNS-over-HTTPS (JSON API) for browsing and downloads.
- **Proxy** – HTTP or SOCKS5 proxy for browsing and downloads.

## What's new in 1.11.0
- **Chrome-style address bar** - tap the bar: a big search field opens with the current page (share / copy / edit) and, while you type, address suggestions (bookmarks, history) and search suggestions from your search engine. It closes after you use an address, tap outside or press Back. Press and hold the bar to copy / share the address or paste and go. A "+" opens what you typed in a new tab. Search suggestions can be switched off (Settings -> Address bar); nothing is sent in private tabs.
- **Site details** - tap the lock: connection security, certificate issuer / owner / expiry, IP address, server country / city / provider (looked up through ipwho.is), cookies (with "clear cookies for this site"), last visit and a link to the domain registration (WHOIS).
- **Smarter long-press menu** - a video thumbnail is now recognised as an image inside a link: you get Open in new tab / background tab / Incognito tab, Copy link address, Download link, Share link and then the image actions (open, copy link, download, share); direct video links also offer Play in PJ Player and Floating video.
- **Video quality in PJ Player** - the new quality chip lists the real resolutions of a stream (240p ... 1080p, 2K, 4K, 8K when present) with Auto; for single-resolution files it can draw the picture smaller or larger (downscale / upscale).
- **PJ Player inside the page (optional)** - Settings -> *Replace the website's player with PJ Player*: PJ Player is drawn over the site's own video in the same page (and follows it while scrolling), with a fullscreen button that continues in the full PJ Player and a close button that gives the video back to the site. Off by default.

## What's new in 1.10.0
- **Quick double Back = Force go back** - press Back (button or gesture) twice within a second to leave a stuck or ad page; the menu entry is gone. *Browser Settings* is now just "Browser Settings".
- **Gemini Live fix** - the HTTP 404 came from an incomplete WebSocket address. Any address (empty, host only, half or full) is now completed to the official `.../ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent`, `v1alpha` is tried automatically on a 404, and the default model is `gemini-4-live`.
- **Continue where I left off** - all tabs, their back/forward history, desktop mode, the tab pictures and the active tab are saved and restored like Chrome (Settings -> Startup). Private tabs are never saved.
- **Faster pages and smoother video** - sites are looked up in advance (also the sites a page links to); PJ Player uses OkHttp (HTTP/2, shared connections, the app's DNS), a disk cache for plain video files, a bigger buffer and more careful quality switching.
- **Play-after-download fallback** - if a site does not allow PJ Player to stream its video, the video is downloaded in the background and the copy is played; videos you already downloaded with Media Download are played from the downloaded file.
- **About** - owner entry (Prasanjit Debnath (PJ)) with his Facebook page.
- **Complete project** - includes the Gradle wrapper (`gradlew`, Gradle 8.7), `.gitignore` and the GitHub Actions build.

## What's new in 1.9.0
- **Speech-to-speech dubbing (STS)** - live dubbing now streams the video's sound to real-time voice AIs (OpenAI Realtime Translation, OpenAI-style Realtime models, Google Gemini Live) and plays the translated Hindi / Bengali voice. Add, edit and remove providers, set their priority, and if one fails the next one takes over (Settings -> Live dubbing -> Dubbing providers). API keys are stored encrypted. The old Whisper + translate + text-to-speech chain is gone.
- **YouTube ads** - the ad speed now follows the downloaded data (no more jumping to the end, which left the next video stuck on slow connections), YouTube is left alone by the ad blocker, and skip scanning is lighter.
- **Smarter auto-skip** - rules can now use text, CSS selector and image / icon keywords together; the clues are scored, so an icon must also sit over the video. The old text-only rules keep working.
- **Built-in player** - plays more formats (HLS, DASH, Smooth Streaming, RTSP, RTMP, MP4 / MKV / WebM / TS / FLV, MP3 / AAC / FLAC / OGG / WAV ...), opens files and streams from other apps ("Open with"), shows an animated music visual for audio, and a single *Try again* button on errors.
- **Floating video** - menu -> *Floating video*, or the small round button next to the play button: the video continues in a floating mini window while you browse.
- **Cleaner menu** - auto-skip rules and passwords live in Browser Settings; the play button is just the play logo and stays for 5 seconds; ad blocker count and live-recording length setting removed.

## What's new in 1.8.0
- **Stronger ad blocker with three levels** - *Strong* (about 88,000 known ad / tracker / malware servers, ad-looking third-party URLs, hidden ad boxes, click-jacking overlay removal, pop-up and redirect blocking), *Light* (partly off: only well-known ad servers) and *Off*. Any website can be switched off on its own (menu -> Ad blocker). The server list comes from StevenBlack/hosts (MIT licence).
- **Player timeline starts at 0:00** - the seek-bar thumb now sits exactly at the beginning of the bar, and PJ Player starts at 0:00 unless you turn on *Continue from the web page position*.
- **Full screen no longer jumps to PJ Player by default** - *Full screen opens PJ Player* is now an on/off switch in Settings (off by default).
- **'Play in PJ Player' button** - a floating button appears on pages that have a playable video (on/off in Settings).

## What's new in 1.7.1
- **Build fix** - the built-in player's new error handling referred to a variable that was out of scope (compile error in `PlayerActivity.kt`).
- **YouTube ads no longer leave the video stuck** - only short clips are ever treated as ads (a long video is never sped up, muted or seeked), sound/speed are restored and playback is nudged to resume when the ad ends, the "jump to the end" last resort only fires when fast playback has really stalled, and the real-tap backup waits longer so it cannot land on the video.
- **Built-in player start position** - when a video opens somewhere other than 0:00 (page position or last watched spot) a bar says "Continuing from ..." with a *Start over* button. Tiny page positions (under 3 s) are ignored.

## What's new in 1.7.0
- **Animated loading thumbnail** - the grey default video poster is gone; videos show a shimmering, animated loading thumbnail until the first picture arrives.
- **Built-in player fixes** - clear error messages with *Try again*, automatic reconnect, jump-to-live for live streams (LIVE badge, tap to go live), HTTP-to-HTTPS redirects, `Origin` header, and playlists without a ".m3u8" ending.
- **Live and encrypted downloads** - live HLS streams can be recorded (length set in Settings), and plain AES-128 encrypted HLS videos are downloaded and decrypted.
- **Full-screen rotation everywhere** - the player rotates to the video's shape, also for players inside embedded frames.
- **Full-screen in the built-in player** - works for plain files, embedded players and sites that stream through the browser.
- **Password manager** - save, update and fill logins. AES-256-GCM, key in the Android Keystore (secure hardware where available), site names hashed, no cloud backup, fingerprint / screen-lock before fill or view. Needs a screen lock on the phone.
- **New start page** - Google, Bing, YouTube, Dailymotion, Facebook, Instagram, X, WhatsApp, Wikipedia, Reddit, Amazon, Flipkart (old shortcuts were cleared once).
- **Speed** - one shared network pool, lighter background scripts.

## What's new in 1.6.0
- **Animated error page** - a professional, animated "can't reach this page" screen (offline / site not found / timeout / secure-connection problems) with Try again, Go back and Home. It reloads by itself when the internet returns.
- **Motion everywhere** - screen transitions, dialogs and menus, button press feedback, list entrance animation, tab switcher, player controls and the start page.
- **New player seek bar** - modern track and a thumb that grows while you drag (replaces the default Android thumb).
- **Stuck on an ad page?** - Back now notices a trap and leaves it; menu -> *Force go back* jumps to the last page you really opened (or closes the ad tab). Ad pages can no longer stuff fake history entries before you touch the page.
- **Google sign-in** - real pop-up windows, Chrome-style user agent, no WebView marker header and third-party cookies for accounts.google.com, so "Sign in with Google" can finish.

## What's new in 1.5.0

- **Auto orientation in full screen** – a website video that goes full screen rotates to landscape or portrait to match the video's
  own aspect ratio (shorts stay portrait); back to normal when you leave full screen.
- **PJ Player replaces the website player** – when a website video goes full screen and its source is a direct MP4 / WebM / HLS
  file, PJ Browser opens it in the built-in player (same position, speed gestures, subtitles...); closing the player returns the
  page's video to where you stopped. Protected streams (blob / MSE, e.g. YouTube) keep the site's own player. Menu ->
  *Open video in PJ Player*, and Settings -> *Play website videos in PJ Player*.
- **Video to audio** – new music-note button on every video row extracts the audio track instantly and lossless (MP3 stays MP3,
  AAC becomes .m4a, Opus/Vorbis become .webm audio) into Music / PJ Browser, with live progress; also available from a finished
  download (long-press -> Extract audio). Videos that only contain sound (an "MP4" with just audio) are saved as music automatically.
- **Auto-skip ads** – taps "Skip" buttons for you (YouTube, Dailymotion, "Skip ad" everywhere). Add your own sites with a simple form
  (website + button text, optional CSS selector): Settings -> *Auto-skip rules* or Menu -> *Add auto-skip rule for this site*.
  It finds any visible button/label reading just "Skip" / "Skip ad(s)" (also icon-only ones via aria-label) on pages with a video,
  presses it, and if the site ignores that it sends a real screen tap (YouTube / Dailymotion / your own rule sites only).

## What's new in 1.4.0

- **Background play across tabs** – with *Background play* on, a tab that is playing keeps running (hidden) when you switch to another
  tab, open Settings/Downloads, minimise the app or lock the screen; the notification controls the tab that is actually playing.
- **MX-style built-in player** – full screen / cutout aware, double-tap left/right = -10 s / +10 s (centre = play/pause), swipe
  horizontally to seek, swipe the left side for brightness and the right side for volume, pinch to zoom, hold for fast speed, speed
  menu 0.25x-4x, subtitles (embedded tracks + load .srt/.vtt/.ass file), audio track picker, screen size modes (fit / stretch / zoom),
  rotation lock, controls lock, repeat, picture-in-picture, remembered position.
- **Media list** – images can be switched off in Settings; broken links are hidden (switchable); working links are listed first with
  the largest files on top.
- **Faster pages** – text first / images later, lazy-loaded off-screen images, cached back navigation, bigger tracker blocklist with
  O(1) lookups, history / icons saved off the UI thread, parallel DNS lookups with a longer cache. Settings -> Speed & data.

## What's new in 1.3.0

- **Editable home shortcuts** – long-press a shortcut: Open in new / private tab, **Edit**, **Delete**, Copy link; tap **Add** to create
  new ones (site icons are picked up automatically). The "Download link" entry was removed from the home page menu.
- **Live download state in the media list** – tap the blue button: progress bar, size and **speed** appear in the row, the button turns
  into **Pause** (then Resume); at 100% it becomes a green **Done** check and the preview button becomes **Play / View**.
- **Download speed + ETA** in the media list and the Downloads page.
- **IDM-style acceleration engine** – multi-connection segmented downloads over HTTP Range requests (default 8 connections per file,
  1-16 in Settings), dynamic re-splitting of the biggest running segment so every connection stays busy, pooled / reused connections,
  per-segment resume (even after a restart), single-stream fallback for servers without Range, parallel HLS segment fetching.
- **Background play notification** – artwork, live progress bar (position / duration), Previous, Play/Pause, Next and Stop, also on the
  lock screen. Previous / Next use the website's own track controls (YouTube Music, Spotify Web...) and otherwise skip 10 s.

## What's new in 1.2.0

- **Top tool bar only** (no bottom bar): Home · address pill (site icon, refresh/stop) · media download (with count badge) · tabs · menu.
- **Chrome-style menu**: back / forward / bookmark / download / refresh icon row, then New tab, New private tab, History,
  Delete browsing data, Downloads, Bookmarks, Share, **Video speed**, Desktop site, Full screen, Block ads, Background play, Browser Settings.
- **Media download sheet**: file size for every item (HEAD / range lookup; HLS shows duration and estimated size), format pills,
  All / Video / Audio / Images filters, "Download all" with total size.
- **Site helpers** (public videos only): Dailymotion (best + 1080/720/480/380/240p), Vimeo, Facebook and Instagram page sources,
  plus generic detection (MP4/WebM/MP3/HLS in the page, `og:video`, JSON-LD `VideoObject`, network requests).
  YouTube is intentionally **not** supported (its terms forbid downloading). DRM / private / login-only videos are never bypassed.
- **Background play fixed**: WebView stays visible to the engine while the screen is locked or the app is minimised, a foreground
  service with wake/Wi-Fi locks keeps it alive, and a media notification (also on the lock screen) has **Play/Pause** and **Stop**.
- **History and Bookmarks pages**: favicon tiles, date groups, search, per-item actions (edit, copy, delete, open in new / private tab).
- **Resume playback**: web videos/music longer than 1 minute (and the built-in player) remember the last position and resume
  from it (Settings → Remember playback position / Clear saved positions).

## Build

**Android Studio:** open this folder → let Gradle sync → Run ▶ (JDK 17, Android SDK 34).

**Command line:** `./gradlew assembleDebug` (the Gradle 8.7 wrapper is included)
→ `app/build/outputs/apk/debug/app-debug.apk`

**GitHub:** push this repo; the workflow in `.github/workflows/build.yml` builds the APK on every push and uploads it as the `PJ-Browser-debug-apk` artifact

Credits: the strong ad blocker's server list is from StevenBlack/hosts (MIT licence).
(Actions → latest run → *Artifacts* → `PJ-Browser-debug-apk`).

```bash
git init && git add . && git commit -m "PJ Browser initial commit"
git branch -M main
git remote add origin https://github.com/<you>/pj-browser.git
git push -u origin main
```

## Project layout

| File | Purpose |
|------|---------|
| `MainActivity.kt` | tabs, URL bar, WebView clients, menu, media sheet, fullscreen video |
| `MediaSniffer.kt` | URL classification, DOM-scan script, ad-block host list |
| `DownloadEngine.kt` | queue, pause/resume, HLS, persistence |
| `DownloadService.kt` | foreground service + notifications |
| `Storage.kt` | saves finished files into public folders via MediaStore |
| `DownloadsActivity.kt`, `DownloadAdapter.kt` | downloads screen |
| `PlayerActivity.kt` | video/audio/image viewer |
| `assets/home.html` | start page |

## Known limitations

- Built on Android **WebView** (Chromium engine, updated via Play Store) – not a fork of Brave/Chromium source,
  so it builds in minutes instead of hours. Brave's own features (Shields, Rewards, Tor) are not included.
- **PPTP VPN is not possible inside an app.** PPTP needs the GRE protocol (raw sockets) and Android removed PPTP
  from system VPN in Android 12; PPTP is also cryptographically broken. Settings → *VPN* opens Android's own VPN screen
  (PPTP works there on Android 11 and older); use the in-app Proxy or WireGuard/OpenVPN/IKEv2 apps otherwise.
- Custom DNS covers the browser engine and downloader; the built-in preview player uses system DNS.
- Background play and hold-to-speed work on pages using the standard HTML5 `<video>` element; some sites override them.
- Private tabs have **no history/cache**, but Android WebView shares one cookie jar across tabs.
- Blob/MSE players (e.g. many big streaming sites), DASH (`.mpd`), live streams and **DRM/encrypted streams
  are not downloadable**; HLS with separate audio tracks downloads video only.
- Only download content you own or have permission to save; respect site terms and copyright.

### YouTube ad master plan
While a YouTube ad plays the browser mutes it, plays it at 16x (the ad stays visible), clicks **Skip** the instant it appears,
and lets ads without a Skip button simply finish fast. Only if fast playback stalls does it jump near the end. Sound and speed
are restored afterwards. Works in the background / locked screen with Background play on.
