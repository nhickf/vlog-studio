# Vlog Studio

A Windows desktop editor for POV / ASMR vlogs, Shorts and Reels. Built with Compose Multiplatform Desktop and ffmpeg.
It runs the same pipeline used for *Vlog 1 – Daily life of a father*, so you can make your edits without chatting back and forth.

## What it does

| Step | Screen | What happens |
|---|---|---|
| 1 | **Footage** | Open a folder of camera clips. Makes 540p previews and thumbnails. Originals are never changed. |
| 2 | **Cut** | **Suggest cut with Claude** (contact sheets go to the Anthropic API) or click thumbnails to add shots. Edit in/out, speed (time-lapse), card labels (`title`, `MORNING`, `end`…), chapters and blur per shot. |
| 3 | **Privacy** | Finds faces (YuNet) in shots with blur on and builds soft blur masks. Only steady faces are blurred, so objects don't get blurred. *Blur, keep me* keeps the filmer's face clear. Click any frame to turn blur off for ±1 s. |
| 4 | **Music** | Royalty-free tracks per section of the day, crossfaded and kept soft under the natural sound (default −26 LUFS against −14 LUFS). |
| 5 | **Export** | Renders shot by shot in 4K or 1080p with the light grade, title, section and end cards, and two-pass loudness to −14 LUFS. Changed shots only are re-rendered. |
| 6 | **Shorts** | 9:16 clips from the finished vlog: framing slider, hook text, −14 LUFS. |
| 7 | **Publish** | Title, description with chapters built from the cut, tags, and a 1280×720 thumbnail maker. |

## Requirements
- Windows 10/11, 8 GB RAM or more (16 GB+ for 4K)
- **ffmpeg**: *Settings → Install ffmpeg* uses `winget install Gyan.FFmpeg`
- Optional: an Anthropic API key for *Suggest cut with Claude* (Settings)

## Install & updates
Install the latest `Vlog Studio-x.y.z.msi` from **Releases** once. After that the app updates itself: every push to `main` publishes a release, and the app shows **Update & restart**.
While the repo is private, add a fine-grained GitHub token (Contents: read-only on this repo) in *Settings → Updates*.

## Build
```
./gradlew :app:run              # run from source
./gradlew :app:packageMsi       # Windows installer (on Windows)
```
CI downloads the YuNet face model (`app/src/main/resources/models/yunet.onnx`, Apache-2.0, from opencv_zoo). For a local build, put it there yourself.
Publish a GitHub release (tag `v1.2.3`); CI builds and attaches the MSI.

## Project files
Everything the app makes lives in `<footage folder>/.vlogstudio/`: `project.json`, previews, thumbnails, face scans, masks and rendered shots (the cache). Final videos go to your output folder (default: `Videos`).

## Credits
Inter font (SIL OFL) · YuNet face detector (Apache-2.0) · OpenCV via openpnp · ffmpeg (LGPL/GPL, installed separately)
