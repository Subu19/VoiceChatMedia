![VoiceChatMedia](assets/cover.png)

# VoiceChatMedia

A cinema for Paper servers. Build a screen out of maps, then watch YouTube videos and Twitch streams on it together. The sound comes from the screen itself through [Simple Voice Chat](https://modrinth.com/plugin/simple-voice-chat).

The plugin also streams music into voice chat groups: YouTube, SoundCloud, Bandcamp, Spotify links, direct audio links and internet radio.

## Requirements

- Paper or Purpur 26.3+
- Java 25+
- [Simple Voice Chat](https://modrinth.com/plugin/simple-voice-chat) on the server

On first start, the plugin downloads [yt-dlp](https://github.com/yt-dlp/yt-dlp), [ffmpeg](https://ffmpeg.org) and [Deno](https://deno.com) into `plugins/VoiceChatMedia/bin/` and checks their hashes. yt-dlp updates itself daily. To use your own copies instead, set `auto-install: false` or set the paths under `ytdlp:` in `config.yml`. You need your own copies in two cases:

- Alpine/musl: install Deno with `apk add deno`.
- Hosts that mount the plugin folder `noexec`.

## Quick start

1. Drop the jar in `plugins/` and restart.
2. Build a wall of solid blocks. A 16:9 shape such as 8×5 or 16×9 wastes the least space.
3. Run `/vcm screen select`. **Left-click** one corner of the wall and **right-click** the opposite corner, both on the side people watch from.
4. Run `/vcm screen create <name>`.
5. Players **right-click the screen**, or type `/video` near it, then paste a link or a search.

For music, players type `/music` in a voice chat group to open the music panel.

## Commands

| Command | Who | What |
|---|---|---|
| `/video [play <link or search> \| pause \| resume \| seek <time> \| stop]` | everyone | Controls the nearest screen. On its own, opens the controls. Aliases: `/cinema`, `/movie`, `/screen` |
| `/music [play \| search \| queue \| skip \| pause \| resume \| stop \| volume \| bassboost \| kill]` | everyone | Music in your voice chat group. On its own, opens the music panel (search, queue, volume, autoplay) |
| `/music broadcast <song> \| skip \| stop` | op | Plays to everyone in voice chat |
| `/vcm screen select \| create \| remove \| list \| test` | op | Builds and manages screens |
| `/vcm reload` | op | Reloads config, messages, tool paths and screens |
| `/vcm reconnect` | op | Hooks into Simple Voice Chat again |

**Permissions:**

| Permission | Default |
|---|---|
| `voicechatmedia.music` | true |
| `voicechatmedia.screen.play` | true |
| `voicechatmedia.screen` | op |
| `voicechatmedia.broadcast` | op |
| `voicechatmedia.admin` | op |

## Configuration

`plugins/VoiceChatMedia/config.yml` explains each setting in a comment. These are the ones you're most likely to change:

| Setting | Default | What it does |
|---|---|---|
| `video.view-distance` | 48 | Players within this many blocks of a screen see it and hear it. Keep it about the size of the hall. |
| `video.max-mbps-per-player` | 20 | The most bandwidth any one player gets for video. |
| `video.max-viewers-per-screen` | 0 | Caps how many players receive a screen's video. `0` means no limit. |
| `video.pixel-size` | 2 | How many map pixels each video pixel covers. `2` halves the data and still looks fine from a few blocks away. |
| `video.fps` | 20 | Video frame rate. |
| `video.av-offset-ms` | 0 | Shifts the picture if it's ahead of or behind the sound. |
| `ytdlp.cookies-file` | (empty) | YouTube cookies, for hosted servers that YouTube blocks. Use a throwaway account. |
| `allow-direct-urls` | true | Set it to `false` on public servers, so players can't make the server fetch any URL. |
| `spotify.client-id` and `spotify.client-secret` | (empty) | Needed for Spotify links. The plugin plays the YouTube match. |

Every message is in `messages.yml`, written in [MiniMessage](https://docs.advntr.dev/minimessage/format.html). Paper doesn't add new keys to an existing config, so copy them over from the defaults after an upgrade.

To change the idle screen:

- Put your logo in the plugin folder as `idle-logo.png`.
- To use your own finished picture instead, name it `idle.png` (all screens) or `idle-<screen>.png` (one screen).
- Run `/vcm reload`.

## How it works

**Sound:**

- [LavaPlayer](https://github.com/lavalink-devs/lavaplayer) decodes the audio to Opus, and Simple Voice Chat plays it.
- Music goes to a group.
- A screen's sound goes to a locational channel at the screen, so it gets quieter with distance.
- YouTube is streamed: yt-dlp only finds the stream links. SoundCloud is downloaded to `cache/` first.

**Picture:**

- ffmpeg decodes the video, which is dithered to the map palette and sent as map packets.
- The picture follows the sound's clock, and waits for it at the start and after a seek.
- ffmpeg only ever reads from a small localhost proxy (`LocalStream`), because static ffmpeg builds can't resolve host names.

**Keeping bandwidth down:**

- A map packet only carries the rectangle that changed, so still parts of a scene cost almost nothing.
- Each player gets their own rate, learned from their connection. It grows while the connection keeps up, and is cut when packets pile up or ping rises.
- When most viewers or the server can't keep up, the screen drops to every 2nd, 3rd or 4th frame.
- Players out of range, behind the screen or looking away get nothing. The screen's frames are also hidden from players out of range.

**Limits:**

- YouTube live streams are refused, because they get the server's IP flagged as a bot.
- Twitch can't seek.
- On servers whose internals the plugin doesn't recognise, it falls back to sending whole maps through Bukkit and says so in the console.

## Building

**Downloads:** stable jars are on the Releases page. The `dev` pre-release is the latest build of the `develop` branch: newer, but untested.

**Publishing:**
- Pushing to `develop` replaces the `dev` pre-release.
- Pushing a tag such as `v4.1.0` publishes a release, and the tag sets the plugin version.

```sh
mvn clean package   # target/VoiceChatMedia-<version>.jar (the shaded jar; ignore original-*.jar)
```

`src/test` has manual checks that run without Minecraft:

```sh
# test music sources; "--ytdlp <query>" also runs the offline self-checks, "--stream <query>" tests video, "--install" the tool downloads
mvn -q test-compile exec:java -Dexec.classpathScope=test -Dexec.mainClass=io.github.subu19.voicechatmedia.SourceCheck -Dexec.args="--ytdlp <query>"
```

## Contributing

Issues and pull requests are welcome. See [CONTRIBUTING.md](CONTRIBUTING.md).

## Disclaimer

VoiceChatMedia is an independent project. It isn't an official Minecraft product, and it isn't approved by or associated with Mojang, Microsoft, Google/YouTube, Twitch, Spotify or the Simple Voice Chat project. All trademarks belong to their owners.

The plugin only plays media; it doesn't host any. What players stream, and who watches it, is up to the server running it. Server owners are responsible for:

- **Rights:** having the right to show or play the content. Showing a film or a match to a server full of people can count as a public performance.
- **Platform terms:** following the terms of service of YouTube, Twitch and the other sites. Fetching streams with yt-dlp may break those terms. A site can rate-limit or block your server's IP, and an account whose cookies you use can be suspended. Use a throwaway account.
- **Bandwidth:** video uses a lot of upload bandwidth. Check your host's limits.

The software is provided as is, without warranty of any kind. Use it at your own risk.

## Credits

Inspired by [Simple Voice Chat Music](https://github.com/ItzDerock/simplevoicechat-music) by ItzDerock, and its Paper port by GavinGoGaming and MrTronMan.
