# Five-round consensus on the ImmichGallery 1.2.0 audit

**Decision · Needs revision.** On 2026-12-10 the audit author and Claude Opus 5.5 agreed on all eleven findings after five review rounds. The final count is **five major implementation defects, one major problem with the existing sync requirement, three minor implementation defects, one desktop product decision, and one dependency risk**. The discussion used the original finding numbers and source revision `53c6719`. [Original audit and host evidence](CR_w19_v1.2.0.md)

**Repair order.** Start with **#1 archived Timeline membership**, then **#7 incorrect date navigation**, then **#4 removed albums returning to the cache**. **#3 clean builds** can proceed independently. Move **#2 People pagination** up for affected deployments. Address **#5 edited-photo sync** before the minor items.

## Agreed dispositions

| ID | Final rating | What the evidence establishes |
| --- | --- | --- |
| 1 | Major | An archived photo entered the signed-in user's Timeline cache in a host check. The slideshow reads those same rows. Its exposure was traced in source. Both Immich 3.1.0 and 3.4.2 include archived photos by default for this own-account request. [3.4.2 bucket queries](https://github.com/immich-app/immich/blob/v3.4.2/server/src/repositories/asset.repository.ts) · [Visibility default](https://github.com/immich-app/immich/blob/v3.4.2/server/src/utils/database.ts) |
| 2 | Major on affected servers | The client rejects a valid explicit last page when its item count falls short of the reported total. The mismatch is present in the server source at 3.1.0 and 3.2.0. At 3.3.0 and 3.4.2 the list and count share the minimum-face filter. The installed server version is unknown. [3.1.0](https://github.com/immich-app/immich/blob/v3.1.0/server/src/repositories/person.repository.ts) · [3.2.0](https://github.com/immich-app/immich/blob/v3.2.0/server/src/repositories/person.repository.ts) · [3.3.0](https://github.com/immich-app/immich/blob/v3.3.0/server/src/repositories/person.repository.ts) · [3.4.2](https://github.com/immich-app/immich/blob/v3.4.2/server/src/repositories/person.repository.ts) |
| 3 | Major | The shared source-generation task fails in a clean checkout without the ignored `local.properties`, even with local defaults disabled. An empty file works around it. Clean builds must also work when that file is absent. |
| 4 | Major | A late album-detail response restored an album and its photo references after a newer list refresh removed it. Rejecting stale responses must still allow the first open of an uncached album and an authoritative later re-add. |
| 5 | Major sync requirement | The repository follows the documented all-or-nothing rule. A host check showed its cost when one previously unresolved edited photo with missing EXIF prevented the entire month from loading on repeated attempts. [Current rule](../ai/timeline-sync.md#bucket-asset-sync) |
| 6 | Minor | A malformed success response missing the required `items` field can clear local cache. Albums was reproduced against Room. Person detail shares the decoder and analogous write path. A valid explicit empty array must still clear membership. |
| 7 | Major | The same UTC instant can produce a different day and a different target photo depending on its wire spelling. The two-photo host check below demonstrated the navigation consequence. [Date-target implementation](../../composeApp/src/commonMain/kotlin/com/udnahc/immichgallery/domain/model/TimelineDateNavigation.kt#L25) |
| 8 | Minor | Tapping a photo opens the correct ID. In an ascending album, the grouped grid and the pager disagree about which photo comes next. Agree on one traversal order for both. Either grid order or server order can satisfy that condition. |
| 9 | Minor | After a failed logout, the Albums ViewModel still reported a refresh in progress with zero active jobs. The matching People path was traced. The duration until recovery was not measured. |
| 10 | Desktop product decision | The focus listener and Compose draw condition establish that a visible, unfocused library replaces photos with placeholders. The intended desktop focus/privacy behavior needs a product decision before treating this as a defect. |
| 11 | Dependency risk | The Skiko dependency mismatch is confirmed. Its effect on packaged image loading and zoom remains unverified. A packaged rendering check would determine whether remediation is needed. |

## What would make the fixes correct

- **Archive and offline use.** Old Timeline memberships carry no visibility information. Withhold unverified legacy Timeline buckets with an explicit offline or verification-pending state. Use verified membership consistently for counts, grids, and slideshows, and preserve assets owned by Albums or other collections. A verified offline bucket reflects the server as of its last successful check. [Warm-cache policy](../../composeApp/src/commonMain/kotlin/com/udnahc/immichgallery/ui/screen/timeline/TimelineViewModel.kt#L237) · [Cached asset fields](../../composeApp/src/commonMain/kotlin/com/udnahc/immichgallery/data/local/entity/AssetEntity.kt#L7)
- **Edited photos.** Permit provisional geometry for a previously unresolved edit only after a successful matching asset response lacks usable EXIF. Keep it eligible for a later retry and preserve any exact cached geometry. A failed request or mismatched identity must still fail safely. The current resolver can return the same empty outcome for missing dimensions and a failed edit request. [Resolver](../../composeApp/src/commonMain/kotlin/com/udnahc/immichgallery/data/repository/AssetEditsEnricher.kt#L42)
- **Dates.** Normalize the known-UTC Timeline field before grouping, sorting, or choosing a target. Preserve server-owned month memberships and true local dates. Rebuild derived day data from a known source where possible. Ambiguous legacy timestamps can require an online refresh and may remain mislabeled offline until it succeeds.
- **People pagination.** Honor a valid explicit terminal page on affected servers. Preserve the previous list when an incomplete or ambiguous continuation cannot establish full membership.

## Five rounds and verification

| Round | What changed |
| --- | --- |
| 1 | Opus challenged the initial ratings for clean builds, malformed responses, and date handling, and asked whether the Album viewer opened the wrong photo. |
| 2 | The project build rubric and the four server tags established the scope of #3 and #2. The ID lookup narrowed #8 to navigation after opening. The reviewers agreed to lower #6. |
| 3 | The reviewers agreed to withhold unverified legacy Timeline memberships while keeping other collections usable offline. They narrowed the proposed edit-rule exception and agreed that desktop focus handling needed a product decision. |
| 4 | A direct check of the compiled JVM date-target function established that the wrong photo can be selected. Both reviewers supported raising #7, distinguished #5 from an implementation error, and agreed on repair order. |
| 5 | Opus explicitly confirmed all eleven dispositions, their counts, and the priority order with no dissent. |

**New host evidence.** In `America/Chicago`, two photos in the same June server bucket were taken at 23:59 on June 1 and 00:01 on June 2. With Immich's offsetless UTC strings, the production date-target function selected the **after-midnight** photo for June 1. With the same instants marked `Z`, it selected the **before-midnight** photo. A second pair reproduced the wrong-ID result for a June 2 target. These checks exercised the domain function directly. A screen-level date selection, packaged desktop rendering, and the owner's live server remain unverified.

**Discussion verification.** Five distinct replies came from one Claude Code session. All five native request records specified `claude-opus-5-5` and `output_config.effort = medium`. An earlier setup attempt produced only tool-call markup and was excluded. The full build and host-suite results remain those recorded in the original audit.
