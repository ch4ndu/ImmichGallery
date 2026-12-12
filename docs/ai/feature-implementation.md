# Feature Implementation

Load this for new features, bug fixes, UI work, and significant refactors.

For Mosaic rendering, cache artifacts, scheduling, fallback, or placeholder changes, load `docs/ai/mosaic-rendering.md`.
For standard row packing or justified `RowItem` changes, load `docs/ai/row-packing.md`.
For Timeline cold sync, warm launch sync, manual refresh, or no-op bucket refresh changes, load `docs/ai/timeline-sync.md`.
For Album Detail or Person Detail loading, sync, pagination, shared layout coordination, Mosaic runtime behavior, or overlay return changes, load `docs/ai/album-person-detail.md`.
For login, startup routing, saved sessions, local-network permission, server status, or logout, load `docs/ai/auth-session.md`.
For Album/People lists or Search, load `docs/ai/collection-lists-search.md`.
For photo/video viewing, asset information, slideshow, viewer gestures, or viewer shortcuts, load `docs/ai/media-viewer.md`.

## Before Editing

- Read `AGENTS.md`, then load only the task-relevant focused docs.
- Project-local TRIP workflows live under `.agents/skills/trip-*` and require
  `.agents/trip/initialized.json`. Use `trip-1-plan` for feature planning,
  `trip-2-implement` for an approved plan, `trip-review` for manual review,
  `trip-test` for focused test work, and `trip-3-release` only after explicit
  release confirmation. `docs/ARCHI.md` is their system-level prerequisite;
  the focused `docs/ai/*` contracts remain authoritative for feature details.
- When explicitly selected, the global `trip-explorer-workflow` uses
  `.agents/trip-explorer/config.json` for this project's guidance, verification
  commands, and reviewer selections. Its bundled runner supplies the role
  profiles: Sol 6.1/high Explorer, Sol 6.1/medium implementer, and independent
  Astra/high plan reviewer, code reviewer, and fresh final verifier. This
  matches JellyScope's role configuration; project paths and Gradle tasks remain
  ImmichGallery-specific. Keep the existing project-local TRIP suite independent.
  Verification entries are starting points; the affected feature guides and
  approved plan determine additional checks.
- Explore existing code for reusable UseCases, Actions, repositories, composables, utilities, strings, icons, and theme dimensions.
- Identify whether the change belongs in `commonMain` or requires platform-specific code.
- Keep the change minimal and aligned with existing architecture.
- When a code change updates durable architecture, workflow, layout, or verification behavior, update the relevant `docs/ai/*` file in the same change.

## Data Layer

For a new persisted cache entity or schema change:

- Add API response model in `data/model/` if the Immich API response is new.
- Add Room entity in `data/local/entity/` and DAO methods in `data/local/dao/`.
- DAO reads should be `Flow` when UI observes them and `suspend` when used as imperative cache lookups.
- Add or update repository behavior in `data/repository/`; repositories wrap `ImmichApiService`, Room DAOs, and settings.
- Add mapper functions in `domain/model/Mappers.kt` or the relevant domain model file for API to entity, entity to domain, and API to domain conversion.
- Update `AppDatabase.kt` entities, DAO accessors, and version.
- Register the shared migration in each platform builder and verify the upgrade with a populated cache. Follow the [Room cache rules](data-cache-time.md#room-cache) for the data each upgrade must preserve.
- Register repositories in `di/AppModule.kt`.

## Domain And ViewModels

- Add or reuse one UseCase per read in `domain/usecase/{entity}/`.
- Add or reuse one Action per write or side effect in `domain/action/{entity}/`.
- Put derived and filtered flows in UseCases where possible.
- Put screen-specific projections, row packing, pagination state, and overlay source lists in the screen ViewModel.
- ViewModels should expose typed UI message values for user-visible errors and banners; composables resolve them with `stringResource()`.
- ViewModel work must not inherit the UI dispatcher by accident. Use `Dispatchers.IO` for network/DB actions, `Dispatchers.Default` for collectors, schedulers, state projection, row packing, Mosaic preparation, and other CPU/scheduling work. UI-only composable animation scopes may stay on the composition dispatcher.
- Visible sync entry points and explicit blocking Mosaic preparation should be wrapped in `SyncActivityTracker` so Android can mirror active foreground work with a foreground `dataSync` notification. Manual Timeline refresh is intentionally service-owned on Android through `TimelineManualSyncCoordinator`; cold sync, cached launch, visible refresh, detail sync, layout publication, cache invalidation, and render-demand Mosaic remain outside the Android service.
- Persisted view preferences such as row height and Mosaic settings should flow through settings UseCases/Actions and `ServerConfigRepository`, not direct repository access from ViewModels.
- Mosaic is enabled by default for new installs so Timeline first sync can precompute persisted Mosaic assignments. Existing saved user preferences must still win over the default.
- For direct photo-grid screens, use `PhotoGridLayoutRunner` for expensive zoom-driven row or detail Mosaic projection work. Keep the runner as coroutine orchestration only; do not move screen projection ownership out of the ViewModel.
- `PhotoGridLayoutRunner` must advance generation and job ownership atomically: only the installed latest lazy job may start, displaced jobs must be cancelled, and cancelled or replaced work must pass `isCurrent()` before publishing results.
- Route CPU-heavy Album Detail and Person Detail Mosaic assignment work through `MosaicWorkScheduler`; foreground visible detail groups must not wait behind offscreen prefetch work. Timeline Mosaic is different: cache-enabled sync can precompute changed buckets, while current-config cache misses and cache-off views use the ordered render-demand runtime queue. `TimelineViewModel` must never calculate assignments continuously during active scroll. Keep the detailed Timeline queue, generation, cache-miss, repair, and publication contract in `docs/ai/mosaic-runtime.md` rather than duplicating it here.
- For Timeline sync/layout changes, keep asset revisions per bucket. Do not use a successful full sync as a global row-packing or Mosaic invalidation signal. Cached Timeline launch should remember which buckets have cached Room refs and materialize asset rows only for visible/nearby buckets. Under cache-only warm policy, completed-cold-cache launch, visible/target loading, retry, explicit bucket-load paths, and blocking Mosaic prepare must not hit the server; manual refresh is the explicit full asset refresh path and should publish changed buckets progressively. If warm server refresh is enabled, cached launch may sync bucket metadata only and visible refresh remains serial/cache-preserving. Enabled cached background refreshes should not mutate bucket loading/error display state unless content changes or the bucket has no cached rows. Unchanged already-loaded bucket refreshes should not rewrite Room rows, bump asset revisions, rebuild row packing, or enqueue Mosaic work when ordered assets match and edit enrichment is resolved. Timeline Mosaic requests must distinguish render demand from sync precompute. Cache-enabled sync may precompute changed buckets; visible/target render demand may load a valid current-config artifact or compute runtime Mosaic on a miss, and successful runtime work may persist repair artifacts. Cache-off render demand computes runtime Mosaic directly. Timeline uses the normalized shared `ViewConfig.mosaicColumnCount`; it has no separate fixed column policy. Persisted preparation limits outer bucket pipelines on `Dispatchers.IO`, while assignment, projection, and artifact derivation run on bounded `Dispatchers.Default` work. See `docs/ai/mosaic-runtime.md` for the authoritative scheduling and generation rules.
- Timeline UI hot paths should use the ViewModel's precomputed display index for visible bucket detection, scrollbar fraction mapping, and scroll targeting. Keep long-lived `LaunchedEffect`s stable with `rememberUpdatedState` for changing display lookup data, and avoid storing transient scroll jobs in Compose state. Timeline detail overlay should collect projected bucket/page state rather than full `TimelineState`, while continuing to read shared `bucketAssetsCache` for pager assets and shared-element transitions.
- Detail screens that read Room assets, such as Album Detail and Person Detail, should render cached assets immediately and sync the opened detail in the background. Treat sync success and ordered content change as separate signals; album-name-only updates and cache bookkeeping changes must not repack rows or rebuild Mosaic assignments.
- Album and Person detail visible-group changes should reprioritize pending `MosaicWorkScheduler` work without bumping layout generation or republishing display items. Use a precomputed display index for visible-group effects instead of scanning `displayItems` in a `LaunchedEffect` keyed by the list.
- Album and Person detail page refreshes must avoid mixed cached snapshots. When a fetched page changes membership/order, truncate refs from that page start and let `loadMore()` refill later pages; final pages must also clear stale tail refs. Ignore `loadMore()` while its detail sync is active; Person surfaces the existing one-shot Material snackbar message.
- Do not preload Person detail assets from the People list. Person detail caching starts only when that person is opened, and cold/warm opens fetch page 1 before near-end pagination.
- Add nearby code comments for cache invalidation, sync freshness, and layout reuse logic when the invariant is not obvious from the type names alone.
- Suspend UseCases and repositories that return `Result` must preserve structured concurrency by rethrowing `CancellationException`; use the shared cancellation-preserving Result helper instead of plain `runCatching` around suspend work.
- Register UseCases and Actions in `di/AppModule.kt`.
- Use a screen-specific ViewModel for screen state.
- Register ViewModels in `di/AppModule.kt` with `viewModel { ... }`.

## UI

- Add screens under `ui/screen/{feature}/`.
- Add shared components under `ui/component/` only when the pattern is reused or clearly cross-screen.
- Obtain ViewModels with `koinViewModel()` at the screen call site.
- Wire new tabs or destinations in `ui/navigation/`.
- Follow `docs/ai/ui.md` for theme, strings, dimensions, previews, overlay padding, and recomposition rules.
- If a feature shows photo assets, use the ViewModel-owned photo-grid projection. Choose justified rows or the established Mosaic layout from persisted `ViewConfig`; do not transform assets into layout items inside composables.
- When touching Mosaic fallback behavior, keep the policy explicit in `MosaicPacking.kt` and `JustifiedPhotoRow`. Completed Mosaic fallback renders deterministic cropped full-width `RowItem(kind = MOSAIC_FALLBACK)` rows, not standard justified rows and not fallback `MosaicBandItem`s. Timeline, Album, and Person runtime Mosaic must not show fallback thumbnails for pending, partial-gap, failed, or cancelled work; those states render placeholders until real Mosaic assignments or completed fallback rows are available.
- Add Mosaic controls only where photo assets are displayed directly. Collection grids such as AlbumList and PeopleList should not expose photo-layout controls.
- If a feature opens photo detail, use the existing overlay/detail patterns before adding a new pager.
- If an Immich API endpoint paginates, implement `loadMore()` with a duplicate-request guard and near-end detection through `snapshotFlow` or `derivedStateOf`.

## Platform

- Prefer `commonMain`.
- Use `expect`/`actual` only for platform services such as database builders, HTTP engines, system gesture exclusion, haptics, wake locks, edge-to-edge, or platform media playback.
- Android context-dependent setup belongs in Android entry points and platform modules.
- Android foreground work notifications use a platform notifier plus `SyncForegroundService`; the service should start foreground immediately, handle `dataSync` foreground-service requirements, and stop when tracked foreground work completes. Android manual Timeline refresh starts this service with a manual-sync command, and the service resolves the shared coordinator from process-level Koin.
- Android Koin startup must be process-level when a service needs shared actions/coordinators. Compose should reuse the existing Koin context on Android instead of owning the only startup path.
- Android API-37 permissions that need an Activity Result launcher must bind from each `MainActivity` instance; do not route them through the process-wide weak activity reference used by unrelated utility helpers. Keep the platform controller behind a domain Action so ViewModels never access Android APIs directly.
- Local developer login defaults come from gitignored root `local.properties` keys `immichGallery.loginServerUrl` and `immichGallery.loginApiKey`; Gradle generates blank-fallback common constants for builds where those keys are absent.
- Distribution gates reject a generated nonblank API-key default on Android
  release, release Apple framework, Xcode archive, and desktop package paths,
  including regular and release Uber-JAR tasks (which are not `AbstractJPackageTask`).
  `-PimmichGallery.includeLocalLoginDefaults=false` generates blank defaults
  without editing local credentials. The gate reads only a generated presence
  marker and never logs the key; ordinary development builds retain prefill.
- Android’s `devRelease` build type inherits Release shrinking rules, signs
  with the debug key, and accepts local login defaults for an optimized local
  run. Build it with `:androidApp:assembleDevRelease` or select `devRelease`
  in Android Studio. The `release` build type retains distribution verification.
- The shared iOS `iosApp Dev Release` scheme uses a Release-derived
  `DevRelease` configuration with `KOTLIN_FRAMEWORK_BUILD_TYPE=Release` for
  Run/Profile. Non-archive DevRelease builds explicitly enable local defaults
  and exempt only release Apple framework linking from the distribution gate.
  They always invoke Gradle even with the Kotlin IDE override. Archive uses
  normal `Release`; `ACTION=install` preserves all credential checks even if
  a caller manually chooses `DevRelease` for an archive.
- The iOS Kotlin-framework build phase intentionally invokes
  `:composeApp:embedAndSignAppleFrameworkForXcode` on every Xcode build unless
  the existing Kotlin IDE override is active for a non-distribution build.
  Archives and Release builds always verify and rebuild/embed even with that
  override, avoiding reuse of a previously credential-bearing framework.
  Do not add a second timestamp or
  environment freshness heuristic in the shell helper; Gradle task inputs and
  up-to-date checks own that decision.

## Verification

For changes to desktop image dependencies, check the JVM main and test runtime
classpaths and the optimized package. Exercise a thumbnail and zoom in both
directions using isolated synthetic media in that package.

### Delegated runtime visibility

- TRIP runtime invocations write their live machine-readable stream to the
  invocation's ignored `events.jsonl`. During implementation and code-review
  delegation, monitor new agent messages, concise rationale summaries, todo
  progress, and command lifecycle events at least once per minute and surface
  meaningful checkpoints instead of reporting only that the process is active.
- Use `.agents/skills/trip-2-implement/scripts/runtime_progress.py` with its
  returned cursor to avoid replaying old events. Do not expose or request hidden
  chain-of-thought; status, decisions, evidence, and blockers are sufficient.
- After a release has consumed the promoted review and final-gate artifacts,
  `trip-3-release` removes that target's transient invocation directories and
  thread pointers. Keep the aggregate runtime ledger for usage accounting.

- Run `./gradlew :composeApp:compileKotlinJvm` for normal shared code changes.
- macOS packages use the display name `ImmichGallery` and preserve the
  bundle identifier `com.udnahc.immichgallery`. Include `java.net.http` in the
  linked runtime for Ktor's Java client; Gradle-run success does not prove the
  packaged runtime has its modules. Launch the packaged app when validating
  desktop packaging changes. DMG tasks add an Applications shortcut directly
  after jpackage because its optional Finder script can fail without failing
  packaging. Validate the mounted image's app name and shortcut as well as its checksum.
- Desktop release ProGuard uses `composeApp/compose-desktop.pro` to retain
  ServiceLoader providers and reflection/JNI entry points for Ktor, Coil, Room,
  SQLite, and MediaMP. Check packaged service descriptors against their provider
  classes after dependency changes; compile success cannot detect stripped providers.
  Preserve Okio's custom-named Kotlin multifile implementations from return-type
  specialization: the generic Compose `**Kt__*` workaround does not match them.
  Verify actual thumbnail/original fetch and decode with optimized JARs; a normal
  main window does not prove the release image pipeline works.
- Desktop runtime uses the matching `kotlinx-datetime` compatibility artifact
  while KmLogging 2.0.3 references the old `kotlinx.datetime.Clock`/`Instant` ABI.
  Keep its base version aligned with the common dependency. Release ProGuard
  validates these references; do not suppress missing-class warnings to package.
- Build the installable Android application with `./gradlew :androidApp:assembleDebug`; `composeApp` is the KMP library and must not apply `com.android.application`. It uses `com.android.kotlin.multiplatform.library`, so use `:composeApp:compileAndroidMain`, `:composeApp:testAndroidHostTest`, and `:composeApp:connectedAndroidDeviceTest` rather than legacy variant task names.
- Android release-sensitive changes must also run `./gradlew :androidApp:assembleRelease`; the release build enables R8, so debug assembly does not validate shrinking, obfuscation, or release-only missing-class rules.
- For platform-sensitive changes, also run the relevant Android or iOS compile task.
- For broad shared changes, prefer `./gradlew :composeApp:compileKotlinJvm :composeApp:compileKotlinIosSimulatorArm64`.
- For UI-visible changes, run Desktop manually when that path is in scope.
  Run a device or simulator only when the current user request explicitly
  authorizes it; otherwise report the relevant platform check as unperformed.
- Search changed Kotlin code for `!!`, hardcoded user-visible strings, hardcoded non-trivial `dp` values, and data transformation in composables.
- After running Gradle, run `./gradlew --stop`.
- Finish completed work with a local git commit whose message explains what was addressed. Do not push unless explicitly requested.
