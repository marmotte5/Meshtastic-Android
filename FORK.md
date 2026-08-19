# FORK.md

Divergences of this fork from upstream [`meshtastic/Meshtastic-Android`](https://github.com/meshtastic/Meshtastic-Android).

Purpose of the fork: a phone-based offline map for hiking in French Guiana. A ~400 MB SCAN 25 / Plan IGN `.mbtiles`
file, no network in the field, and a non-technical second user who must be able to open the app and see the map with
no setup.

Licence: GPL-3.0, same as upstream. If an APK is distributed, the sources must be published with it.

Trademark: "Meshtastic" is a registered trademark. The app name and `applicationId` are unchanged so far, which is
fine for personal use. They must be changed before any distribution beyond that.

## Divergences

| # | Area | Change | Upstreamable |
|---|------|--------|--------------|
| 1 | Offline map persistence | Imported custom tile providers and the active layer now survive an app restart. | **Yes** — pure bug fix, no fork-specific behaviour. |
| 2 | Offline map priority | On start-up, an imported local (MBTiles) provider is selected automatically when no valid saved selection applies. | No — deliberate product choice for this fork. |
| 3 | Bluetooth-only connections | The transport selector is hidden and the Connections pane is pinned to BLE. | No — upstream deliberately supports three transports. |
| 4 | Compass shortcut on the map | A map toolbar button opens the existing compass straight onto the favourite node. | Possibly — the `openCompass` route flag is generic; the map button is opinionated. |
| 5 | Map control legibility | Map buttons pin an explicit 44dp touch target and a 26dp glyph. | **Yes** — it brings the controls up to the project's own documented minimum. |
| 6 | IGN Géoportail tile sources (fdroid) | Plan IGN and IGN aerial imagery added to the osmdroid map, listed first. | Possibly — keyless public sources, but France-specific. |
| 7 | MBTiles as an overlay (fdroid) | The imported archive draws above the base map, transparent where it has no tile, instead of replacing it. | Possibly — the layering is generic; "always on top" is a fork choice. |
| 8 | 24-hour position tracks | Recent positions of yourself and favourites are drawn as coloured lines on the map. | Possibly — useful generally, but the fixed 24h window is opinionated. |
| 9 | Hard-coded landmarks | Four fixed camps and trailheads for this trip are always on the map, with bearing and distance. | No — trip-specific data compiled into the app. |
| 10 | French map and navigation labels | Map controls and the navigation bar carry captions, in French, at the bottom of the screen. | No — upstream is localised through Crowdin, not hard-coded strings. |
| 11 | Morpho branding and launcher icon | App name and icon replaced. | No — fork identity. |
| 12 | LeakCanary removed | The debug build is the field build here, so the leak watcher is dead weight. | No — upstream wants it in debug builds. |
| 13 | Alarm-stream sound for favourites | A favourite's message plays on the alarm stream when the screen is off. | No — deliberately louder than a normal notification. |
| 14 | Automatic retry of undelivered messages | A failed direct message to a favourite is resent when that node is heard from again. | Possibly — see below; the mechanism is general, the favourites-only scope is a fork choice. |
| 15 | Return to camp | A map button gives bearing and distance back to the nearest base camp, measured from the phone's own GPS. | Partly — the compass/`Node` decoupling is upstreamable on its own; the hard-coded camps are not. |
| 16 | Landmark distances measured from the phone (fdroid) | The distance and bearing in each landmark marker's title now come from the phone's GPS rather than our node's last reported position. | **Yes** — the phone's fix is fresher and more accurate; nothing here is trip-specific. |
| 17 | Own position shown by default | The my-location marker is on from the moment the map opens, with the keep-screen-on flag decoupled from it. | Possibly — the default is opinionated; decoupling the screen flag is a fix in its own right. |
| 18 | Today's track | A toolbar button draws where the phone has been today, recorded every 2 min 30 by the service and wiped at the day's turn. | Partly — the `holdsLocationAccess` gate is general; the interval and daily wipe are this trip's shape. |
| 19 | Offline archive coverage | The map-style dialog reports the imported archive's zoom range and which landmarks actually have a tile. | Possibly — reading real coverage rather than declared `bounds` is general; checking it against this trip's landmarks is not. |
| 20 | Heading arrow from the magnetometer | The map's direction arrow is drawn from the phone's compass rather than the GNSS course over ground, so it works standing still. | **Yes** — osmdroid's own arrow has this weakness for everyone; nothing here is trip-specific. |
| 21 | Durable diagnostic journal | A small rotating file records connection transitions, wake-lock lifetime, service types and GPS outcomes, and is prepended to the log export. | **Yes** — the exported logcat is scoped to the live process and cannot describe a restart, for anyone. |
| 22 | Wake lock renewed rather than left to expire | The mesh service's partial wake lock is re-armed every 10 minutes instead of lapsing 30 minutes after the last app open. | **Yes** — upstream bug; the lock is acquired with a timeout and never renewed. |
| 23 | Foreground service type never narrowed | A start command arriving while the app is backgrounded no longer strips `location` from a service already holding it. | **Yes** — upstream bug; a reboot silently ends background location work until the app is reopened. |
| 24 | Own node's mesh track no longer drawn | The map draws today's phone track for yourself and mesh tracks only for favourites. | Partly — the duplication is specific to this fork having added a phone track; the rolling-window fix is general. |
| 25 | Position fused from both receivers | Where the user is comes from the phone's GPS and the node's, combined by inverse-variance weighting with staleness discounting. | **Yes** for the combiner and the accuracy estimator; the map wiring is this fork's. |

### 6. IGN Géoportail tile sources, and why the map is moving to osmdroid

On-device testing settled a question left open since the start of this fork: **the Google flavor renders nothing at all
without a valid `MAPS_API_KEY`** — not just Google's own base tiles, but every `TileOverlay`, which is how both the
imported MBTiles map and any custom online source are drawn. The earlier assumption, that switching the base map to
`MapType.NONE` made the key irrelevant, is wrong.

The evidence: with the placeholder key the map shows the Google logo and scale bar but no tiles; adding IGN Géoportail
as a custom URL source renders nothing either, while the exact same tile URL fetched directly returns a valid PNG. So
the URL is good and the SDK is the blocker.

That leaves two ways out. A real Maps API key is free at this usage (10,000 map loads/month, far above two hikers) but
requires a Google Cloud billing account with a payment card. The alternative is osmdroid, already used by the `fdroid`
flavor, which needs no key at all and reads both MBTiles archives and WMTS sources natively — a better fit for an
offline-first map than Google Maps turned out to be.

This fork takes the osmdroid route. Step one, here: Plan IGN and IGN aerial imagery as keyless WMTS sources, listed
first so the app opens on them.

Note for anyone with an existing install: `MapPrefs.mapStyle` stores a positional index into `mTileSources`, and
inserting two entries at the front shifts the saved value. A previously selected style will come back as a different
one, once.

Still to come: porting the MBTiles import — which lives only in the Google flavor — onto osmdroid, and the compass
shortcut with it.

### 4. Compass shortcut on the map

The compass itself is upstream's, and it already does the hard part: it reads the phone's magnetometer, so the arrow
points where to walk rather than showing a bearing relative to north, and it reports distance, alignment, and the
degraded cases (no magnetometer, no location permission, location off, no fix). Nothing here reimplements it.

What the fork adds is reach. Upstream's path is: node list → find the right node → open it → tap the compass. This
adds a toolbar button on the main map that lands on the compass in one tap:

- `NodesRoute.NodeDetail` gains `openCompass: Boolean = false`, and `NodeDetailScreen` opens the compass overlay once
  the node has loaded when it is set.
- `MapViewProvider.MapView` and `LocalMapMainScreenProvider` gain a `navigateToNodeCompass` callback, defaulting to
  plain node details so nothing else has to change. The osmdroid (fdroid) provider accepts it and ignores it.
- The button appears only when a favourite node has a known position, so it is never a control that does nothing.

Targeting is by **favourite node**, not a hard-coded node number: mark the companion's device as a favourite once,
and it stays changeable in the field without a rebuild. If several nodes are favourited, the first with a position
wins — fine for a two-person trip, worth revisiting for a larger group.

### 5. Map control legibility

`MapButton` sets its touch target and glyph size explicitly instead of inheriting Material's defaults, which left the
map controls below the 44dp minimum in `.skills/design-standards`. Buttons are now 44dp with a 26dp glyph.

Sized to 44dp and not the roomier 48dp on purpose: `HorizontalFloatingToolbar` does not scroll, and a fully-populated
map toolbar (compass, find-favourite, filter, map type, layers, site planner, location) at 48dp overflows a 360dp-wide
screen and clips its last buttons. 44dp meets the standard and still fits. If the toolbar ever gains horizontal
scrolling, 48dp becomes the better value.

Deliberately **not** changed: the icon glyphs themselves. Which symbols read as unclear is a judgement that needs eyes
on a real screen, and swapping artwork blind would trade a known set of icons for an unverified one.

### 1. Offline map persistence (bug fix)

Symptom: after every app close, the imported `.mbtiles` had to be re-imported and its layer re-enabled by hand.

Two independent root causes, each sufficient on its own:

- **The provider list was lost on every cold start.** `CustomTileProviderRepositoryImpl` read
  `MapTileProviderPrefs.customTileProviders.value` in its constructor. That flow was a `StateFlow` seeded with `null`
  while the real value arrived asynchronously from DataStore, so the constructor always read the placeholder and cached
  an empty list, permanently. The next edit then persisted a list built on that empty baseline, **destroying** the
  stored providers rather than merely failing to display them — and orphaning their ~400 MB files in internal storage.
- **A local provider's selection could never be restored.** `MapViewModel.loadPersistedMapType()` matched the saved
  selection with `it.urlTemplate == savedCustomUrl && isValidTileUrlTemplate(savedCustomUrl)`. An imported MBTiles
  provider has an empty `urlTemplate` and is persisted by its `file://` URI, which contains no `{z}/{x}/{y}`, so both
  conditions were always false. The fallback branch then actively cleared the stored preference. The renderer
  (`MapView.kt`) resolved the same selection correctly, so the two paths disagreed.

Fix:

- `MapTileProviderPrefs.customTileProviders` and `GoogleMapsPrefs.selectedCustomTileUrl` /
  `selectedGoogleMapType` are plain `Flow`s instead of `StateFlow`s. A `StateFlow` has to invent an initial value, and
  callers cannot tell that placeholder apart from a genuine "nothing saved".
- `CustomTileProviderRepositoryImpl` keeps a nullable cache — `null` meaning "not read yet" — publishes only once the
  store has answered, and serializes read-modify-write cycles behind a `Mutex`.
- Selection resolution lives in `CustomTileProviderConfig.selectionKey` / `matchesSelection`, used by both the restore
  path and the renderer so they cannot drift apart again.
- `MapViewModel.restoreMapSelection()` awaits both stores before deciding, and only clears a stored selection once the
  provider list is known to be loaded.
- Fixed along the way: editing a provider left the persisted selection pointing at a stale key, so the layer was
  dropped on the following start.

Also removed: `feature/map/src/androidUnitTestGoogle/` (`MapViewModelTest`, `MBTilesProviderTest`). Those files sat in
a source set no Gradle task builds, targeted an `org.meshtastic.feature.map` package that does not exist, and used a
`MapViewModel` constructor signature several parameters out of date. They never compiled or ran — which is how this
bug shipped. Replacement tests live in `androidApp/src/testGoogle/`, the source set that is actually wired up.

#### Follow-up: the same trap caught a third call site

Found on hardware after the first fix shipped: `MapTypeDropdown` marked the active layer with
`selectedCustomUrl == config.urlTemplate`, so an imported MBTiles provider never showed its checkmark. The selection
itself worked — the map rendered the offline tiles — but the menu said otherwise, which reads as a broken import.

`selectionKey` / `matchesSelection` existed precisely to stop this, and were applied to the renderer and the restore
path but not to the menu. The lesson is that adding the shared helper is not the fix on its own; every existing
comparison has to be swept. A sweep for `urlTemplate ==` / `localUri ==` now confirms the menu was the last one, and
`CustomTileProviderConfigTest` asserts the invariant a local provider's selection key is never its `urlTemplate`.

### 2. Offline map priority (fork behaviour)

`MapViewModel.restoreMapSelection()` selects the first local provider when there is no usable saved selection, so the
app opens on the offline map with no network and no user action.

Trade-off, stated plainly: while an MBTiles provider exists, a deliberate switch to a Google base map does not survive
a restart — the offline layer wins again on the next launch. That is intended here (the app must always come up usable
in the forest). To soften it, drop the `offlineProvider` branch in `restoreMapSelection()`; restoring an explicit saved
selection keeps working without it.

### 14. Automatic retry of undelivered messages

Upstream already retries the leg it owns. `SendMessageWorker` keeps trying until the packet is handed to your own
radio, so a phone with Bluetooth off or a radio out of reach recovers on its own. Once the radio accepts the packet the
worker marks it `ENROUTE` and stops — whether it ever reached the recipient is the mesh's business, reported later as
an ack or a routing error.

Nothing retried that second leg. On a walk where two people separate for hours it is the common failure, not the rare
one, and the only recovery was noticing the red icon and pressing resend by hand.

`UndeliveredMessageRetry` (`core/service`, `commonMain`) watches `lastHeard` on favourite nodes. That value advances
whenever anything at all arrives from a node, so an advance is the mesh confirming a path exists *right now* — which is
the only moment a resend is worth spending airtime on. Polling on a timer would spend it at every other moment too.

Choices worth stating:

- **The original packet id is reused.** Mesh nodes discard ids they have already seen, so a message that did arrive but
  whose acknowledgement was lost is silently ignored by the recipient rather than shown twice. Minting a fresh id — what
  the manual resend button does, by deleting the row and sending anew — would deliver the duplicate.
- **Retries are unbounded in count, bounded in time.** A message does not stop mattering because it failed five times,
  so there is no attempt cap; but after seven days it has been overtaken by whatever was said face to face, so it is
  dropped. The same bound keeps the sweep — which runs on every reappearance — off the full message history.
- **At most one attempt per message per 30 minutes**, so a node flickering in and out of range cannot turn into a burst
  of transmissions on a slow LoRa preset.
- **Only `ERROR`, plus `ENROUTE` older than 30 minutes.** The first is the mesh reporting failure; the second is the
  mesh reporting nothing at all, which is what losing the radio mid-send looks like. `DELIVERED`-but-unconfirmed direct
  messages are deliberately left alone: upstream counts them retryable for a human pressing the button, but resending
  all of them automatically would be a lot of duplicate traffic for little gain.
- **Attempt times are held in memory, not persisted.** Persisting them would buy only the suppression of one early
  attempt after a restart, at the cost of a schema migration on the table holding the message history.
- **Favourites only**, so a busy mesh cannot enlist the app into replaying traffic at every node it hears.

`nonRetryableMessageRoutingErrors` in `core/model` was made public rather than duplicated, so the automatic sweep and
the manual resend button agree on which failures are permanent.

Upstreamable in principle — the mechanism is not fork-specific and the gap it fills is real for anyone whose contacts
go out of range. The favourites-only scope and the fixed intervals would need to become settings first.

### 15. Return to camp

A second map-toolbar button opens the existing compass dial on the nearest base camp, giving bearing and distance back
to somewhere with a roof. It works with the radio off, out of range, or flat: the phone supplies where you are and the
camp is a compiled-in coordinate, so nothing in the measurement touches the mesh.

- **The compass already used the phone's GPS**, which was the surprise. `CompassViewModel` has always injected
  `PhoneLocationProvider` for *your* position and used the node only as the *target*. So this change is entirely on the
  target side; no positioning code was touched.
- **Only the two camps are candidates**, not all four landmarks. The Coq-de-Roche trail is 1.7 km from Camp Patawa, so
  over the full landmark set it would win "nearest" for anyone walking it — and be sent to a trail with no shelter.
  `Landmark.isBaseCamp` marks the two places we sleep; `LandmarkGeographyTest` fails if that distinction is lost.
- **"Nearest" is decided automatically only because the camps are 32 km apart.** You are staying at one or the other,
  never between them, so the choice cannot flicker as the fix wanders. That reasoning does not survive being applied to
  points a few hundred metres apart.
- **The button is hidden until the phone has a fix**, matching the rule already used for the favourite-node shortcut: a
  control that is offered must do something when pressed. The sheet also closes itself if the fix is lost while open,
  because a dial left frozen on screen reads as "the camp is that way".
- **`CompassTarget` decouples the dial from `Node`.** A camp has no node number, never moves and carries no position
  report, so the uncertainty and "last heard" lines fall away on their own — both are derived from the position proto a
  node target carries and a fixed point does not.

The `CompassTarget` split is upstreamable on its own and would let the official app point the compass at a waypoint.
The camps themselves are trip data and stay here.

### 16. Landmark distances measured from the phone

The distance and bearing in each landmark marker's title used to be measured from our own node's last reported
position. They now come from the phone's GPS.

The node broadcasts a position every few minutes at best, travels in a pocket or strapped to a pack, and reports a fix
taken under whatever sky it had at the time. The phone is in your hand at the moment you read a distance off a marker
and decide to walk on it. Upstreamable as a straight improvement — there is nothing trip-specific about preferring the
better fix.

### Audit: two defects in the fork's own map code

Found by reading the fork's divergences rather than by hitting them. Both were invisible to the existing suites, for the
same reason the `Marker(null)` crash was: the parts of this fork that only exist on Android had no tests until recently.

**The position tracks were being drawn underneath the offline archive.** osmdroid draws its overlay list front to back,
so index 0 is the bottom of the stack. Both the archive and the track overlays were inserted at index 0 — correct only
for whichever is added first. The archive is built once, from the imported file; the tracks are rebuilt on every
position report. So the ordering was right until the first time anyone moved, and wrong from then on. Because an
imported archive is opaque over exactly the ground this trip covers, the effect in the field would have been track
lines that appear briefly and then never again.

Fixed by hoisting the archive overlay out of its effect and placing the tracks directly above it (`trackOverlayIndex`).
Confirmed against osmdroid's own `DefaultOverlayManager.onDrawHelper`, which iterates the list forwards, rather than
from the assumption.

**A failed import of the offline archive destroyed the archive it was replacing.** Opening a file for writing truncates
it before the first byte arrives, so copying straight into `offline.mbtiles` meant that any failure partway — a phone
short of space is the obvious one for a several-hundred-megabyte file — left a file that still existed, still passed
the existence check, and drew nothing. Silently: the outcome was only logged.

Fixed by staging the copy and renaming it into place, so a failure leaves the previous archive untouched, and by
reporting the outcome to the screen instead of only to the log. An offline map that is silently empty is worse than one
that is obviously absent, because the difference is only discovered somewhere it cannot be fixed.

Both fixes are locked by tests that were checked the only way worth checking: by reintroducing each bug and confirming
they go red.

Also considered and left alone: the map now holds a GPS fix while it is on screen, where before it only did so with
location tracking switched on. `stateInWhileSubscribed` drops it five seconds after the screen stops, so the cost is
bounded to the time someone is actually looking at the map — which is when they want their position anyway.

**A third defect, introduced by the change directly above.** Switching the landmark marker titles to the phone's GPS
also switched them to the phone's *rate*. The node reported a position every few minutes; the phone reports one about
every second. The markers were keyed on that position, so four markers and their drawables were being destroyed and
rebuilt, and the map invalidated twice, every second the map was open — for text that is only read when someone taps a
marker.

Fixed by building the markers once and rewriting their titles in place (`updateLandmarkMarkerTitles`). Worth recording
because the audit found it and the previous change created it: measuring from a better source also meant measuring from
a much faster one, and nothing in the change itself made that visible.

### 17. Own position shown by default

The my-location overlay — the marker that turns into a direction arrow once you are moving, and recentres the map — is
upstream's and was already wired to the toolbar button. It is now on from the moment the map opens rather than waiting
to be switched on. Knowing where you are is why this screen exists on this trip, and making it something to remember is
how it ends up off.

Silent when it cannot work: no location permission, or location switched off, means no marker and no prompt. The map
opening is not the moment to interrogate someone.

`FLAG_KEEP_SCREEN_ON` had to be decoupled from it. That flag was tied to the overlay merely existing, so enabling the
overlay by default would have held the screen awake for as long as the map was open — days of it, on a trip whose
limiting resource is battery. It now follows the button being pressed, not the marker being present.

### 18. Today's track

A `History` button on the map toolbar draws where the phone has been today. Recorded every 2 min 30 from the phone's own
GPS, wiped when the day turns over, and redrawn as each new fix lands so the line grows while it is on screen.

- **Recorded by the service, not the map screen.** The point is to have the day's walk whether or not anyone was looking
  at a screen. That placement is also what makes it legal without `ACCESS_BACKGROUND_LOCATION`: a foreground service
  holding `FOREGROUND_SERVICE_TYPE_LOCATION` counts as in-use. `MeshService` already declares that type, so no new
  permission and no extra prompt.
- **Gated on actually holding the type**, via `ForegroundStartPolicy.holdsLocationAccess`. From Android 14 a service
  started in the background cannot claim `location`, so a reboot brings the service up without it; recording that ran
  regardless would get nothing back and leave an empty track with no sign of why. `onStartCommand` recomputes the type
  on every start, and `MainActivity.onStart()` re-issues the start on each app open — so opening the app once after a
  reboot picks recording back up, on the same path that upgrades the type itself.
- **A single fix per cycle, not a registered update stream.** Under canopy a fix can take the best part of a minute to
  acquire, and the difference between the two approaches is a GPS on roughly a fifth of the time and one effectively
  never off.
- **A plain file, not a Room entity.** A day holds a few hundred points thrown away that evening; a table would mean
  bumping a schema version shared with upstream for data with a lifetime of hours. The file exists only so a day's walk
  survives Android killing and restarting the service, which it will.
- **The wipe happens on read**, keyed on the day of the fix that triggered it. No alarm to schedule, no exact-alarm
  permission to request, and nothing to miss if the phone was off at midnight.
- **Off until asked for.** The line covers the whole day's walking and would otherwise be the first thing on the map
  every time it opens, over the ground you are standing on.

The daily track shares the node tracks' overlay effect rather than getting its own. Two effects both inserting relative
to the offline archive is exactly the arrangement that buried the node tracks underneath it (see the audit above); one
effect owning the whole band keeps the order decided in one place.

Not upstreamable as it stands — the interval and the daily wipe are this trip's shape, not a general feature. The
`holdsLocationAccess` gate is, and would suit anything upstream that wants to do background location work honestly.

### Audit: three defects in the two changes above

All three were in code written in the previous two commits, found by re-reading it rather than by hitting them.

**The location gate was reading the wrong value.** `holdsLocationAccess` exists so background recording never runs
without the right to read the GPS — and it was being called with the type the service *requested*, not the type it was
*granted*. `startForegroundSafely` silently retries as `connectedDevice` alone when Android refuses `location`, so in
exactly the case the gate was written for, recording started anyway. It now returns the granted type instead of a bare
boolean, and the caller conditions on that. The gate, its comment, and its test were all correct; only the wiring was
wrong, which is the kind of mistake a test of the gate alone cannot catch.

**Yesterday's track was shown in the morning.** The wipe is triggered by a fix landing on a new day, but `start()`
returned early when the loop was already running, so it never re-read the file. Opening the app at 07:00 and tapping the
track button showed the previous day's walk as today's — for two and a half minutes, longer under canopy. The reload now
happens on every start (which the app re-issues on every open), serialised against the recording loop with a mutex so a
reload cannot drop a point that was just appended.

**Showing the position by default hijacked the camera.** The toolbar button calls `enableFollowLocation()`, which is
right when someone asks for their position and wrong when the marker merely appears because the map opened: it
overrode the saved camera position and snapped back on every fix as soon as anyone panned away to look at a camp.
Following is now a parameter — set by the button, not by the automatic display.

### Audit: the retry was blind to the state its own send path produces

`SendMessageWorker` sets `MessageStatus.QUEUED` on **every** failure, including the ordinary one of the radio being
disconnected, and then returns `Result.retry()` — whose WorkManager backoff climbs to hours. Nothing swept that state:
not this retry, whose `UNDELIVERED_STATUSES` covered only `ERROR` and `ENROUTE`, and not the manual resend button,
which does not offer `QUEUED` either.

So the most ordinary sequence on this trip — write to someone whose T-Echo is off, worker fails, backoff climbs, they
switch it back on and walk into range — produced nothing. That reappearance is the exact moment this whole class exists
to act on.

Worse, the retry itself sets `QUEUED` before re-enqueuing. A message that failed afterwards moved from `ERROR`
(red icon, manually retryable) into `QUEUED` (invisible, swept by nothing), so the feature was *reducing*
recoverability in the case it was meant to improve.

`QUEUED` now counts as undelivered, guarded by the same 30-minute staleness rule already used for `ENROUTE` so a
message the worker is legitimately mid-attempt on is left alone. Re-enqueuing is safe and useful: the work is unique per
packet id under `ExistingWorkPolicy.REPLACE`, so it replaces a pending attempt and resets the backoff rather than
waiting it out.

Also fixed: the daily track recorded duplicate points. `getCurrentLocation` may hand back a cached fix when it cannot
obtain a fresh one, which under canopy is the normal outcome — appending it anyway wrote the same fix every cycle,
stacking hundreds of identical points on one spot and drawing a line that claimed someone stood still somewhere they
had already left. Skipped when the fix timestamp matches the last recorded point.

**A note on the testing, because it nearly went wrong.** The first run of the new repository test *passed* with the fix
reverted. It had been run as `:core:data:testAndroidHostTest` while the test lives in `jvmTest`, and Gradle succeeds
quietly when a `--tests` filter matches nothing. Re-run on the right task it fails as it should. This is why each fix
here is checked by reintroducing the bug rather than by watching a green test: a test that never runs is
indistinguishable from one that passes.

### 19. What the offline archive actually covers

The map-style dialog now shows the imported archive's zoom range and which of the trip's landmarks have a tile at the
highest zoom — "Zoom 8–16 · tous les repères couverts", or the names of the ones that are not.

This answers the only question about the offline map that cannot be answered once you are in the forest, and that had
so far been left to hope and a reminder to check by hand. Coverage is established by looking each landmark's tile up
directly rather than reading the archive's declared `bounds`: the MBTiles format makes that metadata optional, many
producers omit it, and where present it describes what the export was meant to contain rather than what it managed to.
The lookup hits the tiles table's primary key, so it stays cheap on a several-hundred-megabyte file.

The trap worth naming is the row convention. MBTiles counts rows from the south (TMS); everything else in the app
counts from the north. Getting it backwards does not fail loudly — it looks up the tile mirrored across the equator,
which at 4°N is a nearby, entirely plausible row that simply holds no tile. The conversion is pinned against tile
coordinates computed outside the app, because the other tests build their fixtures with the same functions the reader
uses and a symmetric mistake would agree with itself and pass.

### Audit: the location provider outlived the map

osmdroid stops `MyLocationNewOverlay`'s provider from `MapView.onPause()` and `MyLocationNewOverlay.onDetach()`.
Neither is guaranteed on this screen: the MapView is kept alive with `setDestroyMode(false)` and nothing calls
`onDetach` on it, so leaving the map for another screen in the same activity could leave the provider registered with
no map to feed it. That previously required someone to have switched tracking on by hand; since the marker is enabled
when the map opens, it would have been every visit — a GPS left running for the rest of the day.

Now disposed explicitly with the overlay.

Also checked and found sound this round: the alarm-stream notification. The `Alert` channel already carried
`setBypassDnd(true)` and the alarm-stream audio attributes upstream — this fork only routes favourites' messages to it
— so the Android rule that a notification channel's settings are fixed at creation does not bite here. An upgrade
keeps the configuration the feature depends on.

### Field report: an indoor test, and what it actually showed

A five-minute test on a Paris flat produced a track scattered over roughly a hundred metres. Three things came out of
it, only one of which was a defect.

**The scatter is the receiver, not the app.** Indoors in a dense city is the worst case for GNSS: the signal reaches
the phone after bouncing off buildings, and the fix lands wherever the reflection says. The receiver reports that
uncertainty honestly in `Location.getAccuracy()`, so it can simply be believed — fixes worse than 50 m are now dropped
rather than drawn. A gap only makes the line coarser; a bad point makes it claim a place nobody went.

**The track was recording once per app launch, not once per interval.** The logcat shows `MeshService` stopping five
seconds after start — "no device selected after address flow settled" — and `onDestroy` stops the recorder with it. On
a phone with no radio selected, each app open therefore captures at most one fix and then stops. This is a consequence
of hosting the recorder in the mesh service, which is what makes the background location legal; it is fine once a radio
is paired, and worth knowing when testing before one is.

**The direction cone needs movement.** `MyLocationNewOverlay` draws its direction icon from `Location.hasBearing()`,
which GNSS derives from travel over ground. Standing still there is either no bearing — no cone — or one computed from
noise, pointing anywhere. Deliberately not fixed: the app already has a magnetometer compass that works at a standstill
(the camp and favourite shortcuts), and rebuilding the cone on the magnetometer days before departure would risk a
working navigation tool to improve a decorative one.

### 20. A heading arrow driven by the magnetometer

osmdroid's own direction arrow is fed from `Location.getBearing()` — a course over ground that GNSS derives from
travel. Standing still there is no bearing and no arrow; at walking pace under canopy there is one computed from noise,
pointing anywhere. A five-minute test in a flat produced exactly that: an arrow that came and went and pointed wrong
whenever it appeared.

`setDirectionIcon` is therefore left unset, and `HeadingArrowOverlay` draws the arrow instead, from the magnetometer —
through `TYPE_ROTATION_VECTOR`, the phone's own fusion of accelerometer, gyroscope and magnetometer, which the app's
compasses already use. It works at a standstill.

- **Corrected to true north.** `MapViewModel.heading` applies `MagneticFieldProvider.getDeclination`, the same
  correction the compass sheet uses. In French Guiana declination is around 16° west; an arrow on the raw magnetic
  heading would look entirely convincing and be a quarter of a kilometre out over a kilometre walked.
- **The rotation convention is copied, not derived.** osmdroid's own arrow does `canvas.rotate(+bearing)` on a bitmap
  that points north at rest, so a compass heading maps straight through — while `Marker` rotates by `-bearing`
  internally, so an arrow built on `Marker.setRotation` would need the heading negated. Reading that out of the AAR
  bytecode was the only way to be sure, because a wrong sign here does not look broken: it looks like a confident arrow
  pointing the wrong way.
- **Quantised to whole degrees.** The sensor reports at roughly 16 Hz and every distinct value redraws the map. A
  heading is not worth more precision than a degree, and certainly not sixteen redraws a second — the same mistake the
  landmark markers already made once.
- **Nothing is drawn without both a position and a heading.** An arrow pointing at a guess is worse than no arrow.

Still unverified on hardware: whether the arrow points where the phone points. The sign convention is pinned by test
against osmdroid's, but only a device can confirm the whole chain.

### Field report from French Guiana: what an empty logcat proved

Three reports arrived from the trip: the mesh seems not to work unless the Android app is open, the GPS tracks are not
wiped every 24 hours, and a request for anything else worth logging. The attached export was four lines covering six
seconds.

That last fact turned out to be the finding. `captureAppLogcat()` runs `logcat -d -v time --pid=<current process>`, so
the export begins when the app was last opened and can say nothing about a process the system killed overnight — which
is exactly the case being reported. Diagnosing background behaviour from it is not hard, it is impossible. Everything
below follows from fixing that first.

### 21. A journal that outlives the process

`DiagnosticJournal` is a two-file rotating log in `filesDir/diagnostics`, appended off the caller's thread, capped at
256 KB per file, and prepended to the log export above the logcat. It records service creation and destruction,
foreground-service types granted, wake-lock acquisition, renewal, lapse and release, every connection transition, and
every GPS fix taken, refused as too vague, or never obtained.

- **Coarse on purpose.** Nothing that happens more than a few times a minute. It is not a second log; it is the handful
  of state changes worth reconstructing hours later.
- **Never records coordinates.** Accuracies and counts only. The point is a file that can be handed to a stranger.
- **A failed write is dropped, not retried.** A diagnostic that can stall the thing it is diagnosing is worse than none.
- **Line format matches `logcat -v time`.** The export carries both halves, and a reader correlating a dropped
  connection against a wake-lock lapse should not have to reconcile two timestamp formats to do it.

The absence of an entry is itself evidence: a service that was killed rather than stopped leaves no "service destroyed"
line, and that gap is what distinguishes the two.

### 22. The wake lock expired half an hour after you last looked at the app

`MeshService` acquires a `PARTIAL_WAKE_LOCK` with a 30-minute timeout. Nothing renewed it. The only calls to
`acquireWakeLock()` sit on the start-command path, which in practice means "the user opened the app" — so half an hour
later the platform took the lock back and the CPU was free to sleep.

What depends on that CPU staying awake:

- `SharedRadioInterfaceService.startHeartbeat()` is `while (true) { delay(30 s); keepAlive(); checkLiveness() }`. The
  heartbeat exists to stop the firmware's idle timer from dropping the BLE link.
- `checkLiveness()` restarts the transport after 60 s of silence — it is the machinery that would notice a dead link
  and reconnect.

Both are plain coroutine delays. On a sleeping CPU neither fires: the firmware drops BLE for want of heartbeats, and
the code that would recover it is asleep as well. That is the precise shape of "it only works when the app is open".

The fix renews the timeout every 10 minutes rather than removing it. An untimed lock would be simpler, but a leaked one
then drains a battery for days, and in the forest that is the worse of the two failures. The renewal loop is safe from
the problem it solves: it only has to run while the lock is held, and while it is held the CPU is awake to run it. A
renewal that finds the lock already lapsed writes its own journal entry, because that window is where the link can drop.

Upstream bug, and upstreamable as-is.

### 23. A background start command was taking `location` away

`onStartCommand` recomputes the foreground-service type every time, which is what upgrades a background-started service
once the user opens the app. It runs the other way too, and that was never handled: `BootCompleteReceiver` starts the
service with nothing on screen, `foregroundServiceType()` correctly declines to claim `location` from the background,
and passing that narrower mask to `startForeground()` strips the type from a service that legally held it.

In the field: reboot the phone, or let the battery die and charge it, and there is no track at all until someone opens
the app. `retainedForegroundServiceType()` now re-asserts a held `location` — and only while its permission is still
granted, since holding a type is not a licence to keep claiming it after the user revokes the permission behind it.

Upstream bug, and upstreamable as-is.

### 24. Two lines for one walk, and why one of them looked broken

The report that tracks "are not wiped every 24 hours" was accurate, and about the other track.

The map drew two lines. `dailyTrack` — the "retour trace" — is scoped to a calendar day and pruned on read; that works,
and thirteen tests cover it. `nodeTracks` also always included *your own node*, drawn unconditionally with no toggle,
over a **rolling 24-hour window** of the mesh log. At ten in the morning it still showed everything back to ten the
previous morning, which is indistinguishable from a daily wipe that failed to run.

Own-node tracks are now dropped from `nodeTracks` entirely. The daily track is the better record of the same walk
anyway: the phone's receiver rather than the node's, every 2 min 30 rather than whenever a position happened to be
broadcast, and filtered for accuracy before it is drawn.

The rolling window stays for *other* people, deliberately — someone looking for a walking companion at half past
midnight needs the evening that just ended, not the thirty minutes since the date changed. It did have a real defect:
`cutoffSeconds` was only recomputed when the packet flow emitted, so a node that went quiet left its window frozen and
kept drawing points long past the twenty-four hours it claimed. A five-minute tick now re-applies it, with
`distinctUntilChanged` so an unchanged track does not rebuild its overlay.

### 25. One position, from both receivers

The phone and the node carry two independent GNSS receivers a metre apart, and the app used one and ignored the other.
`fusePositions` combines them by inverse-variance weighting; `fuseOwnPosition` does the conversion.

- **Weighted, not averaged.** A phone is multi-band and multi-constellation with assisted ephemeris; a node's module is
  typically L1-only behind a chip antenna, in a pocket. A plain mean of a 10 m fix and a 40 m fix lands at 20 m — worse
  than believing the better of the two. Weighting by `1/sigma^2` is the minimum-variance combination.
- **A single source is the degenerate case, not a branch.** "If one is unavailable, use the other" is what the weighted
  mean already does with one term.
- **Staleness is discounted, not thresholded.** Each fix's uncertainty is inflated by how far its holder could have
  walked since: `sqrt(sigma^2 + (v*t)^2)`. A node broadcast five minutes ago acquires hundreds of metres of uncertainty
  and is weighted into irrelevance without any cutoff having to be picked. Without this the naive version would be
  actively harmful — averaging a fresh fix with a five-minute-old one drags the answer hundreds of metres back down the
  path just walked.
- **Two node positions are refused outright.** `LOC_EXTERNAL` means the node is echoing a position the phone gave it, so
  fusing it averages a measurement with a lagging copy of itself; a degraded `precision_bits` means the coordinate was
  truncated to a privacy grid before broadcast, and its error is a quantisation artefact, not a variance. Neither looks
  wrong at the call site.
- **A node fix that cannot be dated is refused.** Ageing is the entire defence against a stale broadcast, so an
  undatable fix is not a conservative input — it is an unbounded one.

Honest about the gain: the two receivers share their ionospheric, ephemeris and satellite-clock error, so averaging only
attacks the independent part — receiver noise and multipath. A 15 m phone fix against a 35 m node fix improves by about
8%; two comparable fixes improve by about 30%. Under canopy, where multipath erases the phone's hardware advantage, the
two are more often comparable than in the open — which is the one place this trip needs it.

Two stated assumptions, both documented at their definitions: `DEFAULT_NODE_ACCURACY_METERS` (30 m) stands in when the
module reports no dilution of precision, which small modules routinely do not, and `WALKING_SPEED_METERS_PER_SECOND`
(1.4) is a brisk pace chosen because overstating it only ever trusts a stale fix less.

Deliberately **not** used by the daily track. A track is a claim about where someone physically walked, and its points
are already filtered to fixes good enough to draw a line through; a position part-derived from a node fix taken minutes
ago somewhere else would put that claim back in doubt. Also not used for the distances shown on other nodes' markers,
which compare two node positions and are at least consistent with each other as they stand.
