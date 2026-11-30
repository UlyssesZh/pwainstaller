# PWA Installer

Native Kotlin Android app (`io.github.ulysseszh.pwainstaller`) that builds, signs, exports, and installs independent APKs backed by the system WebView. The installer and generated apps require Android 7.0 (API 24), target API 37, and use Java 11 bytecode.

## Build and validation

Use JDK 21, Android SDK platform 37, and build tools 37.0.0. The project uses AGP 9.5.3 with built-in Kotlin and the Gradle 9.9.3 wrapper. Dependency versions are in `gradle/libs.versions.toml`. Set `ANDROID_HOME` or `sdk.dir` in untracked `local.properties`.

```sh
./gradlew :app:assembleDebug
./gradlew :core:test :app:testDebugUnitTest :app:lintDebug :browser:lintDebug
./gradlew :app:connectedDebugAndroidTest
```

- The debug APK is `app/build/outputs/apk/debug/app-debug.apk`. Building the installer automatically builds and embeds both unsigned runtime templates.
- Run device tests on API 24 as the minimum supported version. Set `ANDROID_SERIAL` when multiple devices are connected. Tests serve a local fixture website and temporarily install/remove `io.github.ulysseszh.pwainstaller.integration*` packages.
- Freeform tests require `android.software.freeform_window_management`; feature-dependent tests should skip with a specific reason when unavailable. Physical display reconnection still needs device verification; see `docs/external-display-recovery.md`.
- Release builds use `:app:assembleRelease`. Keep the installer signing certificate stable: generated apps pin it for profile access. CI signing secrets are `SIGNING_KEY_BASE64`, `ALIAS`, `KEY_STORE_PASSWORD`, and `KEY_PASSWORD`; these are separate from the on-device key used to sign generated apps.
- Reinstall generated apps to test runtime changes. Updating only the installer does not update their embedded code.
- `.github/workflows/tests.yml` runs JVM tests/lint before the API 24/37.2 device matrix. Gradle state and build outputs are cached; clean AVD snapshots are saved before tests and keyed by emulator/image revisions and configuration. Compilation uses platform `37.0`; API 37.2 device tests use the `google_apis_ps16k` image.
- API 24 clipboard tests skip cross-app image reads only when the framework logs its refusal to delegate a clipboard URI grant. Keep providers private; same-app image actions remain covered. Seed synthetic insets from real window insets so pre-30 fixtures are not marked consumed; separate synthetic IME types require API 30.

## Source style

- Use tabs in Kotlin (including Gradle scripts), original JavaScript, and `.github/scripts`. Follow `.editorconfig` and `.prettierrc.json`.
- Put a blank line between function definitions. Control-flow bodies require braces and multiple lines. Put each statement on its own line.
- Preserve vendored JavaScript formatting, including AdGuard ExtendedCSS, Scriptlets, and core-js.
- Prefer current Android APIs and AndroidX helpers. Keep compatibility code only for API 24 and newer; isolate unavoidable deprecated calls in small, documented functions.
- Do not bypass dependency minimum SDK declarations with manifest overrides.
- Keep README.md concise. Put development guidance here and detailed investigations or measurements under `docs/`; avoid accumulating UI walkthroughs and change histories.

## Modules

- `app`: activities, private SQLite metadata, authenticated fetching, APK generation, signing keys, file transfers, and persistent installation/migration jobs.
- `browser`: shared WebView navigation, permissions, downloads, fullscreen, clipboard, and profile behavior used by the temporary browser and generated apps.
- `runtime`: small R8-optimized APK template, WebView launcher, and certificate-pinned profile provider.
- `runtime-ui`: alternative template sharing runtime sources/resources and adding the Material toolbar for `display: browser`. Keep those UI dependencies out of the minimal template.
- `core`: package identity, binary Android manifest/resource handling, URL scopes, colors, and validated profile archives.

## Implementation constraints

### APK generation

- Generated APKs retain version `1.0.0` / code `1`. Default package names are `io.github.ulysseszh.pwainstaller.p_<hex>`, using the full lowercase SHA-1 of the resolved manifest ID; retain existing saved package names.
- Rebuild manifest string pools with stable indices. Resolve icon resource paths from the compiled resource table, including sparse, compact, and 16-bit-offset entries. Keep resource optimization enabled and use public Gradle variant APIs.
- Preserve `runtime/src/main/res/raw/pwa_runtime_keep.xml`: APK generation selects `web_maskable_foreground` after resource shrinking, so static references alone cannot retain it.
- Compress DEX/XML/text; store and four-byte-align PNGs and the resource table. Include only needed filtering helpers. The minimal generated APK size regression limit is 400 KiB.
- Sign with v2 signatures and verify output with apksig. Preserve imported keystore formats and credentials; changing the configured signing key must not silently replace installed apps.
- Store original icon bytes and purposes. SVGs retain their source and `sizes: "any"`; raster previews are not intrinsic SVG dimensions. Multiple resolutions work together rather than being exclusive choices.

### Background work and persistence

- Keep fetching, rule processing, signing, metadata parsing, and profile transfers off the UI thread. Library rows use cached summaries/thumbnails; pending-job headers must not repeatedly parse full metadata.
- Editor Save uses cached metadata/icons/rules and performs no web fetches. Explicit fetch actions replace downloaded data. Return to the list promptly and run saving/preparation/building through the persistent job pipeline.
- Build concurrency is configurable (1–16). APK builds may run concurrently; installation confirmations and migrations must remain ordered. Retain interrupted work across process restarts.
- Each operation has one notification through building and installation. Remove completed status and the foreground placeholder when idle. Keep progress monotonic, logs available live, and notification updates bounded fairly across builders.
- Archive temporary browsing data before another session can clear it. A new draft starts clean; reopening that draft continues its session. Profile replacement requires confirmation and retains recovery data until successful import.

### Data and security

- Manifest IDs resolve against the start URL origin and exclude fragments. Keep start URL, manifest scope, ID, and handler actions within their required origin/scope constraints. Resolve relative resources against the manifest URL.
- Confine custom headers to the base origin, select cookies per destination, reject HTTPS downgrades, and bound redirects, timeouts, and payload sizes. Leave TLS validation and WebAuthn origin checks to the platform.
- Runtime profile providers authenticate Binder UID, installer package, and pinned installer certificate. Stop the separate browser process and obtain its profile lock before transferring data.
- Validate archives before replacement: reject traversal, duplicates, unexpected roots, and size overruns; stage changes and roll back failures. Never remove the old app until backup/install/profile migration succeeds or the user explicitly approves data loss.
- Metadata excludes keystore credentials and browsing profiles, but can include sensitive fetch headers. Full backups include signing secrets and sessions; re-encrypt imported signing settings with the receiving device's Android Keystore.
- Do not expose reflection-based JavaScript interfaces. The clipboard WebMessage adapter is write-only, origin checked, main-frame/resume restricted, bounded, and requires confirmation; cancel pending requests on navigation/backgrounding.

### WebView behavior

- Preserve documents, forms, and scroll positions through resizing, theme changes, and display reconnection. Reattach only for relevant display geometry changes; unnecessary repairs can flicker video surfaces. Provider-reflection repairs must fail safely.
- Handle system bars/cutouts/keyboard natively and forward zeroed insets to WebView to avoid double-reserved space. Fullscreen content uses an overlay while preserving the underlying document geometry.
- `display` / supported `display_override` control both native UI and CSS display-mode reporting. Only `browser` includes the toolbar; `fullscreen` hides system bars. Other modes show bars until an element enters fullscreen.
- Page theme metadata overrides saved theme colors. Dark overrides provide fallbacks. Sample only full-width page backgrounds for system bars; keep foreground controls readable.
- Check out-of-scope HTTP redirects with the app user agent and cookies, then hand the final destination to Android's URL associations. Do not interpret HTTP 200 HTML as a redirect or route the intent back to the calling app.
- Gate WebView capabilities with feature checks independently of Android version. Keep applicable fallbacks for providers available on API 24. Passkeys remain with the credential provider and are excluded from profile backups.
- Share targets must honor GET/POST and enctype. Map a bare URL to the URL field and other text to the text field without duplication. Shared files require read grants and bounded staging.

### Filters and user files

- Global filter updates never modify saved per-app snapshots. Refreshing an app's defaults selects from the global cache without downloading lists or compiling matchers.
- Compile rules with percentage progress; cache by complete rule content and compiler version. Preserve rule order when compiling in parallel. Measurements are in `docs/rule-selection-benchmarks.md` and `docs/build-benchmarks.md`.
- Selected scripts/styles are copied into app metadata. Later library edits must not mutate installed apps. Run original scripts once per main document with isolated function scopes/error handling; do not add userscript-manager APIs implicitly.
- Keep icons, filter rules, and user files in bounded/chunked storage so large records fit SQLite cursor windows. Preserve atomic metadata imports and backup rollback.

## Third-party code

Original code is MIT. AdGuard ExtendedCSS and Scriptlets are GPL-3.0, core-js is MIT, and the Public Suffix List is MPL-2.0; preserve notices and component licenses. See `third_party/adguard/README.md` for reproducible vendored builds. Notifications/Push remain unimplemented; see `docs/notification-support-proposal.md` before changing that boundary.
