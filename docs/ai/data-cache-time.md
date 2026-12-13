# Data, Cache, API, And Time Rules

Load this for Room, DAOs, repositories, cache invalidation, Immich API work, settings, or timestamp/date work.

For Mosaic cache artifact shape, readiness, runtime-vs-cache behavior, and invalidation rules, load `docs/ai/mosaic-rendering.md`.
For Timeline cold sync, warm launch, manual refresh, and no-op bucket refresh details, load `docs/ai/timeline-sync.md`.

## Room Cache

- Room uses `BundledSQLiteDriver` and KSP code generation.
- Migration 4→5 adds `asset_edit_revisions` without rebuilding existing tables.
  Keep the image revision and refresh flag independent of asset membership.
  Pruning and live-only results must preserve them. Clear them on session replacement.
- Crop writes require strict validation of the whole ordered edit list.
  The tolerant geometry reader is unsuitable for writes. Recheck source and
  edit identity before PUT or DELETE. Immich has no atomic conflict check.
  Reconcile ambiguous replies with one read, without retrying the mutation.
  Commit the revision, existing asset geometry and affected Timeline snapshots
  together under the session guard. Never create membership for a crop.
- Immich generates edited images asynchronously. Use bounded read attempts
  with an uncached edited preview. A previous thumbhash can delay an early
  read of the old pixels. Accept only a positive decode matching known
  geometry within rounding tolerance. A same-shape edit can share a hash.
- Save assigns a new revision. Clearing its pending flag keeps that revision
  stable for concurrent metadata reads because pending images bypass caches.
  Explicitly refreshing an already loaded image rotates the revision again.
  Include the revision in ready image URLs and Coil keys.
- `AppDatabase` uses schema version 5. Android, iOS and desktop register the
  same explicit migrations. Version 1→2 preserves the schema. Version 2→3
  upgrades Timeline geometry and adds bucket snapshots. Version 3→4 rebuilds
  only the legacy Timeline data described below. These upgrades preserve the
  other collections for offline use.
- DAOs expose `Flow` for observed reads and `suspend` functions for writes and imperative reads.
- Room builders set `setQueryCoroutineContext(Dispatchers.IO)` on every platform, and repositories still wrap imperative DAO reads/writes in `withContext(Dispatchers.IO)` at the call site. Do not rely on caller dispatcher for counts, sync metadata, cached asset reads, or cache clears.
- iOS stores this re-fetchable database under
  `Library/Application Support/ImmichGallery`, marks that directory excluded
  from backup, and relocates the legacy Documents database together with its
  `-wal` and `-shm` files before Room opens. A partial move, mixed source/target
  state, or backup-exclusion failure removes the known cache file sets and
  starts fresh or aborts before opening; this is filesystem cache migration,
  not a Room schema migration.
- Room v4 replaces legacy Timeline membership, catalog, snapshots and Mosaic
  layouts. The migration preserves shared assets, Album and People membership,
  Detail Mosaic and other owners’ sync metadata. A successful filtered catalog
  and each verified month have separate versioned entries in `sync_metadata`.
  The month entry commits with the refs, including when the verified list is
  empty, and disappears on catalog removal. Timeline refs own the capture time
  used for date navigation and day layouts. Album and Person writes can update
  the shared asset’s timestamp independently. A failed read of the startup
  metadata or a rejected catalog or month transaction produces a local cache
  error. Previously committed membership remains available when it can be read.
- Cache replacement should be transactional where multiple tables or relationship rows must stay in sync.
- Stale relationship data should be replaced atomically: delete or replace refs for the scoped owner, then insert current refs. Timeline bucket metadata is the exception: count-changed buckets keep old refs until that bucket's asset refresh succeeds so cached launch rows do not collapse during background work; removed buckets still clear refs immediately.
- Relationship-removing writes capture their old asset IDs inside the writer
  transaction and prune those candidates only after replacement refs exist.
  Pruning uses bounded ID batches and deletes a shared asset row only when no
  Timeline, Album, or Person reference remains. This covers removed owners,
  full replacements, changed-page tail truncation, and skipped raw page ranges.
  It is candidate-only cleanup, not a global orphan sweep or a retention timer;
  unrelated historical orphans remain until session cache reset. Session
  admission plus the shared commit boundary serializes repository writers;
  each later writer upserts metadata before installing its references.
- Timeline keeps session-only copies of metadata removed from its references so
  a photo moving between buckets can still be recognized as known-edited after
  SQL pruning. The session commit boundary serializes bounded preparation reads,
  retained-copy access, and admitted DB writes; network requests stay outside it.
  Persisted rows take precedence. Preparation validates both the persisted rows
  and any retained copies before writing. DB commit and retained-copy publication
  complete together in a narrowly non-cancellable section, and a failed
  destination request leaves its copy available for retry. Destination writes
  consume their copies. Unused copies are retired only by a successful full
  bucket pass following metadata requested after those copies were retained,
  with unchanged metadata and removal revisions. A removal watermark captured
  before the metadata request prevents a late response from certifying a move
  that occurred while it was in flight. Partial passes and concurrent removals
  cannot retire pending copies.
  Session reset clears the copies; app restart intentionally loses them. This
  accepted memory-only policy changes no Room schema or SQL pruning rules.
- Each Timeline asset contributes to at most one verified month. For legacy
  duplicates, project the first verified month key and retain the other refs
  until an authoritative response resolves ownership. The same rule governs
  ordered reads, counts, fingerprints, Mosaic inputs and pager lookup.
  An unexplained missing row keeps the month unreadable. Check both the
  verified count and ordered fingerprint before admitting cached assets.
- Timeline Mosaic cache rows are split by purpose: assignments are width-independent, while section geometry, aggregate bucket geometry, and mixed display-record cache rows are width/key/version dependent. `PrepareTimelineMosaicCacheAction` and `TimelineMosaicArtifactBuilder` derive Timeline Mosaic artifacts through `MosaicRenderEngine`; `TimelineMosaicCacheRepository` persists, reads, clears, and validates these rows only (wrapping imperative Room reads/writes in `withContext(Dispatchers.IO)`). `TimelineRepository` stays bucket/asset-sync focused, clears all four Timeline Mosaic tables for removed buckets inside `syncBuckets()`'s `immediateTransaction` as the sole disk-cleanup owner, and exposes `getBucketSnapshot(...)` reading ordered assets and metadata count in one deferred Room read transaction on `Dispatchers.IO`. `ViewConfig.cacheMosaicResults = false` disables sync-time Timeline Mosaic artifact preparation and disk reads for rendering; materialized Timeline buckets compute runtime Mosaic state for the requested config only from render-demand work after active scrolling settles instead of fetching old rows from disk.
- Album and Person detail Mosaic cache uses owner-scoped assignment, mixed display-record, section-geometry, and aggregate-geometry artifacts. Cache keys must include owner identity, group/section identity when section-scoped, Mosaic column count for every artifact type, normalized Mosaic families, ordered asset fingerprint, rounded geometry keys, and artifact version. Aggregate geometry lookups require an explicit `expectedOwnerFingerprint` (returning `null` when omitted) so superseded fingerprint rows cannot match, and multi-table artifact reads run in one Room transaction. Both detail screens must only persist/read owner Mosaic cache after the full asset set is known (`hasMore == false`).
- Album and Person detail asset sync resolves edited-asset dimensions before its Room writer transaction. Edit simulation requires a complete, positive, orientation-normalized pre-edit EXIF pair (swapping axes once for orientations `5`–`8`, `90`, or `-90`); when EXIF dimensions are absent, edit simulation returns unresolved rather than replaying edits against potentially post-edit top-level dimensions. Before edit resolution runs, a separate one-time pre-resolution transaction checks `sync_metadata` (`edits_resolution_version = 2`), clears legacy v3 `editsResolved = 1` flags in `assets`, and commits so previously double-rotated cache rows re-resolve on their next detail refresh while newly resolved rows remain reusable. After resolution, the later owner commit transaction reads pre-commit DB state inside the commit boundary, writes final asset rows and owner refs, detects the resulting ordered owner content, and clears all four artifact families for that owner only when it changed. A no-op page must not rewrite rows or invalidate artifacts; when only `editsResolved` bookkeeping flips from `false` to `true` with an unchanged aspect ratio, that owner commit transaction updates only the affected `editsResolved` flags in the `assets` table (alongside any normal sync-metadata write) while leaving owner refs and Detail Mosaic artifacts untouched. Reuse a resolved detail aspect only with matching visible fields and supporting dimensions or a matching session resolution signature. Otherwise recheck `/edits`. Capture revisions before fetching membership, then validate only candidate IDs in SQLite-safe batches during commit.
- The local image revision only tracks saves and refreshes in this client.
  For locally edited assets, recheck edits on detail sync even when visible
  fields match. If an individual lookup fails, preserve usable cached geometry
  or leave it unresolved so the page can still load. For other assets, remote
  edits with no visible field changes may remain cached until a later visible
  change or cache reset.
- Detail invalidation is deliberately current-owner scoped: an Album or Person sync does not immediately invalidate Timeline or another owner that happens to reference the same `AssetEntity`. Those scopes refresh on their own next sync or recreation. Removing an Album or Person clears that owner's refs, detail artifacts, and sync metadata together.
- Columnar Timeline responses omit filename and edit state. Preserve cached
  filenames using bounded lookups across the shared asset table, including
  assets learned only through Album/Person. For cached known-edited assets,
  fetch full asset info and fresh edit actions before the writer transaction;
  full info with `isEdited = false` clears obsolete edit state/aspect, while
  `true` normally requires fresh edit-dimension resolution. A previously
  unresolved photo with a matching detail response and unusable pre-edit EXIF
  can keep a valid provisional aspect. It stays unresolved and retries on the
  next sync, including when membership is identical. One
  repository-wide eight-permit gate bounds these additional requests across
  all concurrent buckets. Any failed revalidation preserves the whole cached
  bucket. Before mutation, compare current incoming shared rows with the cache
  snapshot used for preparation; a concurrent change fails the bucket so a
  later retry can use the newer metadata. No automatic retry loop is added.
  New assets and assets never known to be edited use Timeline's ratio until
  a full detail response learns their edit state; no per-asset cold scan occurs.
- Mosaic cache lookup tables should have composite indices matching their config lookup paths, not only owner or bucket indices. Cached Mosaic config apply treats matching persisted rows as readiness; it should skip already prepared rows and compute only missing rows. Timeline manual sync with `ViewConfig.cacheMosaicResults = false` must not clear Timeline or Detail Mosaic artifacts before it knows content changed; no-op refreshes preserve runtime Mosaic state and Detail artifacts, while changed Timeline buckets use normal per-bucket invalidation and later runtime Mosaic rebuilds come only from visible/target render demand.
- Mosaic cache readiness requires source-slice-valid assignments, contiguous positive section geometry ranges, and fingerprint/current-section-valid aggregate geometry. Assignment gaps are legal completed fallback ranges; overlap, wrong-slice ids, duplicate ids, bad visual order, unknown templates, malformed JSON, and height mismatches are cache misses. Mixed display rows are optional for renderability and must independently cover current ordered assets and match the section geometry ranges one-to-one by source slice and height. Timeline skeleton hydration does not read assets: it validates bucket and section geometry against `timeline_bucket_snapshots` in one Room read transaction (chunking `IN` lists by 500 and running validation on `Dispatchers.Default`); assignments/display rows remain visible-demand reads. Within-day sections sort by parsed `Instant` descending (raw timestamp tie-breaker) and bump Mosaic geometry/display cache versions when ordering changes. Repositories only persist, read, clear, and validate artifacts produced through the domain engine/builder.
- Runtime exact geometry may be kept in memory for render safety even when `ViewConfig.cacheMosaicResults = false`; this is not a disk-cache read or readiness signal. Disk cache remains disabled in cache-off mode, but render paths still require in-memory exact geometry before publishing partial or ready Mosaic replacements.
- `timeline_buckets.displayLabel` is a legacy schema column kept for migration
  compatibility. Timeline presentation derives typed `AssetGroupDisplayLabel`
  values from `timeBucket`; do not persist localized month or unknown-date text
  as cache identity.

## Repository Rules

- Repositories wrap `ImmichApiService`, Room DAOs, and settings.
- ViewModels do not inject repositories directly.
- Network fetches that update cached data write through Room before exposing refreshed state where the feature depends on cached reads.
- DB and network writes use `Dispatchers.IO`.
- Imperative DB reads also use `Dispatchers.IO`; only pure entity-to-domain mapping may move to `Dispatchers.Default`.
- Asset-ID lookups for full-owner detail preparation use the shared bounded
  query chunk size. Network pagination does not bound the accumulated owner
  list; never pass that entire list to one SQLite `IN` query.
- Flow transforms that map entity lists to domain projections use `.flowOn(Dispatchers.Default)` where appropriate.
- Reconstruct URLs from current server config and asset IDs where possible so cached rows do not retain stale server URLs.
- Every logical cache-producing operation registers with the shared session
  boundary before its first network/cache read. Long-lived Timeline/detail
  owners pair their immutable owner epoch with the current admitted generation;
  deferred workers, repair requests, and platform-service commands carry that
  complete stamp and never recapture it after suspension. Each Room or Mosaic
  write validates the stamp at the commit boundary. Logout and changed-identity
  login close admission, advance the generation, cancel and join registered old
  work, and clear state before reopening admission. A successful mutation also
  advances the owner epoch so the old mounted UI cannot submit new cache work;
  a failed mutation keeps the owner epoch so the same UI can retry under the new
  generation.
- Explore Search results, server feature/preference reads, Tags, and typed
  suggestions are memory-only for the Search destination lifetime. Successful
  suggestions may be cached in that ViewModel by normalized dependency tuple;
  none of these values are written to Room or settings.
- Search People and Album selectors observe and synchronize the existing Room
  list caches through their domain UseCases. Do not create Search-owned entity
  tables, duplicate repositories, or separate invalidation/logout rules.
- Include `edited=true` on asset image URLs when non-destructive edit support requires edited variants.
- Timeline ordered asset fingerprints are stored as a 64-bit FNV-1a hash (`OrderedFingerprintHasher`) of the same ordered per-asset fields, never the concatenated field string. `timeline_bucket_snapshots` holds each bucket's current asset count and fingerprint hash; it lives outside `timeline_buckets` because metadata sync replaces that table wholesale. Album and Person writes use `AssetDao.upsertAssetsRefreshingTimelineSnapshots(...)`. Ordinary shared updates change the fingerprint so stale artifacts stop matching. Timeline replaces refs and refreshes snapshots in one transaction. Reconcile changed sibling snapshots and clear their stale artifacts. For the destination, the matching-ref shortcut clears artifacts when correcting stale verification. Full replacement clears them only for changed ordered content. Removed buckets delete their snapshots.
- Mosaic cache writes should use ordered asset fingerprints for invalidation, not timestamps or counts alone. A no-op sync must keep existing Mosaic rows, geometry, display cache, and asset revisions intact; changed or removed scoped content must clear the matching Mosaic cache rows with the relationship/content update. A true Timeline no-op requires matching visible fields and ownership, resolved edit enrichment and a consistent verified count and fingerprint.
- Detail repositories must decide no-op versus changed from the final rows (including resolved edit aspect), not the pre-enrichment API response. They must never run a later background edit-enrichment write after replacing refs, because that leaves owner content and Mosaic artifacts out of sync.
- When `ViewConfig.cacheMosaicResults` is enabled, Mosaic settings apply is a blocking cache-preparation operation. Persist the new `ViewConfig` only after the applicable Timeline/detail cache rows are ready; failed preparation must keep the previous config. Timeline blocking prepare normally fetches/materializes current metadata buckets through asset sync, retries failures once, then runs explicit Mosaic cache preparation before reporting readiness. Under cache-only warm policy, Timeline blocking prepare uses cached bucket rows only and must not perform non-manual asset sync. Timeline Mosaic read use cases must not backfill or upsert rows; only Actions write cache rows. Standalone persisted-ref precompute must reject empty Room asset reads when bucket metadata still reports assets, so unsynced buckets cannot persist zero-height geometry.

## Immich API

- The optional authenticated `GET /api/config` supplies thumbnail and preview short-side sizes. Missing or invalid fields fall back independently to 250 and 1440 pixels. Image disk keys distinguish rendition and estimated or reported size; decoded memory keys also include pixel dimensions and scale.

- Auth uses the configured API key as an explicitly attached `x-api-key`
  header. Capture URL and key atomically for each normal request. Candidate
  server ping is anonymous; candidate validation attaches only the entered key
  to that candidate origin.
- The shared Ktor client and authenticated image clients do not automatically
  follow redirects. Image authentication is exact-origin only: scheme, host,
  and effective port must match the configured server.
- The shared Ktor client has explicit cross-platform timeouts: 15 seconds to connect and 60 seconds for request/socket activity. Endpoint-specific work may override these only when its transfer contract requires a longer bound.
- JVM's Java engine uses HTTP/1.1 to avoid h2c upgrade failures against
  self-hosted HTTP endpoints. API and shared-client image requests inherit
  this setting; TLS validation and redirect restrictions are unchanged.
- Hidden assets should be filtered out before writing or presenting timeline bucket assets.
- Immich v3 album detail returns metadata only. Fetch album assets through paged metadata search with `albumIds`, the album's server order, and the returned `nextPage` token.
- People list sync requests `withHidden=true`, accumulates the pages in memory,
  and replaces Room after a complete fetch. The DAO hides hidden rows. An
  explicit `hasNextPage=false` finishes a filtered result, including an empty
  list, even when the reported total is larger. An omitted flag uses the raw
  count and total to decide continuation. A duplicate ID, a count above the
  total, or a continuation that makes no progress preserves the prior cache.
- Album assets, Person assets, and search endpoints may paginate. Parse and
  follow the endpoint's returned `nextPage` value; never synthesize the next
  page by incrementing local state. A non-null token must be a positive numeric
  page strictly greater than the current page and not already consumed;
  malformed, equal, backward, or cyclic tokens are API compatibility failures.
  A syntactically valid token is still incompatible if the page window or raw
  asset ordinal cannot be represented by the schema-v2 `Int sortOrder` used by
  Album/Person refs. Full loops retain the consumed-page set, and incremental
  state must not expose a rejected token for another automatic attempt. When an
  accepted token skips numeric pages, an unchanged current page clears exactly
  the skipped raw ref range while preserving the later target page; a changed
  current page keeps the conservative tail truncation so cached pages cannot mix
  snapshots. Guard duplicate loads with `isLoadingMore`.
- Explore Search builds endpoint-specific JSON from normalized criteria rather
  than serializing one defaults-heavy request DTO. Omit inactive fields, encode
  explicit missing-value filters as JSON `null`, preserve selected Person,
  Album, and Tag id order, and select Smart versus Metadata before performing
  network I/O. Date filters use inclusive selected calendar boundaries labelled
  as `T00:00:00.000Z` and `T23:59:59.999Z`, matching Immich web's wall-clock
  date semantics.
- Search filter support reads authenticated `/api/server/features`
  independently from authenticated `/api/users/me/preferences`. Tags use authenticated
  `/api/tags`; typed camera/location values use authenticated
  `/api/search/suggestions` with only the dependency query values supported by
  that suggestion type. Raw option values and dependencies must not be logged.
- `AssetResponseDto.stack` is nested and supplies the persisted/displayed stack count. Only `IMAGE` and `VIDEO` enter the gallery cache or domain model; filter `AUDIO` and `OTHER` responses at API-to-cache/domain boundaries.
- Album and Person relationship order is the raw API ordinal, not the compacted
  supported-asset index. Enumerate before filtering, persist supported refs with
  sparse `sortOrder`, compare exact `(assetId, sortOrder)` ranges, and use a raw
  tail query for a terminal page. Raw page starts, range ends, and
  `baseRawOffset + rawIndex` are checked with `Long` arithmetic before network
  continuation or Room mutation; values outside the schema-v2 `Int sortOrder`
  range are compatibility failures that preserve the prior cache. A normal
  refresh self-heals legacy compact refs without a Room migration. Ref-only
  ordinal repair writes the corrected refs but is not a visible-content change
  and must not invalidate Detail Mosaic.
- Detail dimension mapping uses EXIF width and height first, with the matching
  top-level asset field as an independent fallback for each missing dimension.
- Complete stacks are live viewer data. Resolve the current stack id from
  `/api/assets/{id}` before reading `/api/stacks/{stackId}`, normalize supported
  members in memory, and do not add stack ids or member relationships to Room.
  Permission denial, unavailable endpoints, transient failures, authoritative
  no-stack responses, and stacks with no supported members remain distinct
  outcomes. Stack reads must preserve coroutine cancellation.
- Favorites is live-only. Resolve the authenticated owner through
  `/api/users/me`, request favorite metadata-search pages of 50 with
  `withStacked=true`, and filter each response by exact `ownerId` before mapping
  supported assets. Do not set `withStacked=false`: Immich uses that value to
  filter out every asset carrying a stack id, including the primary. Sparse partner
  or unsupported pages may be consumed within one logical load. Preserve the
  consumed-page set and first unconsumed retry page on failure; malformed,
  repeated, backward, or consumed next tokens terminate without replaying an
  earlier page.
- Memories is live-only. Send an authenticated `GET /api/memories` with the
  exact `for=YYYY-MM-DD` local-date query and `type=on_this_day`, keep only
  OnThisDay responses and supported image/video assets, and do not persist
  memory ids, relationships, or seen/saved state. Permission denial and
  unavailable endpoints remain distinct from transient request failure.
- Result-producing suspend boundaries must rethrow `CancellationException`; cancellation is control flow, not a connection or content failure.
- Album and Person detail page refreshes replace the fetched raw ref window and
  truncate stale later refs when page membership/order changes. Nonterminal
  windows span the requested page size even when the response is short;
  terminal pages compare and replace the full persisted tail. Preserving later
  cached refs after a changed page can mix snapshots because subsequent pages
  may have shifted.
- Removed Album and Person list owners must clear their owner refs, Detail Mosaic artifacts, and detail sync metadata in the same Room transaction that replaces the list.
- Timeline buckets load lazily. Cached Room refs only mark asset availability. The ViewModel should materialize cached asset rows into memory for visible/nearby buckets and avoid render-facing loading/error mutations for unchanged cached refreshes. Under the cache-only warm policy, completed-cold-cache launch and visible/target bucket changes do not hit the server; top-bar manual refresh is the explicit full Timeline asset refresh. If warm server refresh is enabled, cached launch syncs metadata only and visible/nearby bucket asset refresh is serial and cache-preserving. Unchanged already-loaded refreshes should not republish bucket state or enqueue Mosaic reads.

## Settings And Credentials

- Server URL and API key live in `ServerConfigRepository` backed by `multiplatform-settings`.
- JVM Desktop uses the app-owned Java Preferences node
  `com/udnahc/immichgallery`. Its one-time legacy migration copies only known
  app keys from the root, flushes the app node before deleting those legacy
  copies, stores its migration marker in the child node `migration` (surviving
  `ServerConfigRepository.clear()` on logout), and never clears unrelated
  root-node values.
- On Android API 37+, local Immich endpoints require `ACCESS_LOCAL_NETWORK` before validation or cached-session startup. Classify literal loopback/private/link-local/CGNAT IPv4, local IPv6, single-label hosts, and `.local` as local immediately; resolve other hostnames on IO for at most 1.5 seconds and classify them as local when any address is local. Keep classifications in memory only. A timeout or resolution failure does not prompt and follows ordinary connection handling.
- A saved local endpoint must resolve permission before `MainScreen` is composed. If access is denied, return to Login with the saved credentials available for editing; new local logins retain entered credentials and offer retry plus app settings. Public endpoints and iOS/JVM bypass this Android-only gate.
- Lightweight user view preferences, including per-screen row height and Mosaic `ViewConfig`, also live in `ServerConfigRepository` backed by `multiplatform-settings`.
- Favorites uses its own `favorites_target_row_height` setting; it does not
  read or modify Explore Search density.
- Treat view preferences as settings, not Room cache data.
- Slideshow configuration is device-wide and accessed through
  `GetSlideshowConfigUseCase` / `SetSlideshowConfigAction` and the viewer
  preferences ViewModel. Its explicit setting-key allowlist survives logout
  and changed-server cleanup; credentials and all other existing server-scoped
  settings clear (resetting in-memory `_timelineGroupSize` and `_viewConfig`,
  with rollback on credential-save failure). Identical-credential login is
  evaluated inside the serialized session-mutation mutex before closing
  admission so active work and epoch remain intact while racing safely with
  logout. Persist only order, duration, motion, transition, video policy, mute,
  optional video limit, captions, and fullscreen. Asset identities, playback
  position, shuffle history, and caption metadata remain viewer-session state.
- Clear-login and changed-session flows shut down the installed Coil loader,
  close its disk cache, and delete its app-owned image-cache directory before
  clearing Room, Mosaic, API/runtime, and settings state that could leak from
  the previous server. The process-global slot stays pointed at the shut-down
  loader during that mutation; the prepared fresh loader is installed only
  after configuration-last completes, or after a failed block leaves the
  current identity retryable.
- Normalize server URLs consistently, usually by trimming the trailing slash before composing endpoint or image URLs.

## Date/Time

- Use `kotlinx-datetime` or `kotlin.time.Clock.System.now()` for time.
- Avoid raw day-millis literals such as `86400000L`; use date/time utilities or named constants.
- Keep timeline bucket parsing and labels in one place when adding date grouping behavior.
- Memories sends a `LocalDate`. On entry and in Today mode, the ViewModel uses
  `Clock.System.now()` and `TimeZone.currentSystemDefault()`, including on retry.
  Day arrows and the calendar pin a date through retries. Picker milliseconds
  encode the calendar day at UTC midnight regardless of the device time zone.
