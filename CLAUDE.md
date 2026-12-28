# Kids OS: developer notes

How it fits together, and the details that took a while to learn. (A box's own
notes, with household specifics, can live in `CLAUDE.local.md`, which is
gitignored.)

## Workflow

- **Branches**: `main` is development (a dev VM follows it), `stable` is what
  real boxes run. Test on the VM, then fast-forward `stable` to `main`.
- **Updates**: `tablet-update` (before GDM at boot, and by hand) fetches the
  branch, diffs, and re-runs only affected stages: a changed `stages/NN-*.sh`,
  the stages that install a changed `files/<name>` (by grep), stage 35 for
  `android/` and `files/themes/`. Stages that didn't finish are retried until
  they do (`/var/lib/tablet-os/update-pending-stages`). Every run writes
  `/var/lib/tablet-os/last-update` ("<epoch> <commit> <result>").
- **Stages must be idempotent** and safe to re-run while a kid is playing:
  never restart GDM while any user session is on screen (it ends the kid's).
- **Dev VM** (VirtualBox): EFI, VMSVGA 3D, USB multi-touch, SSH on a forwarded
  port. With Windows Hypervisor Platform, never take live snapshots (the VM
  hangs); snapshot only when powered off.

- **Stress testing** (dev VM): `tools/stress-bridge.py` (concurrent reads and
  writes, malformed input on every route, an idle-connection flood, stream
  start/stop; no 500s expected) and a monkey run over the kid apps (`monkey -p
  org.tabletos.home -p org.tabletos.movies -p org.tabletos.dance -p
  org.tabletos.paint ... --pct-syskeys 0 --pct-nav 0`), both with movie time on
  and paused; check `logcat -b crash` and `am_anr`.

## The pieces

- **Kid session**: GDM session `tablet-kiosk` → `tablet-kiosk-session` (Cage, with
  a pixman fallback if the GPU renderer dies) → `tablet-android` (Waydroid
  session, splash until `sys.boot_completed` and `ce_available`, installs newer
  app builds into this kid's Android, `show-full-ui`).
- **Accounts**: every kid is a password-less user in group `kidsos-kids` (a tap
  on the login screen logs them in). One kid: GDM TimedLogin straight into
  them. Several: the login screen lists them, each with a picture made from
  their theme and initial (`tablet-users-admin sync`). Each kid has their own
  Android data (`/var/lib/tablet-os/android-data[-<user>]`, symlinked from
  `~/.local/share/waydroid/data`).
- **Tablet Home** (`android/tablet-home`): device owner, lock task, the carousel,
  parent mode (`persist.waydroid.tablet_mode=parent`), floating home bubble,
  theme picker, the sleeping screen (polls the bridge's `/api/allowed`), the
  screen-sleep overlay (`ScreenReceiver`), the kid volume (`VolumeReceiver`)
  and the web page's carousel editor (`AppsReceiver`: every launchable app
  with a 64 px icon as base64 JSON in the result data; switches one in or
  out). These receivers require the DUMP permission (shell/system only);
  the bridge reaches them through root `.path` helpers (`tablet-volume`,
  `tablet-apps`, which also uninstalls an app the parent added: `pm list
  packages -3` only, never `org.tabletos.*`). They talk to whichever Android
  is running (the kid on screen's), so the page says whose it is. A changed
  list re-renders the carousel at once (a prefs listener).
- **Bridge** (`files/tablet-movies-bridge`, Python, user `tablet-movies`, port
  8766): Movies & TV, Dance, themes, schedules, history and the parents' web
  page (`files/movies-portal.html`). Android reaches it at 192.168.240.1;
  parent routes need loopback or the parent on the desktop; the web page
  needs a home-network client and the PIN. Per-kid state goes through
  `KidView` (lists) and `kid_settings` (schedule, overrides). The web page has
  bottom tabs (Home, Lists, Activity, Settings); Home has the TV's volume
  (LG: level and mute over SSAP `audio/*`; Roku: Volume keys only, no level),
  Settings → TV finds and chooses the TV (`choose_tv`, the same as Movies &
  TV setup) and pairs AirPlay in two steps (start: `tablet-airplay pair`
  waits on stdin; then the PIN), Settings → Power restarts or
  shuts down the box via the root `tablet-power` (.path unit; a running
  `tablet-update` finishes first), and has an optional daily restart
  (`cfg["daily_restart"]`, off by default): at its time, once nothing is in
  use (a kid on screen with the screen awake in tablet time, the parent on the
  desktop, a stream fetched in the last 2 min), for up to 3 h, else not that
  day; a box booted after that day's time counts as done
  (`daily-restart-last`). Settings also sets the box's time zone (root
  `tablet-timezone`, .path unit, `timedatectl`; schedules go by local time,
  and an installed box starts on UTC, so the Dell's bedtimes ran 5 h early
  until 2026-11-28); the bridge switches its own clock with `TZ` + `tzset`.
  Settings → Wait times sets `cfg["timings"]` (`/api/portal/timings`): the
  lockout after a Movies & TV or Dance pick (`cooldown`, 30 s) and the
  player's wait for an Android fix (`fix_wait`, 30 s). `cooldown` may be
  `"auto"`: the recommendation, from how long the chosen TV took to start its
  last 10 picks (`play()` times `start`/`start_dance`, `tv-starts.json` per TV
  serial): the slowest + 10 s, rounded up to 5 s, after 3 picks (30 s until then).
  AirPlay/Cast pick-up (2026-12-14, the Dell: Plex's transcoder stopped answering
  11 min into Clifford, `00680.ts` timed out, and 2 min later the LG reported
  `error` + `itemRemoved` and sat on its AirPlay screen, while `tablet-airplay`
  waited on): the helper now ends "failed" on those; `airplay_follow` then
  restarts a video that had played and failed >30 s from its end with a fresh
  transcode from 5 s before where it stopped (`stream_start(offset=)`: Plex
  `offset`, no `copyts`; Jellyfin `StartTimeTicks`), at most 3 times per pick,
  under the same checks as the next episode (`still_wanted`).
  Holiday sections (`cfg["holidays"]`, shared; defaults Easter 03-20–04-25,
  Halloween 10-01–10-31, Christmas 12-01–12-31 until first changed; an empty
  list stays empty): a title's `holiday` id hides it outside those month-days
  (an end before the start wraps New Year) in `GET /movies`, `start` and
  `play_local`; `GET /movies` sends the sections on today and the app shows
  each under its heading first. Deleting a section untags its titles in every
  kid's list. The in-app parent setup reads `GET /movies`, so it lists only
  titles in season; the web page lists them all. Minute-by-minute usage, history, TV
  volumes and loudness live in their own files (config writes re-trigger the
  login-screen sync). Usage isn't counted while the screen sleeps
  (`tablet-parent-switch` keeps `/var/lib/tablet-movies/screen-dark`, "<idle
  since> <dark since>", fresh while dark; the idle stretch before it is taken
  back off) or while the sleeping moon is up.
- **Watching on the tablet**: while movie time is paused or no TV is set up
  (`tablet_mode`, `"local"` in `/api/movies` and `/api/dance`), picks play on
  the tablet. `POST /api/play-local/<key>` / `dance-local/<id>` check tablet
  time and the list. Netflix titles are dimmed (TV only).
  - **Plex** plays in Movies & TV's own `PlayerActivity` (themed "Here it
    comes!" until the first frame, big 🏠 and ⏸/▶, no seek bar; a show goes on
    to its next episode in order via `POST /api/hls-next/<session>`, while
    tablet time and the list allow; a movie goes back to the posters). The bridge streams it: `/api/hls/<session>/…` passes
    each HLS request to the server's universal transcoder as the kid's profile
    (offset 0, screen-sized, ≤3 Mbps h264/aac), so no Plex token reaches
    Android. The transcoder answers `start.m3u8` with a bare 400 unless
    `decision` was asked first with the same query. The player is a
    SurfaceView with its own MediaPlayer on a separate thread, never a
    VideoView: Android's software h264 decoder can hang while flushing, and
    VideoView's `reset()` on the UI thread then froze the whole app (ANR).
    A hung decoder also blocks every later video, so the player watches for
    it (a MediaPlayer call stuck 10 s, no picture 25 s after prepared, a
    release that never returned) and asks the bridge (`/api/android-fix`,
    kid route) for a fix by root `tablet-android-restart` (.path unit):
    first `media` (kill the OMX HAL and `media.swcodec`; init restarts them;
    not mediaserver, which stayed unregistered), then the video starts over
    with a fresh transcode; if that fails, "Oops! A system restart is
    needed" and `restart` (the Waydroid container; `tablet-android`'s loop
    brings Android back under the splash). Rate-limited (1 min / 10 min),
    only while a kid is on screen; the last fix shows on the web page.
    Before acting, the fix saves a snapshot (Android's log, and for `media`
    `dumpsys media.player` and `debuggerd -b` of mediaserver and the OMX HAL)
    in `/var/lib/tablet-os/android-fix-logs/` (last 10), since a restart
    wipes the log. The player waits `cfg["timings"]["fix_wait"]` s (30 by
    default; the bridge sends it in the POST answer) for the answer; a
    wedged mediaserver can make the snapshot alone take ~40 s. As of 2026-12-10 the freeze (6 in ~34 plays: a Plex pick
    after a stopped one, after YouTube Kids, or a show's next episode) didn't
    reproduce on demand (the same sequences all played), and the `media` fix
    helped once in 5: the restarted video's first call then hung too.
    The Plex Android app
    can't be used: none of its links start a title (tested on the Dell).
  - **Dance** hands the song to YouTube Kids (one song, no party):
    `https://kids.youtube.com/watch?v=<id>` starts it at once (youtube.com
    links don't resolve there).
    YouTube Kids opens in its own fresh task (`NEW_TASK | CLEAR_TASK`):
    stacked inside Dance's task, a paused YouTube Kids came back when Dance
    later finished (a TV pick), autoplaying with no shield and no home
    button (2026-11-20). The players (`PlayerCover.PLAYERS`) are on the
    lock-task allowlist only during a hand-off: Dance sends an ordered
    broadcast to Tablet Home's `PlayerCover`, which allows them and answers,
    and only then opens YouTube Kids; Tablet Home back on screen takes them
    off again, which makes Android clear their tasks. Dance's 🏠 goes home on
    purpose (finishing alone shows whatever task is next). `PlayerCover` then: a themed overlay swallows every tap until media sound has
    run 1.5 s, with the floating home button (`HomeBubble`) on top while the
    player is open; after 90 s with no sound it says to tap home. For YouTube
    Kids the overlay then turns clear but stays, still swallowing taps (its
    own screen leads to other videos), so only 🏠 works (a swallowed tap
    bounces it). The song is over once media sound has run about its length
    (`seconds` from Dance) and then stops 2.5 s, or at length + 60 s (ads),
    or after 60 s of silence: the media key pauses YouTube Kids and Dance
    (`back`) comes back to the front.
- **Paint** (`android/paint`): fill/brush on coloring pages or blank paper,
  undo (wipe included), each page's painting saved in the kid's Android. The
  bridge downloads each page once, makes it pure black lines on white
  (threshold 170, lines thickened so fills don't leak) and keeps it in
  `/var/lib/tablet-movies/coloring/`. Sources: **Crayola's free coloring pages**
  (personal use, so downloaded to the box only, never committed or shown in
  the README; page names from their sitemap, cached a week; the picture is the
  one `coloring-page-images/` image on the print page), ids `c-<name>`;
  Openclipart (public domain) ids are numbers; the parents' own pages (a link
  or a file upload, SVG via rsvg-convert) are `u<12 hex>`. A Crayola starter
  set is added on first run (`coloring_starter`: 2 replaced the first
  Openclipart set). Parents manage the shared list on the web page's Coloring
  tab. publicdomainpictures.net search is behind a Cloudflare challenge, but
  its picture links work through "Add your own page".
- **Bluey colouring sheets** (Paint): bluey.tv's free printable sheets, ids
  `b-<yyyy>-<mm>-<file name>`. The index (bluey.tv/colouring -> each /make/ page's
  PDFs, `bluey-sheets.json`, a week) is searched for "bluey" (web page: "Bluey
  sheets" button), or a /make/ or PDF link is pasted. PDFs become pictures with
  `pdftoppm` (parents' own PDFs too); a frame most of the way round the page is
  trimmed (`coloring_unframe`). Personal use: on the box only, never committed.
- **Games** (`android/games`, org.tabletos.games; was "Bluey Games", then
  "Minigames" until 2026-12-10; added 2026-12-05): web games the parents approved (`cfg["games"]`, shared; ids
  `g<10 hex>` of the URL). The catalog (`games_catalog`, each source cached a
  week): bluey.tv/play's games (`bluey-games.json`: each page's
  `data-game-launcher-src`, a CBeebies embed or, for Bluey's Library, a relative
  link to bluey.tv's own `/blu-library-src`, whose tag.aticdn.net tracker is
  blocked) and cbeebies.com/play's (`cbeebies-games.json`: the page's
  `embed.cbeebies.com/<game>/`; Hey Duggee, Sarah & Duck, Go Jetters, Andy's),
  nick.com/games/all-games' Nick Jr. ones (`nick-games.json`, `NICK_SHOWS`
  prefixes only: no SpongeBob/Loud House/Turtles; the game runs on its own
  nick.com page, which loaded no ad servers when checked 2026-12-05, and its
  files also come from assets.nick.com and images.paramount.tech: the game's
  `sites`) and kids.lego.com's (`lego-games.json`: each page's
  `minigames.thelegogroup.com/<game>/` only: its Unity games on their own
  kids.lego.com pages say "Device not supported" in Android; checked
  2026-12-05), the same game once; grouped by `show`
  on the web page. Pictures are the pages' og:image, kept in `game-thumbs/`.
  The WebView is locked to the game's host (and subdomains), and pages to the
  game's own path; files may also come from the game's `sites`; other
  navigations and other hosts' subresources are refused, no pop-ups, downloads,
  dialogs or
  permissions; 🏠 closes the game, 🏠 again goes home. **Apps moved into
  Games** (2026-12-10): the web page's Apps tab has "In Games" next to each
  app's home-screen switch (`tablet-apps games|ungames`, `AppsReceiver --ez
  games`); Tablet Home keeps them in prefs `in_games` (per kid), off the
  carousel and on the lock-task allowlist. An app is in one place: on the home
  screen, in Games, or off. Games reads the list from Tablet Home's
  `GamesProvider` and opens one through its invisible `LaunchActivity` (both
  behind the signature permission `org.tabletos.permission.GAMES`), which
  checks it, reports it to the history and floats the 🏠 bubble over it; the
  apps come first, before the web games. Only official sources
  whose game pages have no ads go in (the lock would strip a site's ads):
  NuMuKi/plays.org (unlicensed Disney copies, ads) were declined; PBS Kids and
  Sesame Street are in the PBS KIDS app already. DisneyNOW (shows) was dropped
  2026-12-05: its episodes need Widevine, Waydroid has only ClearKey, and the
  parents chose not to add a host-side Chrome player for it. The icon is an original
  balloon + game pad; anything Bluey on screen is the sites' own, fetched to
  the box, never committed.
- **Jellyfin** (next to Plex; either or both): linked with a Jellyfin user's
  name and password (web page Settings, `--jellyfin <server> <user>`); only the
  token is kept (`cfg["jellyfin"]`). Its titles are `jf<item id>` on the
  lists (`is_jf`), with `"source": "jellyfin"`. Tablet and AirPlay streams:
  `/api/hls/<session>/start.m3u8` is Jellyfin's `master.m3u8` (h264/aac,
  MPEG-TS, StartTimeTicks 0); its playlists link relatively *with a query*
  (`main.m3u8?…`, `hls1/main/0.ts?…`), so `stream_get` passes the query on
  and the token goes in the Authorization header, never in a link. Stop is
  `DELETE /Videos/ActiveEncodings`. On a Roku, or an LG without AirPlay, the
  TV's Jellyfin app is opened (Roku deep link `launch/592369?contentId=`;
  LG `org.jellyfin.webos`) and sent `PlayNow` through `/Sessions` (it must be
  signed in as the same user); not yet tried on a real TV. Shows with no
  Jellyfin poster get one made from their wide art (purple strip). Tested
  2026-11-21 on the dev VM against Jellyfin 12.4 (`apt` from
  repo.jellyfin.org, test media in `/srv/media`, user `kids`).
- **Other TV kinds** (`OTHER_TVS`; Roku and LG are the tested ones): Samsung,
  Google TV / Android TV (`googletv`), Chromecast / Cast built-in (`cast`),
  Vizio, Fire TV, Apple TV. **Built from each platform's documented protocol,
  never tried on a real TV of these kinds** (the README says so; 2026-11-21
  tests: a fake Samsung on loopback, the VM's own Android over adb standing in
  for a Fire TV, a read-only Cast status from the household LG, which also
  answers Cast). Each kind has power / home / Netflix / YouTube / now / volume
  (`other_*`); Plex and Jellyfin go out as the bridge's own HLS stream through
  `tv_player()` (the same following as the LG's AirPlay, `airplay_start`):
  Cast for googletv/cast/vizio (`tablet-cast play`, Default Media Receiver),
  AirPlay v2 for Samsung (as the LG), classic AirPlay for an Apple TV
  (`TABLET_AIRPLAY_MODE=classic`); a Fire TV uses its Plex app (Companion, as
  the LG fallback) or Jellyfin app (remote control). Discovery adds SSDP
  (Samsung `RemoteControlReceiver`, DIAL for Fire TV: description manufacturer
  Amazon) and the helpers' mDNS scans (`tablet-cast discover`, `tablet-airplay
  scan`), first match per IP wins in the order Roku, LG, Samsung, Cast, Apple
  TV, Fire TV. Pairings after choosing (`TV_PAIRINGS`, web page two-step,
  `pair_command`): `airplay`, `companion` (Apple TV), `remote` (Google TV's
  remote protocol, androidtvremote2; certificate in
  `/var/lib/tablet-movies/googletv`), `vizio` (SmartCast token). Samsung's token
  (Allow on the TV) and a Fire TV's adb authorization happen when it's chosen.
  adb runs its own server on port 5039 with keys under the bridge's state.
  Helper venv `/opt/kidsos-cast` pins pychromecast 14.1.1 and
  androidtvremote2 0.3.2. `--tv discover|status|pair <what>|stop` is the
  on-box tester.
- **Posters from TMDB and OMDb** (optional; the parents' own free keys in
  `cfg["posters"]`, web page Settings): for Netflix titles and titles a server
  has no poster for (`poster_lookup`: TMDB, then OMDb, closest name only, then
  the old fallbacks: TVmaze for Netflix shows, the wide-art composite). Saving
  a key re-fetches the cached Netflix and Jellyfin posters. TMDB's terms need
  the "uses the TMDB API but is not endorsed" line (README, web page). IMDb has
  no public API (and forbids scraping), so it isn't used.
- **Loudness**: Plex is far quieter than YouTube (2026-11-20, ebur128 on the
  transcoder's output: a Bluey episode -32 LUFS, Despicable Me -18; YouTube
  Kids logs songs at -14 to -24). The transcoder's `audioBoost` changes
  nothing. So the bridge meters every Plex stream's audio as its segments
  pass (`Meter`: ffmpeg `ebur128` on a pipe, from stage 36) and keeps each
  title's and show's loudness (`loudness.json`); Movies & TV's player asks
  `GET /api/hls-gain/<session>` and boosts (`LoudnessEnhancer`) or softens
  toward -18 LUFS. On the TV only its volume can help: on an LG the bridge
  keeps a volume per kind (Plex/AirPlay, Netflix, YouTube) from what the TV
  was at while that kind played, and sets it before the next pick of that
  kind (`tv-levels.json`, the web page can edit or switch it off).
- **Carousel**: big ◀ ▶ arrows under the middle tile's corners (level with
  the theme button; at the screen's sides they covered the peeking tiles)
  move one tile, fading out at the ends, as well as swiping.
- **Grid or carousel**: the round button bottom left on the home screen
  swaps the carousel for a grid (up to 4 across, scrolls if they don't fit)
  and back; it draws the other layout. Tablet Home prefs `layout`, so per kid.
- **Carousel order** (the grid's too): the app opened most recently first (Tablet Home prefs
  `used_<package>`, so per kid). `BUILT_IN` packages (ours, plus Khan Academy
  Kids) are switched on once when first seen.
- **Favorites** in Movies & TV: titles the kid picked twice or more in the last
  30 days come first (up to 8); the web page has a "This week" card
  (`/api/portal/week`).
- **Parent switch** (`files/tablet-parent-switch`, root, evdev): corner taps /
  key combo end the kids' sessions (SIGTERM everything but
  `gdm-session-worker`; `loginctl terminate-user` would break GDM), restarts GDM
  for pending login-screen changes when the screen is free, and does screen
  sleep.

## Hard-won details

- **Plex on a Roku**: a remote `playMedia` only plays cleanly right after a fresh
  start with a profile picked on Plex's "Who's watching?" screen (with Plex
  "Automatically sign in" off). So: ECP Home, launch Plex, wait for the
  companion port, Select, then `playMedia` with the profile's server token and
  a play queue. With a token to an already-open Plex it shows the user screen
  over the video; without one, a managed profile ignores it. Offset 0 is taken
  as "resume", so a watcher seeks to 0 if playback starts >15 s in.
- **Roku ECP** needs "Control by mobile apps: Default" (Limited blocks
  keypresses, app lists and `/query/media-player`). `media-player` state and
  position are the only reliable "is it really playing" signal; Plex's own
  timeline `location` always says "navigation".
- **Netflix**: `launch/12?contentId=<id>&mediaType=series|movie`; it resumes, so
  the bridge rewinds (Rev x3, then Play as soon as `media-player` shows the
  position under 3 s or stopped near 0; ~position/5 is only the fallback
  limit) when it starts >15 s in. A show plays a random episode (not last
  time's) on every TV kind: the episode numbers are on the show's public title
  page (`"__typename":"Episode","videoId":N`, near the end, which often arrives
  cut off, so up to 3 reads; `netflix-episodes.json`, a week, read ahead at
  start); the Roku gets `mediaType=episode`. An episode's `title/<id>` link
  redirects to its show, so adding one keeps the show's number (Go Dog Go was
  saved as S1E7 and always played it).
  Title, art and show/movie come from the public title page (og: tags; the
  TVSeries marker is ~2 MB in, read incrementally). That art is wide, and the
  title's own portrait boxshot isn't on its page, so shows get their poster
  from TVmaze (`api.tvmaze.com/search/shows`, no key; best match only if the
  name is close). Movies, or shows TVmaze can't match, fall back to the wide
  art composited onto a 2:3 card.
- **Kid lists** (Movies & TV, Dance) have a `ScrollRail` on the right (▲, a
  draggable track, ▼), so a kid can scroll without touching a poster. The
  same class is copied into each app's package, so keep the copies in step.
- **YouTube** (Dance): `launch/837?contentID=<id>` opens on a profile picker
  ~15-25 s later; Select there, never while playing (OK = pause). Ads run on
  their own position counter before the song; YouTube's position stops a few
  seconds short of the listed length. Song lists come from `yt-dlp
  --flat-playlist` on a channel (one request, no downloads); single-video
  extraction trips YouTube's bot check and isn't used (title via oEmbed,
  length from the watch page when present).
- **Android audio**: `DISALLOW_ADJUST_VOLUME` is enforced with AudioFlinger
  master mute, i.e. no sound at all. Don't use it. Also set ALSA and the
  kid's PipeWire sink to 100% so Android's volume is the only control.
- **Touch panels** that report a pen "Stylus" without resolution are ignored by
  libinput: reclassify with udev (`90-kidsos-touchpanel.rules`, generated by
  stage 40 from `/etc/tablet-os/touch-panels.conf`: `as-touch`). Some report
  20-35 ms lifts mid-drag, which Android sees as taps: `tablet-touch-debounce`
  grabs the panels marked `debounce` there and re-emits a clean uinput
  touchscreen. Kids OS is meant for any PC: keep hardware specifics in such
  lists or in detection, never hard-coded for one box.
  `tablet-hardware-check` (stage 40; runs before install too) tells an
  installer what their PC needs (`--touch` counts mid-drag blips).
- **Ad blocking**: `files/kidsos-adblock.hosts` (stage 70) goes into
  `/etc/hosts` between markers as 0.0.0.0/::, which Waydroid's dnsmasq
  (`--conf-file=/dev/null`, still reads /etc/hosts; SIGHUP re-reads) and
  resolved both answer from. Only pure ad/promo/analytics names (exact, no
  wildcards). Budge's games (2026-12-10) have no ad SDK: their "ads" are
  Budge's own cross-promotion and subscription screens from
  `*.budgenetwork.com`, which also serves the games' content, so it isn't
  blocked. Paid content isn't unlocked (owner asked; declined).
- **needrestart** (run by Ubuntu's nightly unattended-upgrades) restarted
  `waydroid-container` and the `tablet-*` services after a library upgrade,
  ending the kid's Android mid-play (Dell, 2026-12-10 06:25, twice). Stage 90
  excludes them (`/etc/needrestart/conf.d/90-kidsos.conf`); they pick up new
  libraries at the next boot.
- **loginctl** prints `-p` properties in its own order: parse `key=value`.
- **Cage 0.1.5** (Ubuntu 24.04) has no wlr-output-power-management, so screen
  sleep is a black Android overlay rather than monitor power-off.
- **Android "restricted networking mode"** can cut apps off from the bridge;
  stage 35 turns it off.
- **Waydroid headless** (first boot, no session): needs Cage's headless backend,
  pixman, `dbus-run-session`, its own `XDG_RUNTIME_DIR` and a placeholder
  `pulse/native`; the boot animation is sized from the monitor's native mode.
- **GDM on Ubuntu** reads `/usr/share/gdm/dconf` (not `/etc/dconf/db/gdm.d`);
  the login background is a patched Yaru gresource via `update-alternatives`;
  Plymouth's theme also goes through `update-alternatives` + `update-initramfs`.
- **ARM apps** need libndk (casualsnek/waydroid_script, pinned); libhoudini
  builds expire.
- **Widevine L3** (stage 30, same waydroid_script, 2026-12-28): Netflix
  Playground (`com.netflix.kids`) said "not compatible" with only ClearKey.
  Installing restarts the container, so it waits for a boot with no session
  up (the stage exits 1 and tablet-update retries). L3 only; no L1 on Waydroid.
- **Cloudflare-fronted Plex servers** reject Python's default user agent.
- **LG webOS TVs** (`cfg["tv"]["kind"] == "lg"`; Roku is the default): SSAP over
  a WebSocket (wss 3001, else ws 3000; a minimal stdlib client in the bridge),
  found by SSDP `urn:lge-com:service:webos-second-screen:1`. Choosing one
  pairs (Accept on the TV; the client key goes in the config, never to
  Android). Netflix: `launch netflix` with `contentId
  m=https://www.netflix.com/watch/<id>&source_type=4`; YouTube:
  `youtube.leanback.v4` with `contentTarget https://www.youtube.com/tv?v=<id>`;
  Plex (`cdp-30`): close, launch, ENTER on "Who's watching?", then Companion
  playMedia directly (ports 32500/8324) or relayed by the server
  (`/clients` by IP), then seekTo 0. Buttons go over the pointer socket.
  Play state is `com.webos.media/getForegroundAppInfo`; the LG gives no
  position, so there's no Netflix rewind and a dance party plays only its
  first song. `--lg` is the on-box tester. On a real LG (NU710BAUA,
  2026-11-09): pairing, buttons, Netflix and YouTube work; **Plex doesn't**.
  Its webOS app has no Companion port, no GDM reply, isn't in the server's
  `/clients` and has no remote-control setting; the phone app casts to it
  only over **AirPlay** (the TV's foreground app is `airplay`; Accept + code
  once per device). ENTER 12 s after launch came before "Who's watching?".
  - **So Plex on an LG goes over AirPlay** (`files/tablet-airplay`, venv
    `/opt/kidsos-airplay`, pinned pyatv 0.18.0 + srptools 1.0.1: 2.0 breaks
    pairing). The bridge sends the TV the same HLS stream as the tablet's
    player (1080p, 8 Mbps, from the start, the kid's profile) and lets only
    that TV fetch only that stream. Pair once: `--lg airplay-pair` (PIN on
    the TV; credentials in `cfg["tv"]["airplay"]`, never in a reply).
    Unpaired, the old Plex-app route is the fallback. Roku is unchanged.
    A TV's stream asks as "Plex for Android": as Plex Web the transcoder
    gives HLS MP3 audio (whatever the profile extra says), silent on the LG.
    And with `directStream=0`: direct stream passed some files' own video
    through (Toy Story 5, 1924x1040, 2026-11-26), which the LG took and then
    reported an error without fetching a segment.
    The LG ignores pyatv's unicast `hosts=` scan; scan the network.
  - The LG is AirPlay video v2 only: `POST /play` is a 404. What works (as
    macOS does it, cf. pyatv PR #2941): a second SETUP for a remote-control
    stream (type 130, controlType 1), then `POST /command` with
    `insertPlayQueueItem` (mediaType "streaming" for HLS), `actionAtItemEnd`,
    `setRate`; reports come back as `/command` on the event channel.
    Closing the connection stops playback (that's Stop). At the end of a
    show's episode (`itemPlayedToEnd`, or "stopped" within 15 s of the end)
    the bridge sends the next one, unless there was a newer pick, a pause or
    the kid's time ran out. On a Roku, Plex's own app autoplays the next one.
