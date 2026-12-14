# Contributing

Thanks for helping! A few things make it easy to review.

## Bugs

Open an issue and include:

- your Paper and Simple Voice Chat versions;
- what you played (link or search);
- what happened;
- the console lines from `VoiceChatMedia` around that time.

Remove any cookies or tokens from logs before posting them.

## Pull requests

- **One change per pull request.** Say what it fixes and how you checked it, for example in game or with `SourceCheck` (see the README).
- **Match the code around it:** plain Java 25 and the Paper API. Don't add a dependency for something a few lines can do.
- **Never block the server thread.** Network calls, yt-dlp and ffmpeg run on their own threads. Bukkit calls happen on the main thread.
- **Put player-facing text in `messages.yml`**, with a default. Don't hard-code it.
- **Document new settings** in `config.yml` with a comment, plus a line in the README if players or admins need to know.
- **`mvn clean package` must pass.**

## Code map

| Package | What's in it |
|---|---|
| `audio/` | Music. LavaPlayer setup (`MusicManager`), per-group queues (`GroupManager`, `TrackScheduler`), yt-dlp (`YtDlp`, `YtDlpSourceManager`) and the tool installer (`ToolInstaller`). |
| `video/` | The cinema. `Screen` is one wall of maps; `Screens` stores the screens and sends map packets, including per-player rates; `ScreenPlayer`, `VideoSession` and `TwitchSession` handle playback; `Dither` converts to map colours; `MapPackets` sends the packets; `LocalStream` is the ffmpeg proxy. |
| `commands/` | `/music`, `/video` and `/vcm`. |
| `util/` | Messages, dialogs and helpers. |
