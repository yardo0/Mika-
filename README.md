# Mika-
Mika is a lightweight, privacy-first Android browser built with Rust and GeckoView. Designed for performance, security, and accessibility, it features intelligent memory management, integrated uBlock Origin, and a customizable Liquid Glass interface. Built for efficient browsing without telemetry, data collection, or personal data monetization.

## Development status

Mika 0.3.0-alpha is an experimental ARM64 Android application. Its Rust core handles tab metadata, memory policy, bookmarks, history and settings. Kotlin provides the native UI; GeckoView renders websites. The bundled uBlock Origin integration, privacy behavior and APK have not yet been validated on a device. No security audit has been performed. The app has no Mika analytics SDK or collection server, but GeckoView, uBlock, search providers and visited sites may communicate over the network. Liquid Glass is a translucent visual approximation, not real optical refraction.

## Build

Use JDK 17, Gradle 8.11.1, Android SDK 36, NDK 28.2.13676358, Python 3 and Rust. Set ANDROID_HOME and ANDROID_NDK_HOME. From the repository root:

    python3 tools/prepare_ublock.py
    rustup target add aarch64-linux-android
    cargo test --manifest-path core/Cargo.toml
    cargo install cargo-ndk --locked
    cargo ndk -t arm64-v8a -p 28 -o app/src/main/jniLibs build --manifest-path core/Cargo.toml --release
    gradle :app:assembleDebug

Expected debug APK: app/build/outputs/apk/debug/app-debug.apk.

uBlock Origin is GPL-3.0: https://github.com/gorhill/uBlock . Before redistributing an APK, comply with corresponding-source and notice requirements for all bundled components. This prototype is not ready for production security use.
