# UI And Compose Rules

Load this for Compose UI, screens, bottom sheets, previews, theme work, or recomposition-sensitive changes.

For Mosaic-specific rendering, placeholder, fallback, and scheduling rules, load `docs/ai/mosaic-rendering.md`.
For standard justified row packing and `RowItem` behavior, load `docs/ai/row-packing.md`.
For Compose performance or correctness audits, also load `docs/ai/compose-performance-audit.md`.
For shared photo/video viewing, information sheets, slideshow, viewer gestures, and desktop viewer shortcuts, load `docs/ai/media-viewer.md`.

## Edited images

Restore the session's image revisions before rendering gallery images.
Use the current per-asset revision in Coil memory and disk keys, prefetch
and displayed-image identity, including covers, pickers and playback.
While refresh is pending, avoid repeated grid requests and prefetch.
The viewer uses a bounded uncached preview. Keep the editor's unedited
preview separate from every edited request.

Show the pencil on loaded photo cells using the same effective `isEdited`
flag as the thumbnail cache key. A revision can also represent removal of
the last edit. Keep the pencil clear of stack counts, videos and pending
previews. Do not fetch asset details solely for this indicator.

## Theme And Resources

- Use Material3 with the custom theme in `ui/theme/`.
- Use `Dimens` from `ui/theme/Dimensions.kt` for `dp` values, except 0-2dp inline spacing and preview containers.
- Use `stringResource()` for user-visible strings.
- Use icons from `composeResources/drawable/`.
- Keep UI text, spacing, and behavior consistent with existing screens.

## Layout

- Bottom navigation and top app bars overlay content with translucent alpha. Screens must pad for them.
- A visible desktop library window keeps accepted thumbnails and covers drawn
  when focus moves elsewhere. New requests still require focus. Hiding the
  window or replacing the session, asset or image request clears the held
  image. Mobile uses foreground state for both drawing and loading.
- For `MainScreen` tabs, account for status bar plus `Dimens.topBarHeight` and navigation bar plus `Dimens.bottomBarHeight`.
- For scaffold-style screens, use `innerPadding.calculateTopPadding()` and `innerPadding.calculateBottomPadding()` when wiring scrollbars.
- `ScrollbarOverlay` requires explicit `topPadding` and `bottomPadding`; do not rely on hidden defaults.
- Search result content already owns the top inset above its scrollable results,
  so its `ScrollbarOverlay` top padding is `0.dp`; do not add the scaffold top
  padding again there.
- Search keeps its compact input, mode/filter actions, and removable applied
  chips above the result surface, but permanent category navigation belongs
  only inside the atomic filter editor. That editor uses a bottom sheet with
  horizontal categories below 600dp and a bounded dialog with side navigation
  at wider widths; its option body scrolls independently so the entity search
  field and Apply/Cancel footer remain reachable on short or enlarged-text
  layouts.
- Search's inline descriptive mode choices keep their responsive one-column or
  two-column layout. Only the expanded choice body scrolls inside a height cap
  derived from the available viewport; compact actions, applied chips, and
  usable result or discovery space stay outside that scroll.
- Photo grids should use justified rows or the established Mosaic layout, not unrelated fixed-grid or staggered-grid layouts.
- Text must fit its container on mobile and desktop.
- Do not add nested cards or unrelated decorative surfaces.

## Photo And Media UI

- Refresh pending crops once per revision at the gallery level, including
  after restoration. Rebinding grid cells must not launch uncached preview
  reads. Gallery Refresh retries unfinished edits and reloads visible local
  edits while retaining their displayed pixels until replacement.
- Keep the viewer's manual image refresh in the three-dot menu. Show only
  pending status and refresh progress over the photo, clearing them when ready.
- Shared thumbnail requests use measured physical pixels, source aspect and Fit/Crop to select the smallest sufficient Immich rendition. Face images keep their dedicated endpoint. Round decode targets upward after rendition selection and bound them to 4096 pixels per edge and four million pixels.
- On resize, keep the displayed image while a larger target settles for 150 ms. Reuse a sufficient image on shrink. A remounted grid cell can recover its most recent decoded image from the screen’s grid keys and Coil memory cache.
- Android Coil image loading must not use the shared Ktor `HttpClient`; Lazy item disposal cancels image requests from Compose, and Ktor/OkHttp response cleanup can run on the cancelling main thread. Use the Android OkHttp Coil fetcher with the same `x-api-key` header so cancellation cleanup stays out of Compose-owned Ktor jobs.
- Detail pages use fit-style media presentation and should preserve shared element transition behavior. Overlay dismiss callbacks must make fully off-screen source rows visible before starting the host exit; the simple policy is to scroll those rows to the top and leave already visible rows in place.
- Videos should use the existing platform media player wrappers and avoid auto-playing off-screen pager pages.

## Composable Architecture

- One composable should represent one UI component.
- Screens and bottom sheets should extract inner content into a separate content composable that receives state and callbacks.
- Before creating reusable UI, check `ui/component/` and `ui/util/`.
- If a pattern appears in two or more screens, extract or reuse a shared composable.

## State And Performance

- Prefer immutable UI models. Add `@Immutable` or `@Stable` only when the type
  actually satisfies that annotation's contract; do not annotate a type merely
  because it is passed to a composable.
- Do not transform data in composables. Filtering, sorting, mapping, grouping, and row packing belong in UseCases or ViewModels.
- Timeline section identity uses stable domain keys. Timeline UI state maps those
  keys to typed literal/resource labels so localized labels such as Unknown date
  are resolved in Compose without becoming cache or lazy-item identity.
- Pass `StateFlow` to children when useful and collect at the lowest practical scope.
- Startup checks that can block server access must resolve before composing the main navigation graph. Keep the recovery path on Login, preserve the entered credentials, and use resource-backed permission guidance rather than rendering Main and redirecting afterward.
- Keep `LaunchedEffect` keys narrow and intentional.
- Use `snapshotFlow` for frequently-changing state such as scroll position.
- Wrap composition-time `layoutInfo` reads in `remember { derivedStateOf { ... } }`.
- Use stable keys in lazy layouts, usually `key = { it.id }`.
- Photo-grid lazy lists should use `photoGridDisplayItemContentType(...)` so rows and Mosaic bands are reused only across compatible child shapes.
- Grid thumbnails should keep shared-element and per-cell `AnimatedVisibility` wiring limited to the active photo transition path; normal scrolling cells should use the plain thumbnail path.
- Do not wrap large repeated rows inside one lazy item with `Column { items.forEach { ... } }`; emit keyed lazy `items(...)` where virtualization matters.
- The current Kotlin compiler's strong-skipping mode memoizes lambdas created in composables. Do not add
  `remember` around item or Screen-to-Content callbacks by default. Add manual
  memoization only when an identity-sensitive API, compiler report, or focused
  performance investigation demonstrates a need, and key it to every value
  whose change must recreate the callback.

## Grid And Overlay State

- Grid ViewModels own `targetRowHeight`, `availableWidth`, row packing, and load-more state.
- `setAvailableWidth` should return early when width has not changed.
- Compute rows atomically inside the state update that changes the related data.
- Use `lastSelectedAssetId` or equivalent retained state so overlay content survives dismiss transitions.
- Detail still-photo viewing should keep one stable zoomable full-resolution image path visible outside active transition/drag. Drag-dismiss transforms belong on the fitted media container, using tap-anchored layout size/offset so the touched media point stays under the finger; do not rely on draw-only `graphicsLayer` for the exit source rect. Pinch zoom takes precedence over drag before vertical dismiss commits. Use a short full-image alpha handoff for still-photo open/dismiss transitions, keep the shared thumbnail synchronously visible during real transitions, and only reset transforms to identity for snap-back/cancel. Photo overlay transition participation and grid hiding are separate states: only the active transition asset may mount shared-element thumbnail machinery, non-participating cells stay on the plain thumbnail path, and overlay dismiss must synchronously flip visibility and reveal the grid-side source. The opening transition uses the image displayed by the selected grid cell. Dismissal resolves the returning cell by asset identity and can use a bounded thumbnail when its bitmap is unavailable. The current stable baseline retains overlay exit content with `lastSelectedAssetId` or equivalent state. At dismissal, resolve the current asset and await any required return-source preparation before clearing the overlay selection; do not freeze a stale page or source-preparation input when the overlay first opens. Changes to transition timing still require a focused repro and separately authorized visual verification.
- Both viewer types use the shared slideshow controller and binding; media and
  transition callbacks must retain their request identity after suspension.
  Keep order, timing, readiness, and recovery rules in `media-viewer.md`.
- Viewer filmstrip/footer visibility follows normal chrome visibility and
  coverage gates. Hiding chrome preserves the user's expanded-strip choice.
- Desktop shortcuts restore viewer focus when slideshow controls are removed,
  so later Escape presses remain reachable after stopping a focused control.
- Slideshow Ken Burns transforms are measurement-based: pan translation is a
  fraction of the measured container width/height and progress is clamped before
  linear interpolation. Use the graphics layer's measured size directly rather
  than feeding an initial zero size through composition state. Read animation
  progress and derive the transform inside
  `graphicsLayer` so frame updates invalidate layer properties rather than the
  composable body. Keep request, preset, and measured structural state outside
  that layer callback.
- Grid ViewModels own row-height bounds, effective target height, persisted view config, and photo-grid display items.
- When resizing a cached Timeline, keep the grid mounted. Show layout progress below the toolbar and offer local retry over retained photos if preparation fails. Hide both while the viewer is open.
- Mosaic assignment, progress chunks, fallback projection, and geometry belong behind `MosaicRenderEngine`; composables should only render display items. Timeline can load valid persisted artifacts or schedule current-config render-demand runtime work for visible/target materialized buckets. It does not continuously calculate assignments during active scroll. Keep detailed queue, cache-miss, repair, and publication rules in `docs/ai/mosaic-runtime.md` and Timeline interaction rules in `docs/timeline.md`.
- When Mosaic is enabled, keep it available at all zoom densities for every supported Mosaic density value; do not add target-row-height or group-mode UI gates.
- Mosaic density settings map to internal `ViewConfig.mosaicColumnCount` values from 2 through 6 on normal screens and 4 through 8 on large screens; keep the settings dialog labels, `ViewConfig` normalization, and layout-spec validation in sync with those supported ranges.
- Mosaic template-family settings expose real 4 through 8 tile variants. 7/8 variants are experimental and must remain behind the same Mosaic settings family toggles as the existing variants.
- Mosaic-enabled Timeline, Album, and Person grids use the global `ViewConfig.mosaicColumnCount` for `MosaicLayoutSpec`; Mosaic bands, placeholders, and fallback rows use `availableWidth / columnCount` as cell height. The user-facing label is Mosaic density because this value controls cell sizing, not a guaranteed visible tile count. Row-height zoom must not silently change cached Mosaic density.
- Mosaic-enabled Album and Person detail screens should render shared `PlaceholderItem` rows while foreground Mosaic assignment work is queued or while a cache miss falls back to runtime construction when assets, viewport width, and `MosaicLayoutSpec` are valid (if `mosaicEnabled` is true but `MosaicLayoutSpec` is invalid/null, publish `emptyList()` rather than falling back to `STANDARD` rows).
- The Mosaic settings dialog owns Mosaic enablement, template families, density and `Cache results`. It scrolls its body vertically so lower controls remain reachable on short viewports and enlarged font scales. When cache results is enabled, applying Mosaic changes is a blocking dialog operation: prepare the full applicable Timeline library or detail owner cache first, then persist/apply the config. If preparation fails, keep the old config.
- The Mosaic settings apply path must keep the progress indicator responsive: show the applying UI for at least one frame before starting cache preparation, run prepare/apply callbacks off the composition dispatcher, and bound CPU-heavy precompute parallelism.
- Detail screens report visible Mosaic group indexes from `LazyListState.layoutInfo` so `MosaicWorkScheduler` can prioritize visible groups before prefetch.
- Album/Person detail Mosaic rendering should use `MosaicRenderEngine` through `PhotoGridDetailLayoutCoordinator`. The coordinator owns layout state, generation guards, visible-group priority, progressive chunk publication, in-memory assignment checkpoints, retryable runtime failure state, scroll-state-aware runtime publishing, and deferred offscreen flushes; renderers own cached band mapping and cache-entry creation/writes.
- Mosaic-enabled Album and Person detail runtime rendering must not show fallback-thumbnail bands for pending, cancelled, failed, or partial-gap work. Completed real chunks render as Mosaic bands; unresolved or invalid ranges render `PlaceholderItem`s and remain resumable. Completed Timeline fallback uses `RowItem(kind = MOSAIC_FALLBACK)`; fallback `MosaicBandItem`s are invalid on every screen.
- Timeline and detail Mosaic UI must not render ready or partial Mosaic replacements without matching exact section geometry. Cache-enabled Timeline Mosaic renders one `PlaceholderItem` per geometry range, keyed by source range with the same key and height as the band or fallback row that replaces it, so placeholder-to-ready swaps keep the lazy-list anchor and pixel layout. Detail pending placeholders stay chunk-aligned and capped at 32 pieces per section. Rough count placeholders must not be replaced by progressive chunks.
- Use `PhotoGridLayoutRunner` for expensive zoom-driven row or detail Mosaic projection work. Cached Mosaic column changes come from the settings dialog apply path, not pinch/desktop zoom.
- Persist row-height changes through UseCases/Actions, but debounce gesture-driven writes in the ViewModel.
- Timeline date navigation lives in the Timeline overflow menu and uses the
  shared Material date picker. Its date-only value is encoded at UTC midnight;
  actual asset matching follows Timeline's local-date grouping. Keep jumps
  cancellable and resolve final positions through the display index so both
  justified rows and Mosaic work. See `docs/timeline.md` for fallback rules.
- Timeline scrollbar custom targeting must keep handle position, labels, year markers, and drag target mapping on the same fraction coordinate system.
- Scrollbar drag jumps should use non-suspending lazy-state scroll requests such as `requestScrollToItem(...)`. Do not create and cancel remembered-scope scroll coroutines for every drag tick; rapid disposal/cancellation during scrollbar scroll can surface coroutine completion-handler crashes.
- Scrollbar handles should expose accessibility semantics for their current
  fraction and allow assistive progress-setting through the same fraction
  targeting path used by drag.
- Single-choice rows use one merged row-level radio/selectable action;
  boolean and multi-choice rows use one merged row-level checkbox/toggleable
  action. Child controls have no duplicate action, and decorative thumbnails
  and icons have no content description. Keep a normal Material touch target on
  outer buttons and size only their inner icon.
- Timeline scroll and visibility effects should read the precomputed display index from `TimelineState` instead of scanning `displayItems` in `snapshotFlow`. Keep those effects keyed on stable owners such as `LazyListState`, and use `rememberUpdatedState` for the latest display lookup.
- Timeline scroll anchoring uses measured lazy keys and offsets. Stable items are headers, bands, rows, and exact range placeholders; estimate placeholders (bucket-ordinal ranges) are never restore targets. Capture pins the topmost visible stable item; when only estimates are visible it pins the nearest preceding stable item in the same bucket at its exact pixel distance (per-item `roundToPx` plus rounded spacing, LazyColumn may clamp near the list end), and beyond three viewport heights it stores an estimated bucket ordinal bound to bucket identity (bucket, asset revision, grouping, density) that maps into month or day output. Explicit viewer/date/scrollbar navigation anchors take precedence while pending. Measured keys are resolved against the projection for capture; a missing supplied key never falls back to its numeric index. When a projection changes while scrolling is idle, a composition-applied effect prepares a non-suspending scroll request before the next measure, overriding stale numeric-index fallback. Post-layout verification and fallback numeric restores require matching measured item count and key/index alignment. Pending restores retry on layout observations (including count-only changes), and newer navigation supersedes them. Commit requires the requested keyed offset, an applied pre-measure request at the target first-visible index, or a completed scroll with a fresh coherent layout, admitting LazyColumn's normalized/clamped offsets. Incoherent layouts cannot publish visible buckets, but scroll-state notifications still release deferred work.
- Timeline scroll state is an input to Mosaic scheduling. While the list is actively scrolling, visible asset rows and thumbnails take priority: runtime Mosaic compute is paused, persisted Mosaic reads are limited to visible/target buckets, and Mosaic display replacement is deferred until scroll settles.
- Album and Person detail visible-group effects should follow the same stable display-index pattern. Visibility changes may reprioritize or preempt pending/offscreen Mosaic work, but must not restart layout projection or emit a fresh placeholder list just because the user scrolled. Runtime work may continue through `MosaicWorkScheduler` during scroll; completed visible or near-visible groups publish immediately and offscreen replacement is deferred until scrolling settles. When an incomplete group becomes eligible again, resume from its in-memory assignment checkpoint rather than discarding the group or rereading disk cache.

## Previews

- Keep previews focused on content composables with sample data.
- Preview code should not trigger network, database, Koin, or platform-only behavior.
