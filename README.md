# SafeTube

SafeTube is an Android video-discovery app that uses the YouTube Data API v3 to build filtered video feeds. It includes category feeds, Shorts, watch history, and user-managed trusted YouTube channels.

> **Important:** SafeTube applies metadata-based filters. It cannot watch or understand the full audio/video stream, so it cannot guarantee that every returned video is appropriate. Always review content and trusted channels yourself.

## Features

- **Home feeds:** Movies, documentaries, educational videos, nature and wildlife, and English storytelling.
- **Shorts:** A vertical feed of short videos.
- **Search:** Search YouTube and apply the app's filtering rules to results.
- **Trusted channels:** Add YouTube channel handles to the Tafseer, Hausa Movies, or Hausa News feeds. Videos from these channels bypass the language filter, but they do not bypass the content-word, age-restriction, privacy, or embeddability checks.
- **Watch history:** Recently opened videos are saved locally and can be cleared in the app.
- **Settings:** Each user can enter, save, or remove their own YouTube Data API v3 key. The key is not compiled into the public source code.
- **Local feed cache:** Previously loaded feeds are cached to reduce repeat API calls.

## API key setup

Each user must provide their own YouTube Data API v3 key:

1. Open the [Google Cloud Console](https://console.cloud.google.com/).
2. Create or select a Google Cloud project.
3. Enable **YouTube Data API v3** for that project.
4. Create an API key under **APIs & Services → Credentials**.
5. Install and open SafeTube, go to **Settings**, paste the key, and tap **Save API key**.
6. Return to Home or Shorts to load videos.

The app stores the key in its private internal app storage on the device. It is not checked into this repository and SafeTube does not send it to a SafeTube-owned server. The current implementation stores the key as a private app file, **not encrypted at the application layer**. For public releases, consider replacing this with Android Keystore-backed encryption and keep the Google Cloud key restricted to the Android application and YouTube Data API v3. Do not put a privileged server key in a mobile app.

## Build and development

This source snapshot contains the Kotlin application source files. It does not include the Gradle build scripts, Gradle wrapper, Android manifest, or resource files, so it is not a complete standalone Android Studio project by itself. Add these source files to the matching package paths in your Android project:

```text
app/src/main/java/com/aliyusbly/safetube/
├── MainActivity.kt
├── data/
│   ├── LocalStore.kt
│   ├── SafeTubeRepository.kt
│   ├── TrustedChannels.kt
│   └── YouTubeApi.kt
├── filter/
│   ├── ContentGuard.kt
│   └── LanguageFilter.kt
└── player/
    └── YouTubePlayer.kt
```

The project needs the AndroidX Activity Compose and Compose Material 3 libraries, AndroidX Compose Foundation, Coil Compose, Retrofit, Gson converter, OkHttp, and Google ML Kit Language Identification, plus the Android Gradle Plugin/Kotlin Compose setup appropriate to your project. Ensure the app has Internet permission in its manifest:

```xml
<uses-permission android:name="android.permission.INTERNET" />
```

No `YOUTUBE_API_KEY` Gradle `BuildConfig` field is needed: the user supplies the key in the in-app Settings screen.

## Filtering behaviour and limitations

- Search-based feeds use YouTube search results and then request video details.
- The app rejects videos marked non-embeddable, private, or YouTube age-restricted.
- `ContentGuard` checks video titles, channel names, and the first part of descriptions against a configurable blocked-word list.
- `LanguageFilter` checks declared audio/text language metadata and uses ML Kit language identification on title/description text. The current strict setting rejects videos without audio-language metadata.
- Trusted channels skip only the language filter. The other checks still apply.
- Metadata and automated language identification can be missing or inaccurate. These filters are not parental controls and are not a guarantee of safety.
- YouTube API quota limits apply. Avoid repeated refreshes and restrict your API key in Google Cloud Console.

## Privacy notes

- API key, feed cache, trusted-channel list, resolved channel data, and watch history are stored locally in app-private storage.
- The app uses the supplied API key to make requests to Google's YouTube Data API. Google's handling of those requests is governed by Google's terms and privacy policy.
- Clearing app data or uninstalling the app removes its local files.
- The YouTube embedded player may display YouTube controls, links, and recommendations under YouTube's own behaviour and policies.

## Contributing

Issues and pull requests are welcome. Please do not commit API keys, signing credentials, local configuration files, or personal data. When reporting a filtering issue, include the relevant category and a short description; do not post private API keys.

## License

No license has been specified yet. Until a license is added, standard copyright applies and others do not automatically have permission to reuse, modify, or redistribute this code. Choose and add a license file before inviting reuse under an open-source license.
