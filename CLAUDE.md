# Big Classic TV (codename iptiv)

Native Android TV IPTV client for an Amazon Fire TV Cube. Sideload only. The app is called **Big Classic TV** on
screen. The application id is `tv.bigclassic`; the code package and module names stay `dev.iptiv`, so the
activity is `tv.bigclassic/dev.iptiv.MainActivity`. Never change the application id again: it deletes the
saved sign-in, and Fire OS keeps the name and tile it first saw for an id (which is why it was changed once).
Icon and banner sources are in `branding/` (render with `rsvg-convert` into `app/src/main/res/drawable-nodpi`).
The actual device (checked over adb) is a Fire TV Cube 3rd gen, model `AFTGAZL`: **Fire OS 7.7, Android 9,
API 28, 32-bit only (`armeabi-v7a`)**, not Fire OS 8. Anything that needs API 29+ must have a fallback.
adb on this Mac must be started from iTerm (`adb kill-server && adb connect <ip>:5555`): macOS blocks
local-network access for an adb daemon started from the PhpStorm/Claude session.
**Speed and responsiveness beat everything else.** When a choice trades speed for convenience, choose speed.

## Rules that must not be broken

1. **The UI never waits on the network.** Screens read Room through repository Flows. Only the sync layer
   (`:data/sync`) and playback talk to the provider. No spinner may ever cover the guide or the player.
2. **Room is the single source of truth.** Synced tables are written only by the sync layer. User-state tables
   (`favourite`, `recent`, `hidden_category`, `viewer_allowed`, `channel_number`, `watch_progress`, `recording`) are never touched by sync.
3. **UI code never imports `dev.iptiv.provider.xtream`.** `ProviderFactory` in `:data` is the only place that picks
   a `Provider` implementation, so an `M3uProvider` can be added without UI changes.
4. **Credentials never appear in code, git, or logs.** Profiles live in an encrypted DataStore (AES-GCM, Android
   Keystore key). Classes holding a password are not data classes and override `toString`. Playback URLs contain
   the username and password: never log a URL. `ProviderException` messages are credential-free by construction;
   keep them that way (no `cause` chaining from OkHttp).
5. **The EPG grid is one Canvas** with its own focus and scroll model, virtualised on both axes. Never build it
   from per-programme composables, lazy lists or RecyclerView.
6. **One long-lived ExoPlayer.** Swap MediaItems; never rebuild the player. Hardware decoding only: do not add
   FFmpeg or other software decoder extensions.
7. **Never exceed the provider's `max_connections`.** With live pause on, the one live connection belongs to
   `LiveBuffer` (`:player/timeshift`); the player reads the saved stream from disk and opens nothing itself. Adjacent-channel preloading runs only when it is above 1,
   and preloads are released immediately on zap. The guide preview is the same player, not a second stream.
8. **Parse big responses as streams.** Catalogue JSON is decoded while it downloads; XMLTV is parsed with
   XmlPullParser while it downloads. Never read a whole response into memory.
9. **A sync never wipes good data.** Empty provider answers are ignored; a failed run prunes nothing.
10. **Room runs on the bundled SQLite driver** (`BundledSQLiteDriver` in `DataModule`), never the system one.
    The system path reads big results through cursor windows and crashed the app ("Couldn't read row N from
    CursorWindow") when a sync wrote while the 11k-channel list was being read.
11. **Nothing from the real provider is committed unscrubbed.** `testdata/real` is written only by
    `scripts/capture-fixtures.sh`, which scrubs on the device (`Scrubber`) and refuses to pull if its leak
    check fails. Never paste provider responses, hosts or stream URLs into fixtures, tests or docs.

## Modules

| Module | What it holds | Depends on |
|---|---|---|
| `:provider` | Pure Kotlin/JVM. `Provider` interface, `XtreamProvider`, lenient JSON readers, URL builders. | OkHttp, kotlinx.serialization |
| `:data` | Room schema and DAOs, encrypted profile store, sync workers and scheduler, repositories. | `:provider` |
| `:app` | Single activity, Hilt graph, Compose TV screens. | `:data` |
| `:player` | The ExoPlayer instance, LoadControl, zap controller, preload gate, metrics. | `:data` |
| `:baselineprofile` | Baseline Profile generator and Macrobenchmarks. | `:app` |

Package root is `dev.iptiv`. Application id is `tv.bigclassic`.

## Conventions

- **Xtream responses are untrusted in shape.** Every field goes through the helpers in `Lenient.kt`; mappers
  return null for an entry with no usable id and the caller drops it. Any new field or endpoint gets a fixture
  under `provider/src/test/resources/fixtures` with the messy variants (string, number, null, missing).
- **Times** are stored in UTC (epoch seconds from the provider, epoch millis for our own timestamps) and
  rendered in device local time. Catch-up URLs use the server's timezone from `server_info.timezone`.
- **Sync stamp pattern:** each run upserts rows with its stamp, then prunes rows with an older stamp. Each
  catalogue list is decoded as it downloads and written in one go, so screens re-read a table once per sync.
  `CatalogueRepository.channels` ignores the stamp, so a sync that changes nothing emits nothing.
- **SQL must run on SQLite 3.9** (minSdk 25): no `ON CONFLICT ... DO UPDATE`, no window functions.
- **Refresh cadence:** every 10 minutes while the app is on screen (`SyncScheduler.runForegroundLoop`), every
  15 minutes in the background (WorkManager's minimum period). All runs share one unique work name.
- **Dependency versions** live only in `gradle/libs.versions.toml`. Check Google Maven / Maven Central for the
  latest stable before adding or bumping; do not guess.
- **Room schema:** write a migration for every change (see `IptivDatabase.MIGRATION_3_4`) and compare it with
  the exported schema: a destructive rebuild would delete favourites and recordings. The destructive
  fallback is only still there for versions older than 2.
  Exported schemas live in `data/schemas`.
- ViewModels use `@HiltViewModel` and are obtained with `viewModel()`.
- Tunables (buffer thresholds, EPG window, refresh interval) are named constants now and become settings in
  phase 4; never scatter magic numbers.

## Build and run

The toolchain is Homebrew `openjdk@21` and `android-commandlinetools`; `scripts/tv.sh` sets `JAVA_HOME` and
`ANDROID_HOME` itself. For bare `./gradlew`, export `JAVA_HOME=/opt/homebrew/opt/openjdk@21`.

```bash
scripts/tv.sh connect <ip>     # once; the address is saved in .device (untracked)
scripts/tv.sh info             # model, Fire OS version, hardware decoders
scripts/tv.sh run              # build debug, install, launch
scripts/tv.sh run release      # same with the R8 build (use this for any timing)
scripts/tv.sh key KEYCODE_CHANNEL_UP   # keys the Fire remote does not have
./gradlew :provider:test :data:testDebugUnitTest :player:testDebugUnitTest   # what CI runs
scripts/capture-fixtures.sh    # refresh testdata/real from the provider (debug build, runs in the background)
```

## Tests

- Hand-written fixtures (`provider/src/test/resources/fixtures`) cover the odd shapes we thought of.
- `testdata/real` holds scrubbed samples of what the provider really sends: the first entries of each list
  plus one entry of every distinct shape, and a slice of the guide. `RealDataTest` (`:provider`) runs the
  parsers over them; `RealDataSyncTest` (`:data`) runs a whole refresh through the real HTTP client.
  `manifest.json` records the totals and the capture time, which those tests use as "now".
- GitHub Actions (`.github/workflows/ci.yml`) runs the unit tests and builds the debug app on every push.
- There are no database or UI tests yet: DAO SQL and Compose screens are only checked on the device.
  That includes the viewer filter and the 3-to-4 migration.

Measure performance only on the release build on the real device. `tv.sh run release` also runs
`cmd package compile -m speed`, because the Cube (API 28, not rooted) cannot use a Baseline Profile.
`MUTE=1 scripts/tv.sh run` launches with the sound off. Timings are in logcat under the `BigClassic` tag:
`first frame after Nms` (zap and start-up), `guide open after Nms`, `epg: N programmes, N KB, N ms`,
and `key KEYCODE_…` for every remote button that reaches the app. The remote's layout, which buttons are
reserved by Fire OS and what each does here is in `docs/remote.md`; keep it current when key handling changes.

`scripts/shot.sh <name>` saves a screenshot of the UI on the debug build (PixelCopy in `DebugShot`); `adb
screencap` is blank while hardware video plays.

**Never run Gradle `connected…AndroidTest` tasks against the Cube without
`-Pandroid.injected.androidTest.leaveApksInstalledAfterRun=true`:** Gradle uninstalls the app afterwards, which
deletes the saved sign-in. The Baseline Profile generator needs API 33+ or a rooted device, so not the Cube.

## How the screens fit together

- `TvShell` owns the one video surface. Full-screen viewing is `PlayerScreen`; everything else is `HomeScreen`,
  one tab bar (TV Guide, Movies, Series, Recordings, Search, Settings) with the live picture kept in the top-right corner.
- Back climbs one level: details page, then tab content, then the tab bar, then live TV. Menu toggles Home.
- A profile whose channels have never been downloaded gets `FirstRunScreen` (progress of the first
  refresh, leaves by itself when channels, movies and series are in). Whether to show it is one
  SharedPreferences flag (`AppSettings.isSetUp`), read synchronously, so every later start still goes
  straight to `TvShell`. `am start … --ez firstrun true` previews it on a profile that is already set up.
- Questions (record options, "stop recording?", a planned recording coming due) are `Choices` shown through
  the one `DialogHost` in `TvShell` (`LocalDialogs`). It moves focus itself so it can't leak into the screen
  underneath, and hands focus back through `refocus`, which the screen on top registers.
- Opening Home resets the guide to the channel being watched (`GuideViewModel.onOpened`, called from
  `HomeScreen`). Switching tabs does not: the guide stays as it was left, and tabs never grab focus. The one
  exception is returning from a details page to its poster, which is a one-shot flag (`Shelf.returnPending`):
  left set, it pulled focus into the posters whenever the Movies tab was merely passed over.
- Colours and gradients live in `ui/theme/Theme.kt` only. Focus is always the amber plate (`FocusPlate`);
  pink (`Hot`) means live or now; the selected-but-unfocused item wears the brand gradient outline.
- The guide is `GuideGrid` (one Canvas) driven by `GuideState`; rows are loaded around focus by
  `GuideViewModel` and held as parallel arrays (`RowData`). Logos for the Canvas come from `LogoCache`.
- The guide is refreshed with `If-None-Match` / `If-Modified-Since`; an unchanged guide costs one small
  request. `EpgIngestor` upserts under a new generation and prunes old rows only after a non-empty parse.

## Viewers: profiles, PINs and limits

On screen a "profile" is a **viewer** (`Viewer`, `ViewerRepository` in `:data/profile`): a person, not a
sign-in. The provider sign-in (`Profile`) is called a "provider account" on screen. Viewers are stored in the
same encrypted DataStore as the sign-ins; viewer 1 always exists and owns whatever was saved before viewers did.

- Favourites, recents, watch progress and the last channel are per viewer (`viewer_id`). Recordings and
  hidden categories are the household's.
- A **limited** viewer sees only the categories listed for it in `viewer_allowed` (an allow list, so a
  category the provider adds later starts out blocked) and never a channel flagged `is_adult`. Turning the
  limit on allows everything whose name does not look adult (`ViewerRepository.looksAdult`), to be reviewed.
- The filter is in SQL (`LIVE_ALLOWED`, `VOD_ALLOWED`, `SERIES_ALLOWED` in `Daos.kt`, driven by `:filterId`,
  0 for no limit). Repositories read `ViewerRepository.who` themselves, so screens never pass a viewer and a
  list follows a change of viewer by itself. **Any new query that shows content must take `filterId`.**
  `CatalogueRepository.channel` is deliberately unfiltered (recording); viewer-driven code uses `allowedChannel`.
- A limited viewer's Settings tab has one row, Switch profile. Everything else there could undo the limit.
- Which viewer is in use is kept in memory only. At start, and after five minutes off screen
  (`RootViewModel.onBackOnScreen`), the app starts as the viewer set in Settings, else the last one; if that
  one has a PIN, `WhoScreen` is shown and nothing plays until it is entered. PINs are four digits, stored as
  PBKDF2 hashes; five wrong tries lock entry for a minute. There is no recovery: a forgotten PIN on the only
  unlimited viewer means clearing the app's data and signing in again.
- Once a build with viewers has run, do not install an older build over it: the older one can not read the
  stored profiles (it would treat them as corrupt and drop the sign-in) and has no database downgrade.

## Movies and series lists

Order (`VodSort`: as listed, top rated, newest release, A to Z) and a lowest rating are two chips above the
posters, kept in `AppSettings` per tab and applied in memory in `VodViewModel`. The release year comes from
the provider's date field, else from a year in brackets in the name (`releaseYear` in `XtreamMappers.kt`).
"Continue watching" lists what the viewer stopped part of the way through (`watch_progress`), the latest
first; a series is there while one of its episodes is unfinished. It is not filtered or reordered.

## Measured on the Cube (release build, 13 Dec 2026)

Cold start to first video frame about 1.2-1.3s; zap 690-820ms (H.264 1080p); guide open 95-130ms, 180-240ms
the first time after launch; guide scrolling 99th percentile frame 19ms with no missed vsync; 36MB XMLTV
(73k programmes kept) ingested in 15s in the background.

## Live pause and rewind

Live TV is saved to `cacheDir/timeshift` as it downloads (16 MB segment files, oldest deleted at the limit in
Settings, default 2 GB, or when under 400 MB of disk is free). The player reads `timeshift://` URIs through
`TimeshiftDataSource`. A raw transport stream cannot be seeked, so rewind and fast forward restart the player
at a byte offset looked up by arrival time; that takes about as long as a zap. So Rewind and Fast forward
are a search (`PlayerEngine.scan`): the position on the bar moves at 1×, 2×, 4× or 10× (one step per
press), and Play or OK restarts the player there. While it moves, the paused player is restarted at the new
offset to show a still, the next one only after the last was drawn (logged as `search: N stills in Nms`;
3-4 a second on the Cube). Video uses the same search by seeking to the nearest keyframe; for movies and
series each still is a new request to the provider after the last has closed, paced to about one a second
(measured 13 Dec 2026: 17 stills in 19 s on an HEVC movie, none refused). Changing channel deletes the
buffer. Setting the limit to Off plays straight from the network, as before. Measured with the buffer on:
zap 530-800ms, the same as without it.

## Recording

A recording is a copy of the one live stream `LiveBuffer` is already downloading (`LiveBuffer.copyTo`), so
it never needs a second connection. `Recorder` (`:app/playback`) owns the rules; `RecordingRepository`
and the `recording` table (`:data`) hold the list; files are `filesDir/recordings/<id>.ts`.

- **Record what is on:** OK twice on live TV. **Plan one:** OK on a programme that has not started, in the guide.
  The Recordings tab lists, plays, cancels and deletes them.
- Anything that would change the stream while recording (`Playback.guarded`) asks first. Recordings
  themselves are local files and may be played while another is being made.
- A planned recording is started by an exact alarm (`RecordingAlarmReceiver`) through `RecordingService`,
  a foreground service that only keeps the process, CPU and Wi-Fi alive. With the app off screen it
  records with no player at all (`PlayerEngine.capture`); if something else is on screen the viewer is
  asked, and it records after 30 seconds if nobody answers. Leaving the app mid-recording keeps the
  download and drops the picture (`detach`); coming back shows that channel again (`attach`).
- One recording at a time. It stops at the storage limit in Settings (default 4 GB, about 32 MB a minute
  of HD) or with under 500 MB of disk free; nothing is ever deleted to make room.
- Never `am force-stop` the app while testing this: it cancels the alarms. `adb shell am kill tv.bigclassic`
  kills the process and keeps them. Debug builds can plan a test recording from adb, which exercises the
  background path without touching the screen:
  `adb shell am broadcast -n tv.bigclassic/dev.iptiv.debug.DebugRecordReceiver --ei in 75 --ei for 40`
- Measured 13 Dec 2026: alarm woke a killed process, recorded 92 MB in 171 s with YouTube in the
  foreground, then stopped the service and released the connection.

## Not built yet

Recording does not: include what was already in the pause buffer when it starts, play a recording
that is still being made, or use USB storage.
There is no "all movies" list: order and rating apply to the category shown, and "Recently added" is the
latest 120. Finishing an episode does not offer the next one in Continue watching.
Channel renumbering and reordering (`channel_number` table exists, nothing writes it). Tunneled playback is
not enabled and has not been evaluated. Catch-up playback is wired (OK on a past programme of an archive
channel) but has not been tested against the provider. `M3uProvider` does not exist; only the seam for it.

## Acceptance targets

Cold start to video under 2s with cache; zap to first frame under 1s; guide open under 200ms; programme details
on focus within one frame; guide scrolling at a sustained 60fps; a 100MB XMLTV ingest with no OOM and no UI
impact; fully usable from cache with the network down.

## Phases

1. Skeleton, DI, profile entry, Xtream client and parsing tests, Room schema, catalogue sync
2. Player with TV remote behaviour, fast zapping, launch-to-last-channel, debug overlay
3. EPG ingestion and the Canvas guide with preview
4. Favourites, recents, search, settings, hidden categories
5. VOD and series, baseline profiles, benchmarks, polish

After each phase: build, install on the device, and give a short remote-control test checklist.
