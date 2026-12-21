# Futsal Player

A minimal Android video player for reviewing futsal footage (e.g. GoPro wide view) frame by frame.

<img src="docs/screenshots/landscape.png" alt="Landscape playback with compact controls" width="720">

<img src="docs/screenshots/speed.png" alt="Playback speed menu" width="480"> <img src="docs/screenshots/portrait.png" alt="Portrait layout" width="160">

The screenshots use a generated test clip with the frame number burned in; the `f193` label at the top right matches the frame on screen.

## Features

- **Controls never auto-hide** — play/pause and frame step stay on screen.
- **Fullscreen button** rotates to landscape (and back to portrait), like YouTube. Wide videos open in fullscreen automatically.
- **Frame-accurate stepping** — `|◀` / `▶|` move exactly one frame (uses the file's real frame rate). Hold to repeat.
- **Pinch to zoom** (up to 10×) and drag to pan while zoomed. Tap `N× reset` to go back.
- **Double tap** left / right half of the video: −5s / +5s.
- **Playback speed**: 0.1x – 2x.
- **Clips**: `[▶` / `◀]` mark the current frame as clip start / end, then **Save**. The clip is cut frame-accurately (only the frames up to the first keyframe are re-encoded; the rest is copied losslessly) and saved next to the original, e.g. `DCIM/GoPro/GX010764.MP4-slice-705-715.mp4`. Finding the original's folder needs the video access permission; without it (or for cloud-only videos) clips go to `Movies/Futsal Player/`.
- Current frame number and fps shown at the top right.

## Opening videos

- Folder icon → system file picker (local storage; Google Photos / Drive are available from its side menu).
- From Google Photos: **Share** or **Open with** → Futsal Player.

## Build

```sh
./gradlew assembleDebug        # app/build/outputs/apk/debug/app-debug.apk
./gradlew assembleRelease      # minified, signed with the committed app/release.jks
adb install -r app/build/outputs/apk/release/app-release.apk
```

Built with Kotlin, Jetpack Compose and Media3 ExoPlayer.

## CI / Releases

Every push to `main` runs the unit tests, bumps the patch version from the latest `v*` tag and publishes a GitHub Release with the signed APK.
