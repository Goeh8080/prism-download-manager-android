# Prism Download Manager for Android (arm64-v8a)

An Android port of **[FortoGraphy/prism-download-manager](https://github.com/FortoGraphy/prism-download-manager)** -
the open-source, IDM-style multi-connection download manager - for modern 64-bit Android phones.

> Download the APK from [Releases](https://github.com/Goeh8080/prism-download-manager-android/releases/latest)
> (Prism-v1.0.0-arm64-v8a.apk), allow "Install unknown apps" for your browser / file manager, and install.

## Features

- **Up to 32 parallel connections** per download (default 16, choose 1-32 per download).
- **Dynamic work stealing** (Prism's segment table): when a connection finishes, it splits the largest
  remaining segment at its 4 KiB-aligned midpoint (only if at least 2 x 512 KiB remain), and when nothing can be
  split it *races* the slowest tail - every connection stays busy until the last byte.
- **Direct positioned writes** (FileChannel.write(buf, offset)) into one pre-allocated file - no assembly step.
- **Crash-safe pause / resume**: byte ranges, ETag and Last-Modified are checkpointed atomically (fsync + rename,
  after the data is forced to disk). Pausing, killing the app or losing network resumes from exact byte offsets;
  if the file changed on the server, the download restarts instead of corrupting.
- **Server-aware**: learns connection limits from 429/503 (and Retry-After), probes back up later, retries dropped
  connections with Prism's equal-jitter exponential backoff (0.5 s x 2^n, capped at 30 s).
- Falls back to a single stream when the server has no Range support or no Content-Length.
- Live speed, ETA, active connections and a per-segment progress bar.
- **Share to Prism** from Chrome (ACTION_SEND text, ACTION_VIEW http/https links).
- **Foreground service** (dataSync) with a progress notification and Pause / Cancel actions.
- Saves to **Downloads/Prism** through MediaStore (Android 10+) - visible in Samsung My Files, no storage permission.
- Open / Share completed files, built-in **speed test**, dark / light theme, edge-to-edge Material 3 UI.

## Architecture

| Module | What |
| --- | --- |
| engine/ | Pure Kotlin/JVM engine (OkHttp, HTTP/1.1 only so connections are really parallel): PrismDownload, SegmentTable, Checkpoint, Backoff, SpeedMeter. Unit + integration tests against a local server with Range support, per-connection throttling, a 503 connection limit and random drops. |
| app/ | Jetpack Compose UI, DownloadService (foreground), Exporter (MediaStore), JSON-persisted download list. |

### Why a Kotlin port instead of the Rust prism-engine via JNI?
Upstream prism-engine needs Rust 1.88+, tokio, rustls with aws-lc-rs (C/assembly cross-build) and
rustls-platform-verifier (which needs its own Android/JNI initialisation), plus FTP, HLS/DASH and NTLM pieces that a
phone download manager does not use. The segmentation algorithm itself (segmented/table.rs, supervisor.rs, backoff.rs)
is small, so it was ported faithfully to Kotlin. The result has no native code at all: the APK is pure
DEX, runs on any arm64-v8a phone, and is tested on the JVM.

## Build

Requirements: JDK 17+, Android SDK 35.

    ./gradlew :engine:test          # engine unit + integration tests
    ./gradlew :app:assembleRelease  # app/build/outputs/apk/release/app-release.apk

Release signing: create keystore.properties (git-ignored) with storeFile, storePassword, keyAlias, keyPassword,
or set PRISM_KEYSTORE_PATH / PRISM_KEYSTORE_PASSWORD / PRISM_KEY_ALIAS / PRISM_KEY_PASSWORD. Without them the
release build is signed with the debug key. CI (.github/workflows/android-build.yml) uses the secrets
PRISM_KEYSTORE_BASE64, PRISM_KEYSTORE_PASSWORD, PRISM_KEY_ALIAS, PRISM_KEY_PASSWORD.

## License & credits

MIT - see [LICENSE](LICENSE). The download algorithm is derived from
[Prism Download Manager](https://github.com/FortoGraphy/prism-download-manager) (c) Jan Sechovec and Prism contributors.
Android port by [Goeh8080](https://github.com/Goeh8080).
