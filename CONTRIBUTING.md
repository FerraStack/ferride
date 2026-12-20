# Contributing to Ferride

Thanks for helping! Ferride is early, so the most useful contributions are focused and small.

## Ground rules

- **Discuss big changes first** in an issue (new crates, new dependencies, UI direction).
- **VS Code parity is a feature.** When adding a UI feature, use VS Code's name, command id, keybinding and setting key if one exists.
- **Rust for the core, Kotlin for Android.** Text, parsing, search, LSP and git logic go in `crates/`; Android APIs, UI and IME in `android/`. Offsets crossing the FFI are UTF-16.
- **Nothing executes inside Ferride.** Processes run in Ferrux via the host interface (`ferride-host`).
- Don't copy code from GPL/LGPL projects (e.g. sora-editor, Xed-Editor). Ideas are fine; code must be Apache-2.0 compatible, with attribution where required.

## Workflow

1. Branch from `main`, keep commits small, use [Conventional Commits](https://www.conventionalcommits.org/) (`feat(buffer): …`, `fix(android): …`, `docs: …`).
2. Before pushing, run the cheap checks locally:
   ```sh
   cargo fmt --check
   cargo clippy --all-targets -- -D warnings
   cargo test -p <crate you touched>
   ```
3. Open a PR using the template. CI runs fmt/clippy/tests, builds the APK, runs unit + Roborazzi screenshot tests and an emulator smoke test, and posts screenshots on the PR. Please check them.
4. Add tests with your change: Rust unit/integration tests for the core, Robolectric tests for Kotlin logic, and a screenshot test for new screens.

## Offline notices

After changing registry dependencies, run `python3 scripts/rust-notices.py` with
Python 3.11 or newer and review the changed notices. The script reads archives
matching Cargo.lock, including build tools, and retrieves any missing originals
from crates.io. If a crate omits its license text, review the license in its
upstream revision and add the pinned source and digest to `EXTRA`.

## Debug builds

Anything not signed with the release key (every `debug` variant, and the release variant under `-Pferride.signReleaseWithDebugKey`) is a separate app: applicationId `dev.ferride.debug`, version suffix `-debug`, launcher label "Ferride (debug)". It installs beside a released Ferride and cannot take its place or block its next update. CI checks that none of its APKs carries `dev.ferride`.

- Start it with the full class name: `adb shell am start -n dev.ferride.debug/dev.ferride.MainActivity`.
- **Ferrux:** the debug Ferride still talks to the package `dev.ferrux` (the default of `ferrux-client`), never to `dev.ferrux.debug`, which has no Linux environment. That Ferrux has to grant `dev.ferrux.permission.API` to your debug key: use your own release-variant build signed with your own keystore and `-Pferrux.api.knownSigners=<your debug certificate SHA-256>`. A released Ferrux grants it only to released FerraStack apps.
- **Ferrux emulator test APK:** CI's cross-app test builds Ferrux with `-Pferrux.emulatorTestApk=true`, which keeps `dev.ferrux` under a debug key. It is for CI emulators only: x86_64 Android devices, including Chromebooks, can install it, and it would then block the update to a released Ferrux. CI uploads it as `ferrux-emulator-test-apk`, kept for one day.

## Code style

- Rust: `rustfmt` (config in `rustfmt.toml`), clippy clean with `-D warnings`, no `unwrap()` on user input paths.
- Kotlin: official Kotlin style; Compose UI reads colors from `LocalWorkbenchColors`, not hard-coded values.
