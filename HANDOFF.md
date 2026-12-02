# Mixtape handoff

Personal-use Android app (one user, sideloaded, never published) that merges Spotify and YouTube Music playlists into one library and plays merged playlists ("mixes") across both apps.

**Design doc (source of truth):** https://claude.ai/artifact/He12hYjrF7zyNbEvnHzDGi

## Status

All six milestones of the build plan are built and merged to `main` (PR #1). `./gradlew testDebugUnitTest lintDebug assembleDebug` is green (18 JVM tests, 0 lint errors). GitHub Actions runs the same on every push to `main` and on every PR, and uploads the debug APK as the `mixtape-debug-apk` artifact.

**The user installed the APK and reported "the app works" (2026-11-13).** They gave no detail on which flows they exercised, so do not assume every item below was checked. Ask before relying on any one of them:

- screen-off advance for Spotify and for YouTube Music
- Spotify to YouTube handoff and back inside a mix
- match review, and a linked YouTube track playing from Spotify
- whether Spotify refused the tracks of any playlist (Development Mode limits)

## Feature plan (agreed with the user 2026-11-13; one PR per phase, one commit per step)

The user said on 2026-11-14: complete all steps, and merge each PR yourself once CI is green. That also confirms steps 8 and 10.

1. **Mix backup/restore**: built, see below.
2. **Repeat, shuffle rest, sleep timer**: built. Chips on Now Playing. `nextIndex()` in `Player.kt` is the pure rule (tested). Shuffle-play of a playlist or mix already existed.
3. **Search**: built. Field on the Library screen, `LibraryDao.searchTracks` (one `LIKE` query, 200 rows).
4. **Matching under WorkManager**: built. `MatchWorker` in `PlaybackService.kt`, unique work `match`, retries while unmatched tracks remain.
5. **Play history and stats**: built. `Player.logPlay` records a listen (played to the end, or 30 s before a skip). Stats screen from the Library menu.
6. **Smart mixes**: built. `SmartRule` in `Matcher.kt` (pure, tested), stored as JSON in `mix.rules`, evaluated in `MixScreen` on open; no `mix_item` rows.
7. **Library cleanup**: built. Read-only lists from the Library menu: twice in one playlist, kept on both services, YouTube only (opens `MatchPicker`).
8. **Media session**: built, in `PlaybackService`. Reverses an earlier decision. Mixtape plays no audio, so headset and Bluetooth buttons still go to the playing app; the session drives the system media controls only. If the phone shows a confusing second media card, remove `session` and the `setMediaSession` call.
9. **Widget**: built. `MixtapeWidget` in `PlaybackService.kt`, `res/layout/widget.xml`. Updated by the service; no per-widget configuration.
10. **Export**: built. Mix menu, "Export to Spotify" / "Export to YouTube Music": a new private playlist. `Sync.exportSpotify` / `exportYouTube`, `Matcher.exportIds` (tested). Spotify needs the new `playlist-modify-private` scope, so sign out and in once. YouTube asks for the write scope `youtube` only at export time; sync stays on `youtube.readonly`. YouTube costs 50 quota units per track, about 199 tracks a day. The Spotify write endpoints (`POST /me/playlists`, `POST /playlists/{id}/items`, falling back to `/tracks` on 404) are written from memory of the February 2026 API and are unverified.

All ten steps are built. None has been tried on the phone.

Added 2026-11-16 at the user's request, also untried on the phone:

- **Play next / add to queue**: `Player.playNext` / `enqueue`, offered by `TrackMenu` (playlist rows and search results).
- **Queue editing**: drag and remove on Now Playing. `queueMove` / `queueRemove` in `Player.kt` are the pure rules (tested). List positions there are queue positions plus 2.
- **Catalog search**: Library search adds "More on Spotify" (10 results, the Development Mode cap; 600 ms after typing stops). Results are upserted into `track` so they can be queued, logged or put in a mix; the next sync clears unused ones. Spotify only: a YouTube search costs 100 quota units. In particular the v2 to v3 migration has only been checked against the exported schema and by running its SQL on a v2-shaped SQLite file, not on a device.

Added 2026-12-01 (10 improvements, one PR), untried on the phone:

- **Routing**: `route()` in `Player.kt` is the one rule for which app plays a track (tested). A queue carries a `Source` (auto / Spotify only / YouTube only); a mix stores it in `mix.play_from` (schema v4, `MIGRATION_3_4`), and `forSource()` in `Matcher.kt` narrows or swaps its tracks (tested).
- **Settings** (Accounts screen, "Playback"): play pending matches from Spotify (`likely`), shuffle in runs per app (`group`, on by default; `fewerSwitches()`, tested).
- **Faster switches**: App Remote connects when a queue starts; YouTube Music is first asked through its media session (`playFromUri`) and opened on screen only if that fails within 3 s (`yt_bg` pref turns the attempt off after one miss: unverified that YouTube Music accepts it). Relinked Spotify copies are adopted by name at once.
- **Skips**: a track that cannot play is skipped with a snackbar (`PlayerState.notice`); three in a row stop playback. Setup errors still stop at once.
- **UI**: per-row app badge and "Next: switches to ..." on Now Playing; "Wrong song?" opens the match picker and replays; Resume card on Library; sync on open only when the last one is over 6 h old, Spotify and YouTube in parallel.

Backup (step 1): Accounts screen, "Back up mixes" / "Restore", through the system file picker. The file (`BackupJson` in `Mappers.kt`, version 1) holds mixes, their items, the tracks they use, and `manual`/`reviewed` links. `LibraryDao.restore` only adds: a mix with the same name and creation time is skipped, existing track rows and the user's own link decisions are kept. 

Other candidates, not requested: tune the matching thresholds (0.85 / 0.6 in `Matcher.kt`) on the real library; replace the hand-written mapper fixtures with recorded API responses; move to AGP 9.1 / compileSdk 37 to unpin AndroidX.

Workflow: branch from `main`, open a PR, and merge only when the user asks.

The Spotify client ID is in `gradle.properties`. Debug keystore SHA-1 (registered with Spotify and with the Google Android OAuth client): `77:94:58:84:0D:39:AE:EF:08:3C:29:6E:41:58:17:87:2C:CC:60:A8`.

## Where things live (`app/src/main/java/dev/mixtape/`)

- `Db.kt`: Room schema v4: `playlist`, `track`, `playlist_track`, `track_link`, `mix`, `mix_item`, `play_event`, the DAO, and `MIGRATION_2_3`. Schemas are exported to `app/schemas`. IDs are `"<service>:<remote_id>"`.
- `Mappers.kt`: JSON to rows for both APIs (pure, tested).
- `Matcher.kt`: title cleanup, scoring, mix dedupe and interleave (pure, tested in `MatcherTest`).
- `Sync.kt`: paged read-only sync of both libraries, Spotify search, the matching backlog.
- `Auth.kt`: `SpotifyAuth` (PKCE, tokens in EncryptedSharedPreferences), `YouTubeAuth` (Identity Authorization API).
- `Player.kt`: the queue engine. The only code that touches playback.
- `PlaybackService.kt`: `MixtapeApp` (holds the long-lived objects), the foreground service and its notification, the empty `NotificationListener`.
- `MainActivity.kt`: scaffold, route stack, mini player, add-to-mix dialogs. `Screens.kt`: Connect, Library, Playlist, Mix builder, Now Playing, Match review.

## How playback decides things (read before touching `Player.kt`)

- Each queue item resolves to Spotify (a Spotify track, or a YouTube track with a playable `track_link`) or to YouTube Music. The other app is paused first.
- Spotify: App Remote `play(uri)`, then player-state events. YouTube Music: `ACTION_VIEW` on `https://music.youtube.com/watch?v=<id>` in its package, then its `MediaController`, found through `MediaSessionManager.getActiveSessions` (this is why notification access is needed).
- "Ours has started" = the app reports our track playing. Spotify: the URI we asked for (after 5 s with no sign of it, whatever is playing is adopted, for relinked tracks). YouTube: metadata whose media ID, duration (within 2.5 s) or title matches the track (after 15 s, whatever is playing is adopted).
- "Ours has ended" = the app moved to a different track, or it paused at the end (Spotify also: paused at position 0) without Mixtape or the user asking. Mixtape then pauses that app and starts the next item.
- `gen` is bumped on every start; every callback checks it, so late events from an earlier item do nothing.
- A linked track that Spotify cannot play falls back to its YouTube audio.

## Decisions

- HTTP is `HttpURLConnection` + `org.json`; no Ktor/Retrofit. Coil loads artwork; `sh.calvin.reorderable` does drag-to-reorder.
- The App Remote AAR is committed in `app/libs/` (it is not on Maven; from the github.com/spotify/android-sdk release `v0.8.0-appremote_v2.1.0-auth`).
- Matching runs under WorkManager after each sync, about one Spotify search per second. Tracks already in the Spotify library are matched locally with no search call.
- Score = 0.5 title + 0.25 artist + 0.25 duration. `track_link.source`: `auto` (0.85 and up), `pending` (0.6 to 0.85, shown on the review screen, not used for playback), `reviewed`, `manual` (never re-matched; null Spotify ID pins the track to YouTube), `none`.
- Queue state is a SharedPreferences entry (track IDs and index), not DataStore.
- Sync keeps going when Spotify answers 403/404 for one playlist's items: the playlist is listed empty and its name is reported.
- Icons are a dozen inline path strings (`Glyphs`), not the Material icons artifact.
- AGP 8.13.2, Gradle 8.14.3, compileSdk 36. Newer AndroidX needs AGP 9.1 and compileSdk 37, so versions are pinned one step back.

## Gotchas

- Schema: v1 is dropped on upgrade (it held only re-syncable data). Mixes exist only on the phone, so **any further schema change needs a real Room `Migration`**, written to match the new JSON in `app/schemas`. `MIGRATION_2_3` also nulls `playlist.version`, so the first sync after the upgrade re-reads every playlist (to fill `added_at`).
- The Spotify Feb 2026 API could not be checked from the build environment (developer.spotify.com is not reachable). The mapper accepts `item` and `track`; ISRC is read when present, and dedupe and matching work without it.
- Sideloaded APKs on Android 13+ may show notification access greyed out: App info, ⋮, "Allow restricted settings". Installing with `adb` or `./gradlew installDebug` avoids this.
- The screen-off launch of YouTube Music depends on "Display over other apps". If Android still blocks it, playback stops with an error after 15 s. This is the doc's main open risk; test it early.
- A Spotify sign-in made before playback existed lacks the `app-remote-control` scope; Spotify asks for it on first playback.
- Mapper fixtures are hand-written to the documented shapes, not recorded responses.
- The playback rules above were written from documented behavior. The user reports the app works, but which edge cases (relinked Spotify tracks, autoplay taking over, the 15 s YouTube fallback) were hit on the phone is unknown.
- Cloud sessions: the Android SDK needs `dl.google.com` (the personal `mixtape` cloud environment allows it); `local.properties` is not committed. If `/opt/android-sdk` is missing, install the command-line tools from dl.google.com, then `platforms;android-36`, `build-tools;36.0.0`, and write `sdk.dir`. Maven Central sometimes answers 429; re-run the build.

## Rulings that bind

- Personal use only: no store listing, no extended quota, no backend, no client secrets in the APK.
- Spotify plays through App Remote; YouTube plays in the YouTube Music app via its media session. No embedded YouTube player.
- Mixes are local only. The one exception, allowed by the user on 2026-11-14: exporting a mix creates a new private playlist. Nothing else is written, and existing playlists are never changed.
- Keep it to one module and the fewest files that work.
