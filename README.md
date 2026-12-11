# VoiceChatMedia for Paper/Purpur

_Formerly SimpleVoiceChatMusic, a **port** of the [Simple Voice Chat Music](https://modrinth.com/mod/simple-voice-chat-music) fabric mod._

A cinema for your server: build a screen out of maps, and watch YouTube videos and Twitch streams on it together, with the sound coming from the screen through [Simple Voice Chat](https://modrinth.com/plugin/simple-voice-chat). And separately, music: stream youtube, spotify, soundcloud, bandcamp, vimeo, twitch, mp3, flac, wav, m3u, and more into voice chat groups.
Powered by the lightweight [lavaplayer](https://github.com/lavalink-devs/lavaplayer) library.

## Requirements

- Paper (or Purpur) 26.3 or newer
- Java 25 or newer
- [Simple Voice Chat](https://modrinth.com/plugin/simple-voice-chat) installed on the server
That's all. On first start the plugin downloads [yt-dlp](https://github.com/yt-dlp/yt-dlp), [ffmpeg](https://ffmpeg.org) and [Deno](https://deno.com) (YouTube's JavaScript runtime) into `plugins/VoiceChatMedia/bin/`, checks each download's SHA-256, and updates yt-dlp once a day at startup. The server starts right away; the first song waits until the download is done.

### Optional: your own installs

Set `auto-install: false`, or change `ytdlp.path` / `ytdlp.ffmpeg-path` (a changed path always wins), to use programs you installed yourself. You need this when:

- the server runs on Alpine (musl): there's no Deno download for it, so `apk add deno` (yt-dlp and ffmpeg downloads work there)
- the host doesn't allow programs in the plugin folder to run (`noexec`); the log says so

Without yt-dlp the plugin still starts, logs a warning, and uses LavaPlayer for YouTube and SoundCloud.

## Cinema

The cinema is separate from `/music`: a screen has its own player, and its sound comes from the screen itself through Simple Voice Chat, so everyone nearby hears it, quieter further away. No group to join. Players use `/video` (also `/cinema`, `/movie`, or the old `/screen`); admins build screens with `/vcm screen`.

**Admins build screens** (`voicechatmedia.screen`, op by default): build a wall of solid blocks, run `/vcm screen select`, **left-click** one corner block of the wall and **right-click** the opposite corner (both on the side people will watch from), then `/vcm screen create <name>`. Each block becomes one map. Any size or shape works: the picture always fills the largest 16:9 area of the wall, with black bars around it. A 16:9-ish wall such as 8×5 or 16×9 wastes the least. Run `/vcm screen select` again to stop selecting without creating.

- `/vcm screen list` shows the screens and what's on, `/vcm screen remove <name>` removes one (run it near the screen)
- `/vcm screen test <name>` shows a colour test pattern in the 16:9 area, so you can see where the picture will be

**Players use them** (`voicechatmedia.screen.play`, everyone by default): **right-click the screen** (or type `/video` near it) for its controls: a box for a YouTube or Twitch link (or a YouTube search) with **play**, a time box (`1:23`, `1:02:30`, `+30`, `-10`) with **go**, and **⏪ 10s**, **10s ⏩**, pause/resume and stop. The same as commands, on the nearest screen: `/video play <link or search>`, `/video pause`, `/video resume`, `/video seek <time>`, `/video stop`. Everyone near the screen sees a short line when someone plays, pauses, jumps or stops.

Sound and picture are both streamed straight from YouTube or Twitch, nothing saved to disk. Twitch works for live channels, past broadcasts and clips; it can't skip around, and pausing a live stream for long may end it. When a video starts or you jump to a time, the sound waits until the picture is ready, then both go together: a few seconds for a new video, about a second for a jump. If the picture can't load within 30 s, the sound plays without it. One video per screen; playing another replaces it.

Streams are fetched fresh for every play, so replays cost bandwidth again, and their links only work from the server's own IP.

Players within `video.view-distance` blocks get the video at up to `video.fps` (20) and hear it. Players further away see the server's own slow map updates (about 2 a second). If the picture is ahead of or behind the sound, set `video.av-offset-ms` once.

Bandwidth: the picture reaches players as map packets, one per changed map per frame, to every player in range. Compressed, a map is about 3.5 KB in a busy video, so a 7×4 screen at 20 fps wants about 14 Mbit/s per player. That's more than many home connections take steadily, and their ping climbs as packets queue up. So each player gets at most `video.max-mbps-per-player` (8 by default): past that, their picture updates less often (about 10 full frames a second on a 7×4 screen at 8 Mbit/s) instead of their ping going up. Lower it if players still lag while watching; raise it if everyone has fast internet. `video.pixel-size: 2` (the default) draws each video pixel as a 2×2 block, which halves the data per frame and looks nearly the same from a few blocks away; `video.dither: none` saves another third but shows colour bands. Measured on an 8×6 screen: about 115 KB per busy frame at full detail with dither, 60 KB at pixel-size 2, 38 KB at pixel-size 2 without dither. Your server uploads that much to each viewer, so keep `video.view-distance` to the size of the hall.

## Upgrading from SimpleVoiceChatMusic

Remove the old jar. On first start `plugins/SimpleVoiceChatMusic/` is moved to `plugins/VoiceChatMedia/`, so your config, messages and cache carry over. Permissions are now `voicechatmedia.*`; the old `simplevoicechatmusic.*` nodes still grant them.

## Commands

Players need two commands, and each opens a menu on its own: `/music` for music in your voice chat group, `/video` for the nearest screen (see Cinema). Admins use `/vcm`: `/vcm reload`, `/vcm reconnect` and `/vcm screen ...`. The old `/music reload` and `/music reconnect` still work.

String args like `<song>` do not need quotes around them due to this version just joining args instead of using brigadier.

- `/music` - Opens the music panel: now playing, search, volume and every control in one screen
- `/music play <song title | URL | spotify URL>` - Searches and queues the first result. Playlist links queue up to `max-playlist-tracks` songs
- `/music search <song>` - Shows the top YouTube results as buttons; click one to queue it
- `/music playing` - Opens the music panel
- `/music queue` - Shows the whole queue
- `/music skip` - Skips the current song
- `/music pause` - Pauses the current song
- `/music resume` - Resumes the current song
- `/music stop` - Stops the current song and clears the queue
- `/music volume <0-200>` - Sets the volume (100 = normal)
- `/music kill` - use when something goes wrong and you want to restart the plugin without restarting the server
- `/music bassboost <0-200>` - adds bass boost
- `/music broadcast <song | URL>` - plays to **everyone** connected to voice chat, whether or not they're in a group. `/music broadcast skip` and `/music broadcast stop` control it. Needs `voicechatmedia.broadcast` (op by default)

Song can be a URL or just a search term. Plain text searches YouTube; `ytsearch:`, `ytmsearch:` (YouTube Music) and `scsearch:` (SoundCloud) prefixes pick the search engine.

### Source status

YouTube links and searches are **streamed**: yt-dlp only finds the links, and the plugin plays the audio straight from YouTube, so a song or film starts within seconds and nothing is saved. A playlist link queues its songs right away; each song's stream is looked up when it starts, so links in a long queue never go stale. Live streams are refused.

SoundCloud and `ytdlp.extra-domains` sites are **downloaded** into `cache/` with yt-dlp and played from disk (SoundCloud only serves AAC streams that LavaPlayer can't stream). Playlist links (SoundCloud `/sets/`) work too. Downloads are cached and reused, so replaying is instant; incomplete downloads are deleted automatically, and the oldest are removed once the cache passes `ytdlp.max-cache-mb` (checked at startup and after every download).

| Source | Status (2026-12-10, lavaplayer 2.2.7) |
|---|---|
| YouTube via yt-dlp, streamed (`ytmsearch:` searches normal YouTube) | ❓ new in 4.0, untested (3.2.0 downloads passed 10/10 YouTube URLs). Hosted servers may still need `ytdlp.cookies-file` |
| SoundCloud via yt-dlp, downloaded | ✅ tested: a SoundCloud track and `scsearch:` |
| YouTube without yt-dlp | ⚠️ unreliable; hosted servers usually need `youtube.oauth` |
| SoundCloud without yt-dlp | ❌ broken upstream: AAC streams lavaplayer can't decode ([lavaplayer#204](https://github.com/lavalink-devs/lavaplayer/issues/204)) |
| Bandcamp | ✅ works |
| Direct audio links (mp3, flac, ogg, m3u, internet radio) | ✅ works |
| Spotify track links | ✅ when credentials are set (plays the YouTube match, through yt-dlp if available) |
| Vimeo | ❌ broken upstream ([lavaplayer#169](https://github.com/lavalink-devs/lavaplayer/issues/169)). Adding `vimeo.com` to `ytdlp.extra-domains` may work (untested) |
| NicoNico | ❌ broken upstream |
| Twitch | ❓ live channels only; untested (needs a channel that's live at test time) |

### Testing sources without Minecraft

`SourceCheck` uses the plugin's exact lavaplayer setup and pulls the same Opus frames the plugin sends to voice chat:

```sh
# check every source (exit code 1 if any fail)
mvn -q test-compile exec:java -Dexec.classpathScope=test -Dexec.mainClass=dev.klash.simpleVoiceChatMusic.SourceCheck
# check your own queries, separated by |
mvn -q test-compile exec:java -Dexec.classpathScope=test -Dexec.mainClass=dev.klash.simpleVoiceChatMusic.SourceCheck "-Dexec.args=https://www.twitch.tv/somechannel|scsearch:lofi"
# test the yt-dlp path (download, then play the cached file); also runs offline self-checks
mvn -q test-compile exec:java -Dexec.classpathScope=test -Dexec.mainClass=dev.klash.simpleVoiceChatMusic.SourceCheck "-Dexec.args=--ytdlp https://soundcloud.com/forss/flickermood|ytsearch:daft punk get lucky"
# hear it through your speakers for 20 s
mvn -q test-compile exec:java -Dexec.classpathScope=test -Dexec.mainClass=dev.klash.simpleVoiceChatMusic.SourceCheck "-Dexec.args=--listen never gonna give you up"
# download yt-dlp, ffmpeg and deno like auto-install does (to a temp dir) and check each runs
mvn -q test-compile exec:java -Dexec.classpathScope=test -Dexec.mainClass=dev.klash.simpleVoiceChatMusic.SourceCheck "-Dexec.args=--install"
```

Set `YTDLP_PATH` / `FFMPEG_PATH` if those programs are not on `PATH`, and `YT_OAUTH_REFRESH_TOKEN` to test with YouTube sign-in.

### Spotify
Spotify "Integration" does work with this, it uses the Spotify API to get the title and artist and searches it on YouTube. Server owners must create an app at https://developer.spotify.com/dashboard and put its client id and secret in `plugins/VoiceChatMedia/config.yml`. You can paste only spotify URLs that look like `https://open.spotify.com/track/...` It does not need a "forced search". It can be pasted in normally like: `/music play https://open.spotify.com/track/19fKJrO9XdOf6Xla2QHecO?si=1f494f7a8d664d62`

## Configuration

`plugins/VoiceChatMedia/config.yml` is created on first start:

- `spotify.client-id` / `spotify.client-secret` - needed for Spotify links
- `music-group.enabled` (true), `music-group.name` (`Music`), `music-group.password` (blank) - a voice chat group that always exists, like a Discord music channel. Players can still play in their own groups
- `now-playing-bossbar` (true) - show the playing song and its progress in a boss bar to everyone listening
- `max-queue-size` (100) - most songs waiting in one group's queue
- `max-playlist-tracks` (50) - most tracks queued from one playlist link
- `youtube.oauth` / `youtube.oauth-refresh-token` - optional YouTube sign-in for videos that need login (see comments in the file; use a throwaway Google account)
- `allow-direct-urls` (true) - allow direct http(s) audio links. Set to `false` on public servers so players can't make the server fetch arbitrary or internal URLs
- `auto-install` (true) - download yt-dlp, ffmpeg and Deno into `bin/` (see Requirements)
- `ytdlp.enabled` (true), `ytdlp.path` (`yt-dlp`), `ytdlp.ffmpeg-path` (`ffmpeg`)
- `ytdlp.cache-dir` (`cache`), `ytdlp.max-cache-mb` (2048) - where downloads go; oldest are deleted first
- `ytdlp.timeout-seconds` (600), `ytdlp.convert-to-mp3` (false), `ytdlp.cookies-file`, `ytdlp.extra-args`
- `ytdlp.extra-domains` - more sites to send to yt-dlp. Only list sites you trust: this also enables yt-dlp's generic downloader

- `video.fps` (20), `video.max-mbps-per-player` (8), `video.pixel-size` (2), `video.max-maps` (48), `video.view-distance` (48), `video.max-height` (480), `video.av-offset-ms` (0), `video.dither` (`bayer` or `none`) - see Cinema

Paper does not add new keys to an existing `config.yml`; the defaults above apply until you copy them in.

### The music panel

Type `/music` on its own to open the music panel, a small native dialog screen (Minecraft 1.21.6+). It shows the song playing now and the next one, has a search box with **play** and **search** buttons, and has queue, sound (volume and bass boost sliders), pause, skip and stop buttons. `/music playing` opens it too. `/music search` shows the results as buttons (hover for the full title), `/music queue` lists the queue, and `/music kill` asks for confirmation.

Every button closes its menu right away. Chat stays quiet: each event is one short line like `ᴘᴀᴜꜱᴇᴅ ʙʏ Steve`, song titles are shortened (hover for the full title, artist and length), and "finding…" shows above the hotbar. While a song plays, everyone listening sees it with a progress bar in a boss bar at the top of the screen (`now-playing-bossbar` in `config.yml`).

### Messages

Every line players see, including the dialog text and button labels, lives in `plugins/VoiceChatMedia/messages.yml`, so the server can be themed without editing code:

- `prefix` (default `♪ `) is added to every chat message, but not to menus or the hotbar.
- `small-caps` (`"true"`) turns the plugin's own words into ꜱᴍᴀʟʟ ᴄᴀᴘꜱ. Song titles and player names are left alone. Set it to `""` for no prefix.
- Every other key (`now-playing`, `queued`, `queue-empty`, `play-failed`, ...) is a [MiniMessage](https://docs.advntr.dev/minimessage/format.html) template. `<gradient>`, `<click:...>`, `<hover:...>`, `<newline>` and the rest work.
- Placeholders such as `<song>`, `<player>`, `<query>` and `<duration>` are filled in by the plugin. Their values are inserted **literally**, so a track title can't inject colours, click events or hovers.
- Delete a key to use the built-in default, or set it to `""` to hide that message.
- A broken template is logged once and shown as plain text, so a typo can't break playback.

The default templates are in the generated `messages.yml` (each with its placeholders listed above it), and can be previewed without starting a server:

```sh
mvn -q test-compile exec:java -Dexec.classpathScope=test -Dexec.mainClass=dev.klash.simpleVoiceChatMusic.SourceCheck "-Dexec.args=--messages"
# or your own config
mvn -q test-compile exec:java -Dexec.classpathScope=test -Dexec.mainClass=dev.klash.simpleVoiceChatMusic.SourceCheck "-Dexec.args=--messages-config src/main/resources/messages.yml"
```

### Admin commands

Need `voicechatmedia.admin` (op by default). Both also work from the console.

- `/vcm reload` - re-reads `config.yml` and `messages.yml`. Messages, limits, Spotify keys and the music group apply right away; the boss bar setting applies to groups that start playing afterwards, and `video.*` to the next video on each screen. YouTube sign-in, yt-dlp and `allow-direct-urls` need a server restart.
- `/vcm reconnect` - hooks into Simple Voice Chat again if it loaded after this plugin (replaces the old `/music_register_service`).

## Support
MrTronMan added spotify for personal use, so if there are any bugs with it, please open an issue!
You may open an issue on GitHub (preferred) or contact @gavingogaming on discord for support with this Paper version - there are bugs in this version nonexistant in the fabric mod.

## Bugs

This plugin was lightly tested, but heres some bugs I've found so far:
- @MrTronMan only tested Spotify, SoundCloud, and YouTube all seem to be working fine.
- Quotes are not needed around search terms, unlike the original

## Credits

The original mod was created by @ItzDerok - check out the original mod via the link at the top of this readme. I (@GavinGoGaming) have gotten permission to port the mod to Paper using SVC's bukkit api [here](https://github.com/ItzDerock/simplevoicechat-music/issues/7) and @MrTronMan has kept up the plugin with spotify fixes.
