# Timeline Data, Cache, Mosaic, And Rendering

This document explains how the Timeline screen fetches data, caches it, computes
Mosaic layout data, and renders the photo grid. Keep this document updated when
changing Timeline cache, sync, Mosaic, scrollbar, overlay, or rendering behavior.
For cross-screen Mosaic architecture and shared engine/cache rules, also read
`docs/ai/mosaic-rendering.md`.
For standard justified row packing, also read `docs/ai/row-packing.md`.
For cold sync, warm launch, manual refresh, and no-op bucket refresh rules, also
read `docs/ai/timeline-sync.md`.

A crop in the normal viewer updates the matching asset and its affected
bucket snapshots. Reload changed materialized buckets from Room. A recrop
with unchanged layout inputs refreshes image identity only. Keep the viewer
open during layout repair. Gallery Refresh also retries pending edits. See the
[shared editor rules](ai/media-viewer.md#photo-cropping).

Desktop **Start slideshow in new window** uses a separate window-owned loader
and the existing Timeline overlay. It reconciles captured counts with verified Room membership, resolves
the selected asset by ID, then materializes subsequent cached buckets on demand without
keeping this grid or its ViewModel alive. See `docs/ai/media-viewer.md` for window
behavior and `docs/ai/timeline-sync.md` for its unchanged refresh boundary.

## Main Actors

- `TimelineScreen` owns Compose UI state that is local to the screen: lazy-list
  state, overlay selection, shared-element transition state, visible bucket
  reporting, scrollbar drag callbacks, and width/height reporting.
- `TimelineViewModel` owns Timeline screen state. It observes Room bucket
  metadata, materializes visible bucket assets, optionally queues server
  refreshes according to the Timeline sync policy, reads persisted Mosaic
  assignments, builds `TimelineState`, and keeps derived display-item caches.
- `TimelineOverlayCoordinator` owns the overlay API key/detail/filename access,
  viewer-scoped stack reads, and the atomic asset/bucket return target.
  `TimelineViewModel` remains the screen boundary and delegates those
  overlay-session operations.
- Timeline use cases/actions keep the ViewModel out of repositories:
  `GetTimelineBucketsUseCase`, `GetBucketAssetsUseCase`,
  `LoadBucketAssetsAction`, `SyncAllTimelineAssetsAction`,
  `PrepareTimelineMosaicCacheAction`, and
  `GetTimelineMosaicCacheStatusUseCase`.
- `TimelineRepository` owns Immich API calls, bucket/asset Room writes, ordered
  asset change detection, and sync metadata.
- `TimelineMosaicCacheRepository` owns persisted Timeline Mosaic assignment,
  display-cache, section geometry, and aggregate geometry reads/writes. Mosaic
  assignment, progressive chunks, fallback projection, and geometry math go
  through the domain `MosaicRenderEngine`; old split Timeline/detail renderer
  logic must not be reintroduced.
- Room stores bucket metadata, timeline asset refs, asset rows, and persisted
  Mosaic assignments. The in-memory `bucketAssetsCache` stores materialized
  assets for buckets currently needed by the grid or overlay.

```mermaid
graph LR
    screen["Timeline screen"] --> viewModel["Timeline view model"]
    viewModel --> reads["Timeline read use cases"]
    viewModel --> actions["Timeline actions"]
    reads --> repository["Timeline repositories"]
    actions --> repository
    repository --> api["Immich API"]
    repository --> room["Room cache"]
    room --> repository
    repository --> viewModel
    viewModel --> state["Timeline state"]
    state --> screen
```

## Sync Overview

Timeline sync architecture is documented in `docs/ai/timeline-sync.md`. Keep the
details there so cold sync, warm launch, manual refresh, no-op refresh handling,
and cache-off Mosaic policy have a single source of truth.

In short:

- The Timeline shows its loading gate until a verified catalog is available.
  It accepts Immich’s date-only month identifiers and uses them unchanged to fetch each month.
  Albums and People remain reachable. If a later month fails to load, the grid
  keeps verified photos visible and shows the connection or compatibility error.
  If the app cannot read its startup metadata or save an update, it shows a cache error.
  Cold sync writes its completion marker after required asset sync succeeds and,
  when cache results are enabled, Mosaic geometry is prepared.
- Warm launch is cached-first: it keeps cached refs visible and materializes
  only visible or targeted bucket assets. Current cache-only warm policy skips
  non-manual server refresh; if that policy is disabled, warm launch may also
  refresh metadata and visible bucket assets in the background.
- Manual refresh blocks the visible-refresh queue and refreshes every metadata
  bucket while preserving cached rows on failure. Android owns this work from
  `SyncForegroundService` after the user action starts a foreground service;
  JVM/iOS run the same coordinator from the ViewModel. Cache-off manual refresh
  does not clear Mosaic state before asset sync.
- Unchanged bucket refreshes must not rewrite rows, bump asset revisions, repack
  RowPacking output, or enqueue Mosaic work.

## Warm Launch Screen Flow

This section describes what the user sees and how the Timeline screen behaves
during warm sync. The lower-level sync algorithm lives in
`docs/ai/timeline-sync.md`.

The sync policy uses the verified catalog and the cold-complete marker. The
screen can already display a partial cache offline while a rebuild is pending.
Each verified month supplies its current membership count.

1. `TimelineViewModel` observes cached `timeline_buckets`.
2. It reads the per-month verification markers into `_bucketData.cachedBuckets`.
3. `TimelineScreen` renders verified membership, including a verified empty library.
4. A pending-month message covers unverified catalog entries. Their estimates
   contribute zero pages. Verified refs are materialized on demand.
5. With cache results enabled, skeleton reads load every bucket's section
   manifest and section geometry ranges for both `MONTH` and `DAY` groupings,
   validated against `timeline_bucket_snapshots` without reading assets. Missing
   expected positive-count cached/loaded buckets are repaired via
   `PrepareTimelineMosaicCacheAction` before opening the skeleton gate. The
   Timeline state is held (last layout, or loading on cold start) until all
   expected positive-count cached/loaded buckets have valid skeletons for both
   `MONTH` and `DAY`, then every bucket renders headers plus one placeholder
   per final band with the band's own key and height, so replacement does not
   move the list. Prepared skeletons for both `MONTH` and `DAY` are retained in
   memory by `TimelineSkeletonIdentity` (bounded to the active `MONTH`/`DAY`
   pair plus the most recent alternate prepared pair) and restored under `timelineRuntimePublicationMutex`
   when switching `MONTH` ↔ `DAY` or applying a prepared `ViewConfig`.
   Empty persisted reads before bucket observation marks `isSourceReady` remain
   pending (`Loading`), and an authoritative successful empty library stores
   empty dual-group identities to open readiness.
   `timelineGeometryReady` opens only when dual-group skeleton coverage is
   complete. If repair fails, the skeleton becomes `Failed` and the gate stays
   closed. With verified photos and no drawable layout, Retry rebuilds from
   the local cache. A successful layout repair clears its own error.
6. Under the current cache-only warm policy, no background server sync runs on
   warm launch. If warm server refresh is enabled, a background sync refreshes
   bucket metadata and records stale or removed buckets without fetching every
   bucket's assets.
7. Visible bucket reporting starts immediately from `TimelineContent`. The
   screen maps visible display indexes through `TimelineDisplayIndex` to bucket
   indexes, then calls `onVisibleBucketsChanged(...)`.
8. The ViewModel materializes visible/target cached assets from Room before any
   optional network work. After `250ms` of continued idle time it expands to the
   nearby prefetch window; that neighbor materialization publishes in small
   chunks with cooperative yields between chunks.
9. Materialized buckets update `bucketAssetsCache`, become loaded in
   `_bucketData`, bump a render-only materialization revision, and rebuild only
   their derived display items. Batched publication avoids one RowPacking/
   display-index rebuild per nearby bucket during the first scroll window. If
   Mosaic is disabled, this is where standard RowPacking rows appear. If Mosaic
   is enabled, loaded sections render placeholders until current-config Mosaic
   state is ready.
10. Under cache-only warm policy, the flow stops here for server work; the next
   server update comes from manual refresh. If warm server refresh is enabled,
   the same visible/nearby buckets are queued for serial server refresh, with
   visible or targeted buckets ahead of stale offscreen refresh work.
11. If a refresh confirms an already-loaded bucket’s content, ownership and
   verification, the screen keeps the existing rows/bands without bumping the bucket
   revision or re-requesting Mosaic.
12. Each affected loaded bucket reloads changed Room content, advances its
   revision, clears stale Mosaic state and rebuilds display items. A transfer
   can affect both months.

```mermaid
graph TD
    start["Warm app launch"] --> buckets["Observe cached bucket metadata"]
    buckets --> refs["Read month verification and membership counts"]
    refs --> render["Render normal Timeline shell"]
    render --> placeholders["Show headers and placeholders"]
    render --> visible["Visible bucket callback"]
    visible --> materialize["Materialize visible/nearby cached assets"]
    materialize --> rows{"Mosaic enabled?"}
    rows -->|No| rowPacking["Build RowPacking rows"]
    rows -->|Yes| mosaicState["Show Mosaic placeholders or ready bands"]
    visible --> policy{"Cache-only warm policy?"}
    policy -->|Yes| stop["Stop before server refresh"]
    policy -->|No| queue["Queue serial visible server refresh"]
    queue --> server["Fetch bucket assets from server"]
    server --> changed{"Ordered content changed?"}
    changed -->|No| keep["Keep current display state"]
    changed -->|Yes| invalidate["Reload assets and invalidate bucket layout"]
```

Warm sync should feel like a cached screen. The user can scroll, open the
overlay, use the scrollbar, and load targeted buckets while Room-backed assets
materialize. Under cache-only warm policy there is no background repair until
manual refresh; when warm server refresh is enabled, metadata sync and visible
bucket refreshes continue in the background. Network work should never collapse
already cached rows into unloaded placeholders unless that bucket's content
actually changes or no cached rows exist.

## Cache And Invalidation Model

Count a moved photo once across verified months, including previously duplicated
caches. See [bucket ownership](ai/timeline-sync.md#bucket-asset-sync). A failed
local read offers Retry in the grid or pager. Verified empty months stay empty.

Timeline uses multiple cache layers, each with a different purpose.

- Room `timeline_buckets`: ordered bucket metadata from Immich.
- Room `timeline_asset_refs`: ordered relationship rows from bucket to asset.
- Room `assets`: shared asset metadata used by timeline, details, albums, and
  people where applicable.
- `TimelineRepository` retains removed asset metadata in session memory while
  a move between months is unresolved. Destination preparation uses it only
  when Room has no row, then revalidates known edits. Successful destination
  writes consume it; unused copies wait for a successful full pass after bucket
  metadata requested after their removal. Failures preserve it for retry.
  Session reset clears it,
  and app restart intentionally loses it; Room schema and candidate-only SQL
  pruning remain unchanged.
- Room `timeline_mosaic_assignments`: persisted Mosaic assignments for a bucket
  or day section, keyed by group mode, configured column count, asset fingerprint, and
  enabled Mosaic families.
- Room `timeline_mosaic_geometry`: width-keyed placeholder geometry summaries
  for persisted Mosaic sections. Geometry rows are keyed by assignment identity,
  rounded Timeline width, and geometry version; max row height and spacing are
  validation fields and stale rows are recomputed. Each row stores both the
  aggregate `placeholderHeight` for the section and `geometryRangesJson`.
  Geometry ranges store source range plus layout height for each final real
  Mosaic band or completed fallback row. Cache-enabled Timeline renders one
  placeholder per range keyed by source range; bucket aggregate geometry is
  only a fallback when no valid skeleton exists.
- Room `timeline_bucket_snapshots`: per-bucket asset count and hashed ordered
  fingerprint, refreshed by every shared asset write and Timeline ref
  replacement, used to validate the skeleton without loading assets.
- Room `timeline_bucket_geometry`: width-keyed aggregate placeholder geometry
  for whole buckets. Unloaded buckets use this after cold sync and on warm
  launch, including day group mode where the aggregate includes day headers and
  spacing. Runtime readiness is keyed by bucket, group mode, column count,
  families, asset revision, rounded full Timeline width, max row height,
  spacing, and geometry version; missing exact geometry falls back to projected
  or count placeholders instead of rendering header-only.
- Room `timeline_mosaic_display_cache`: optional width-keyed mixed display cache
  for ready Mosaic sections. If `ViewConfig.cacheMosaicResults` is disabled,
  Timeline bypasses disk Mosaic artifact reads for rendering and computes
  runtime Mosaic state for materialized buckets after active scrolling settles.
  Reads never backfill missing rows.
- `bucketAssetsCache`: in-memory `timeBucket -> List<Asset>` used by both grid
  display building and `TimelinePhotoOverlay`.
- `_bucketData`: render-facing bucket state: buckets, cached, exact-key
  geometry-ready, loaded, loading, failed sets, and per-bucket `assetRevisions`.
  Geometry-ready means exact placeholder height exists for the active geometry
  key; it does not mean assets are materialized.
- `_uiConfig`: group size, row height, viewport, Mosaic config, banners, sync
  flags, and requested Mosaic config.
- `_mosaicStates`: runtime view of persisted Mosaic assignment availability for
  sections that have been requested by the ViewModel.
- `TimelineRuntimeStateStore`: CAS-backed owner for Timeline runtime-only
  Mosaic state that must be coherent across workers: day-group memoization,
  runtime Mosaic resume checkpoints, deferred materialized bucket ids, and the
  deferred-scroll Mosaic publish batch. It guards entries with global and
  per-bucket runtime generations so stale computations cannot reinsert
  checkpoints, deferred publishes, materialized-bucket publishes, or day groups
  after invalidation.

Sync success and content change are intentionally separate. A server refresh can
succeed and write rows without changing ordered persisted assets. In that case
the ViewModel should not bump `assetRevisions`, clear display caches, or repack
the bucket. Only ordered content changes increment that bucket revision.

Removed buckets are different from count-changed buckets. Removed buckets clear
refs and Mosaic assignments immediately. Count-changed buckets keep old refs
until that bucket's asset refresh succeeds, so cached rows do not collapse while
background work is in flight.

## Mosaic Calculation

Timeline Mosaic avoids continuous computation while scrolling. Visible cached
asset rows publish before Mosaic readiness so thumbnail loading is not blocked
by assignment or cache work. The expensive assignment calculation happens after
server sync for buckets whose ordered asset content changed, or after scroll
settles when cache results are disabled. Runtime Timeline Mosaic uses a
dedicated ordered one-bucket worker and the Mosaic dispatcher. Requests merge
into the worker queue outside interactive scroll. Lazy-list scrolling and
scrollbar dragging share one pause state: an already-running bucket may finish,
but unstarted render-demand work is discarded and new drag targets replace one
recorded final target instead of entering the queue. At settle, the final target
runs before settled visible buckets. Radius neighbors are warmed only after
`250ms` of continued idle time. Successful Mosaic display replacement produced
during scroll is deferred and filtered to the final target and settled viewport
before publication.

If a materialized requested bucket misses current-config persisted Mosaic
artifacts, the ViewModel computes runtime Mosaic for that same active config so
the bucket does not remain placeholders-only after an interrupted cache build.
That runtime path never reads old-config artifacts. It displays placeholders
while pending, interrupted, failed, or partially unresolved, and may display
fallback Mosaic rows only after the active-config section reaches completed
ready projection.

Changed or missing Timeline Mosaic rows may also publish session-only
progressive chunks while the full assignment pass is still running. Progressive
chunks are not a Room persistence contract: they exist only in ViewModel runtime
state so large sections can show ready Mosaic content before the final complete
section row is written.

### When Mosaic Is Computed

Mosaic assignments are computed in these cases:

- Cold first sync with cache results enabled: after all bucket assets are synced,
  changed successful buckets are precomputed.
- Visible bucket refresh: after a visible/nearby bucket server refresh succeeds
  and `TimelineBucketAssetSyncResult.changed == true`, but only for sync-time
  cache preparation when cache results are enabled.
- Manual refresh: each refreshed bucket can trigger precompute if its ordered
  assets changed and cache results are enabled.
- Requested config repair: if current-config persisted Mosaic artifacts are
  missing or invalid for a requested materialized bucket, render-demand runtime
  Mosaic compute repairs that requested config. Timeline rendering does not
  fetch or display an older Mosaic config as a substitute.
- Cache-off render demand: when Mosaic is enabled and cache results are disabled,
  visible/targeted materialized buckets compute runtime Mosaic directly. Cold,
  warm, and manual sync sources do not compute runtime Mosaic.

Active scroll and scrollbar drag do not start new Mosaic assignment work.
After an applied width, grouping, density, or Mosaic-family change, visible or
targeted materialized buckets request the new current configuration. A valid
persisted artifact may satisfy that request; otherwise render-demand runtime
work computes the current configuration and can persist a repair when cache
results are enabled. Timeline never substitutes an older configuration.
Pending rows remain geometry-preserving placeholders, and Timeline
Mosaic-enabled photo content must not render standard justified-row fallback.

### How Persisted Mosaic Is Built

`PrepareTimelineMosaicCacheAction` owns persisted Timeline Mosaic preparation.
It limits bucket work to four concurrent buckets, reads each bucket once through
`TimelineBucketSnapshotReader`, computes both `MONTH` and `DAY` groupings
(`TIMELINE_MOSAIC_PRECOMPUTE_GROUP_SIZES`) on `Dispatchers.Default`, validates
and returns inline `TimelineMosaicBucketSkeleton`s plus bucket and section
geometry summaries for both groupings, and sends complete bucket artifacts to
`TimelineMosaicCacheRepository` for atomic replacement. A bucket is marked
successful only when all requested groupings succeed. The repository
does not compute Mosaic assignments, display records, fallback rows, or
geometry; it persists, reads, clears, and validates rows only. This standalone
precompute path only operates on materialized Room refs. If bucket metadata says
a bucket has assets but the ordered snapshot is empty, the action fails that
bucket instead of persisting zero-height Mosaic geometry. A legitimately empty
bucket is successful only when metadata confirms the expected count is zero or
absent.

For each bucket:

1. Read `TimelineBucketSnapshot`, which contains ordered domain assets plus the
   bucket metadata count, and reject unsynced empty reads when metadata still
   reports assets.
2. Compute `orderedTimelineAssetsFingerprint(assets)`.
3. Split into Mosaic sections:
   - month/group modes use one month section.
   - day group mode uses one shared domain projector for both Timeline display and
     Mosaic precompute. It writes valid local-date sections newest-first, then a
     stable final unknown-date section for unparseable timestamps. Unknown-date
     assets preserve Timeline source order, so grouping never drops an asset.
4. For each section, call `MosaicRenderEngine.computeSection()` using the fixed
   assignment `MosaicLayoutSpec`, measured display `MosaicLayoutSpec`, grid
   spacing, max row height, and normalized enabled families.
   When progressive runtime updates are enabled for a missing or changed
   section, the same source-order scan emits an in-memory chunk after each
   stable batch of eight Mosaic bands. A chunk owns a contiguous source-asset
   range. If no valid template exists at a source index, the scanner advances
   by one asset instead of using standard row packing as a skip heuristic.
5. `TimelineMosaicArtifactBuilder` converts completed `SectionReady` values
   into assignment artifacts, optional mixed display records, section geometry,
   and aggregate bucket geometry. If cache results are enabled and any display
   row cannot independently validate source coverage, the whole bucket artifact
   build fails and writes nothing.
6. Compute aggregate bucket geometry from section geometry. Month mode stores
   placeholder chunks for the month section height. Day mode uses exact section
   heights plus one day header per section, inter-item spacing, and the same
   placeholder chunk count used by `buildPhotoGridPlaceholderItemsForHeight()`.
7. Replace rows for that exact bucket/group/column/family config in
   `timeline_mosaic_assignments`, display cache, section geometry, and
   aggregate bucket geometry. Cache-off preparation clears stale display rows
   in the same transaction because the transaction replaces the full artifact
   set for that bucket/config.

Progressive chunks use the same generation, group mode, column count, Mosaic
families, bucket revision, and full-screen geometry identity as persisted cache
reads. Stale chunks must be ignored after a config, width, or content-revision
change. Once the complete persisted section row is available, `Ready`
assignments replace the partial runtime chunks.

Partial rendering must preserve source order and exact height: valid ready
chunks render final real Mosaic bands only when matching section geometry is
available, invalid chunks render placeholders, and pending source ranges render
chunk-aligned exact placeholders. Partial output maps chunk ranges onto
`geometryRangesJson`; unresolved final geometry ranges collapse into exact-
height placeholders and the mixed partial output must preserve the final ready
section height within `0.5f`. If validation fails, Timeline keeps the exact
placeholder until ready output arrives. Without section geometry, partial
chunks remain buffered/resumable and must not render rough placeholder output.

Progressive chunks are buffered in the ViewModel before entering
`_mosaicStates`. The buffer is protected by a mutex, deduplicates chunks by
source range, and only drains chunks for visible, nearby, or explicitly targeted
buckets. New chunk arrivals use a short 250 ms throttle so a large bucket does
not rebuild Timeline state for every computed band batch; visibility and
scrollbar-target changes flush immediately. The buffer has no memory cap today:
chunks are session-only, cleared on bucket/config invalidation, and superseded
by complete persisted assignment rows when those rows become available.

```mermaid
graph TD
    changed["Changed bucket ids"] --> action["Precompute Mosaic action"]
    action --> parallel["Run bucket work with limit four"]
    parallel --> snapshot["Read TimelineBucketSnapshot"]
    snapshot --> fingerprint["Compute ordered asset fingerprint"]
    fingerprint --> sections{"Timeline group size"}
    sections -->|Month or larger| month["One month section"]
    sections -->|Day| days["One section per local day"]
    month --> assign["MosaicRenderEngine.computeSection"]
    days --> assign
    assign --> builder["TimelineMosaicArtifactBuilder"]
    builder --> persist["Repository atomic artifact replace"]
```

### Normal Scroll

Normal scroll is driven by one `snapshotFlow` over lazy-list scroll activity and
visible item indexes in `TimelineContent`.

1. Compose reports scroll activity and visible display indexes from one
   snapshot so settle visibility is recorded before the ViewModel resumes work.
2. `visibleBucketIndexesForDisplayIndexes()` maps them through
   `TimelineDisplayIndex`.
3. `onVisibleBucketsChanged(..., VisibleScroll)` stores visible bucket indexes
   and updates the Mosaic anchor while active scroll is paused; it does not
   start materialization, geometry, or Mosaic reads for transient viewports.
4. On settle, cached assets for the final visible buckets are materialized from
   Room before network refresh when possible. Nearby prefetch begins after
   `250ms` idle, so cached rows can render without per-frame rebuild churn.
5. Persisted Mosaic rows are read for loaded requested buckets through the same
   ordered Mosaic worker queue. Visible or targeted buckets stay ahead of
   offscreen and deferred buckets. Config changes enter the queue through
   `BeginReset` / `ResetBoundary` / `EndReset`, so new work starts only after
   runtime generations and buffered state are cleared. A generation, config,
   geometry, and asset-revision guard prevents stale reads from publishing after
   the user scrolls elsewhere, content changes, or Mosaic config changes.
6. `_mosaicStates` receives `Ready` assignments for available sections. The
   state combine pipeline rebuilds only bucket/section display items whose cache
   key changed. Starting scroll drops unstarted render demand but does not cancel
   the active bucket worker; settle queues only the final visible/target demand.
   Deferred Mosaic output is keyed by state section, geometry section, and
   repair bucket; scroll-settled drains publish the newest current value per key
   through one atomic signal-buffer insertion.
7. If progressive Mosaic chunks were buffered for any visible or nearby bucket,
   the ViewModel flushes them immediately; offscreen chunks remain buffered
   until their bucket becomes visible, nearby, targeted, invalidated, or
   replaced by a complete persisted row.

```mermaid
sequenceDiagram
    participant UI as TimelineContent
    participant VM as TimelineViewModel
    participant DB as Room
    participant Repo as TimelineRepository

    UI->>UI: read visible list indexes
    UI->>VM: report visible buckets
    VM->>VM: pause while scrolling; select settled buckets
    VM->>DB: materialize cached assets if available
    alt cache-only warm policy
        VM->>VM: stop before server refresh queue
    else warm server refresh enabled
        VM->>VM: queue serial visible server refresh
    end
    VM->>Repo: request persisted Mosaic rows
    Repo->>DB: read Mosaic assignment rows
    Repo->>DB: validate asset fingerprints
    Repo-->>VM: ready assignments and missing buckets
    VM->>VM: publish current Mosaic state
    VM-->>UI: timeline state with display items
    VM->>VM: wait 250ms idle, then warm nearby buckets
```

When scrolling stops, a second `snapshotFlow` sends `ScrollSettled`. This uses
the same visible bucket mapping, but it lets the ViewModel reprioritize around
the final settled viewport after fast gesture movement.

### Scrollbar Fast Scroll

Scrollbar dragging uses the Timeline page index instead of raw lazy-list item
fractions. This keeps scrollbar labels, year markers, handle position, and drag
targets aligned with asset counts instead of display row counts.
The label provider uses typed section labels from `TimelineDisplayIndex`
instead of parsing localized strings; localized month/unknown-date text is
resolved at composition time, while scroll/pager identity remains keyed by
stable bucket, section, page, grid, and asset identifiers.

1. `ScrollbarOverlay` sends a fraction during drag.
2. `TimelineViewModel.scrollTargetForFraction()` maps that fraction through
   `TimelinePageIndex` and `TimelineDisplayIndex` to a `TimelineScrollTarget`.
3. The UI scrolls the `LazyColumn` to the target display index.
4. The first drag target and each bucket change call
   `onViewportBucketTargeted(..., ScrollbarDrag)` immediately. The ViewModel
   records only the latest target; it does not start per-target materialization,
   Mosaic reads, or geometry work during the drag.
5. Drag stop always calls `onViewportBucketTargeted(..., ScrollbarStop)`
   immediately, even if it stops on the last drag bucket.
6. On drag stop, the ViewModel loads the final target first, followed by settled
   visible buckets. It does not cancel an already-running Mosaic worker or
   persisted-geometry read.
7. If the viewport remains idle for `250ms`, nearby buckets are materialized and
   persisted geometry is warmed. The ViewModel does not compute new Mosaic
   assignments during the drag.

```mermaid
graph LR
    drag["Scrollbar drag fraction"] --> target["Resolve scroll target"]
    target --> scroll["Scroll list to display index"]
    scroll --> commit{"Drag committed"}
    commit -->|No| dragTarget["Record latest drag target"]
    commit -->|Yes| stop["Immediate stop target"]
    dragTarget --> drag
    stop --> load["Load final target and visible buckets"]
    load --> read["Read persisted Mosaic assignments"]
    read --> state["Update Mosaic state"]
    state --> render["Render Mosaic placeholders or bands"]
```

### Mosaic Display State

`_mosaicStates` stores section-level runtime state:

- missing or `Pending`: unloaded buckets render exact placeholders; loaded
  materialized sections render placeholders, not fallback thumbnail bands.
- `Partial(chunks)`: valid chunks render real Mosaic bands and unresolved or
  invalid materialized ranges render placeholders.
- `Ready(assignments, displayRecords)`: replay persisted mixed display records when they
  exist, cache results are enabled, and those rows validate source coverage for
  the current ordered assets. Otherwise project the completed assignments through
  `MosaicRenderEngine.projectReadySection(...)`; that completed projection may
  include cropped full-width fallback rows for source ranges no template could represent.
- `Failed`: render placeholders and retry through the normal runtime/cache
  preparation path. Failed state must not show fallback thumbnail bands.

Pending Mosaic placeholders should preserve list position. If cached assets and
persisted assignments are already available, the preferred placeholder height is
the persisted geometry summary for the current rounded Timeline width. Timeline
Mosaic cache reads are pure: if matching geometry or display-cache rows are
missing, reads report the missing state and do not backfill rows. Explicit
prepare/precompute actions are the only paths that write Mosaic cache rows. If
cached assets are available but assignments are still missing, placeholders use
exact section geometry when available and otherwise use count/width estimates.
Count-only bucket metadata estimates are used only when asset rows have not been
materialized yet.

When persisted section geometry exists, the placeholder phase emits chunk-
aligned `PlaceholderItem` pieces derived from `geometryRangesJson`, capped at
32 pieces per section unless a piece must split for
`PHOTO_GRID_MAX_PLACEHOLDER_HEIGHT_DP`. The same geometry keeps progressive
partial output height-exact, so placeholders and Mosaic bands can mix without
resizing the section. When section geometry is missing, count/width estimates
are blocking/loading placeholders only and must not be replaced by partial
chunks.

Timeline Mosaic display cache is width-dependent and requested-config scoped. It
stores portable mixed display records, not Compose display objects, keyed by bucket,
section, group mode, configured Timeline Mosaic column count, families key, ordered
asset fingerprint, rounded width, spacing, max row height, and display-cache
version. Assignment rows remain width-independent. Replacing or clearing a
bucket Mosaic config must clear assignments, display cache, section geometry,
and aggregate bucket geometry together.

Runtime Timeline Mosaic also keeps validated mixed display records
inside in-memory `Ready` section state when final projection covers the ordered
section assets. These records avoid repeated assignment projection during state
rebuilds. Assignments remain canonical, partial chunks remain transient, and an
empty resolved-record list means the renderer projects from assignments later.

Timeline Mosaic uses the global `ViewConfig.mosaicColumnCount` while enabled.
The Mosaic settings dialog presents this as density because it controls cell
sizing, not a guaranteed visible tile count. Density changes happen through the
Mosaic settings dialog, not pinch or desktop zoom. When cache results is enabled, applying Mosaic changes blocks in
the dialog while every current Timeline metadata bucket is prepared for the
requested group/column/family/full-screen-geometry key. The blocking prepare
path normally materializes buckets with asset sync, retrying failures once, then
runs explicit Mosaic cache preparation before cache readiness is reported. Under
cache-only warm policy, blocking prepare uses cached bucket rows only and does
not perform non-manual asset sync. The previous requested layout stays visible
until preparation succeeds. If any bucket fails, the draft config is not
persisted or applied. The Timeline grouping control is disabled while Mosaic is
enabled. Width and scroll changes may request persisted rows, but they must not
compute assignments or write cache rows on the hot scroll path.

The reset used before blocking preparation cancels and joins obsolete Mosaic
work, advances runtime ownership, and removes transient partial chunks while
preserving the previously completed layout. Once a prepared group, Mosaic
policy, or layout geometry is actually applied, the ViewModel serializes that
config write with final publication: it installs the new config and clears
incompatible ready/partial state, section and bucket geometry, readiness flags,
and progressive chunks in one publication-gated mutation. The queue reset then
cancels and joins pre-change work before persisted geometry is requested and
visible reads resume. A reset failure aborts the post-reset read path.

## Rendering Pipeline

The ViewModel builds state from three flows:

```mermaid
graph TD
    bucketData["Bucket data state"] --> combine["Combine state flows"]
    uiConfig["UI config state debounced"] --> combine
    mosaicStates["Mosaic runtime state"] --> combine
    combine --> build["Build timeline state on Default"]
    build --> display["Build display items"]
    display --> index["Build timeline display index"]
    index --> state["Timeline state"]
    state --> compose["Timeline content lazy list"]
```

`buildDisplayItems()` is a pure in-memory projection over bucket metadata,
Mosaic state, geometry state, and `bucketAssetsCache`; it must not read Room.
If a bucket has cached refs but no in-memory assets, projection emits
placeholders and waits for the materialization queue. `buildDisplayItems()`
caches derived items per bucket. The cache identity
includes group size, available width, target row height, max row height, Mosaic
column count, view config, bucket order, load/failure state, per-bucket asset
revision, render-only materialization revision, and relevant Mosaic section
state. Bucket order is part of the cache identity because display items store
`bucketIndex`; reusing items across bucket insert/remove/reorder would corrupt
scroll, click, and return targeting.
Timeline launch reports measured width, viewport height, and Mosaic column count
through one combined ViewModel update so the first normal render does not clear
layout/Mosaic state three times. When Mosaic is disabled, launch metric changes
only rebuild RowPacking display state and do not request Mosaic reads.

With **Cache results** enabled, rotating or unfolding keeps the last verified
photos on screen while Timeline loads or prepares Day and Month layouts for
the new viewport. A progress bar below the toolbar indicates pending layout
work. Completed assignments can be projected at the new size once the exact
ranges are ready. Visible months resume without a scroll or server refresh.
If preparation fails, the grid keeps its photos and offers a local retry.
Removing the scrollbar releases any interrupted drag so it cannot keep the
replacement screen paused.

The ViewModel also caches the derived page index, scrollbar data, and display
index by their input identities. Launch-time state emissions that do not change
bucket counts, loaded asset identities, labels, or display items reuse those
derived structures instead of rescanning the whole Timeline.

For each bucket, display items start with a header. Then the bucket renders one
of the following:

- `ErrorItem` if the bucket failed and has no cached rows to keep.
- `PlaceholderItem` rows if assets are not materialized yet or Mosaic rows are
  pending.
- `RowItem` rows from `packIntoRows()` only when Mosaic is off.
- Real `MosaicBandItem` bands and completed full-width `RowItem(kind = MOSAIC_FALLBACK)`
  rows from persisted display cache or strict assignment projection when Mosaic
  is enabled and assets are materialized. Pending, unresolved, invalid, or
  cache-miss Mosaic ranges become placeholders.

`TimelineContent` renders a `LazyColumn` with stable `gridKey` values and
shape-aware content types from `photoGridDisplayItemContentType(...)`. `RowItem`
content type includes photo count and complete/incomplete state, while
`MosaicBandItem` includes tile count and band kind. This keeps Compose slot
reuse within compatible row/band child shapes and avoids rebuilding a reused
item tree from a different thumbnail count while scrolling large buckets.
`TimelineContent` also owns visible bucket reporting, scrollbar callbacks,
sticky header overlay, and sync banners.

Timeline remaps placeholder and Mosaic band keys into Timeline-local keys that
include bucket and section identity. Shared grid builders may produce keys that
are only unique inside one section; reusing those keys directly in the full
Timeline list can make Compose reuse the wrong item when placeholders transition
to partial or ready Mosaic rows. The screen renders with item-based
`LazyColumn.items(...)`, not index-based access, so content identity is driven by
these stable keys and display-item content type.

The sticky month header should derive its label from `TimelineDisplayIndex`, not
by rescanning or keying effects on the full `displayItems` list. The display
index carries `sectionLabelByDisplayIndex`, so the header can map the current
first visible item to a label even while progressive Mosaic updates replace rows
inside the same bucket. During a transient index/key mismatch it keeps the last
non-null label instead of briefly clearing the header.

The same index owns the first asset ID and grid key for every display position,
plus reverse grid-key lookup. Scroll anchoring, bucket restoration, and
scrollbar targeting read those mappings from long-lived effects keyed only on
`LazyListState`; changing display indexes and callbacks flow through
`rememberUpdatedState` rather than restarting effects or scanning display items.

When display items change while the user is scrolled inside loaded content, the
screen anchors the first visible real asset and its current item offset. After
the new `TimelineDisplayIndex` is published, it scrolls that asset back to the
same offset. This preserves the visible position when placeholders above or
inside the viewport are replaced by partial or ready Mosaic rows.

## Date Navigation

The Timeline overflow menu offers **Jump to date** and **Back to today** while
nonempty cached content is available. The shared Material calendar supports year
selection and direct date input. Cancel, outside dismissal, and Back/Escape
leave the viewport unchanged. Back to today resolves the device-local current
date through the same navigation path.

Date navigation chooses the requested metadata month, or the nearest nonempty
dated month (ties prefer the newer month). It reads only that bucket's cached
assets through the existing UseCase, then chooses the closest dated photo
within the month using the same local-date grouping as Timeline. Equal day
distances prefer the newer day; assets within a day retain Timeline's newest
first order. Unknown dates are not date targets. The picker year range includes
the library's dated buckets and the current year.

A jump first reveals the selected bucket and submits it to the existing settled
viewport-target queue. Once the selected asset's justified row or Mosaic band
appears in the display index, it jumps to that exact item with space for the
sticky header. This does not change grouping, layout preferences, or the
cache-only warm-sync policy and does not scan or refresh the full library.
A missing cached asset falls back to the bucket; a failed cache lookup shows
an actionable message.

Programmatic anchor restoration does not cancel a date jump. The grid observes
pointer presses and wheel input without consuming them; those user actions
release any pending date anchor before ordinary viewport anchoring resumes.
An exact date target retains its asset identity across intervening projections,
even when old visible content is in the same month.

Each date selection replaces the previous request, including repeated choices
of today. User scrolling, scrollbar targeting, opening a photo, leaving the
screen, or opening another date picker cancels a pending jump so delayed cache
or Mosaic publication cannot pull the user back.

Viewer Info's **Show in Timeline** uses this same resolver. The root navigation
owner retains an ephemeral date plus unique request ID, pops any detail route
to the existing Main entry, and Main selects its existing Timeline tab. Delivery
waits for the viewer's successful return preparation and exit to finish, then
for Timeline's action registration. Requests are acknowledged by ID only after
acceptance, so same-date repeats and newer replacements remain distinct.
An initially loading Timeline retains the request; a ready-empty Timeline can
accept it and show the existing unavailable-date message while keeping the
date menu hidden. Logout-start invalidates pending and accepted requests and
rejects callbacks captured before that session ended. These requests are never
persisted and do not create another Main/Timeline instance.

## Overlay And Return Targeting

Resolve the asset’s owning month through the Room asset ID index, then combine
its ordered position with the verified start page. Avoid loading unrelated months.
The navigation entry retains an active [crop editor](ai/media-viewer.md#photo-cropping)
through configuration changes, including the original return target. A bucket
reload can temporarily hide that ID. Retain the draft until the target resolves
or removal is confirmed. After an accepted save, a failed month read offers
local Retry while the editor awaits the matching photo.

`TimelineScreen` keeps the grid composed behind `TimelinePhotoOverlay` so
drag-to-dismiss can reveal the grid. The overlay receives:

- a narrow `TimelineOverlayState` containing page index, buckets, candidate load
  statuses, and asset/materialization revisions.
- the shared `bucketAssetsCache`, so detail paging and grid display use the same
  materialized asset source.
- `onBucketNeeded`, so paging into an unloaded bucket can trigger lazy load.
- an explicit `onRetryBucket`, so retry can reach the existing eligible retry
  path rather than the ordinary failed-load-suppressing path. Cache-only missing
  rows remain unavailable until manual Timeline refresh; playback cannot opt out
  of that policy.

Grid thumbnails are shared-element sources, but normal scrolling cells must use
the plain `ThumbnailCell` path. Per-cell `AnimatedVisibility` and
`sharedElement` wiring are enabled only for the active open/dismiss transition
or the currently hidden/transitioning asset. Applying shared-element machinery
to every thumbnail in a large bucket caused first-scroll jank even when image
loading was disabled.

When a photo opens, `getGlobalPhotoIndex()` first uses `TimelinePageIndex` and
`bucketAssetsCache` to find the asset without a Room round trip. Timeline tracks
whether the Room bucket source has emitted, including an authoritative empty
result. Before that source is ready, a restored unresolved selection remains
pending; readiness and loading participate in the host retry identity. If a
page is not materialized yet, the host also treats the open source as pending
and waits; only an authoritative absent source clears the request, never by
falling back to page zero. A pending pager anchor retains its stable bucket and
local offset and updates its absolute page when preceding buckets move, so a
later materialization/removal resolves from the shifted position. On dismiss,
the overlay reports the current asset id and
bucket. `TimelineOverlayCoordinator` records both values as one
`TimelineOverlayReturnTarget`, preventing the screen from observing a mixed
old/new pair. The screen then asks the ViewModel for a return display index,
preferring the exact rendered asset and falling back to the bucket
placeholder/header when the asset row is not materialized yet. Timeline photo
paging uses the same settled still-image prefetch and slideshow revalidation
contracts as the static viewer, but supplies bucket-projected candidate pages
around the current Timeline page.

Slideshow uses stable bucket/local-offset slots for order and displayed history.
Loaded-ID projection changes and materialization revisions update candidate
readiness without starting a new shuffle cycle; genuine membership/order changes
reconcile the source. Failed/unavailable candidates are distinct from videos
when scanning for Skip policy, and upcoming candidate demand remains bounded.

The `HorizontalPager` item key encodes its materialized-asset or unresolved
bucket/local-offset identity as a namespaced `String`. Android lazy saveable
state requires Bundle-saveable key types; typed domain pager-key objects must
not be passed directly to the Compose pager.

Timeline stack browsing is nested inside `TimelinePhotoOverlay`. Its
authoritative stack reads and child paging never write `bucketAssetsCache`,
change the Timeline pager's settled page, or replace the coordinator's atomic
asset/bucket return target. Dismissing the stack first restores the initiating
Timeline asset; dismissing the base viewer afterward follows the existing exact
asset-or-bucket fallback path.

Explore's live Memories route is isolated from Timeline. Opening Memories,
changing the date or retrying triggers a request. Memories does not prefetch
from Timeline, read or write Timeline Room rows, or change cold sync, cache-only
warm launch, manual refresh, Mosaic work, or Timeline's current asset/bucket
return policy.

## Performance Invariants

- Warm launch must not read, sync, or pack every bucket before first render.
- An initial load can block the Timeline tab before catalog verification.
  A partial offline cache retains its verified months and the collection tabs.
- Bucket metadata, cached refs, materialized assets, display items, and Mosaic
  assignments are distinct states; do not collapse them into one global loading
  flag or revision.
- Settled visible or scrollbar-targeted buckets preempt stale offscreen work.
  Cache materialization for those buckets should happen before their network
  refresh and before waiting for another visible-bucket boundary.
- Scrollbar drag-stop buckets replace earlier drag targets and outrank settled
  visible buckets. Do not debounce recording the target, but defer its actual
  bucket-loading work until stop; warm radius neighbors after `250ms` idle.
- Placeholder heights should match final cached geometry as closely as possible:
  exact persisted geometry first, cached-asset aspect projection second,
  count-only metadata estimates last. Missing geometry is repaired by explicit
  prepare/precompute actions, not by read-side backfill. Once exact section
  geometry exists, rough placeholders must not replace it.
- Placeholder and Mosaic item keys must remain stable across placeholder,
  partial, and ready transitions. Include Timeline bucket and section identity
  when shared grid builders return section-local keys.
- Sticky header labels must use the precomputed Timeline display index and
  retain the last non-null label during transient progressive updates; do not
  key header state directly on the whole display-item list.
- Scrollbar labels must use typed section labels from the precomputed Timeline
  display index and keep label localization separate from bucket/page identity.
- Progressive Mosaic chunks should be throttled before publishing to UI state,
  but settled visibility and scrollbar-target changes must flush eligible chunks
  immediately. Do not debounce recording the current target.
- Geometry reads for warm launch are visible-first and generation/config
  guarded. Stale reads from a previous group, Mosaic family set, column count,
  width, or full-screen height must be ignored. Background hydration re-checks
  interactive-scroll state before every chunk and yields until settle; settle
  does not cancel a geometry read already in flight.
- Bucket-load display updates must remain immediate for shared-element return
  transitions. Debounce zoom/config work, not bucket materialization signals.
- No-op syncs must not bump revisions or repack unchanged buckets.
- Settled scroll and scrollbar targets may request persisted Mosaic rows, but
  active interaction must not start reads or continuous assignment computation.
- Timeline Mosaic-enabled rendered ready photo content must be real
  `MosaicBandItem` output or completed cropped full-width `RowItem(kind = MOSAIC_FALLBACK)`
  rows. Missing, invalid, interrupted, cache-miss, and partially assigned ranges
  render placeholders, not standard row-packing rows or fallback thumbnail bands.
  Fallback `MosaicBandItem` bands are not valid Timeline output.
- Stale Mosaic cache reads and queued runtime publishes must not publish after
  generation/config changes. Timeline publish application is guarded by a global
  Mosaic runtime generation plus per-bucket generations, so one changed bucket
  cannot resurrect stale bands and does not invalidate unrelated visible work.
  Applied group, Mosaic-policy, width, height, and column changes update config
  and clear incompatible published state under that same publication gate; a
  producer cannot validate the old config and publish after the new one becomes
  visible. The config mutation also advances runtime generation before the
  asynchronous queue-reset boundary, so an A-to-B-to-A config cycle cannot
  re-admit work from the first A. Manual sync captures runtime generations and
  asset revisions before its platform producer starts. Completion validates
  that origin atomically with the sync's own bucket invalidations and revision
  publication, then derives the post-invalidation origin used for geometry and
  failure output. Superseded producer output is skipped in favor of a current
  render-demand read. That output also retains the originating
  Mosaic-enabled/cache-results policy instead of deriving it when the sink runs.
  Queued Mosaic publish and repair work uses keyed newest-value buffers with one
  conflated wakeup instead of unbounded channel entries. A single publish inserts
  its matching state, geometry, and repair fragments atomically; a late obsolete
  same-key value cannot replace a current value, while distinct section,
  geometry, and repair keys still drain together. Runtime compute, persisted
  reads, and persisted-read cache-miss descendants publish with the origin
  runtime stamp captured before that work started, not a stamp minted after the
  work finishes. Deferred materialized buckets and Mosaic publishes are
  generation-filtered when they enter the runtime store; materialized buckets
  carry bucket-only stamps through final `_bucketData` publication, while
  Mosaic publishes carry global plus bucket stamps. A conflated settled-drain
  signal prevents post-scroll defers from being stranded. Active scroll must
  not cancel the running Timeline Mosaic bucket. Cancellation from config/
  generation invalidation may leave a valid checkpoint resumable only when the
  captured runtime generation and originating session are still current.
- Room asset rows should not store stale server URLs; domain assets reconstruct
  URLs from current server config where possible.
