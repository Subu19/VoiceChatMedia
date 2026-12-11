# Simple Voice Chat Music Player for Paper/Purpur

_This mod is a **port** of the [Simple Voice Chat Music](https://modrinth.com/mod/simple-voice-chat-music) fabric mod!_

Enjoy music with your friends on a Paper server. This mod allows you to stream youtube, spotify, soundcloud, bandcamp, vimeo, twitch, mp3, flac, wav, m3u, and more into SimpleVoiceChat groups.
Powered by the lightweight [lavaplayer](https://github.com/lavalink-devs/lavaplayer) library.

## Requirements

- Paper (or Purpur) 26.3 or newer
- Java 25 or newer
- [Simple Voice Chat](https://modrinth.com/plugin/simple-voice-chat) installed on the server
- [yt-dlp](https://github.com/yt-dlp/yt-dlp#installation) on the server, for reliable YouTube and SoundCloud. Keep it up to date. YouTube may also need a JavaScript runtime such as [Deno](https://deno.com); see yt-dlp's install notes
- [ffmpeg](https://ffmpeg.org/download.html) for SoundCloud and other sites that only serve m4a/mp4

Without yt-dlp the plugin still starts, logs a warning, and uses LavaPlayer for YouTube and SoundCloud.

## Commands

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
- `/music broadcast <song | URL>` - plays to **everyone** connected to voice chat, whether or not they're in a group. `/music broadcast skip` and `/music broadcast stop` control it. Needs `simplevoicechatmusic.broadcast` (op by default)

Song can be a URL or just a search term. Plain text searches YouTube; `ytsearch:`, `ytmsearch:` (YouTube Music) and `scsearch:` (SoundCloud) prefixes pick the search engine.

### Source status

YouTube and SoundCloud links and searches are downloaded with yt-dlp into `cache/`, then played from disk, so playback starts after the download. Playlist links (YouTube playlists/albums, SoundCloud `/sets/`) work too. Live streams are not downloaded.

Downloads are cached and reused, so replaying a song is instant. The cache survives restarts; incomplete downloads are deleted automatically, and the oldest songs are removed once the cache passes `ytdlp.max-cache-mb` (this is checked at startup and after every download).

| Source | Status (2026-12-10, lavaplayer 2.2.7) |
|---|---|
| YouTube and SoundCloud via yt-dlp (`ytmsearch:` searches normal YouTube) | ✅ tested: 10/10 YouTube URLs, a SoundCloud track, `ytsearch:` and `scsearch:`. Hosted servers may still need `ytdlp.cookies-file` |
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
```

Set `YTDLP_PATH` / `FFMPEG_PATH` if those programs are not on `PATH`, and `YT_OAUTH_REFRESH_TOKEN` to test with YouTube sign-in.

### Spotify
Spotify "Integration" does work with this, it uses the Spotify API to get the title and artist and searches it on YouTube. Server owners must create an app at https://developer.spotify.com/dashboard and put its client id and secret in `plugins/SimpleVoiceChatMusic/config.yml`. You can paste only spotify URLs that look like `https://open.spotify.com/track/...` It does not need a "forced search". It can be pasted in normally like: `/music play https://open.spotify.com/track/19fKJrO9XdOf6Xla2QHecO?si=1f494f7a8d664d62`

## Configuration

`plugins/SimpleVoiceChatMusic/config.yml` is created on first start:

- `spotify.client-id` / `spotify.client-secret` - needed for Spotify links
- `music-group.enabled` (true), `music-group.name` (`Music`), `music-group.password` (blank) - a voice chat group that always exists, like a Discord music channel. Players can still play in their own groups
- `now-playing-bossbar` (true) - show the playing song and its progress in a boss bar to everyone listening
- `max-queue-size` (100) - most songs waiting in one group's queue
- `max-playlist-tracks` (50) - most tracks queued from one playlist link
- `youtube.oauth` / `youtube.oauth-refresh-token` - optional YouTube sign-in for videos that need login (see comments in the file; use a throwaway Google account)
- `allow-direct-urls` (true) - allow direct http(s) audio links. Set to `false` on public servers so players can't make the server fetch arbitrary or internal URLs
- `ytdlp.enabled` (true), `ytdlp.path` (`yt-dlp`), `ytdlp.ffmpeg-path` (`ffmpeg`)
- `ytdlp.cache-dir` (`cache`), `ytdlp.max-cache-mb` (2048) - where downloads go; oldest are deleted first
- `ytdlp.timeout-seconds` (600), `ytdlp.convert-to-mp3` (false), `ytdlp.cookies-file`, `ytdlp.extra-args`
- `ytdlp.extra-domains` - more sites to send to yt-dlp. Only list sites you trust: this also enables yt-dlp's generic downloader

Paper does not add new keys to an existing `config.yml`; the defaults above apply until you copy them in.

### The music panel

Type `/music` on its own to open the music panel, a small native dialog screen (Minecraft 1.21.6+). It shows the song playing now and the next one, has a search box with **play** and **search** buttons, and has queue, sound (volume and bass boost sliders), pause, skip and stop buttons. `/music playing` opens it too. `/music search` shows the results as buttons (hover for the full title), `/music queue` lists the queue, and `/music kill` asks for confirmation.

Every button closes its menu right away. Chat stays quiet: each event is one short line like `ᴘᴀᴜꜱᴇᴅ ʙʏ Steve`, song titles are shortened (hover for the full title, artist and length), and "finding…" shows above the hotbar. While a song plays, everyone listening sees it with a progress bar in a boss bar at the top of the screen (`now-playing-bossbar` in `config.yml`).

### Messages

Every line players see, including the dialog text and button labels, lives in `plugins/SimpleVoiceChatMusic/messages.yml`, so the server can be themed without editing code:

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

Need `simplevoicechatmusic.admin` (op by default). Both also work from the console.

- `/music reload` - re-reads `config.yml` and `messages.yml`. Messages, limits, Spotify keys and the music group apply right away; the boss bar setting applies to groups that start playing afterwards. YouTube sign-in, yt-dlp and `allow-direct-urls` need a server restart.
- `/music reconnect` - hooks into Simple Voice Chat again if it loaded after this plugin (replaces the old `/music_register_service`).

## Support
MrTronMan added spotify for personal use, so if there are any bugs with it, please open an issue!
You may open an issue on GitHub (preferred) or contact @gavingogaming on discord for support with this Paper version - there are bugs in this version nonexistant in the fabric mod.

## Bugs

This plugin was lightly tested, but heres some bugs I've found so far:
- @MrTronMan only tested Spotify, SoundCloud, and YouTube all seem to be working fine.
- Quotes are not needed around search terms, unlike the original

## Credits

The original mod was created by @ItzDerok - check out the original mod via the link at the top of this readme. I (@GavinGoGaming) have gotten permission to port the mod to Paper using SVC's bukkit api [here](https://github.com/ItzDerock/simplevoicechat-music/issues/7) and @MrTronMan has kept up the plugin with spotify fixes.
