<div align="center">

<img src="doc/images/logo.svg" width="104" alt="doona">

# doona for Android

English | [繁體中文](README.zh-TW.md)

[Features](#features) / [Development](#development) / [Build](#build) / [Verify geo bundle pins](#verify-geo-bundle-pins) / [Run a bench](#run-a-bench) / [Contributing](#contributing) / [Related projects](#related-projects) / [License](#license)

</div>

doona is an Android VPN client for the [honk](https://github.com/daeuniverse/honk) proxy engine. It runs honk in the app as a native library and requires an arm64 device with Android 12 (API 31) or later.

[Build](#build) and install the APK. If you have node share links, copy them one per line, tap **Paste share links**, review the nodes and tap **Add**. If you have a subscription URL, tap **Add subscription**, enter the URL and tap **Add**. Public HTTP links require confirmation before downloading without encryption. When the subscription is ready, tap **Done**. On **Activity**, tap **Connect** and approve Android's VPN prompt.

<img src="doc/images/overview-en.webp" alt="Activity, Policies and Connections above Statistics, Settings and a node detail page">

## Features

### Activity

- Connect or disconnect, switch **Mode** between **Rule**, **Global** and **Direct**, or tap **Latency** to test nodes. The doona Quick Settings tile also connects and disconnects. The VPN notification has a disconnect action.
- If **Activity** reports that VPN traffic is paused, traffic routed through the VPN stays blocked. Tap **Retry** to reconnect, or **Disconnect** to turn the VPN off.
- Tap **Download** or **Upload** to open **Traffic**. View the live rate and inspect points on the chart over windows from 1 minute to 1 hour. The totals and elapsed time start from when honk began counting traffic.

<img src="android/doona-android/app/src/test/screenshots/app-rv-traffic-en-light.png" width="280" alt="Traffic with download and upload tabs and a live rate chart">

### Policies

- Create and edit groups, choose their members, and test a group's latency. The group policies are **Manual**, **Fastest**, **First available**, **Load balance** and **Score**. **Score** selects a node based on observed reliability and recent connection quality. **Split TCP/UDP** lets a group use different nodes for the two protocols.
- In **Rule** mode, add, edit or reorder **Routing rules**. The first match applies. Add preset rules with **Add service rules**, review the changes a **Template** would make, or enable **Block ads**. In this mode, **Block QUIC** appears only when the rules come from a template.

### Nodes and subscriptions

- Search nodes, filter by subscription, and sort by **Latency**, **Name** or **Region**. Choose **Stability** when the nodes have enough measurements to compare. Open a node to see its latency history and connection details. Shareable nodes have **Copy share link** and **Show QR code** actions.
- In **Add node**, paste share links one per line, scan a QR code, or use **Proxy chain** to put two to four existing nodes in order. You can add the resulting nodes to groups.
- In **Add subscription**, choose a User-Agent preset or enter your own. Leave the field empty to use honk's default.
- Update a subscription with **Update now**, or set its own update interval and User-Agent. Use **Download route** to fetch a subscription directly, by the routing rules, or through a group. This setting does not change how its nodes route traffic.
- In **Settings**, pause scheduled subscription updates without changing individual intervals. **Reminders** can notify you when a subscription is within three days of expiry, has expired, or has used at least 90% of its quota.

<img src="android/doona-android/app/src/test/screenshots/app-rv-addnode-ready-en.png" width="280" alt="Add node with a share link ready to add">

### Connections and statistics

- In **Connections**, search live connections or filter by app. Open a connection to see its **Path** or start a routing rule for its destination. Close connections individually or use **Close all**, which acts only on the current list after any search or app filter. If the kernel handles a connection directly, doona cannot close it.
- In **Statistics**, view data usage for **Today**, **This week** or **This month**. Check subscription quotas, node locations, latency spread and routing split. You can also test all node latencies or update all subscriptions from this page.

<img src="android/doona-android/app/src/test/screenshots/app-rv-connections-en-light.png" width="280" alt="Live connections with an app filter and per-connection traffic totals">

### Configuration and DNS

- In **Configuration**, import a honk configuration, start from a template, or edit source files and review the diff before applying it. Open **History** to restore a revision or export the configuration.
- Open **Effective config** to see what honk is using. **Trace simulation** tests the active routing rules against a domain or IP address without applying the current outbound mode.
- In **Settings** > **DNS**, choose an upstream preset or enter a custom address. Manage **DNS servers** and edit rules for DNS queries and responses.

<img src="android/doona-android/app/src/test/screenshots/app-rv-config-diff-en.png" width="280" alt="Configuration diff before applying a source edit">

### Settings

- In **Per-app**, choose **All apps**, **Only checked** or **All but checked** to control which apps use the VPN. **Always-on VPN** opens Android's VPN settings. **Turn off IPv6** limits apps using the VPN to IPv4.
- Use **Drop old connections** to close affected connections when you switch routes, or **Notify on disconnect** to get a notification if the VPN drops.
- In **Theme**, choose **Follow system**, **Light**, **Dark** or **Pure black**. Use the system accent or pick a fixed color. In **Language**, follow the system or choose English, Traditional Chinese or Simplified Chinese.
- Use **Check for updates** to check GitHub for a newer version. If one is available, the result links to the repository's releases list.

<img src="android/doona-android/app/src/test/screenshots/app-rv-perapp-en.png" width="280" alt="Per-app VPN with All apps, Only checked and All but checked options">

### Diagnostics

- Open **Diagnostics** to inspect **Flows** and **Traffic path**, run a **DNS query**, and view **DNS cache**, **DNS log**, **DNS statistics**, **Logs** and **Events**. Change **Log level** in **Settings**.
- In **Report a problem**, use **Share file** to export a diagnostic ZIP or **Report on GitHub** to open a prefilled issue. Attach the ZIP yourself if you file the issue.
- If the report contains a VPN stop, `lastVpnStopCause` in `report.json` gives the most recent recorded cause.

<img src="android/doona-android/app/src/test/screenshots/proto-rv-diag-events-en.png" width="280" alt="Recent events in Diagnostics">

## Development

The app is in `android/doona-android`. `crates/doona-core` is its JNI bridge to honk's embedded engine. `crates/honk-android` and `android/tunbench` are the benchmark tooling; their measurements are not a CI gate.

### Layout

| Path | Contents |
| --- | --- |
| `android/doona-android/` | The Jetpack Compose app (application ID `org.daeuniverse.doona`). Gradle builds its native core with cargo-ndk. |
| `crates/doona-core/` | The Rust JNI bridge, built as `libdoonacore.so`, linked against honk's embedded engine. |
| `crates/honk-android/` | The Rust crate, built as `libhonkengine.so` with cargo-ndk. It is a standalone crate with its own `Cargo.lock`, `rust-toolchain.toml` and release profile. |
| `android/tunbench/` | TunBench, the Gradle app (package `dev.tunbench`). hev-socks5-tunnel is a submodule under `app/src/main/jni/`. |
| `android/scripts/` | `run.sh` and `analyze.py` for bench runs, `build-netstack-bench.sh`, and the build and run guide. |
| `android/plans/` | Bench plans: `smoke.json`, `compare.json` (the first round) and `compare-v2.json` (the second, which adds bulk at a 2000 Mbit/s target rate). |
| `doc/en/design/android-bench.md` | The harness design and the rules that make its figures valid ([Chinese](doc/zh/design/android-bench.md)). |
| `doc/en/troubleshooting.md` | [Troubleshoot the doona VPN on Android](doc/en/troubleshooting.md). |
| `.github/workflows/android.yml` | CI: script checks, file and function limits, rustfmt, Clippy, tests, Kotlin format, the APK build, Android lint, the JVM tests and the 16 KiB page alignment check. |

`crates/honk-android/Cargo.toml` pins the benchmark to honk-netstack at `92211429` on
[Glassyiris/honk](https://github.com/Glassyiris/honk).

To regenerate the README overview images from the screenshot goldens, run this from `android/doona-android`:

```sh
uv run --no-project --with pillow python -I tools/readme_overview.py
```

### Build

Install JDK 21, the Android SDK with the API 37.1 platform and NDK `30.0.16248370`,
the repository's Rust toolchain via rustup with the `aarch64-linux-android` target, and cargo-ndk 4.1.2. See
[`android/scripts/README.md`](android/scripts/README.md#prerequisites) for toolchain setup.
The client's native core also requires CMake and libclang on the build host. Build the debug APK:

```sh
git clone --recursive https://github.com/Zakkaus/doona-android
cd doona-android/android/doona-android
./gradlew assembleDebug
```

The APK is `android/doona-android/app/build/outputs/apk/debug/app-debug.apk`; [`android/doona-android/README.md`](android/doona-android/README.md)
covers the release build. The TunBench benchmark APK builds the same way from `android/tunbench`, into
`android/tunbench/app/build/outputs/apk/debug/app-debug.apk`. There `assembleDebug` runs
`:app:buildHonkEngineDebug`, which provides that variant's native library: it runs `cargo ndk` in
`crates/honk-android` with `rustc --lib --crate-type cdylib --release --locked --features bench`.
It builds the `cdylib` alone because Cargo skips `lto = "fat"` for a unit that is also an `rlib`.

[`.github/workflows/android.yml`](.github/workflows/android.yml) lists the checks CI runs.

### Verify geo bundle pins

From the repository root, use `uv` with Python 3.11 or newer to fetch the pinned full MetaCubeX DATs
and write `geo-manifest.json` to a separate output directory. The Rust verifier uses the
`doona-core` toolchain. Its host build needs CMake and libclang.

```sh
bundle=$(mktemp -d)
uv run crates/doona-core/tools/update_geo.py "$bundle"
uv run crates/doona-core/tools/update_geo.py --check "$bundle"
(cd crates/doona-core/tools/geo-check && DAE_LOCATION_ASSET="$bundle" cargo run --locked -- tests/fixtures/required-labels.dae)
```

[The Geo workflow](.github/workflows/geo-bundle.yml) runs weekly or on demand. It fetches the
latest MetaCubeX bundle, verifies the files and checks the required Geo labels. If the verified
pins change, it regenerates the Geo entries in the third-party notices, commits `geo-pins.json`,
`THIRD_PARTY_NOTICES.md` and the license index to `main`, then dispatches the Android workflow.
A commit made with `GITHUB_TOKEN` does not trigger a push workflow.
The schedule requires the workflow on the default branch. The build bundles the pinned DATs into the
doona APK. The repository does not track them.

CI fails a `v*` tag, and skips its release APK, when a pinned DAT differs from the newest MetaCubeX
release. To check before tagging, run
`uv run crates/doona-core/tools/update_geo.py --current`. To start the update workflow, run
`gh workflow run geo-bundle.yml`. After a successful run, tag a commit with the verified pins.

MetaCubeX replaces its `latest` assets and force-pushes its `release` branch. The pins use
commit-qualified snapshot URLs, with sizes and SHA-256 digests from the release API. The URLs
cannot move to newer bytes, but GitHub may garbage-collect old `release` commits.

When installing the bundled DATs, the app checks both files' sizes and SHA-256 digests before opening
the core. It retries an interrupted installation on the next open and preserves complete online
replacements. In **Settings**, update **GeoIP/GeoSite** manually or set **GeoIP/GeoSite auto-update**.
Both manual and scheduled updates require an active VPN connection.

### Run a bench

A bench run needs `adb` connected to the phone over USB or Wi-Fi. On Android 11 or later,
you can pair with Wireless debugging without enabling USB debugging. The guide's `adb tcpip`
method needs a USB connection with USB debugging enabled for setup. Unplug the cable to measure on battery.
[`android/scripts/README.md`](android/scripts/README.md) covers installing the APK, running a plan
with `run.sh`, and turning the Perfetto trace into energy and wakeup figures with `analyze.py`.

## Contributing

Use the [support guide](.github/SUPPORT.md) for bug reports and [CONTRIBUTING.md](CONTRIBUTING.md) for pull requests.

## Related projects

- [honk](https://github.com/daeuniverse/honk): the proxy engine. honk-netstack lives there.
- [doona](https://github.com/Zakkaus/doona): the web UI for honk.

## License

doona-android is licensed under AGPL-3.0-only; see [LICENSE](LICENSE).
If you distribute modified source, keep it under the AGPL and prominently state that you modified it, with a relevant date. If you distribute a binary such as an APK, provide the corresponding source in one of the ways the license allows, including distributing it with the binary. If users interact with a modified version remotely over a network, that version must prominently offer them free network access to its corresponding source.

> **Fork notice (2026-12-25):** This fork (`st8wzs44dz-svg/doona-android`) modifies upstream `Zakkaus/doona-android` to add Android 16+ Live Notification (Promoted Ongoing / Live Updates / Fluid Cloud) support and CI APK artifact uploads for non-tag builds.

honk remains GPL-3.0-only and is combined with doona-android under [GPL-3.0 section 13](https://www.gnu.org/licenses/gpl-3.0.html#section13).
The hev-socks5-tunnel submodule keeps its own MIT license.
