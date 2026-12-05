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

## Build

**Android Studio:** open this folder → let Gradle sync → Run ▶ (JDK 17, Android SDK 34).

**Command line:** `gradle wrapper --gradle-version 8.7` once, then `./gradlew assembleDebug`
→ `app/build/outputs/apk/debug/app-debug.apk`

**GitHub:** push this repo; the workflow in `.github/workflows/build.yml` builds the APK on every push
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
