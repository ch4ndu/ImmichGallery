# Photo And Video Viewer Architecture

Load this when changing photo/video detail viewing, overlay paging, shared
transitions, expanded asset information, slideshow, drag dismissal, platform
video playback, or desktop viewer shortcuts.

## Photo cropping

- Offer **More options → Crop** for the settled still photo in the normal
  Timeline and static viewers, including a stack member. Exclude playback
  and detached slideshow windows. Check ownership and media support on entry.
- Keep the editor bound to that asset and session. Suspend parent input.
  Use the unedited authenticated preview and oriented source pixel dimensions.
  Apply the existing mirror and rotation operations in order for display.
  Map the selection back to source pixels before placing crop first in the PUT.
- Keep the draft and pending operation in the navigation entry’s `CropEditorSession`
  across configuration changes. Restore the same viewer, base page and selected
  stack member. Wait for matching access and deliver the result to the current
  UI once. A temporary Timeline gap preserves the draft and any in-flight save.
  Defer new submissions until the same target resolves. If its month cannot
  load after Save, Retry rereads the month without repeating the write.
  Close on dismissal,
  confirmed removal or identity mismatch. Drafts do not survive process death.
- Reset restores the initial selection. Cancel, Back and Escape confirm dirty
  dismissal. Save or Enter commits one changed selection. Remove crop needs
  explicit Save. PUT any remaining transforms. Only DELETE a sole crop with
  delete permission. Expanding to full frame cannot bypass removal checks.
- Show the selected region and a spinner during Save. Return to the same
  asset and use the bounded editor image for the latest local preview while
  Immich generates replacements. Clip the transformed selection in both the
  viewer and grid. Match the asset, session and revision before drawing.
- The foreground gallery refreshes pending edits independently of the viewer.
  Offer **More options → Refresh image** on a settled photo with a local edit
  revision. The viewer owns the request so dismissing the menu lets it finish.
  Disable the action while refreshing. Neither path repeats the edit.
  A decode alone cannot establish pixel freshness.

## Viewer Owners

- `PhotoOverlayHost` owns open/dismiss state, shared-transition lifecycle,
  transition identity, and the hidden grid asset for Search, Favorites,
  Memories, Album Detail, and Person Detail.
  Opening resolution is explicit: `Found` mounts the overlay at the resolved
  page, `Pending` keeps the requested asset selected while waiting for the
  owner source, and `Absent` clears the request. Hosts must not fall back to
  page zero when a non-Timeline source cannot resolve the requested asset.
  Each host keys resolution by its owner, ordered asset ids, and source
  readiness/completeness so an incomplete source cannot be mistaken for an
  authoritative absence. A restored `Found` selection also reconstructs its
  grid transition identity. Current-asset hosts re-resolve the settled asset
  after the viewer has opened, retaining that distinction through temporary
  `Pending` sources; removing the opening asset does not close a surviving
  current page. Origin-return hosts still resolve their origin, because
  Memories' source resolver deliberately accepts only its cover. Return origin
  and settled media identity remain separate.
- `StaticPhotoOverlay` pages an already materialized ordered asset list for
  those screens.
- Timeline uses `TimelinePhotoOverlay` because its pager spans lazy buckets.
  `TimelineOverlayCoordinator` owns the API key, expanded asset/file-name
  lookups, projected overlay state, and atomic asset/bucket return target.
- `AssetPage` is the shared still/video/slideshow media surface.
- `AssetDetailSheet` fetches and renders expanded asset information.
- `SlideshowOptionsDialog` edits `SlideshowConfig` before playback starts.
- Both overlay types use `SlideshowBinding` and one shared
  `SlideshowPlaybackController`. The binding serializes synchronous decisions
  on a Default-dispatcher consumer and publishes immutable flow snapshots;
  source-supplier materialization and 33ms tick wakeups are deferred while
  inactive, materialized atomically on `start(...)`, and cleared on `stop()`.
  Pager/transition presentation remains owned by Compose.
- `PlatformVideoPlayer` is expect/actual platform UI.
- `StackSessionOverlay` owns the loading/error/retry surface for one ephemeral
  nested stack viewer and reuses `StaticPhotoOverlay` for ready members.

## Paging And Return Targeting

- The selected asset id is resolved against the current ordered screen asset
  source before opening.
- Horizontal pager pages use the same ordering as the source grid. Timeline
  resolves page indexes through its bucket/page projection and requests a
  bucket when the current or adjacent page has not been materialized.
- Once open, the Timeline pager owns selection through transfers. If a local
  ownership lookup finishes, first check that the page, Timeline projection
  and playback state still match the request. Ignore obsolete results, including
  failures. On a current failure, keep the selected ID and offer Retry and Back.
  Suppress actions on any replacement at the old page. Only confirmed absence
  permits a successor. The host still resolves the covered base photo for Crop.
- The settled asset id is reported to the host so only that grid cell is hidden.
- Every back, drag, or host dismissal reports the currently viewed asset, not
  only the originally selected asset.
- Before the exit transition, the owning screen maps that id through its current
  display index and scrolls only when the source is fully off-screen. Static
  overlay hosts must await this return-source preparation before starting the
  host exit animation, so the grid-side shared-element source is visible in the
  exit composition. Timeline commits asset id and bucket together through
  `TimelineOverlayCoordinator`.
- `lastSelectedAssetId`/host-retained content keeps the exit destination alive
  until the shared transition completes. `PhotoOverlayHost`'s keyed
  `SharedTransitionLayout` is the sole writer of `stlTransitionActive`
  (resetting it in `finally`) so child overlay disposal cannot leave transition
  activity stuck or prematurely release host exit awaits. `StackSessionController`
  offloads `loadAssetStack` onto `Dispatchers.IO` while publishing state back on
  the owning Compose scope.
- `PhotoOverlayHost` has an explicit return policy. Current-asset mode is the
  default for Timeline, Album, Person, Explore Search, and Favorites. Memories
  selects origin mode: the cover stays hidden and remains the shared-element
  exit target while settled-page changes continue to drive Info, playback,
  slideshow, and stack actions.
- The Memories base viewer shows a bottom-center page-dot indicator when a
  memory has more than one supported asset. When every fixed-width dot slot
  fits the measured available width, one dot is shown per asset and the pager's
  fractional position continuously transfers size and opacity from the
  outgoing dot to the incoming dot. When the complete dot row does not fit, a
  compact full-width segmented progress bar uses that same fractional position.
  Accessibility continues to announce the settled page. The indicator stays
  visible when filename chrome is hidden, and nested stack/detail layers cover
  it without changing the base position.
- Normal viewer chrome offers a filmstrip toggle and position text. The lazy
  strip resolves only visible thumbnails, marks the selected item, pages on
  selection, and reveals the settled page with a direct scroll. Static counts
  describe the materialized source only; Timeline uses its projected count and
  stable bucket/offset string keys through materialization. Visible strip demand
  reuses existing bucket loading without a separate library query.
- Collapsing the strip retains normal position chrome. Memories keeps its
  established indicator without a second competing position count. Slideshow,
  drag, shared transition, and covered layers hide the strip; safe-area padding
  and existing zoom/letterbox input ownership remain with the overlay.
  Tap-to-hide normal chrome also hides the new strip/position/toggle without
  forgetting expansion; Memories' original persistent indicator is separate.

## Viewer-Scoped Stack Browsing

- A settled asset with a positive `stackCount` shows **View stack** immediately
  only while its viewer-local availability is `Unknown`. The list count is a
  provisional hint: once an authoritative `Checking`, `Available`, `NoStack`,
  or `Failed` state exists, that state wins even if the source count is stale.
  A zero count is unknown because sparse metadata-search responses can omit
  nested stack data; opening the overflow menu starts one lazy authoritative
  `GetAssetStackUseCase` preflight for that asset.
- Keep the regular menu actions above the stack rows. Start the lookup on
  tap and defer newly resolving rows through the opening animation. Known
  stack actions appear immediately.
- Preflight state is explicit and viewer-local: `Unknown`, `Checking`,
  `Available`, `NoStack`, or retryable `Failed`. Only a successful current
  asset response without a stack publishes `NoStack`; permission, unavailable,
  transient, and unsupported-member failures remain actionable failures.
- An available preflight is reused when **View stack** is selected. A known
  positive count defers the two-read resolution until selection. Only one
  request is active, and paging or closing the base viewer cancels or rejects a
  stale result.
- Stack members are deduplicated, the supported primary is placed first, and
  the originating member is the initial page when still present. Unsupported
  asset types are filtered without changing the remaining server order.
- The nested session disables recursive stack entry and covers the base viewer.
  Base paging, gestures, shortcuts, slideshow, and video activity are disabled
  while covered. Loading and error surfaces consume pointer input before it can
  reach base-viewer chrome while leaving their own Back and Retry controls
  usable. Back, Escape, or nested drag dismissal closes the stack first and
  restores the unchanged base page. Keep the selected stack member and its
  playback session mounted during a base lookup. If the lookup fails, show the
  base recovery controls only after the stack closes.
- Stack children never become `PhotoOverlayHost` grid return targets. Info,
  image zoom, authenticated video, paging, slideshow, and person navigation
  continue through the existing static viewer components.
- From a memory non-cover page, dismissing a nested stack restores that exact
  memory pager page first; dismissing the base viewer then returns to the
  memory cover retained by origin mode.

## Still Images

- The grid captures the displayed image when tapped. The host retains that image for the transition and resolves the returning grid image after paging or resize. The filmstrip uses adaptive requests independently. A missing return bitmap falls back to a bounded thumbnail and does not delay dismissal.
- A visible desktop library keeps the accepted original and its zoom position
  across focus changes. Opening or retrying an image still requires focus.
- Still pages request the edited original URL and use the matching thumbnail as
  the transition/loading source.
- Still-image load state is scoped to the original URL and retained by the
  stable page across transition/drag rendering branches. Loading, success, and
  failure callbacks apply only to the exact URL plus retry-nonce request that
  produced them. Retry increments that nonce in the Coil request while
  preserving the asset/page identity; late callbacks from an older nonce are
  ignored.
- Static and Timeline still-image viewers prefetch only `IMAGE` assets in the
  settled viewport window: current page plus one neighbor on each side for
  static lists, and the resolved candidate pages Timeline supplies for bucketed
  paging. Prefetch requests use the measured viewport size, retain active Coil
  disposables for unchanged targets, and dispose targets that leave the window
  or when the overlay leaves composition. Videos are not prefetched through
  this still-image path.
- During slideshow, the reserved upcoming target participates in bounded
  prefetch, including shuffled and forward-history targets. Lazy Timeline
  candidates retain bucket/offset identity while assets materialize; loading
  state and loaded-ID maps must not reset the shuffle cycle.
- `CoilZoomAsyncImage` owns pinch, pan and double-tap zoom on loaded stills.
  Keep the same system-bar padding at fit and while zoomed. Resizing the
  viewport during a double-tap interrupts the animation. A second double-tap
  returns to fit. Once zoomed, the media zoom gesture
  takes precedence over drag dismissal. The still-page parent observes a
  derived zoomed/unzoomed Boolean, so transform updates that leave that Boolean
  unchanged stay within the image renderer rather than invalidating the parent.
- A tap toggles viewer chrome when the detail sheet and slideshow are inactive.
- The fitted media container owns drag transforms so the touched media point
  remains anchored during dismissal; snap-back restores identity only when the
  dismiss is cancelled.

## Video

- Only the settled pager page is playing; off-screen pages pause.
- Android installs a local range-capable OkHttp Media3 `BaseDataSource` via
  MediaMP's `mediaSourceInterceptor` and passes empty URI headers. Each player
  pins an immutable `(serverUrl, apiKey)` session snapshot at open, disables
  automatic redirects (`followRedirects(false)` / `followSslRedirects(false)`),
  attaches `x-api-key` only on exact scheme/host/effective-port origin matches,
  supports `206` and nonzero-seek `200` responses, and replicates MediaMP's
  fast-opening retry policy (preserving fatal `C.TIME_UNSET` and clearing the
  opening phase on the first nonempty `onTracksChanged`). MediaMP's private
  internal `networkStats.transferListener` is intentionally omitted (unused by
  ImmichGallery).
- JVM and iOS build media URLs through one fail-closed `AuthenticatedMediaUrl`
  boundary. It accepts only absolute HTTP(S) URLs, removes duplicate `apiKey`
  values, appends exactly one percent-encoded key, preserves other query and
  fragment components, and redacts its diagnostic representation. JVM retains
  the existing query-authentication contract with mpv; iOS uses it instead of
  private AVFoundation header options.
- iOS tries the authenticated original file first, then falls back to Immich's
  authenticated playback/transcode URL when AVPlayer fails or stalls. The
  normal failure observer exists only while that pager page is current.
  Each source has a bounded readiness window; the original falls back first,
  then a failed or never-ready playback source exposes Retry. Permanent invalid
  URL or empty API-key configuration failures omit the ineffective Retry action.
  After readiness, watch actual progress for five seconds on the original
  and fifteen on the fallback. Pause, seeking and completion suspend this check.
  Ignore historical error logs on return. Leaving cancels
  observation, returning starts a fresh readiness window for the retained
  source, and disposal clears `AVPlayer`'s current item and `UIKitViewController`'s
  player reference (`onRelease`).
- iOS Picture in Picture is disabled. Enabling it requires a separate contract
  for AVAudioSession and host background-media capability.
- Android uses MediaMP's ExoPlayer backend; desktop uses its mpv backend.
  Both disable native controls and share a common binding with one player per
  authenticated source and slideshow request, closed on disposal. Opening is
  initially paused; current eligibility and user pause intent govern playback
  after opening. Normal end-of-media loops only while current and user-playing.
- Normal video has page-owned Opening/Ready/Failed state. Opening failures and
  terminal playback errors expose resource-backed feedback and Retry on the
  current page even when ordinary chrome is hidden. Retry advances an attempt
  identity and recreates the platform player (restarting iOS at its original
  source), while preserving the same pager asset and user pause, mute, volume,
  speed, and brightness intent. Position/duration reset for the new attempt;
  stale attempt callbacks cannot complete or fail it. Failed/opening players
  do not expose ordinary seek/play controls. Slideshow recovery stays with its
  existing request-bound controller. Unavailable desktop/iOS surfaces use a
  shared sibling tap backdrop beneath recovery actions: clicking Retry records
  interaction without toggling chrome, while plain background taps still toggle
  it. Slideshow retains its parent-owned surface tap.
- Desktop startup prepares the host-specific published mpv runtime from the
  classpath before player construction. Extraction/validation or native-load
  failures show the resource-backed recovery message, as do invalid media URLs.
  There is no system-player fallback. Supported runtime hosts and licenses are
  documented in the README. Native runtime JNA dependencies use the app's JPMS
  pair to avoid duplicate classes. Successful preparation remains process-wide
  and once-only. An explicit normal-video Retry may repeat an IOException from
  pre-load preparation/extraction on an IO dispatcher, using a fresh owned
  directory so a partially copied wrapper cannot bypass extraction. Failed
  pre-load retry directories are removed; loaded runtime files remain until
  process exit. Recomposition and slideshow request changes cannot initiate
  preparation retries. Pending preparation shows Opening, not a failure;
  missing/invalid runtime content, security failures, and native linkage errors
  remain fail-closed with the existing guidance and no ineffective Retry action.
  Post-initialization player construction/open failures remain retryable, and
  native player construction still occurs on the UI thread.
- Normal video uses app-owned play/pause, seeking, elapsed/duration, mute,
  ten-second backward/forward skip and a 0.125×/0.25×/0.5×/1×/1.5×/2× speed menu across
  Android, iOS and JVM. Seek/time and playback actions occupy separate rows;
  skip clamps to valid duration and is disabled while duration is unknown.
  Speed selection preserves pause intent and survives iOS source fallback.
  Pause, speed, volume level, and brightness remain ephemeral per player.
  Mute is one device-wide persisted preference for normal and slideshow videos,
  owned by `ViewerPreferencesViewModel` through the existing settings
  UseCase/Action path. It reuses `SlideshowConfig.muted` and the existing
  `slideshow_muted` key, preserving saved choices (default muted) and surviving
  restart/logout. Normal mute controls, volume-gesture unmute, slideshow mute,
  and confirmed slideshow options all update that same choice. Retained normal
  pages and active slideshow sessions observe it; native players apply it before
  play/resume, including source fallback and retry.
  Native route, track/quality and fit menus remain hidden; video remains FIT.
  The video and original URLs remain server-derived edited variants.
- Vertical drags in the outer left/right 30% of an active normal video adjust
  brightness/player volume. A full-height drag spans the level range; a
  temporary indicator shows the adjustment. The child consumes movement on
  crossing vertical slop; horizontal paging and central dismiss/Info gestures
  retain ownership. Desktop uses primary-button drags. A second pointer or
  cancellation ends adjustment. Controls and the filmstrip own their input.
  Raising volume from mute unmutes before applying the new level; mute/unmute
  retains the chosen volume. No permanent volume/brightness sliders appear.
- Android adjusts the active window's brightness; iOS adjusts its screen.
  Only the eligible normal video owns an override, restores the prior value
  when covered, backgrounded, paged away or disposed, and reapplies a chosen
  level when that same player regains eligibility. Entering a fresh video does
  not override brightness until adjustment. Desktop instead dims only the
  video layer, up to 85%, leaving chrome and thumbnails undimmed. Mobile
  ownership prevents a late disposal from restoring over the newly active page.
- `StaticPhotoOverlay` and `TimelinePhotoOverlay` share a viewer-owned chrome
  state: normal video's top bar, playback controls, filmstrip and Info handle
  show/hide together immediately after three seconds of inactivity. Surface
  taps toggle this state; control actions, thumbnail selection/toggle and
  footer wheel scrolling restart the interval. Pointer holds and open overflow
  menus suspend hiding; release starts a fresh interval. Side adjustments reveal
  hidden chrome and hold it under `VideoGesture`; the speed popup owns
  `VideoSpeedMenu`, separately from control presses and top-bar overflow.
  Menu holds follow actual popup lifetime, including disposal. Photos retain manual
  tap-to-toggle visibility and existing transitions, including the current
  visibility when paging from video to photo.
- Info, slideshow dialogs, covered stacks, drag/shared transitions and inactive
  apps hide normal-video chrome and suspend its timer. Regaining eligibility
  reveals it for a fresh interval. Only the settled page renders playback
  controls. Slideshow keeps its own controller/timing, and the Memories page
  indicator remains independent of normal chrome visibility.
- Android/JVM slideshow video retains pinch zoom up to 3× with one tap owner
  for slideshow controls. Normal video keeps paging and side-level gestures.
- Android/JVM disable built-in normal controls and competing gestures. A
  non-consuming surface-tap observer wraps only the video, with shared controls
  as siblings. iOS uses a full-bounds `AVPlayerViewController` with native
  playback controls disabled and shared Compose controls outside its tap
  recognizer. The shared side-gesture surface wraps the iOS native view;
  cooperative UIKit touch delivery requires native verification, not just a
  successful Kotlin compile. Manual pause intent survives lifecycle pauses
  and source fallback.
- Both viewers measure footer height excluding navigation insets and forward
  `bottomChromePadding` through `AssetPage`. Only the shared controls are offset
  above that footer. The video surface never receives footer-dependent padding;
  its FIT viewport stays stable when chrome hides or the filmstrip expands.
  The parent media layer supplies safe-area padding once.

## Expanded Information

- Opening Info calls `GetAssetDetailUseCase`, which fetches `/api/assets/{id}`
  through `AssetRepository`. This expanded response is on-demand and is not
  persisted in Room.
- The sheet can show filename, localized capture date/time, dimensions, file
  size, recognized people, location/coordinates, camera/lens/exposure metadata,
  and description when those fields exist.
- Selecting a recognized person dismisses the sheet and viewer, then navigates
  to that person's detail route.
- Loading and failure are local to the sheet and do not close or replace the
  underlying pager.
- Detail/loading/error/action feedback is keyed by the displayed asset. A
  cancelled request or response for a different asset cannot publish metadata
  actions for the current sheet.
- Finite latitude/longitude within inclusive geographic bounds expose explicit
  Open in maps and Copy coordinates actions, even without a textual location.
  Maps uses a coordinates-only HTTPS URL; the clipboard receives a plain pair.
  Copy success and dispatch failures use resource-backed accessible feedback.
- The sheet exposes Show in Timeline through an optional date callback. Its
  caller supplies the settled asset's canonical `createdAt` so date grouping
  agrees with Timeline: instants use the device time zone, valid ISO local
  datetimes/dates retain their date. A supplied malformed canonical value hides
  the action. Expanded-detail date fallback is allowed only when canonical
  data was not supplied, and requires a fully valid ISO value.
- A date action closes Info and any child stack, then completes the base
  viewer's return preparation and existing exit lifecycle before routing. The
  clicked child date is separate from the unchanged base return asset/bucket;
  Memories still returns to its origin cover. Root navigation pops to the
  existing Main entry, and Main delivers a uniquely identified ephemeral request
  to the existing Timeline tab/resolver. Loading delays delivery; ready-empty
  targets resolve to the existing unavailable-date feedback. Matching-ID
  acknowledgement, session epochs, and logout-start cancellation prevent replay
  or stale navigation.

## Desktop Fullscreen Ownership

- The desktop window host binds `WindowState` and provides a scoped
  `ViewerFullscreenController`; mobile and previews use an unsupported default.
- A viewer session starts owning placement at its first fullscreen action.
  Slideshow leases additionally retain the placement at show entry. Releasing
  a show restores that entry placement, while closing its viewer restores the
  viewer's entry placement, including maximized or already-fullscreen states.
- Nested stack viewers inherit the parent session through composition. Covered
  parents cannot change placement, and nested releases cannot overwrite parent
  restoration targets. Closing a parent invalidates its entire subtree; stale,
  duplicate, forgotten, and abandoned cleanup is safe.
- Window visibility/non-minimization is distinct from application foreground
  state. The bridge does not alter server-status focus monitoring or the default
  playback foreground gate. Detached slideshow windows explicitly opt into their
  per-window eligibility policy described below.
- Fullscreen controls and F are available only where the host supports them.
  The remembered automatic-fullscreen option acquires a show lease that survives
  pause/coverage/transient focus loss. Focus loss can freeze presentation time;
  it must not stop the show, discard history, or release/recreate the lease.
  Escape stops slideshow first, then exits fullscreen, then dismisses the viewer
  on subsequent presses. Modal and covered-viewer shortcut gates still apply.

## Detached Desktop Slideshow Windows

- The viewer overflow action **Start slideshow in new window** is available only
  when a desktop launch host and source are supplied. It reuses slideshow options
  and captures the settled asset without hiding the base viewer's chrome on
  detached launch; normal in-window playback remains available (and desktop
  `Space` in-place launch requires more than one asset while detached singletons
  remain supported).
  Timeline, Album, Person, executed Search, Favorites, selected Memory, and Stack
  viewers supply independent source descriptors, never screen callbacks or VMs.
- Each native window owns its store, `SlideshowWindowViewModel`, overlay,
  fullscreen controller, playback binding, media players, and wake lease.
  Process Koin/Coil and cached repositories remain shared. Closing the library
  leaves admitted shows running; File -> Show library reopens/raises it, Quit
  closes everything, and closing the last window exits. Closing one show releases
  only its resources. Escape retains stop -> leave fullscreen -> close ordering.
- Album/Person full sync supplies a complete retained metadata snapshot. Search
  uses the executed endpoint/criteria and exhausts validated continuation; Favorites
  preserves owner filtering and sparse-page traversal. Preparation is cancellable,
  can delay playback, and never preloads all media. Failures expose Retry/Close;
  missing opening identity never falls back to page zero. Selected Memory and Stack
  lists are already complete. Static membership remains fixed after preparation.
- A detached Timeline window reconciles captured counts with the active
  session’s verified Room membership before opening the requested asset ID.
  It reads subsequent months from the same verified cache. A missing opening
  ID or an incomplete month exposes manual-refresh guidance.
- Detached eligibility is visible, not minimized, and not terminal. Focus loss
  or another foreground application does not pause it. This explicit binding
  policy also controls its normal-video eligibility; other viewers and server
  monitoring retain their existing lifecycle policy. Info/covered-stack/pause
  gates still apply. Empty sources show unavailable feedback. A singleton photo
  stays still. A singleton video honors its option: Skip shows no-playable feedback,
  Thumbnail stays still, and Play pauses at completion or the video limit, retaining
  the current frame and releasing its wake lease. Resume or Next explicitly replays
  it; it never loops automatically. Skip with one remaining photo shows that photo.
- Auto-start happens once after the opening source resolves. Every manual or
  delayed start samples shared mute inside the binding's serialized command;
  queued mute updates also sample the current value when consumed. Presentation
  options are per-show, while mute remains device-wide without restarting shows.
- Detached Info does not expose person/date navigation without a routing owner.
  Nested stacks keep their source authority. Account admission and termination
  are owned by the contract in `auth-session.md`.

## Slideshow

- Slideshow is offered only when the viewer has more than one page.
- `SlideshowConfig` independently selects sequential/random order, a validated
  1–120-second duration, Still/Pan-and-zoom motion, Cut/Fade/Slide transition,
  Skip/Thumbnail/Play video policy, mute, an optional positive video cap,
  captions, and desktop automatic fullscreen. Preferences go through the
  existing settings UseCase/Action and viewer-preferences ViewModel. They are
  device-wide and survive logout; current assets, history, requests, and caption
  metadata remain ephemeral to the viewer session.
- The in-show mute control also updates the remembered mute preference through
  the ViewModel/Action, preserving the other saved options. It does not persist
  the current slide, timer, media request, or history.
- Sequential order wraps. Random order uses a no-repeat cycle and avoids an
  immediate repeat across cycles. Previous traverses displayed history; Next
  replays forward history before drawing a new target. Skipped and unresolved
  candidates must not become displayed history. Genuine source membership/order
  changes reconcile identity and surviving history; materialization alone does
  not restart playback order. A manual Next advances past a pending target.
  Previous can return to the last displayed visit without recording the pending
  target. Suspend timer wakeups while paused or inactive.
- Full-resolution readiness plus completed transition starts the still-image
  dwell. Thumbnail placeholders, displaced URLs/retry requests, and previous
  visits cannot start or advance the timer. Dwell and pan/zoom share accumulated
  monotonic presentation time; pause/background/coverage/blocking Info freezes
  both. A new manual visit starts a full interval, while resume retains time.
- Cut changes pages directly, Slide uses pager movement, and Fade retains only
  the outgoing and target media rather than traversing intermediate shuffled
  pages. Completion messages are generation-checked before advancing the
  controller. Offscreen/covered videos remain paused.
- Incoming slideshow media receives its request before the pager settles, so
  a Slide destination mounts its pan/zoom renderer at the initial pose before
  becoming visible. Readiness can arrive during movement; dwell still waits
  for transition completion. Actual video playback remains settled-page gated.
- On navigation the controller captures the outgoing still request and motion
  progress before resetting the incoming visit. The outgoing page retains that
  request-keyed renderer and frozen transform instead of reverting to a fitted
  image. Retention is one outgoing still frame, replaced when leaving another
  still and cleared on stop; it contains no decoded bitmap. Stale outgoing
  readiness callbacks cannot complete the incoming request.
- Pan translation uses the graphics layer's current measured size directly,
  avoiding a first-frame zero-size offset followed by a measurement-state jump.
- While slideshow is active, its binding owns Timeline pager navigation.
  Timeline's normal projection reconciler must not restore the previous settled
  anchor when another bucket materializes during a slide. It waits for both
  pager movement and slideshow transition completion before recording the new
  settled identity. This keeps the displayed page and request-bound readiness
  callbacks aligned for manual Previous/Next, keyboard arrows, and auto-advance.
- Slideshow actions use icon-only buttons: Previous/Next,
  Pause/Resume, Retry, Mute/Unmute, Info, fullscreen where supported, and Exit.
  Localized content descriptions name each action for accessibility without
  rendering visible button text. Failure messages and enabled captions remain text.
  Controls retain wrapping layout, existing enablement, and action callbacks.
- Play video starts while awaiting progress, disables looping, and uses a fresh
  player generation for each visit. Pause/resume retains the same visit and
  playback position. MediaMP positive observed position establishes readiness;
  duration, play commands, and initial nonbuffering do not. A valid short-video
  end can complete before the first positive progress event. Completion/cap
  events advance at most once, and the cap uses media position.
- Active-time startup and no-progress watchdogs bound unavailable media to
  15 seconds. Failures remain visible briefly before skipping; three consecutive
  failures pause for Retry/Next/Exit. Successful readiness resets the streak.
  Only known videos stay excluded under Skip. A transient failure remains
  eligible on a later visit. Keep the last possible failed slide available for
  Retry or late readiness. Keep Retry available through repeated identical
  bucket failures until a new status or materialized asset arrives.
  Lazy Skip distinguishes all-video input from
  loading, failed, and cache-policy-unavailable buckets. Retry uses the explicit
  retry callback. Missing cache-only rows require manual Timeline refresh;
  slideshow must not override sync policy or repeatedly restart ineffective loads.
- Captions request only current-slide expanded metadata, discard stale reads,
  and bound date/location/description text. Metadata failure cannot block media
  playback or leave the previous slide's caption visible.
- Previous/Pause-or-Resume/Next/Exit controls remain usable while paused or
  failed; playing controls can hide after inactivity. Tap toggles controls rather
  than stopping the show. Exit restores normal viewer chrome.
- Automatic image/video advancement and failure skipping are not interactions:
  they neither reveal controls nor restart their three-second inactivity timer.
  Manual navigation still reveals controls. Desktop mouse movement, scrolling,
  and keyboard input reveal controls and restart that timer in both static and
  Timeline viewers, including detached windows. Stationary-pointer events caused
  by media replacement do not count as interaction; paused/failed/focused-control
  visibility rules remain in effect.
- `ScreenWakeLock` stays acquired only while actively presenting playback and
  releases on pause/background/exit/disposal. Android reference-counts
  `FLAG_KEEP_SCREEN_ON` per presenting `Window` and iOS reference-counts
  `idleTimerDisabled` per `UIApplication`, with per-handle held state and a
  dedicated lease effect separated from `SlideshowBinding` disposal so window
  changes transfer the lease without closing playback. JVM uses one balanced
  process-wide owner on a single ordered daemon worker thread (returning
  immediately to the UI caller and draining synchronously on `shutdown()`):
  Windows performs acquire/reset on that same dedicated JNA thread, macOS owns a
  `caffeinate` process, and Linux owns a `systemd-inhibit` process when
  available. Missing native commands are a safe unsupported fallback, and
  application exit closes only the process/thread owned by ImmichGallery.

## Input And Chrome

- Mobile/tablet supports horizontal paging, still-image pinch/pan, tap-to-toggle
  chrome, downward drag dismissal, and an upward drag or bottom handle for Info.
- JVM additionally supports Left/Right page navigation (displayed history during
  slideshow), Space to open slideshow options or pause/resume an active show,
  `I` for Info, and F for supported fullscreen. Escape follows slideshow,
  fullscreen, then viewer dismissal precedence. The shortcut focus effect also
  follows slideshow presence: stopping a show can remove its focused button,
  so the normal viewer must reclaim focus for subsequent keys.
- Grid density uses pinch zoom on touch platforms and Ctrl/Cmd-wheel on JVM;
  that is separate from full-image zoom inside the viewer.

## Verification Targets

Synthetic JVM Compose tests may provide `LocalViewerPlaybackEnvironment` to
replace external media rendering, time, and wake inhibition while retaining the
actual overlay, controller, pager, and callbacks. Production defaults retain
native rendering, monotonic time, automatic ticks, and platform wake locks.
Those tests establish interaction/state wiring; native player output, OS window
placement, clipboard/maps dispatch, and Android/iOS device behavior require
separate runtime evidence.

- swiping before dismiss returns to the settled asset rather than the original;
- a Memories viewer returns non-cover pages to its originating cover card;
- missing or still-pending open sources do not fall back to page zero;
- a Memories viewer shows every fractionally active page dot when the complete
  row fits, including 20 assets at 320dp, and otherwise shows fractional
  full-width segmented progress;
- a fully off-screen return source is made visible before exit;
- still-image retry is URL-scoped and prefetch stays bounded/disposed;
- still-image zoom prevents accidental drag dismissal;
- only the settled video plays and platform authentication reaches Immich;
- Info loading/failure does not destroy the pager;
- slideshow preserves displayed history through lazy materialization, skips
  videos in both directions, shares ready dwell/motion time, rejects displaced
  events, bounds failures/stalls, and balances the wake lock;
- desktop shortcuts act only while the viewer is enabled and do not interfere
  with open dialogs/sheets.
