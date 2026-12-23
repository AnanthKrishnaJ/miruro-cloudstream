# Miruro for CloudStream

An unofficial Android extension for browsing Miruro, selecting subbed or dubbed episodes, and using CloudStream's player and download manager. The repository contains code and a plugin package. It hosts no anime files.

## Install on Android

1. Open **CloudStream → Settings → Extensions → Add Repository**.
2. Paste the following URL into **Repository URL**. Use **Miruro** if a name is requested.

   ```text
   https://raw.githubusercontent.com/AnanthKrishnaJ/miruro-cloudstream/main/repo.json
   ```

3. Open the **Miruro** repository and install **Miruro**.
4. From Home, tap the current provider or **None**, then choose **Miruro** in the anime category. You can also search for a title.

For a manual install, download [Miruro.cs3](https://raw.githubusercontent.com/AnanthKrishnaJ/miruro-cloudstream/builds/Miruro.cs3). On builds with local plugin support and storage access, save the file in the **Cloudstream3/plugins** folder at the root of shared internal storage and restart CloudStream. Use a single installation method to avoid duplicate providers. Repository installs can receive updates.

## Watch or download

Open a show, select **Subbed** or **Dubbed** where offered, and tap an episode to play. To save it, tap the episode's download icon and choose a source if prompted. Find saved episodes under **Downloads**. Use only content you have permission to watch or download.

- **Sub** indicates burned-in subtitles. **Soft sub** offers separate subtitle tracks when available. **Dub** uses the dubbed track. Availability may vary across episodes.
- The provider requests new links for each episode. It passes HLS and direct MP4 links to CloudStream and preserves server-supplied Origin and Referer headers. It skips embed-only players. Quality choices depend on the server. HLS with separate audio stays on the master playlist.
- If you see **403**, Miruro declined the request. If you see **429**, wait before retrying. A title appearing in search does not guarantee a playable source or an offline copy. If an episode fails, another available mirror may work.

## Verification

The offline tests use sample page data, including delayed episode and source records, redirects, alternative mirrors, and mixed subtitle tracks. They exercise the CloudStream provider callbacks. The package verifier checks the manifest, DEX entry point, file size and SHA-256 against the repository index.

The build environment received HTTP 403 from Miruro. Live episode playback and offline downloads on a phone remain unverified.

## Build and maintain

Use JDK 17, the Android SDK for API 35, Android build tools 34.0.0, and Python 3. The Gradle wrapper is included.

```sh
./gradlew :Miruro:testDebugUnitTest make makePluginsJson
python3 scripts/verify.py
```

The source branch is `main`. To release an update, raise the integer version in `Miruro/build.gradle.kts`, build and test, then publish `Miruro/build/Miruro.cs3` and `build/plugins.json` together at the root of the `builds` branch. Keep the repository URL unchanged. After publishing, run `python3 scripts/verify.py --published` to check the public installation path.

[CloudStream setup](https://recloudstream.github.io/csdocs/) · [CloudStream extension tooling](https://github.com/recloudstream/gradle) · [Miruro page format reference](https://pkg.go.dev/github.com/alvarorichard/Goanime/v2@v2.0.6/internal/scraper/providers/miruro)
