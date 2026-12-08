# Anivio

An anime-focused mobile media player based on [Nuvio Mobile](https://github.com/NuvioMedia/NuvioMobile).

## Install on iPhone or iPad

- Download the unsigned IPA from [GitHub Releases](https://github.com/Lui35/Anivio/releases/latest).
- In LiveContainer, open **Sources** and tap **+**. Paste the [Anivio source URL](https://raw.githubusercontent.com/Lui35/Anivio/codex/anivio/store.json) and select **Install** on Anivio.
- The same source URL works in AltStore and SideStore.

## Build from source

```bash
git clone https://github.com/Lui35/Anivio.git
cd Anivio
```

### Android

Android development requires Android Studio and the Android SDK.

```bash
./gradlew :androidApp:assembleFullDebug
```

### iOS

iOS development requires macOS and Xcode.

```bash
env NUVIO_IOS_DISTRIBUTION=full xcodebuild \
  -project iosApp/iosApp.xcodeproj \
  -scheme iosApp \
  -configuration Debug \
  -sdk iphonesimulator \
  -derivedDataPath build/ios-derived-full-simulator \
  CODE_SIGNING_ALLOWED=NO \
  build
```

The shared app is built with Kotlin Multiplatform and Compose Multiplatform.

## Link AniList

Register an application in [AniList developer settings](https://anilist.co/settings/developer)
with the redirect URI `nuvio://auth/anilist`. Open **Settings → Tracking → AniList** in
Anivio, enter the public client ID, and approve access in the browser. A distributor
can prefill the ID with `ANILIST_CLIENT_ID` in `local.properties` or the build
environment. The mobile app only needs the public client ID.

Choose **Use AniList for Library and Watch Progress** to show your AniList lists
and watched history in Anivio. Saving an anime, changing its list status, and
finishing episodes updates AniList. AniList stores a count of completed episodes.
Anivio keeps partial playback positions locally.

## License

[GNU General Public License v3.0](./LICENSE)
