# Code Review — ImmichGallery whole-project audit

**Review date** 2026-12-10

**Version** 1.2.0 · **Source revision** `53c6719e74e17710a3e1410dab4a551966f42e49` on `master`

**Files reviewed** Shared production code and host tests in `composeApp`, Android/iOS/JVM implementations, native hosts in `androidApp` and `iosApp`, Gradle configuration and project behavior documentation. The review traced the paths listed below.

**Plan** Standalone audit. The [earlier remediation plan](../1-plans/F_1.3.0_whole-project-audit-remediation.plan.md) and [previous audit](CR_w3_v1.2.0.md) provide historical context.

**Follow-up decision.** The five-round review revised the ratings for findings 6, 7, and 10 and clarified the existing requirement behind finding 5. Use its final dispositions and repair order. [Five-round consensus](CR_w19_v1.2.0_consensus.md)

## Executive Summary

The audit found six major and four minor defects, plus one desktop dependency risk. Archived photos can appear in the main Timeline, valid People responses can fail, and several refresh paths can leave the local library empty, stale, or populated with a removed album. The configured build and all 1,926 existing host tests passed. **NEEDS REVISION**

## Changes Overview

The review covered login, session changes, network requests, Room writes and invalidation, Timeline, Albums, People, Search, Memories, the media viewer, slideshows, and platform build and lifecycle integration. For Compose, it traced foreground state into thumbnail rendering, grouped grid order into viewer navigation, and the ownership of row packing and Mosaic projection. Only this audit record was added.

## Findings

Each finding is open. “Confirmed” identifies behavior established by an executable check or a complete source path. The upstream comparison used the Immich 3.1.0 release contract and the locally available Immich source at `35c2a90`. The user's server version was not observed.

### Critical Issues

None identified in the reviewed paths.

### Major Issues

#### 1. Archived photos appear in the main Timeline and can enter its slideshow

**Confirmed · API visibility.** Both Timeline requests omit the visibility filter. Immich 3.1.0 includes archived and ordinary Timeline assets by default. The app then excludes only `hidden` rows. A mock-server/Room check returned an archived photo and read its ID back from the Timeline bucket. The Timeline slideshow consumes those same cached members. This matters when someone archives a photo specifically to keep it out of their normal gallery. [Bucket requests](../../composeApp/src/commonMain/kotlin/com/udnahc/immichgallery/data/remote/ImmichApiService.kt#L90) · [Cache filter](../../composeApp/src/commonMain/kotlin/com/udnahc/immichgallery/data/repository/TimelineRepository.kt#L211) · [Slideshow source](../../composeApp/src/commonMain/kotlin/com/udnahc/immichgallery/ui/screen/slideshow/SlideshowWindowViewModel.kt#L173) · [Immich visibility default](https://github.com/immich-app/immich/blob/v3.1.0/server/src/utils/database.ts) · [Immich archive behavior](https://docs.immich.app/FAQ/#how-can-i-hide-a-photo-or-video-from-the-timeline)

**Correction.** Request `visibility=timeline` for both bucket counts and contents, admit only Timeline-visible rows, and refresh existing bucket memberships so previously cached archived rows disappear.

#### 2. People sync rejects a valid last page

**Confirmed · API pagination.** On Immich 3.1.0, the People list filters unnamed people below the configured minimum face count. The separate total counts people with visible faces before applying that threshold. The API can therefore return one eligible person, a total of two, and `hasNextPage=false`. The app rejects the whole refresh and keeps the old People list. On first use the People screen reports a connection error. The existing JVM test supplies exactly those values and asserts failure. [Terminal-page check](../../composeApp/src/commonMain/kotlin/com/udnahc/immichgallery/data/repository/PeopleRepository.kt#L425) · [People error state](../../composeApp/src/commonMain/kotlin/com/udnahc/immichgallery/ui/screen/people/PeopleViewModel.kt#L109) · [Existing regression test](../../composeApp/src/jvmTest/kotlin/com/udnahc/immichgallery/data/repository/PeopleRepositoryJvmTest.kt#L105) · [Immich list and count queries](https://github.com/immich-app/immich/blob/v3.1.0/server/src/repositories/person.repository.ts) · [Immich response assembly](https://github.com/immich-app/immich/blob/v3.1.0/server/src/services/person.service.ts)

The upstream development branch now applies the minimum face count before calculating the total. The 3.1.0 example establishes a version-specific compatibility defect. [Upstream People query](https://github.com/immich-app/immich/blob/main/server/src/repositories/person.repository.ts)

**Correction.** Honor an explicit terminal flag, including an empty filtered result. Keep duplicate and forward-progress checks for continuing pages. For servers that omit the flag, use a bounded continuation strategy that can finish on a short or empty page.

#### 3. A fresh checkout cannot build without an ignored local file

**Confirmed · Build.** The Gradle task binds its optional input to the root `local.properties` path unconditionally. Gradle validates that path before running the task's fallback logic. In a clean archive, the task failed with `Input file does not exist` with both default settings and `-PimmichGallery.includeLocalLoginDefaults=false`. Creating an empty file made it succeed. The task generates a shared source directory, so this blocks clean Android, iOS, and desktop builds even where the SDK is already configured. [Input declaration](../../composeApp/build.gradle.kts#L36) · [Task registration](../../composeApp/build.gradle.kts#L122) · [Shared source wiring](../../composeApp/build.gradle.kts#L197)

**Correction.** Make the file property genuinely absent when the file is missing, read it optionally in the task action, and preserve Gradle input tracking when the file exists. Keep a clean-checkout verification with local defaults disabled.

#### 4. An older detail response can restore an album removed by a newer list refresh

**Confirmed · Cache concurrency.** Page one fetches album metadata before opening its Room transaction, then upserts that metadata even if the list sync deleted the owner in the meantime. A JVM check paused an in-flight page, completed an empty album-list refresh, verified the album row was gone, and released the page. Both the album and its photo reference reappeared. The full-album sync performs the same unconditional owner upsert. Each transaction succeeds individually. [List replacement](../../composeApp/src/commonMain/kotlin/com/udnahc/immichgallery/data/repository/AlbumRepository.kt#L129) · [Page-one upsert](../../composeApp/src/commonMain/kotlin/com/udnahc/immichgallery/data/repository/AlbumRepository.kt#L181) · [Full-sync upsert](../../composeApp/src/commonMain/kotlin/com/udnahc/immichgallery/data/repository/AlbumRepository.kt#L318)

**Correction.** At commit time, discard responses for an owner removed since that request began. Preserve the supported first open of an uncached album, and apply the same rule to page and full refresh.

#### 5. One edited photo with missing EXIF can keep an entire month out of Timeline

**Confirmed · Sync availability.** An album can legitimately cache an edited photo with top-level dimensions and `editsResolved=false`. When Timeline later sees that ID, it requires a fresh, exact edit aspect. Without usable EXIF, the resolver returns no result and the repository aborts the entire bucket. A JVM check loaded that photo through Albums, then fetched a previously uncached Timeline month containing it and an unrelated photo. Both the initial request and retry left the month empty. The documented all-or-nothing rule also applies when the cache has never held exact dimensions for that photo. [Detail fallback](../../composeApp/src/commonMain/kotlin/com/udnahc/immichgallery/data/repository/DetailAssetPreparation.kt#L88) · [EXIF prerequisite](../../composeApp/src/commonMain/kotlin/com/udnahc/immichgallery/data/repository/AssetEditsEnricher.kt#L42) · [Bucket failure](../../composeApp/src/commonMain/kotlin/com/udnahc/immichgallery/data/repository/TimelineRepository.kt#L334) · [Current sync rule](../ai/timeline-sync.md#bucket-asset-sync)

**Correction.** Permit a valid provisional aspect for a previously unresolved photo, retain its unresolved state for a later retry, and commit the other valid members. Preserve any previously known exact edit geometry when refreshing it fails.

#### 6. A missing response field is accepted as an empty album or person

**Confirmed · Cache integrity.** Immich requires an `items` array in metadata-search results. The client supplies an empty default when the field is missing. A JVM check seeded an album, returned HTTP 200 with `{"assets":{"nextPage":null}}`, and observed a successful refresh that deleted both the membership and the now-unreferenced local photo row. Person detail uses the same decoder and replacement pattern. A legitimately empty result should clear membership, while a malformed response should preserve it. Server originals are unaffected. [Response default](../../composeApp/src/commonMain/kotlin/com/udnahc/immichgallery/data/model/SearchResponse.kt#L15) · [Album replacement](../../composeApp/src/commonMain/kotlin/com/udnahc/immichgallery/data/repository/AlbumRepository.kt#L227) · [Person replacement](../../composeApp/src/commonMain/kotlin/com/udnahc/immichgallery/data/repository/PeopleRepository.kt#L244) · [Immich response schema](https://github.com/immich-app/immich/blob/v3.1.0/server/src/dtos/search.dto.ts)

**Correction.** Require the array at the decoding boundary. Cover both a missing field with pre-existing cached data and a valid explicit empty array.

### Minor Issues

#### 7. A Timeline photo can move to another calendar day depending on its source

**Confirmed · Date handling.** Immich's columnar Timeline timestamps are UTC and may arrive without an offset. The app stores the string unchanged. Day grouping parses an offset-bearing instant in the device time zone, but falls back to the first ten characters for an offsetless value. With the JVM set to Chicago, the production mapper and grouping code placed `2026-06-02T01:00:00` on June 2 and the same instant with `Z` on June 1. Date navigation uses this same grouping. [Wire mapping](../../composeApp/src/commonMain/kotlin/com/udnahc/immichgallery/data/model/AssetResponse.kt#L108) · [Day grouping](../../composeApp/src/commonMain/kotlin/com/udnahc/immichgallery/domain/model/TimelineMosaicCache.kt#L499) · [Date navigation](../../composeApp/src/commonMain/kotlin/com/udnahc/immichgallery/domain/model/TimelineDateNavigation.kt#L25) · [Immich UTC column contract](https://github.com/immich-app/immich/blob/v3.1.0/server/src/dtos/time-bucket.dto.ts) · [Immich timestamp projection](https://github.com/immich-app/immich/blob/v3.1.0/server/src/repositories/asset.repository.ts)

**Correction.** Normalize this known-UTC field on ingestion and refresh or normalize affected cached rows. Preserve true local dates used by other metadata fields.

#### 8. Paging forward in an ascending album moves backward through its grouped grid

**Confirmed · Viewer navigation.** The default Month grid sorts entries newest first. The viewer pages through the original server order. With an ascending album containing A, B, C, a host check produced grid order C, B, A. Opening B and paging forward selects C, while the next visible grid tile is A. The same sort is used for Day grouping. [Album order](../../composeApp/src/commonMain/kotlin/com/udnahc/immichgallery/data/repository/AlbumRepository.kt#L150) · [Grouping order](../../composeApp/src/commonMain/kotlin/com/udnahc/immichgallery/domain/model/AssetGrouping.kt#L44) · [Viewer input](../../composeApp/src/commonMain/kotlin/com/udnahc/immichgallery/ui/screen/album/AlbumDetailScreen.kt#L130)

**Correction.** Respect the configured album order across grouped standard rows and the viewer, including the order of the date groups. Verify both directions with an ascending album.

#### 9. A failed logout can leave Albums and People stuck refreshing

**Confirmed · [EFFECT_LIFECYCLE].** Logout cancels in-flight repository operations before clearing server state. The collection ViewModels clear their busy flags only in success/failure callbacks, which cancellation bypasses. A JVM check started a cached Album refresh, triggered a failure inside logout cleanup, and observed zero active syncs while the retained Album ViewModel still reported `isSyncing=true`. People has the same control flow. Main keeps the session after failed logout and renders a disabled refresh button for a busy tab. [Session cancellation](../../composeApp/src/commonMain/kotlin/com/udnahc/immichgallery/data/repository/SessionStateRepository.kt#L127) · [Albums flags](../../composeApp/src/commonMain/kotlin/com/udnahc/immichgallery/ui/screen/album/AlbumListViewModel.kt#L68) · [People flags](../../composeApp/src/commonMain/kotlin/com/udnahc/immichgallery/ui/screen/people/PeopleViewModel.kt#L90) · [Logout failure](../../composeApp/src/commonMain/kotlin/com/udnahc/immichgallery/ui/navigation/MainScreenViewModel.kt#L107) · [Disabled refresh](../../composeApp/src/commonMain/kotlin/com/udnahc/immichgallery/ui/navigation/MainScreen.kt#L535)

**Correction.** Clear the operation's busy flags during cancellation cleanup so a retained screen can refresh again. Keep cancellation out of the network-error banner.

#### 10. A visible desktop library loses its thumbnails when another window takes focus

**Confirmed by source · [EFFECT_LIFECYCLE] [IMAGE_PIPELINE].** The JVM library marks the whole app inactive on every window focus loss, including focus moving to a detached slideshow. The grid then removes its thumbnail composable and draws a solid placeholder, including for already displayed images. A side-by-side library therefore stops displaying those photos while the other window has focus. This is a rendering and lifecycle finding. Live desktop drawing and timing were outside the audit. [Library focus listener](../../composeApp/src/jvmMain/kotlin/com/udnahc/immichgallery/main.kt#L55) · [Foreground propagation](../../composeApp/src/commonMain/kotlin/com/udnahc/immichgallery/App.kt#L55) · [Grid placeholder](../../composeApp/src/commonMain/kotlin/com/udnahc/immichgallery/ui/component/ThumbnailCell.kt#L112) · [Image draw condition](../../composeApp/src/commonMain/kotlin/com/udnahc/immichgallery/ui/component/AdaptiveThumbnail.kt#L421)

**Correction.** Let a visible desktop library keep drawing already-authorized thumbnails. Gate new requests and playback on the appropriate lifecycle state, and continue clearing displayed media promptly on session replacement.

### Suggestions

#### 11. Desktop resolves a different Skiko version from the one requested by two image libraries

**Risk · Dependency compatibility.** Compose's JVM main and test compatibility checks both warn that Coil 3.5.0 and ZoomImage 1.6.0 request Skiko 0.144.6 while Gradle resolves 0.150.1. Host compilation and tests pass. Native rendering impact remains unmeasured. [Dependency catalog](../../gradle/libs.versions.toml#L13)

**Follow-up.** Check which Coil, ZoomImage, and Compose releases agree on the desktop rendering dependency before changing versions. Verify image loading and zoom in the packaged desktop app when runtime testing is in scope.

## Verification

| Check | Result |
| --- | --- |
| Configured host build | Android, JVM, iOS arm64 and iOS simulator arm64 Kotlin compilation and Android debug assembly passed. Some tasks were up-to-date or restored from the Gradle build cache. |
| Existing tests | JVM **1,049** and Android host **877**. Both test tasks reran, with zero failures, errors, or skips. |
| Additional focused JVM checks | **7** passed in a disposable copy using production code and existing test helpers. They asserted the reported behavior for findings 1, 4, 5, 6, 7, 8, and 9. Room and Ktor were exercised for the repository cases. |
| Clean checkout | Missing `local.properties` failed Gradle validation with defaults enabled and disabled. An empty file passed the generator control. |
| Android lint | Configured lint and a second run with dependency checking enabled both completed with **0 errors and 2 warnings**, `UnusedAttribute` and `DataExtractionRules` in the app manifest. Backup is explicitly disabled there. |
| iOS framework build script | **20** host-side shell fixture checks passed. They exercise wrapper decisions using a mock Gradle invocation. |
| Runtime boundary | Source and host checks cover the evidence above. Physical devices, launched simulators, a packaged desktop session, live Immich traffic, and performance profiling were outside this audit. |

## Checklist

[Project review checklist](../../.agents/skills/trip-review/checklist.md)

- [ ] 1. Functional Requirements — open visibility, sync, ordering, and clean-build defects.
- [x] 2. Code Quality — the inspected paths use typed models and named domain operations.
- [x] 3. Architectural Compliance — the inspected screens use ViewModels and domain operations, with row packing and Mosaic projection outside composables.
- [ ] 4. KMP Layers And Lifecycle — failed logout leaves collection work marked active.
- [ ] 5. Immich API, Room, And Cache — terminal People pages, archive visibility, stale owner writes, edit resolution, response validation, and UTC normalization need correction.
- [ ] 6. Compose UI And Photo Grids — grouped album order and desktop thumbnail visibility disagree with the corresponding user interactions.
- [ ] 7. Platform Integration — clean builds require an ignored file, and the visible desktop library loses images on focus change. Device and packaged runtime checks remain unverified.
- [ ] 8. Error Handling — valid People results report a connection error and incomplete search results can be committed.
- [ ] 9. Security — archive visibility can surprise users during ordinary viewing or presentation. Authenticated request logging was disabled in the reviewed client.
- [ ] 10. Performance — the image subtree is discarded on desktop focus changes. Rendering cost and the Skiko warning's runtime impact remain unmeasured.

## Verdict

**NEEDS REVISION.** The review identified **0 critical, 6 major, 4 minor, and 1 dependency observation**. The evidence totals are **10 confirmed, 1 risk, and 0 measurement-only findings**. By primary area, four concern API semantics or dates (1, 2, 6, 7), two concern cache or sync (4, 5), one concerns build setup (3), three concern UI behavior or lifecycle (8–10), and one concerns dependencies (11).

Areas that met the reviewed rules include session-scoped commit fencing, domain-owned grid layout, and masked media URL string representations. The first corrections to prioritize are the archive filter, acceptance of valid terminal People pages, and the clean-checkout build.
