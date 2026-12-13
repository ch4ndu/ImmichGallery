# Timeline Sync Architecture

Load this when changing Timeline cold sync, warm launch sync, manual refresh, bucket materialization, no-op refresh handling, Timeline sync metadata, or sync-driven Mosaic work.

For Timeline rendering, overlay, scrollbar, and Mosaic display behavior, also read `docs/timeline.md`. For Room/cache rules, read `docs/ai/data-cache-time.md`. For RowPacking invalidation, read `docs/ai/row-packing.md`.

## Local crop saves

Compare edit revisions across page fetch and commit so a late response
cannot overwrite a new crop. A local crop can change a bucket snapshot
without a server sync. Retire the previous skeleton read when invalidating
the fingerprint, before suspending for Room rematerialization. Rebuild both
groupings without changing the warm-cache network policy.

## Sync Ownership

- `TimelineViewModel.syncFromServer(...)` chooses cold-sync and cached-launch modes and owns their user-facing loading state.
- Manual Timeline refresh is coordinated by `TimelineManualSyncCoordinator`. Android gives each command a process-unique request ID, stamps it with the current session generation/owner epoch at the user action, starts `SyncForegroundService`, and the service validates that same session stamp before running the coordinator from a service-owned coroutine scope after entering foreground. A command delayed across logout or session replacement is rejected. JVM/iOS run the same identified, stamped coordinator request from the ViewModel.
- `TimelineViewModel` observes manual coordinator events/results and applies UI state, banners, removed-bucket invalidation, changed-bucket publication, Mosaic geometry publication, and visible-refresh resumption. The coordinator/action returns structured sync results and does not mutate screen state directly.
- `GetTimelineBucketsUseCase.sync()` refreshes bucket metadata through `TimelineRepository.syncBuckets()`.
- `SyncAllTimelineAssetsAction` and `LoadBucketAssetsAction` refresh bucket assets through `TimelineRepository.syncBucketAssets(...)`.
- `TimelineRepository` owns Immich API fetches, Room writes, hidden-asset filtering, edit enrichment, ordered change detection, and sync metadata.
- `TimelineRepository` owns transactional invalidation of assignments,
  display cache, section geometry and bucket geometry. See the two write paths
  in [Bucket Asset Sync](#bucket-asset-sync). `TimelineViewModel` owns
  runtime Mosaic invalidation, in-memory bucket publication, sync-time
  precompute, and cache-read scheduling after it observes changed bucket
  results.
- `PrepareTimelineMosaicCacheAction` is sync-time Mosaic preparation. It runs only when Mosaic is enabled and `ViewConfig.cacheMosaicResults = true`.
- Runtime Mosaic is render-demand work. Sync paths must not fall through to runtime Mosaic when cache results are off.

## Timeline API Contract

- Both `/api/timeline/buckets` and `/api/timeline/bucket` send query parameters
  through Ktor builders and request `withStacked=true` and `visibility=timeline`. `timeBucket` is never
  manually concatenated into a URL.
- Immich returns catalog month keys as calendar dates such as `2026-01-01`.
  Validate the full date and keep the original key for the month request and
  Room. The same paths also accept month-only and timestamp keys.
- The columnar bucket response requires `createdAt`, `duration`, `id`,
  `isImage`, `fileCreatedAt`, `isFavorite`, `isTrashed`, `livePhotoVideoId`,
  `localOffsetHours`, `ownerId`, `projectionType`, `thumbhash`, `ratio`, and
  `visibility`. Every required array must be present and exactly `id.size`;
  required non-null element types must also decode as non-null. `stack` alone
  may be absent, and when present it must be exactly `id.size` with valid stack
  tuples. Decode, tuple, and shape failures become the sanitized
  Timeline compatibility result and cannot replace existing Room rows. The API
  returns only unarchived Timeline-visible photos and videos to the repository.
  Each ref stores the canonical UTC `fileCreatedAt` from the columnar response,
  including offsetless UTC.
  Offsetless EXIF values retain their local-time semantics.

## Sync Mode Selection

`TimelineViewModel.syncFromServer()` computes cold vs cached launch:

```text
hasWarmTimelineCache = hasVerifiedCatalog && hasCompletedColdTimelineSync

if !hasWarmTimelineCache:
  mode = Cold
else:
  mode = CachedLaunch
```

- Room reads the filtered catalog marker and its months in one snapshot,
  including a verified empty library. The cold-complete marker selects the sync
  policy. Before removing a month, sync validates the full server month key.
- The UI reads each month’s verification separately. After a partial refresh it immediately admits verified months, including empty ones. Unverified months contribute no pages to the grid, scrollbar, Mosaic or slideshow. A pending-month message and the collection tabs remain available while rebuilding.
- Manual refresh is the explicit top-bar refresh path after warm cache exists and bypasses this mode function by building a `TimelineManualSyncRequest`.
- `TimelineViewModel` can run a cache-only warm policy through `DISABLE_TIMELINE_NON_MANUAL_SERVER_SYNC`. When enabled, completed-cold-cache launch and bucket visibility changes do not hit the server; cold sync and manual refresh remain the only Timeline server refresh paths.

Detached desktop slideshows preserve this policy. Their window-owned loader
reconciles captured counts and the opening ID with the active session’s verified Room membership through `GetBucketAssetsUseCase`,
without retaining the Timeline screen or invoking refresh Actions. On a transfer,
remove incoming IDs from earlier cached months before rebuilding page starts. Missing or
partial expected rows and mismatched fingerprints keep their slots and show
cache-unavailable guidance until repaired. A retry
may reread the cache but cannot silently fetch from the server. Presentation and
window ownership are documented in `media-viewer.md`.

## Cold Sync

Cold sync runs until the filtered catalog and required content have completed. The initial Timeline loading gate applies until a verified catalog is available.

### UI State

1. `TimelineViewModel` starts a cold-sync attempt and clears the previous build error.
2. The loading gate reports Timeline width and height. The shell keeps Albums and People reachable.
3. Once the catalog is verified, the Timeline displays verified content and reports pending months. If the cold asset request loses its connection or returns an incompatible response, show the specific error alongside the verified grid. Albums and People remain available.

### Algorithm

1. Wait until `availableWidth > 0`.
2. Read the previous `lastSyncedAt` value for display.
3. Fetch `/api/timeline/buckets`.
   Before the first Timeline request in a process, fetch stable `/api/server/version` for diagnostics. A malformed catalog or month response produces a typed incompatibility error with the server version and endpoint. This includes invalid month keys, inconsistent columns and unknown visibility values. An unfamiliar version alone is accepted.
4. Commit the catalog rows and the filtered catalog’s sync timestamp together in Room.
5. Use the fetched catalog to schedule each month’s asset sync. The Room
   verification flow supplies `_bucketData.buckets` from verified membership.
   A newly discovered month stays pending until its asset response commits.
6. Sync the catalog’s months through `SyncAllTimelineAssetsAction`. A successful
   empty month also receives a verification marker.
7. Retry failed asset buckets once.
8. If any month still fails, finish the attempt with an error. Leave the
   cold-complete marker unset and keep previously verified months available.
9. Removed-bucket Mosaic rows are already cleared atomically inside the
   metadata `immediateTransaction` in `TimelineRepository.syncBuckets()` (all
   four Timeline Mosaic artifact tables, chunked by `SQLITE_IN_QUERY_CHUNK_SIZE`)
   before the fallible asset phase begins. During asset sync, apply the
   [bucket invalidation rules](#bucket-asset-sync) in the writer transaction.
10. If Mosaic is disabled or `cacheMosaicResults = false`:
   - skip `PrepareTimelineMosaicCacheAction`;
   - publish successful buckets as cached, not loaded;
   - mark every successful bucket server-refreshed;
   - mark cold sync complete;
   - clear the blocking state;
   - request visible render-demand Mosaic after the UI can report visibility.
11. If Mosaic is enabled and `cacheMosaicResults = true`:
   - build a full-screen `TimelineMosaicGeometryRequest`;
   - call `PrepareTimelineMosaicCacheAction` for successful buckets across both `TimelineGroupSize.MONTH` and `TimelineGroupSize.DAY` (`TIMELINE_MOSAIC_PRECOMPUTE_GROUP_SIZES`);
   - require every positive-count successful bucket to produce validated bucket geometry and skeletons for both `MONTH` and `DAY` (`isCompleteFor`);
   - publish cached buckets plus in-memory skeletons, bucket geometry, and section geometry for both groupings;
   - mark every successful bucket server-refreshed;
   - mark cold sync complete;
   - clear the blocking state.

   Each section geometry row written here carries the aggregate section
   `placeholderHeight` plus `geometryRangesJson`. Geometry ranges store the source
   range and layout height for each final real Mosaic band or completed fallback row. Timeline renders one
   aggregate placeholder per pending section to keep LazyColumn item count low,
   and uses geometry ranges to keep partial runtime placeholders height-exact.
   Manual refresh per-bucket precompute writes the same field.

### Bucket Asset Sync

Validate parallel arrays and stack data before removing trashed entries. Before
skipping an unchanged write, check for competing month refs. A positive response
transfers those IDs atomically. Refresh affected counts and ordered fingerprints,
clear stale Mosaic artifacts and keep verified zero-count sources. For old
ambiguous duplicates, reconcile snapshots before publication and keep fallback
refs until an authoritative response establishes membership. Reconcile only
when the old count and fingerprint establish the complete pre-transfer rows.
A confirmed payload repairs inconsistent verification even for an empty or
otherwise unchanged response.

For each bucket:

1. Read ordered Room assets before the fetch.
2. Fetch `/api/timeline/bucket?timeBucket=...`.
3. Filter hidden assets before writing or presenting.
4. Read incoming IDs from the shared asset table in bounded chunks, including
   Album/Person-only rows. Preserve filenames omitted by the columnar response.
   If Room no longer has an incoming ID, use its session-only retained removal
   metadata when available. Snapshot these reads under the session commit
   boundary so they cannot race pruning and retained-copy publication.
   For previously known-edited assets, fetch full asset info and freshly resolve
   its edit actions. An authoritative `isEdited = false` removes obsolete edit
   metadata and restores the full response's aspect. A matching detail response with unusable pre-edit EXIF may keep a valid
   provisional aspect only for a previously unresolved edit. It retries on
   later sync. Fetch, identity and geometry calculation failures preserve the bucket. One repository-wide
   semaphore bounds these requests to eight across all concurrent buckets.
   Unknown edits remain undiscovered until a full detail response learns them;
   Timeline does not fetch detail for every cold asset.
5. Map the final enriched responses to candidate `AssetEntity` rows and ordered
   `TimelineAssetCrossRef` rows. Skip the write path only when:
   - ordered visible `AssetEntity` fingerprints match;
   - ordered asset ids match after resolving any competing month refs;
   - every known-edited asset is already `editsResolved = true` in Room.
6. If the skip predicate passes:
   - do not upsert assets;
   - preserve destination refs. Record missing verification for an empty list.
     Repair a stale count or fingerprint and clear the affected Mosaic artifacts.
   - return `changed = false`.
7. Otherwise:
   - verify inside the writer transaction that incoming persisted metadata and
     any retained copies still match the preparation snapshot; if another
     writer changed them, fail the bucket and allow a later retry to reprepare;
   - capture full metadata for IDs actually leaving this bucket and upsert final assets;
   - replace refs atomically, then prune captured IDs that no longer have any
     Timeline, Album, or Person reference;
   - refresh the bucket fingerprint. Clear destination Mosaic artifacts only
     when ordered visible content changes. An unresolved edit can require a
     full write that repairs verification but preserves identical visible rows
     and their artifacts.
   - return `changed = orderedAssetsChanged(before, finalCandidates)`.

Removed-bucket metadata writes use the same candidate-only pruning and clear all four Timeline Mosaic artifact tables (chunked by `SQLITE_IN_QUERY_CHUNK_SIZE`) inside their `immediateTransaction` as the sole disk-cleanup owner. Count-changed buckets retain their cached references and metadata until successful asset refresh; no global orphan sweep is performed.

After an admitted removal transaction commits, `TimelineRepository` retains its
removed metadata in memory before releasing the session commit boundary. This
handoff and the DB commit are narrowly non-cancellable. Persisted rows always
override retained copies; successful destination writes consume their copies.
A fallback-based preparation must take the write path to install destination
rows/refs. Failed or cancelled destination preparation retains its copies for
retry. Session reset clears them; app restart intentionally loses them under
the accepted memory-only policy. SQL pruning and Room schema are unchanged.

Unused copies are retired conservatively: metadata sync captures the removal
watermark before its network request. A full asset pass snapshots only copies
at or below that watermark, and only if its requested buckets equal the current
Room metadata set. A late metadata response cannot certify removals that happened
while it was in flight. After every bucket
succeeds, it removes only those same copies if the metadata revision is still
current. Metadata-only refresh, partial/failing bulk passes, and new removals
cannot evict pending copies. Copies created during metadata sync or an asset
pass may therefore wait for the next metadata-plus-full refresh if no destination
consumes them. This also protects moves into a month absent from a cached bucket
list. Optional cleanup failure does not hide already committed bucket results.

The returned `changed` value is a layout/content invalidation signal, not merely a network success signal.

## Warm Launch Sync

Warm launch is cached-first and non-blocking. Empty persisted skeleton reads before bucket observation sets `isSourceReady` remain pending (`Loading`) instead of failing prematurely. After the cached bucket metadata
observation, `TimelineViewModel` loads persisted skeletons for both `MONTH` and
`DAY` groupings (`getTimelineMosaicSkeletonUseCase`), repairs any missing
expected positive-count cached/loaded buckets via
`PrepareTimelineMosaicCacheAction` while keeping the skeleton gate closed, and
hydrates in-memory skeletons, bucket geometry, and section geometry for both
groupings under `timelineRuntimePublicationMutex` before marking the skeleton
`Loaded` and opening `timelineGeometryReady`. A verified empty library stores
empty dual-group identities when both `failedBucketIds` and `buckets` are empty.
If either grouping remains incomplete, the skeleton becomes `Failed` and the
gate stays closed. Available photos keep their usable layout. A verified grid
without drawable photos offers local Retry. It repairs both groupings even
when server membership is unchanged.

### Startup Shape

1. Room bucket metadata is observed immediately.
2. Room projects the catalog and its per-month verification entries.
3. `_bucketData.cachedBuckets` includes every verified month, including verified empty months.
4. `_bucketData.loadedBuckets` means renderable assets are already in `bucketAssetsCache`; it is not a synonym for cached Room refs.
5. Timeline display projection is in-memory only. `buildTimelineState()`, `buildDisplayItems()`, and bucket projection must never read Room. If cached refs exist but assets are not materialized, the grid renders headers/placeholders.
6. Visible or targeted buckets materialize assets from Room first. For Mosaic buckets with matching aggregate geometry but no renderable section state yet, materialization must keep the exact aggregate placeholder height instead of replacing it with a count estimate. While lazy-list scrolling or scrollbar dragging is active, target changes are recorded but do not start materialization, Mosaic reads, or geometry work. At settle, the final scrollbar target is published first, followed by settled visible buckets. Current-radius neighbor prefetch begins only after `250ms` of continued idle time and publishes in bounded local chunks so launch or fast scroll does not trigger one RowPacking/display-index rebuild per bucket. If the cache-only warm policy is disabled, these buckets may then refresh from the server; if it is enabled, they stay cache-only until manual refresh.

### Background Metadata Refresh

When warm server refresh is enabled, warm launch `syncFromServer()` refreshes bucket metadata only:

1. Fetch `/api/timeline/buckets`.
2. Compare old and new metadata.
3. Mark count-changed buckets as stale.
4. Clear refs immediately only for removed buckets.
5. Keep count-changed bucket refs until that bucket asset refresh succeeds.
6. Replace bucket metadata rows.
7. Queue current visible/nearby buckets for serial server refresh.

Warm launch must not fetch every bucket's assets before first render.

### Cache-Only Warm Policy

When `DISABLE_TIMELINE_NON_MANUAL_SERVER_SYNC = true`, warm launch intentionally skips the server:

1. `syncFromServer(isFullRefresh = false)` still computes `CachedLaunch`, reads `lastSyncedAt`, clears transient syncing UI state, and logs that warm server sync was skipped.
2. It does not call `GetTimelineBucketsUseCase.sync()`, so bucket metadata stays whatever cold sync or manual refresh last wrote.
3. Visible, targeted, scrollbar, retry, and explicit bucket-load paths still materialize cached buckets so Room-backed rows can render.
4. Batch materialization reads Room assets outside the refresh mutex, claims duplicate in-flight buckets, writes `bucketAssetsCache`, and publishes `_bucketData.loadedBuckets` in bounded chunks. A bucket already marked loaded but missing in-memory assets is still materialization-eligible and repaints through a render-only materialization revision. In RowPacking mode this path must not request Mosaic reads, geometry reads, runtime Mosaic, or progressive Mosaic flushes.
5. After materialization, those paths return before queueing `pendingVisibleRefreshBuckets` or starting `visibleRefreshJob`.
6. Blocking Timeline Mosaic settings preparation uses already-cached bucket assets; it must not call `SyncAllTimelineAssetsAction` under this policy.
7. Manual refresh is the only warm-cache path that refreshes metadata and bucket assets from the server.

This policy is currently implemented as a compile-time experiment flag, but if it becomes permanent it should be promoted to a named Timeline sync mode rather than being treated as a transient optimization.

### Visible Bucket Refresh

When warm server refresh is allowed, visible refreshes are serial and cache-preserving:

1. Materialize cached Room assets for the requested bucket before network refresh when available.
2. Add the bucket to loaded/cached state if this is the first materialization.
3. Queue the visible or targeted bucket ahead of stale offscreen work.
4. Fetch server bucket assets.
5. If `changed = true`:
   - clear stale Mosaic artifacts for that bucket;
   - invalidate runtime Mosaic state for that bucket;
   - reload bucket assets from Room;
   - publish loaded state with an incremented asset revision;
   - run sync-time Mosaic precompute only if cache results are enabled.
6. If `changed = false` and the bucket was already loaded with in-memory assets:
   - do not republish loaded state;
   - do not bump the asset revision;
   - do not repack RowPacking rows;
   - do not request Mosaic cache reads;
   - mark the bucket server-refreshed.
7. If `changed = false` but the bucket was not materialized:
   - load Room assets into `bucketAssetsCache`;
   - publish loaded state without revision increment;
   - request render-demand Mosaic as needed.

## Manual Refresh

Manual refresh is the top-bar full Timeline refresh after warm cache exists. It is broader than warm launch but still preserves cached UI.

### Entry

1. `refreshAll()` builds a `TimelineManualSyncRequest` from the current group, Mosaic config, banner state, and valid geometry snapshot when available.
2. `_uiConfig.isSyncing` becomes true and sync banners are cleared.
3. `beginManualRefresh()` sets `manualRefreshActive = true`, clears pending visible refresh queues, and waits for any active visible refresh job to finish.
4. On Android, `TimelineManualSyncStarter` starts `SyncForegroundService` with the request. The service calls `startForeground(...)` immediately, then runs `TimelineManualSyncCoordinator` from a service-owned coroutine scope. On JVM/iOS, the ViewModel runs the coordinator directly.
5. `TimelineManualSyncAction` refreshes bucket metadata (where
   `TimelineRepository.syncBuckets()` atomically clears all four Timeline Mosaic
   artifact tables for removed buckets inside its metadata `immediateTransaction`),
   refreshes every remaining bucket asset with one retry for ordinary failures,
   preserves cached data on failures, and runs sync-time Mosaic precompute only
   when Mosaic cache results are enabled and a valid geometry request was
   supplied. Changed bucket asset writes clear their persistent Timeline Mosaic
   artifacts inside the repository transaction that writes the new refs only
   when final ordered visible content changed.
6. `TimelineViewModel` consumes the coordinator result, publishes removed/changed buckets, records successful buckets as server-refreshed, publishes Mosaic geometry summaries from precompute, sets success/failure banners, calls `endManualRefresh()`, and resumes visible refresh.
7. Album/Person detail syncs may still run concurrently; the foreground notification stays active until every tracked foreground work operation finishes.

The request carries both its command ID and originating session stamp through
the Android Intent. Timeline retains the currently active command ID and only a
matching command may apply Started/Completed/Failed/session-cancelled UI state;
a late terminal from an older overlapping command cannot stop a newer refresh.
The coordinator registers that exact stamp before emitting `Started` or reading
cache/network state, so a queued command cannot re-register under a replacement
session. `SyncActivityTracker` is the sole foreground-activity count owner; its
final decrement runs in non-cancellable cleanup, and the Android service removes
foreground state only when the shared count reaches zero during normal
operation. Android's foreground-service timeout is the required exception: it
terminally cancels all service-owned manual work, removes foreground state, and
stops that service instance immediately instead of re-entering foreground from
a still-positive tracker count. When session mutation cancels or rejects the
command, the coordinator emits a session-cancelled event before preserving
cancellation. Timeline waits for the mutation's published admitted outcome
before applying that exact command's terminal event: a failed logout retains
the owner epoch, clears the still-mounted Timeline's transient manual-refresh
state, and resumes visible work under the new admitted generation without
reporting a network failure; a successful replacement changes the owner epoch
and discards the old terminal. `TimelineViewModel` consumes only `Started` from
the coordinator's buffered `events` `SharedFlow`, and obtains terminal
`Completed`, `Failed`, and `SessionCancelled` outcomes from the coordinator's
retained per-request `terminalEvents` `StateFlow` map so late or paused
collectors never drop a terminal event; each entry is retired via
`acknowledgeOrRetire` / `retireRequests` on consumption, supersession, or
ViewModel disposal. Commands are bound to the issuing coordinator's process
instance ID and explicitly allocated request IDs so delayed commands from a
prior process or duplicate starts cannot run or consume a new refresh's ID.
Started/terminal handlers run through isolated full-stamp gates, so they cannot
cancel the long-lived collector or update a newer session.

### Cache-Off Mosaic Cleanup

If `ViewConfig.cacheMosaicResults = false`, manual refresh does not clear Timeline or Detail Mosaic state before asset sync. A no-op manual refresh must preserve current rows, runtime Mosaic state, geometry state, and Album/Person Detail Mosaic artifacts. Changed Timeline buckets use the normal per-bucket invalidation path after `changed = true`; removed buckets clear their Timeline refs and Timeline Mosaic artifacts. Detail screens own Detail Mosaic invalidation because Timeline sync does not know the affected Album/Person owners.

### Asset Refresh Loop

Manual refresh loops through every current metadata bucket inside `TimelineManualSyncAction`:

1. Removed-bucket Mosaic artifacts are already cleared atomically inside the
   metadata `immediateTransaction` by `TimelineRepository.syncBuckets()` before
   asset requests start.
2. Call `SyncAllTimelineAssetsAction` for all current buckets. Full replacement
   clears destination artifacts only for changed ordered content. The shortcut
   that preserves matching refs also clears them when repairing a stale snapshot.
3. Retry ordinary failed buckets once; successful siblings still complete when
   another bucket has a compatibility failure.
4. Compatibility failures carry the partial successful/failed/changed bucket
   result gathered before the failure. Manual, cold, and blocking-Mosaic bulk
   consumers must publish that partial result before returning the failure so
   any changed sibling that already committed Room rows also invalidates stale
   in-memory assets, runtime Mosaic state, and layout revisions.
5. Keep cached rows visible on failure by applying failure state only after the coordinator result returns.
6. For verified no-op buckets, suppress publication and Mosaic work.
7. The ViewModel clears `isSyncing` when the refresh finishes. Its message
   identifies whether the connection, server response, local cache access or
   Mosaic preparation failed. A successful server refresh can report
   reconnection after a previous connection error.

### Mosaic Policy

- When `cacheMosaicResults = true`, changed successful buckets may run sync-time Mosaic precompute.
- When `cacheMosaicResults = false`, changed buckets do not precompute Mosaic and sync-driven helper paths must not compute runtime Mosaic.
- Runtime Mosaic resumes later only through explicit render-demand sources: visible buckets, targeted buckets, or scroll-settled deferred work.

## No-Op Refresh Contract

A true no-op requires matching ordered content, consistent verification and
resolved ownership. The shortcut can repair a stale destination snapshot and
clear its artifacts with `changed = false`. Full replacement uses the ordered
content comparison for invalidation. Reconcile sibling months separately.

No-op refresh must not:

- replace identical Timeline bucket metadata rows;
- rewrite Room asset/ref rows when the repository skip predicate passes;
- bump per-bucket asset revision;
- clear Mosaic assignments, display cache, section geometry, or aggregate geometry;
- clear Album/Person Detail Mosaic artifacts;
- clear RowPacking derived bucket cache;
- publish a new loaded state for already-loaded buckets;
- publish a new bucket metadata state for identical bucket emissions;
- request sync-time or render-demand Mosaic work.

No-op refresh may:

- update last server-refreshed bookkeeping;
- clear a loading marker if this request set one;
- keep cached rows visible.

## Failure Rules

- Distinguish a verified zero from a read exception or a mismatched row count.
  Keep displayed content on failure and expose local Retry for missing grid or
  pager rows. Restart a failed verification observer on retry. Cache-only retry
  cannot issue a server refresh.
- A failed indexed lookup in an open pager preserves its selected ID. Local
  Retry repeats that lookup even if the projection has not changed. A successful
  lookup with no match permits selection of a neighboring photo.

- A failed cold sync keeps its completion marker unset. Dismissing the error
  leaves the next Refresh eligible to retry cold sync. Failed startup metadata
  reads, local publication or marker writes report a cache error. Failed
  Mosaic preparation requests local layout repair.
- If the first cached Mosaic layout fails for verified photos and the grid has
  no drawable photos, the Timeline shows the layout error and Retry. Retry
  rebuilds the layout from the local cache, including offline. A usable layout
  stays visible when another month is pending. When an empty Timeline gains
  verified photos, its page count updates while the new layout is being prepared.
- Local layout recovery clears its own Mosaic error. A connection error from a
  failed server refresh stays visible until dismissed or resolved by a server
  refresh.
- Warm visible refresh failure can show a bucket error only when no cached rows are available.
- Manual refresh failure keeps cached rows visible and reports a banner after the loop.
- Removed buckets clear refs and Mosaic artifacts immediately.
- Count-changed buckets keep old refs until the bucket asset refresh succeeds.
- Cache-only warm launch cannot discover removed or count-changed buckets until manual refresh or a future cold sync.
- Interactive scroll pauses new Timeline Mosaic demand without cancelling the active bucket worker. Cancellation from config/generation invalidation is control flow, not a sync failure.

## Verification Expectations

Tests or manual log checks for sync changes should cover:

- cold sync cache-on prepares Mosaic artifacts before completion;
- cold sync cache-off skips Mosaic preparation and waits for render-demand runtime Mosaic;
- warm launch does not sync every bucket asset before first render;
- cache-only warm launch skips metadata sync and all non-manual bucket server refresh while still materializing cached Room rows;
- unchanged visible bucket refresh does not rewrite rows or bump revision;
- manual refresh cache-off no-op preserves Timeline runtime Mosaic state and Detail Mosaic artifacts;
- manual refresh cache-off does not run sync-time or runtime Mosaic work;
- render-demand Mosaic still computes when Mosaic is enabled and cache results are off.
