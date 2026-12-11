# Plan: video on map screens + auto-installed tools

Goal: `/music play <youtube url>` plays the audio in the voice chat group (as today) **and** the video on a wall of maps,
in sync. The jar stays a single standalone plugin: nothing to install on the VPS or in the container by hand.

Status (2026-12-11): Phases 1–3 implemented and building, **not yet run on a server**. The plugin is now
**VoiceChatMedia** 4.0.0 (package `dev.klash.voiceChatMedia`); screens use their own `/screen` command, not `/music screen`.
Goal: a cinema on the server where players watch videos together.
Differences from the plan: ScreenStore + ScreenSender became one `video/Screens.java`, and the renderer lives in `Screen`;
**video is streamed, not downloaded** (user's call): `YtDlp.videoUrl` prints the direct stream URL and ffmpeg reads it
with `-reconnect` and input seeking, so there is no `downloadVideo` and no video cache; the URL comes from the track's
`uri` (already the `webpage_url`).
Screens are made by selection (`/screen select`, left/right-click two corners, `/screen create <name>`), any size;
video always fills the largest 16:9 area of the wall with black around it (`Screen.videoBox`); pure black isn't dithered.
**YouTube audio is streamed too** (`YtDlpSourceManager`): `ytdlp:<query>` resolves titles/links with `--flat-playlist`
(no streams), and each track asks yt-dlp for its audio URL when it starts, then lavaplayer streams WebM/Opus (or M4A)
with `PersistentHttpStream`. SoundCloud and extra-domains still download. Track-stuck threshold raised to 30 s. Not done: the `--video` SourceCheck (ffmpeg decode), Phase 2's `sendMap` benchmark, Phase 4.
ffmpeg: the bytedeco jar failed in a real Linux container (its libavdevice needs X11/ALSA/PulseAudio libraries), so
the installer uses ffmpeg-static's pinned `b6.1.1` gzipped builds (fully static on Linux, ffmpeg 7.0.2 + ffprobe).
Static glibc crashes on DNS lookups, so ffmpeg only ever reads `http://127.0.0.1` from `video/LocalStream`, which
fetches the stream with Java's HTTP client (Range passed through, so seeking works).
Tested 2026-12-11 in a Linux container (`SourceCheck --stream never gonna give you up`, virtual 4×3 screen): PASS,
audio 939 Opus frames, video 18.9 fps, 0 invalid map bytes, frames look right. First sound took ~21 s with a cold
yt-dlp/Deno cache (YouTube JS challenge); 7.8 s without Deno; likely the slow test Mac, recheck on the VPS.
**Cinema split from music (user's call, 2026-12-11):** the original goal above (video follows `/music` in a bound group)
is replaced. `/music` knows nothing about screens. Each screen has its own `ScreenPlayer` (own LavaPlayer player, no
queue) whose sound goes to a Simple Voice Chat *locational* channel at the screen (distance = `video.view-distance`),
so everyone nearby hears it, no group or binding. Players right-click a screen (or `/screen` near it) for a dialog:
link/search + play, time box + go, ±10 s, pause/resume, stop; also `/screen play|pause|resume|seek|stop`. `/screen` aliases:
`/video`, `/cinema`, `/movie`. Admin (`voicechatmedia.screen`, op): select/create/remove/list/test; players
(`voicechatmedia.screen.play`, default true): the rest. Map packets go to every player in range.
Sync: at the start and after a seek the sound is held until the first frame is shown. A seek keeps the VideoSession
(same stream link) and only restarts ffmpeg. The video follows ScreenPlayer's own clock (timecode of the last sent
frame, set to the target on seek) because LavaPlayer's position is stale right after a seek. Container test: seek to
1:30 → picture back in 0.8 s, sound at 1:31 a second after resuming, 19.1 fps.
**Twitch on screens** (`TwitchSession`): sound and picture come from ONE ffmpeg reading the HLS stream (yt-dlp gives the
playlist link), so they share a clock: picture on stdout, PCM over a localhost TCP socket, Opus-encoded with
lavaplayer's bundled encoder. `LocalStream` rewrites HLS playlists so every segment goes through 127.0.0.1 (static
ffmpeg can't do DNS; yt-dlp's own HLS downloader refuses live streams and falls back to that ffmpeg). No seeking.
**YouTube `available_at`:** YouTube now issues stream links that 403 until a few seconds later; yt-dlp prints
`available_at` and we wait until then (this broke YouTube on the VPS).
VPS test (Hostinger, 8 cores, Debian 13, no cookies), `~/vcm-test/run.sh`: YouTube first sound 7.7 s, 19.8 fps, seek
picture back in 0.5 s; Twitch (lofigirl live) picture 2.9 s, sound 0.05 s after it, 19.1 fps.

---

## 0. Decisions (and why)

| Decision | Why |
|---|---|
| **Audio stays exactly as it is** (lavaplayer playing the yt-dlp cached file, through SVC) | It works and is tested. Video is an add-on that follows the audio clock and never drives it. |
| **Decode video with the `ffmpeg` program** piping raw frames (`-f rawvideo -pix_fmt rgb24 -`), not JavaCV/MapEngine | The plugin already runs yt-dlp/ffmpeg as processes (`YtDlp.exec`). There's no JNI and no 100+ MB multi-platform jar, and a crash in ffmpeg can't take the server down. |
| **No MapEngine, no PacketEvents, no NMS**: use Paper API `MapView` + custom `MapRenderer` + `Player#sendMap(MapView)` | Keeps it one jar with no other plugins to install. All three exist in paper-api 26.3 (checked). If the spike in Phase 2 shows `sendMap` is too slow, shade PacketEvents as the fallback. |
| **Auto-download yt-dlp, ffmpeg and deno into `plugins/SimpleVoiceChatMusic/bin/`** on first start, SHA-256 checked | This removes the VPS/container setup. It also fixes the "YouTube needs a JS runtime" note in the README. |
| **Video downloads lazily when a track starts**, and only if the group has a screen | No change to the queue or playlist logic, and no wasted bandwidth for audio-only groups. The audio starts at once and the video joins a second or two later at the right position (`-ss`). |
| **Ordered (Bayer 4×4) dithering by default**, not Floyd–Steinberg | Error-diffusion dither "boils" between frames, so every map changes every frame. Bayer is stable over time, looks better in motion, and lets unchanged maps be skipped. |
| **Send maps from the main thread, at most once per tick (max 20 fps)**, with frames prepared on a worker thread | `sendMap` is Bukkit API, so main-thread calls are safe. The heavy work (decode + dither) is off-thread, and the main thread only hands over finished byte arrays. |

Out of scope for v1, so skip it unless asked: livestream video, seeking, per-player screens, rendering screens in other
worlds than the viewer's, text-display or shader renderers, and video for non-yt-dlp sources (Bandcamp, direct mp3 have no video anyway).

---

## Phase 1: auto-install tools (`ToolInstaller`)

Do this first. It is useful on its own and removes the README's "install yt-dlp + ffmpeg + deno" requirement.

### New file `audio/ToolInstaller.java` (no Bukkit, so SourceCheck can test it)

- `record Platform(String os, String arch, boolean musl)` from `os.name` / `os.arch`, with musl detected when `/lib/ld-musl-*` exists.
- `Path ensure(Tool tool)`: returns the path to a working executable in `bin/`, downloading it if it's missing.
- Tools and sources (check the exact asset names against the latest releases while implementing):

| Tool | Source | Checksum |
|---|---|---|
| yt-dlp | `https://github.com/yt-dlp/yt-dlp/releases/latest/download/<asset>`; assets: `yt-dlp_linux`, `yt-dlp_linux_aarch64`, `yt-dlp_musllinux`, `yt-dlp_macos`, `yt-dlp.exe` | `SHA2-256SUMS` from the same release |
| deno | `https://github.com/denoland/deno/releases/latest/download/deno-<triple>.zip` (`x86_64-unknown-linux-gnu`, `aarch64-unknown-linux-gnu`, `x86_64-apple-darwin`, `aarch64-apple-darwin`, `x86_64-pc-windows-msvc`) | `<asset>.sha256sum` |
| ffmpeg | bytedeco jar from Maven Central: `https://repo1.maven.org/maven2/org/bytedeco/ffmpeg/<ver>/ffmpeg-<ver>-<classifier>.jar` (`linux-x86_64`, `linux-arm64`, `macosx-x86_64`, `macosx-arm64`, `windows-x86_64`). It's a zip, so `java.util.zip` extracts it. Pin the version in code. | `.sha1` next to it on Maven Central, plus a SHA-256 pinned in code (the version is pinned, so the hash can be) |

  - **Spike first (30 min):** check that the bytedeco platform jar contains the `ffmpeg` program and that it runs once
    the whole `org/bytedeco/ffmpeg/<platform>/` folder is extracted together (it links to the `libav*` files next to it).
    If it doesn't, the fallback is the BtbN static builds (`ffmpeg-master-latest-linux64-gpl.tar.xz`), which need `org.tukaani:xz` and a small tar reader shaded in.
  - musl (Alpine) has no bytedeco build. Log "install ffmpeg yourself (apk add ffmpeg)" and fall back to `PATH`.

- Rules:
  - HTTPS only. Download to `bin/<name>.part`, verify the SHA-256, then rename it into place atomically and run `chmod +x` (`File#setExecutable`). Delete the file if the check fails, so a bad file is never run.
  - Run the download on an async thread at startup, so the server isn't blocked. `YtDlp.isEnabled()` must wait for it (or report "installing…").
  - yt-dlp must stay current or YouTube breaks. Run `yt-dlp --update-to stable` at startup when the binary is more than 24 h old, and on `/music reload`.
  - Pass deno to yt-dlp with `--js-runtimes deno:<abs path>`.
  - Set the env var `TMPDIR=<dataFolder>/bin/tmp` for yt-dlp. The standalone build unpacks itself to `/tmp`, and hosted panels often mount `/tmp` `noexec`.
  - If the downloaded binary won't run (`noexec` data folder, which some panels have), log once and clearly that the server's data folder doesn't allow programs to run, then fall back to `PATH`.
- Network failure: keep the old behaviour (fall back to `PATH`, then LavaPlayer) and log one line.

### Config (`config.yml`)
```yaml
# Download yt-dlp, ffmpeg and deno into plugins/SimpleVoiceChatMusic/bin on first start (checked with SHA-256).
# Set false to use your own installs (ytdlp.path / ytdlp.ffmpeg-path).
auto-install: true
```
Precedence: if `ytdlp.path` / `ytdlp.ffmpeg-path` differ from the defaults (`yt-dlp` / `ffmpeg`), the user's path wins.
Otherwise the managed binary is used when `auto-install` is true.

### Wire-up
- `MusicManager.createYtDlp`: resolve the paths through `ToolInstaller` before building `YtDlp.Options`. Add `denoPath` to `Options`.
- `YtDlp.run`: add `--js-runtimes` when deno is known, and set `TMPDIR` on the `ProcessBuilder` in `exec`.
- README: change "Requirements" to just Paper + SVC, and move the manual install notes to "Optional".

### Check
- SourceCheck `--install`: run the installer into a temp dir and assert that `yt-dlp --version`, `ffmpeg -version` and `deno --version` all exit 0.
- Offline self-check: the platform → asset-name table, and that the checksum check rejects a changed byte.

---

## Phase 2: map screen rendering (no video yet)

### New package `video/`

**`Screen.java`**: one wall of maps.
- Fields: `name`, `world`, top-left `BlockPos`, `facing` (BlockFace), `widthMaps`, `heightMaps`, `int[] mapIds`, `boundGroupName`.
- `byte[] pixels` of size `(w*128) * (h*128)`, written by the worker and read by the main thread; swap a reference to a new array, never mutate one in place.
- Each map has one `MapView` (`Bukkit.getMap(id)`, or `Bukkit.createMap(world)` when the screen is first created). On it: remove the default renderers, `setTrackingPosition(false)`, `setLocked(true)`, and add a `ScreenRenderer(screen, tileX, tileY)` that copies its 128×128 tile into the `MapCanvas` with `setPixel`. Reuse the map ids so `world/data/map_*.dat` doesn't fill up.
- Item frames: on create, spawn invisible, fixed `ItemFrame`s holding `FILLED_MAP` items with those `MapView`s. Mark them with a PDC key so the plugin can find and remove its own frames.

**`ScreenStore.java`**: saves screens to `screens.yml` (load in `onEnable`, save on change).

**`ScreenSender.java`**: a main-thread `runTaskTimer` every tick.
- For each screen with a new frame, find its viewers: players in that screen's **bound group** (`GroupManager` connections) who are in the same world within `video.view-distance` (default 48 blocks).
- For each tile, if its bytes changed since the last send (compare a cheap hash per tile), call `player.sendMap(view)` for each viewer.
- When a player first comes within range, send every tile once (they'd otherwise see a stale or blank map).

**Spike (decides the fallback):** benchmark a 4×3 screen at 20 fps with 5 fake viewers. Measure the main-thread ms per tick from `sendMap`, and check whether `sendMap` re-runs the renderer for every call. If the cost is over ~2 ms/tick, shade `packetevents-spigot` (relocated) and send `WrapperPlayServerMapData` directly from the worker thread.

### Commands (subcommand `screen`, needs a new permission `simplevoicechatmusic.screen`, default op)
- `/music screen create <name> <width> <height>`: builds the wall on the block face you're looking at (ray trace), going right and down from there. Refuse sizes over `video.max-maps` and walls that overlap occupied blocks or frames.
- `/music screen remove <name>`
- `/music screen bind <name> [group]`: binds the screen to the named group, or to the group you're in. The config's permanent `music-group` is the useful default.
- `/music screen list`
- Add `screen` to `subcommands`, tab completion and `messages.yml` (each new player-facing line is a template, like the others).

### Check
- `/music screen test <name>` (admin): fills the screen with a gradient and colour bars. Use it for the dither/palette check and the benchmark above.

---

## Phase 3: video decode, dither, A/V sync

### Video download (in `YtDlp`)
- `Path downloadVideo(String webpageUrl, int maxHeight)`: puts a video-only file `<id>.video.<ext>` in its own cache dir (it has a different hash key, so the same cache eviction applies).
  - Format: `-S "vcodec:h264,res:<maxHeight>,fps"`, `-f "bv*"`. Prefer h264 because it's the cheapest to decode, and use the screen height to pick `maxHeight` (`min(480, h*128)` is plenty).
  - Same safety flags as `run()` (`--`, `--no-playlist`, `--match-filters !is_live`, the extractor restriction).
- `audioFiles()` must ignore `*.video.*` files.
- The source URL comes from the track's `.info.json` (`webpage_url`). `CacheAudioSourceManager` already reads that json, so expose the URL from there.

### `VideoSession.java`: one per GroupManager while a track with a screen plays
- Created in `TrackScheduler.onTrackStart` when a screen is bound to this group (look it up by group name, or by broadcast for the broadcast group). Closed on `onTrackEnd`, on `GroupManager.cleanup`, and on plugin disable.
- Runs on its own thread (a daemon, named like `SVCGroupMusicExecutor`):
  1. `downloadVideo` (blocking, off-thread). If that fails, log once and the track simply plays audio-only.
  2. Start `ffmpeg -ss <track.getPosition()/1000> -i <file> -vf "scale=W:H:force_original_aspect_ratio=decrease,pad=W:H:(ow-iw)/2:(oh-ih)/2,fps=F" -f rawvideo -pix_fmt rgb24 -an -`.
     Here W×H is the screen's pixel size and F is `video.fps`. Read exactly `W*H*3` bytes per frame from stdout.
  3. Frame `n` has a timestamp of `start + n/F`. Compare it with `track.getPosition() + video.av-offset-ms`:
     - frame early: sleep until it's due
     - frame late by more than one frame: drop it and read the next
     - drift over 1 s (stall, server lag): kill ffmpeg and restart it at the current position
     - `lavaplayer.isPaused()`: hold the frame. ffmpeg blocks on the full pipe, so this needs no extra code.
  4. Dither the frame into palette bytes and publish it to `screen.pixels`.
- Kill ffmpeg the same way `YtDlp.kill` does (descendants too). Read stderr into a file or discard it, never into a pipe nobody reads, because a full stderr pipe deadlocks ffmpeg.

### `Dither.java` (no Bukkit in the hot loop)
- At startup, build `byte[32768] LUT`, mapping rgb555 to the nearest map colour. Use `MapPalette.getColor(byte)` for every valid index, skip the transparent indices 0–3, and compare nearest colours in a perceptual space (weighted RGB is fine).
- Per frame, Bayer 4×4: add the threshold to r, g and b, clamp, then `LUT[rgb555]`. That's one pass, no allocation, and it reuses buffers.
- The LUT build is Bukkit-dependent, so pass the palette array in. That keeps it testable from SourceCheck.

### Config
```yaml
video:
  enabled: true
  fps: 20            # 10 halves the bandwidth
  max-maps: 24       # biggest screen (e.g. 6x4); each map is ~16 KB per changed frame per viewer
  view-distance: 48
  max-height: 480    # video quality downloaded
  av-offset-ms: 0    # if the video is ahead of or behind the sound, nudge it here (calibrate once by ear)
  dither: bayer      # bayer | none
```

### Check
- Offline self-check in SourceCheck `--video <file>`: decode 2 s of a local mp4 through the real pipeline, then assert the frame count is about `2*F`, every byte is a valid palette index, and a pure-red frame maps to the palette's red. Also write frame 0 as a PNG (palette back to RGB) to eyeball it.
- In-game: run `/music play` with a YouTube music video while you're in the bound group by the screen.
  - The video starts within ~2 s of the audio.
  - Lips and beats line up. Calibrate `av-offset-ms`, because SVC's jitter buffer adds a delay.
  - Pause, resume, skip and stop all behave.
  - Leaving the group or walking away stops the updates to you.

---

## Phase 4: polish (only if wanted)
- The music panel (`Dialogs`) gets a "screen: on/off" toggle for the group.
- The boss bar shows "video loading…" until the first frame arrives.
- Optional: `/music screen bind <name> broadcast` for server-wide cinema nights.

---

## Bandwidth and performance numbers (for setting defaults)
- One map is 128×128 = 16 KB raw per frame. Minecraft's network compression (zlib) cuts dithered video to roughly a third or half of that; measure it.
- A 4×3 screen at 20 fps is about 3.9 MB/s raw per viewer worst case. At 10 fps, or with static scenes where unchanged tiles are skipped, it's far less.
- Decoding 480p h264 with ffmpeg is a few % of one core. Bayer dithering on 512×384 is under 1 ms per frame.
- The main-thread cost is only `sendMap` calls. Phase 2's spike decides whether that's acceptable.

## Risks
- **YouTube blocks the server IP.** This hits the video download the same way it hits audio today. The existing `cookies-file` option covers both, because pass-through of the same yt-dlp flags is free.
- **`sendMap` cost or behaviour changes in a Paper update.** The fallback is shaded PacketEvents (see the Phase 2 spike).
- **Panels with `noexec` data folders** can't run downloaded binaries. Detect it and give a clear log message (Phase 1).
- **Licensing:** the plugin downloads ffmpeg at runtime and doesn't ship it, so the jar's licence is unaffected. Pick the LGPL bytedeco build (no `-gpl` classifier); decoding doesn't need GPL parts.
- **Map ids leak** if a screen is deleted. Reuse the ids of removed screens before creating new ones.

## File checklist
New: `audio/ToolInstaller.java`, `video/Screen.java`, `video/ScreenStore.java`, `video/ScreenSender.java`, `video/ScreenRenderer.java`, `video/VideoSession.java`, `video/Dither.java`, `commands/ScreenCommand.java`.
Changed: `YtDlp.java` (deno, TMPDIR, `downloadVideo`, ignore `.video.` files), `MusicManager.java` (installer wiring), `TrackScheduler.java` + `GroupManager.java` (session start/stop, expose listeners), `CacheAudioSourceManager.java` (expose `webpage_url`), `SimpleVoiceChatMusic.java` (screen store, sender task, `screen` subcommand), `plugin.yml` (permission), `config.yml`, `messages.yml`, `README.md`, `SourceCheck.java` (`--install`, `--video`).
