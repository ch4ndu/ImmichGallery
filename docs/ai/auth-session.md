# Authentication, Startup, And Session Architecture

Load this when changing login, saved-session startup, local-network access,
server-status monitoring, logout, or server-scoped cleanup.

## Crop access

Check `/api/api-keys/me` for `all` or the individual
`asset.read`, `asset.view`, `asset.edit.get` and `asset.edit.create` grants.
Use the authenticated user ID to check ownership. Missing access or a failed
capability check disables cropping without changing login. Cache completed grants
and denials per session. Retry a transient failure on a new online signal while
the same session is admitted. A pending recheck cannot authorize a save. Require
`asset.edit.delete` or `all` to remove the last edit. Never publish a save
or preview reload into a different session.

## Ownership And Navigation

- Gate every restored gallery destination before composing its content. A denied
  startup returns to Login until login succeeds. Initialize **Show in Timeline**
  from current admission even when the original destination was Login. Invalidate
  callbacks when that admission ends.
- If logout interrupts a Timeline reload and rolls back, resume verification
  and pending reads only after the same owner is readmitted. A replacement
  account cannot resume work from the previous session.

- `AppNavigation` renders a blocking startup indicator until
  `AppStartupViewModel` resolves `Loading`, `Login`, or `Main`.
- A saved session exists when both the server URL and API key are non-blank in
  `ServerConfigRepository`.
- `LoginViewModel` owns editable credentials, validation state, Android
  local-network recovery, and the one-shot login-success state.
- `MainScreenViewModel` owns server-status monitoring, shared Timeline display
  preferences, logout state, and retained logout completion until navigation
  removes its Main back-stack owner.
- `SessionStateRepository` owns the application-wide session generation,
  long-lived owner epoch, operation admission, commit validation, and exclusive
  mutation boundary.
- Thumbnail sizes are read when the current or restored gallery route has an authenticated session. An active logout suspends admission, and a restored Login route clears it. Sizes are retained across gallery destinations. Logout suspends thumbnail loads. When logout fails for the same owner, readmission reuses a completed lookup or restarts an interrupted lookup against the active loader.
- `CoilImageCacheController` owns the installed singleton image loader and
  rotates it when server-scoped state is cleared.
- ViewModels call auth UseCases and Actions. They do not access repositories or
  platform permission APIs directly.

```text
AppNavigation
  -> AppStartupViewModel
      -> GetLoginStatusUseCase + GetServerUrlUseCase
      -> EnsureLocalNetworkAccessAction
  -> LoginScreen / MainScreen
```

## Login Flow

1. `LoginViewModel` starts with saved credentials when present, otherwise with
   optional generated local developer defaults.
   Login submission atomically claims its ViewModel-local loading state and
   captures the URL/key pair before dispatch. Both fields and their ViewModel
   setters reject edits until the operation finishes; repeated activation does
   not start another request. Failure/cancellation unlocks editing, while a
   successful submission stays locked until navigation removes Login.
2. Empty server URL or API key is rejected locally.
3. The server URL is normalized by trimming trailing `/` characters.
4. Android resolves any required local-network access before contacting a local
   endpoint. iOS and JVM use the no-op controller.
5. `ValidateServerUseCase` reaches `AuthRepository`, which validates the server
   ping and API key through `ImmichApiService.validateConnection(...)`.
6. Validation calls anonymous `/api/server/ping`, then attaches only the entered
   candidate key to `/api/albums` on that same candidate origin.
7. Only a successful validation runs `ReplaceServerSessionAction` and navigates
   to Main. An exact normalized URL-and-key match is a no-clear fast path. Any
   change to either value is a session replacement and clears the previous
   server-scoped state before saving the new pair. A failed validation leaves
   the entered values available for retry.

Normal API requests capture the configured URL and API key as one session
snapshot and attach `x-api-key` explicitly. The shared Ktor client and every
authenticated image client refuse automatic redirects, so a server response
cannot forward the custom credential header to another authority. Image clients also attach the key only when the final request URL exactly matches the configured scheme, host, and port; `isExactConfiguredOrigin` fails closed on blank, scheme-less, or host-less configured server URLs.

JVM Desktop explicitly uses HTTP/1.1 in its Java Ktor engine. Java's default
HTTP/2 negotiation can cause self-hosted HTTP endpoints to close the connection
on an h2c upgrade before anonymous ping or API-key validation completes. This
also applies to the shared client used for desktop image fetching; TLS
certificate validation and the no-redirect policy remain enabled.

On macOS, the OS controls Local Network access when the packaged app connects.
Keep `NSLocalNetworkUsageDescription` and an app-specific launcher UUID in the
macOS package. A shared launcher UUID can misattribute another app's network
policy even with distinct bundle IDs (Apple [TN3179](https://developer.apple.com/documentation/technotes/tn3179-understanding-local-network-privacy)).
An anonymous ping from Terminal checks server reachability independently of
the app's permission.

The normalized server URL and key are stored by `multiplatform-settings`; they
are configuration, not Room rows. Android declares `android:allowBackup="false"`
and `android:dataExtractionRules="@xml/data_extraction_rules"` excluding
`sharedpref`, `database`, and `file` under both `<cloud-backup>` and
`<device-transfer>` so Android 12+ Device-to-Device transfers cannot copy
credentials or cache files. JVM Desktop uses the app-specific Java
Preferences node `com/udnahc/immichgallery`. A one-time migration copies known
legacy root-node keys, durably flushes the destination, and only then removes
those known legacy keys; logout never clears unrelated root preferences.

## Saved-Session Startup

- Without complete saved credentials, startup goes directly to Login.
- With saved credentials, startup resolves local-network access before Main is
  composed. This avoids briefly rendering authenticated screens and redirecting
  afterward.
- If saved local access is denied or the Android permission launcher is not
  available, startup returns to Login with the saved credentials still editable
  and shows the local-network guidance.
- Public endpoints, iOS, JVM, and Android versions below API 37 do not require
  the Android local-network permission gate.

## Android Local-Network Gate

- Android API 37+ requests `ACCESS_LOCAL_NETWORK` only for endpoints classified
  as local.
- Loopback, RFC1918/private, link-local, CGNAT, local IPv6, single-label hosts,
  and `.local` hosts classify locally without DNS.
- Other hostnames may be resolved on IO for up to 1.5 seconds using bounded
  concurrency and prompt cancellation decoupling (`DnsResolver` with
  `CancellationSignal` on Android API 29+, `BoundedEndpointHostResolver` on
  `Dispatchers.IO` elsewhere). A resolution timeout or failure is `Unknown`,
  which follows ordinary connection handling instead of prompting.
- `AndroidLocalNetworkAccessController` binds its Activity Result launcher to
  each `MainActivity`; it is reached through `EnsureLocalNetworkAccessAction`.
- A denied login exposes the app-settings recovery action. The permission result
  never clears the credentials the user typed.
- iOS declares `NSLocalNetworkUsageDescription` and
  `NSAllowsLocalNetworking`; it does not enable arbitrary remote HTTP.

## Server Status And Lifecycle

- `MainScreen` starts monitoring only while the app lifecycle is active and the
  Main composition exists. Disposal, backgrounding and focus loss pause it.
- `ServerStatusRepository` performs `/api/server/ping` every 30 seconds on IO.
- `pauseMonitoring()` detaches the job and keeps the last result. Resuming
  starts one immediate ping. Ignore late results from detached jobs.
  `stopMonitoring()` also clears reachability on session reset.
- The top-bar indicator reflects only this reachability ping. Individual data
  requests still own their own error and retry states.

## Logout And Cleanup

`ClearServerConfigAction` and changed-identity login use the same exclusive
session mutation boundary. The boundary is intentionally cache-first and
configuration-last:

1. Close operation admission, advance the session generation, cancel and join
   registered work from the previous generation, and reject any queued work
   stamped by that generation and owner epoch. Joining old jobs is
   non-cancellable: cancellation of the logout/replacement caller cannot reopen
   admission while an old writer still runs. After the join, caller
   cancellation is checked before any cache or configuration mutation begins.
2. Shut down the installed Coil loader and its disk cache, delete the closed
   app-owned image-cache directory, and prepare—but do not install—a fresh
   loader. The process-global Coil slot remains pointed at the shut-down loader
   while Timeline, Album, People, shared asset/sync metadata, Detail Mosaic,
   Timeline Mosaic, and API/runtime server-scoped state are cleared. If deletion
   or initial replacement creation fails after confirmed shutdown, do not enter
   the state/configuration mutation block; make one recovery creation/install
   attempt for the unchanged identity and then return the original failure.
   If shutdown cannot confirm closure, do not open a competing disk cache. If
   recovery also fails, preserve its cause with the original failure and remain
   fail-closed; a usable replacement cannot be guaranteed under persistent
   resource failure, so a later cleanup retry or application restart is needed.
3. Clear `ServerConfigRepository`, including credentials and server-scoped view preferences,
   or save the validated replacement URL/key, then install the prepared fresh
   loader. Both `clear()` and `replaceSession()` snapshot non-slideshow settings
   and live state and return a rollback closure (preserving any preferences saved
   after mutation) so mid-removal or post-mutation failures restore the previous
   session cleanly; if installing the prepared loader fails, `CoilImageCacheController`
   shuts down that prepared loader and propagates the failure while rollback
   restores the previous configuration.
4. For successful logout, retain completion in `MainScreenState` and navigate to
   Login. Completion survives absent collectors and is terminal for that Main
   owner; navigation removes the owner rather than clearing the completion flag.
   Root-detail/collection navigation callbacks reject activation while logout
   is active or completed, using the latest ViewModel state rather than a
   potentially stale composition snapshot.

Detached slideshow launch capabilities retain their source owner's epoch before
options/deferred callbacks are created. Confirmation combines that retained epoch
with the current generation; `runForStamp` must admit it before registry insertion
or source/media work. An old callback cannot acquire a replacement account's
identity. Viewer disposal invalidates its deferred launch callbacks.
`SlideshowWindowViewModel` keeps the admitted registration alive through playback;
loading, retry, buckets and metadata are structured descendants preserving its
stamp. Mutation-start cancellation makes the window terminal and closes playback;
cleanup must never wait cyclically for Compose disposal while mutation joins work.

Only the explicit slideshow-configuration setting keys survive configuration
cleanup. These device-wide preferences contain no server, asset, or playback
identity. Viewer history, position, captions, and requests are never persisted
with them and must not survive the owning session.

Cache-producing logical work registers at its real start and carries one
immutable stamp, made from the current generation and its long-lived screen or
coordinator owner epoch, across every deferred child. Each cache commit
validates both values. A descendant must never recapture either value after a
suspension. Timeline/detail owners retain their owner epoch for their lifetime;
Timeline queue, repair, and Android manual-service commands carry the originating
stamp explicitly.

Every mutation advances the generation. The published generation changes only
when admission reopens, so synchronous callbacks during cleanup keep an old
stamp and are rejected. A successful mutation also advances the owner epoch,
which rejects callbacks from an old still-mounted screen during the brief gap
before navigation disposes it. A failed mutation keeps the owner epoch, allowing
that still-mounted screen to retry with the new generation. Admission rejection
and stale-operation rejection are cancellation control flow, not user-visible
sync failures. Together these rules prevent an old response, delayed Mosaic
computation, queued foreground-service command, or post-cleanup callback from
repopulating cache.

If any cache clear fails, the action does not clear the active configuration.
Main stays visible and shows a retryable logout message, preventing cached data
from being exposed under a different server identity. Albums and People release
their refresh indicators during cancellation, so a readmitted session can refresh again.

Application logging is disabled on Android, iOS, and JVM for every build. HTTP
logging is also disabled, and retained log call sites use stable operation
labels rather than URLs, identifiers, dates, response bodies, or raw throwable
messages.

## Developer Login Defaults

`composeApp/build.gradle.kts` generates `LocalLoginDefaults` even when the
checkout has no `local.properties`. When enabled, file values take precedence
over Gradle properties and environment variables. Disabling defaults generates
blank values. Local development can supply them with the gitignored
`local.properties` keys:

```properties
immichGallery.loginServerUrl=https://immich.example.com
immichGallery.loginApiKey=your-api-key
```

The same Gradle properties or `IMMICH_GALLERY_LOGIN_SERVER_URL` and
`IMMICH_GALLERY_LOGIN_API_KEY` environment variables are fallback inputs. These
defaults prefill Login only; they do not bypass validation.

Distribution verification rejects generated nonblank API-key defaults before
Android release packaging, release Apple framework linking, Xcode archives,
and desktop packaging, including both `packageUberJarForCurrentOS` and
`packageReleaseUberJarForCurrentOS`. Explicitly setting the Gradle property
`immichGallery.includeLocalLoginDefaults=false` produces blank URL/key defaults
while leaving local input files untouched. Development prefill remains enabled
by default. The packaging check consumes a generated presence-only marker;
failures never print the credential. Xcode archives and Release builds always
check and rebuild/embed the verified framework, even with Debug archive
configuration or the IDE framework-build override, so an earlier credential-
bearing IDE framework cannot be reused after defaults are disabled.

For local Android testing with release optimization, select `devRelease` in
Android Studio. It uses the usual development login defaults and signs with
the local debug key. The regular `release` build checks for an embedded API key.

For local iOS testing with release optimization, select the shared
`iosApp Dev Release` scheme. Run/Profile use `DevRelease`, cloned from Release
with `KOTLIN_FRAMEWORK_BUILD_TYPE=Release`. Non-archive DevRelease builds
explicitly include local defaults and skip the release Apple framework
distribution check; they always rebuild/embed through Gradle even when the IDE
override is set. This exception is scoped to the Xcode configuration and does
not disable Android or desktop distribution checks. The scheme's Archive
action uses regular `Release`; manually archiving `DevRelease` also retains
both the shell and Gradle distribution checks. Use credential-free defaults
for archives as described above.

## Verification Targets

- no saved credentials routes to Login;
- a saved public endpoint routes to Main without a permission request;
- a saved denied local endpoint returns to Login without clearing credentials;
- candidate ping is anonymous and validation sends only the candidate key to
  the exact candidate origin;
- login saves configuration only after validation succeeds, preserves cache
  for an exact normalized URL/key match, and clears old state for any change;
- rapid repeated login activation starts one request and failure/cancellation
  makes a later activation eligible;
- editing during login cannot alter the captured credentials, including before
  the dispatched request starts, and failed submission unlocks a new retry;
- server monitoring starts/stops with Main and lifecycle activity;
- session mutation cancels and joins registered work, refuses old-generation
  commits/deferred work, and admits new-generation work after a failed clear;
- logout rotates and clears Coil plus server-scoped Room/runtime caches before
  configuration and stays on Main if cleanup fails;
- logout success remains observable when the Main collector attaches after
  completion, and repeated logout cannot clear the same completed owner again;
- image-cache deletion/initial creation failure skips configuration mutation
  and restores a usable loader when recovery succeeds; shutdown and persistent
  recovery failure remain fail-closed without opening a competing cache.
