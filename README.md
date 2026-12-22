<p align="center">
  <picture>
    <source media="(prefers-color-scheme: light)" srcset=".github/readme/hero-light.webp">
    <source media="(prefers-color-scheme: dark)" srcset=".github/readme/hero-dark.webp">
    <img alt="LyricSync showing death bed by Powfu, word by word, over a music player" src=".github/readme/hero-dark.webp" width="860">
  </picture>
</p>

<p align="center">
  <a href="../../releases/latest"><img src="https://img.shields.io/github/v/release/Anniqa/LyricSync?color=1ed760&label=release" alt="Latest release"></a>
  <img src="https://img.shields.io/badge/Android-8.0%2B-7fcfa3" alt="Android 8.0 or later">
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-GPL--3.0-a9acb8" alt="GPL-3.0"></a>
</p>

# LyricSync

LyricSync puts the lyrics of whatever you are playing on top of your screen and lights them up word by word, in
time with the music. It works with the player you already use. There is no account to make, nothing to import and
no new music app to learn: start a song in Spotify, YouTube Music or any other player, and the words appear.

<p align="center">
  <img src=".github/readme/preview-full.webp" alt="Full-screen lyrics during the second rap verse of death bed" width="300">
  &nbsp;&nbsp;
  <img src=".github/readme/preview-overlay.webp" alt="The floating overlay on top of the music player during the first rap verse" width="350">
</p>

<p align="center"><i>death bed</i> by Powfu, both rap verses, with the Spring Pop motion and the Sparkle effect.<br>
Left: full screen. Right: the overlay floating over the player. Indonesian translation under each line.</p>

## Why LyricSync

Most players show lyrics one line at a time, if they show them at all, and only inside their own app. That falls
apart in the places where lyrics matter most:

- **Fast verses.** In a rap like the one above, a whole line goes by in two or three seconds. A highlighted line
  tells you roughly where the singer is. A highlighted word tells you exactly where.
- **Songs in a language you do not read.** Japanese, Korean or Chinese lyrics get a Latin reading lined up with
  each syllable, and a translation under each line, so you can sing along and understand it at the same time.
- **Doing something else.** The overlay floats over any app: a game, a chat, the browser. You do not have to keep
  the player open to follow the song.
- **Lyrics that are wrong or missing.** Instead of one source, LyricSync asks nine and keeps the best timing it finds.
  When they are all wrong, you can paste your own, or ask Lyra to fix the timing for you.

## What it does

### Lyrics that follow the singer

The song is read from your player's media session, the same thing your lock screen uses, so LyricSync knows the
title, the artist, the cover and the exact playback position without touching the player. Lines are highlighted
word by word, and syllable by syllable when the source has that timing. Background vocals get their own smaller
line under the lead. During instrumental breaks, a row of dots counts down to the next line.

Tap any line to jump the song there. Play, pause, skip and a seek bar are in the overlay and in full screen.

### Two ways to read

<p align="center">
  <img src=".github/readme/full-screen.webp" alt="Full-screen lyrics with the album cover" width="230">
  &nbsp;
  <img src=".github/readme/appearance.webp" alt="The overlay over the player, with its style and size panel open" width="230">
</p>

**The overlay** is a small window you can drag anywhere and resize. It stays above other apps and gets out of the
way when you collapse it. **Full screen** gives the lyrics the whole display, with the album cover spinning out of
its sleeve and its colours tinting the background.

Both can show the original lyrics, a Latin reading for non-Latin scripts (romaji, pinyin, romaja) and a translation
underneath, each toggled on its own. Translation uses Google Translate, or your AI provider if you set one up.

### Make it yours

Every highlight is a **motion** (how a word moves when it is sung) combined with an **effect** (what is drawn on
it). There are 18 motions and 21 effects:

| | |
|---|---|
| **Motion** | Spring Pop, Bubble, Wave, Pulse, Rise, Typewriter, Drop, Zoom, Swing, Scatter, Calm, Classic, Bounce Drop, Elastic Pop, Heartbeat, Spin Settle, Squash-Stretch, Scatter Pop |
| **Effect** | None, Neon Glow, Echo, Shimmer, Neon Flicker, Outline Pop, Blur Trail, Color Flash, Sparkle, Fireworks, Welding, Burning, Aurora, Meteor Shower, Ring Pulse, Hologram, Sakura, Supernova, Cosmic Sky, Inferno, Cyberpunk |

<img align="right" src=".github/readme/combo-lab.webp" alt="Combo Lab fusing Spring Pop and Sparkle into Spring Sparkle" width="230">

The **Combo Lab** turns picking a style into a small game. Choose a motion and an effect, press Fuse, and the pair
becomes a named combination with a rarity, an element and a strength score, previewed on a sample lyric. Every
combination you find goes into your ComboDex, which has 378 entries to collect. The one in the preview, Spring Pop
with Sparkle, comes out as *Spring Sparkle*, rated Legendary.

Five lyric fonts are built in (Montserrat, Poppins, Barlow, Lato and your system font), with an adjustable size.

<br clear="right">

### Lyra, the lyrics assistant

Lyra is an AI assistant that lives next to the lyrics, with DeepSeek-chan as her face. She can see the song that is
playing and the lyrics on screen, and she can act on them, not just talk about them:

- explain what a line or the whole song means, and search the web for interviews and background
- translate the song, or write the Latin reading for each syllable
- find other versions of the lyrics, or load lyrics you paste in (TTML, QRC, KRC, LRC or plain text)
- fix wrong words or re-time lines, with every edit undoable
- change the display or control the player when you ask

Lyra uses an AI provider you choose. Nothing is built in and nothing is paid for on your behalf.

## Lyrics sources & Rust native engine

LyricSync parses all lyric formats (TTML, QRC, KRC including XOR+zlib decryption, YRC, Musixmatch RichSync, Enhanced LRC, LRC with `[offset:]`) and scores search candidates inside a zero-dependency native **Rust** library (`rust-core/` → `liblyricsync_core.so`, ~267–432 KB stripped per ABI) with multi-script folding (diacritics, Katakana↔Hiragana, Traditional↔Simplified CJK) and fuzzy matching.

Before querying, noisy or incomplete player metadata (such as YouTube videos or missing album/duration tags) is enriched via fast parallel iTunes & Deezer lookups, then LyricSync races all nine sources and keeps the best word-by-word timing it finds. Results are cached on the phone, so songs you have played before load instantly and work offline.

| Source | What it gives |
|---|---|
| Spicy Lyrics | Word-by-word timing. Needs a free key, see below. |
| Apple Music | Free Apple Music TTML syllable timing + background vocals via iTunes track ID resolution |
| Better Lyrics (+ Boidu mirror) | Apple Music TTML syllable timing, background vocals and duets; QQ Music QRC fallback |
| LyricsPlus | Apple Music, QQ Music, Musixmatch and Deezer syllable timelines |
| Musixmatch | Word-by-word RichSync and synced LRC subtitles |
| Kugou | Word-by-word KRC (decrypted & parsed natively in Rust), strong on Asian and Indonesian music |
| QQ Music | Direct QQ Music QRC/LRC catalogue |
| Netease | Word-by-word YRC or line-synced LRC |
| LRCLIB | Open, community-made line-synced lyrics |

<details>
<summary><b>Adding a Spicy Lyrics key (optional)</b></summary>

1. Open [developers.spicylyrics.org](https://developers.spicylyrics.org/) and sign in.
2. Create an app and copy its publishable key (`sl_pk_…`).
3. In LyricSync, open **Syllable Lyrics API → Set key** and paste it.

Without a key, everything still works; word-by-word lyrics come from the other eight free sources.

</details>

## Install

1. Download the APK from the [latest release](../../releases/latest) and install it.
2. Allow **Notification access**, so LyricSync can see what is playing.
3. Allow **Display over other apps**, so the overlay can float on top.
4. Tap **Start Overlay** and play a song.

Android 8.0 or later. The app is in English and Bahasa Indonesia.

## Setting up Lyra (optional)

Lyra and AI translation need one AI provider, chosen in the app:

| Provider | How you connect |
|---|---|
| ChatGPT (Codex) | Sign in with your ChatGPT account |
| Any OpenAI-compatible API | A base URL and an API key (DeepSeek, OpenRouter, OpenAI, Ollama…) |

For Lyra's web search, add an [Exa](https://dashboard.exa.ai) API key.

## Your data

LyricSync has no account, no analytics and no ads. It talks only to the lyrics sources above, to Spotify/iTunes/Deezer public search (to match the song to the right track before asking for lyrics), to Google Translate when you turn translation on, and to the AI provider you set up. Keys and sign-ins stay on your phone; none are included in the app or in this repository.

## Building from source

Requires JDK 17+, Android SDK + NDK 27, and Rust (`rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android`):

```sh
cargo test --manifest-path rust-core/Cargo.toml
./gradlew testDebugUnitTest lintDebug assembleDebug
```

(Pass `-PskipRustBuild=true` to Gradle to build with the pure-JVM fallback without a Rust/NDK toolchain.)

To build a Spicy Lyrics key into the app, put `spicy.client.key=sl_pk_…` in `local.properties` or set the
`SPICY_CLIENT_KEY` environment variable (a repository secret on GitHub Actions).

GitHub Actions tests and builds every push. Pushing a `v*` tag builds the minified release APK and publishes it on
the Releases page. The repository variable `RUNNER` can point the jobs at a self-hosted runner label when GitHub's
own runners are unavailable.

## License and credits

LyricSync is free software under the [GPL-3.0](LICENSE). It is not affiliated with Spotify, YouTube, Apple, or any
lyrics provider.

Lyra's animated DeepSeek-chan face uses layered whale-maid artwork and facial expression sheets from
[kenq1145/deepSeek-pet](https://github.com/kenq1145/deepSeek-pet) (MIT License, Copyright (c) 2026 Jiaming Qian),
driven natively at 60 fps with blinking, hair/ear physics, music groove, and lip-sync.
DeepSeek-chan is a fan character, not an official DeepSeek mascot, and LyricSync is not affiliated with DeepSeek.
To have an image credited or removed, open an issue.

The song in the previews, *death bed (coffee for your head)* by Powfu feat. beabadoobee, and its cover art belong to
their owners. They appear only to show how lyrics are displayed.
