# ✂️ VideoEd — Android Video Editor

A lightweight Android video editing app built with **ExoPlayer** and **FFmpegKit**. Pick a video, drag the timeline handles to select a range, preview the clip in real time, then trim, cut, mute audio, or extract MP3 — all saved directly to your gallery.

---

## 📱 Features

| Feature | Description |
|---|---|
| **Trim** | Keep only the selected segment; discard the rest |
| **Cut** | Remove the selected segment; join the surrounding parts |
| **Mute Audio** | Silence audio within the selected range |
| **Extract MP3** | Pull audio from the selection and save as `.mp3` |
| **Live Preview** | Scrub the timeline and preview the exact clip before processing |
| **Frame Thumbnails** | 8 video thumbnails drawn along the timeline for visual reference |
| **Nudge Controls** | Fine-tune start/end handles by ±100 ms with precision buttons |
| **Snap to Playhead** | Instantly snap start or end handle to the current playhead position |
| **Gallery Save** | Output saved to `Movies/VideoEd/` or `Music/VideoEd/` via MediaStore |
| **Duplicate-safe naming** | Auto-increments filename if a file with the same name already exists |

---

## 🛠️ Tech Stack

- **Language:** Java
- **Video Playback:** [AndroidX Media3 / ExoPlayer](https://developer.android.com/media/media3/exoplayer) with `ClippingMediaSource` for real-time range preview
- **Video Processing:** [FFmpegKit](https://github.com/arthenica/ffmpeg-kit) — stream-copy for lossless trim/cut, re-encode for audio operations
- **UI Components:** Material Design 3 (`MaterialButton`, `MaterialCardView`), custom `VideoTimelineView`
- **File Handling:** MediaStore API (Android 10+ scoped storage compatible)
- **Concurrency:** Separate `ExecutorService` threads for FFmpeg operations and thumbnail extraction

---

## 🚀 Getting Started

### Requirements

- Android Studio Hedgehog or later
- Android SDK 26+ (minSdk 26)
- Android 10+ recommended (MediaStore scoped storage)

### Build & Run

1. Clone the repository:
   ```bash
   git clone https://github.com/AnonymousV73X343/VideoEd.git
   cd VideoEd
   ```

2. Open in Android Studio and let Gradle sync.

3. Run on a physical device or emulator (API 26+).

> **Note:** FFmpegKit requires a real device for best performance. Emulator processing works but is significantly slower.

---

## 📂 Project Structure

```
app/
├── src/main/java/com/example/videoed/
│   ├── MainActivity.java         # Main UI, player setup, timeline interaction
│   ├── VideoProcessor.java       # FFmpegKit wrappers (trim, cut, mute, mp3)
│   └── VideoTimelineView.java    # Custom timeline drag/scrub view
└── src/main/res/
    └── layout/
        └── activity_main.xml     # UI layout
```

---

## 🔐 Permissions

| Permission | Purpose |
|---|---|
| `READ_EXTERNAL_STORAGE` | Pick videos from gallery (Android < 10) |
| `WRITE_EXTERNAL_STORAGE` | Save outputs (Android < 10) |
| `MANAGE_EXTERNAL_STORAGE` | Full file access (Android 11+, for broad picker support) |

---

## 📸 How It Works

1. **Pick a video** from your gallery.
2. **Drag the yellow handles** on the timeline to set your start and end points.
3. **Scrub the playhead** or use the snap/nudge buttons to fine-tune.
4. **Preview** — ExoPlayer loads only the selected clip range.
5. **Choose an action** — Trim, Cut, Mute, or Extract MP3.
6. The output file is saved to your gallery automatically.

---

## 📄 License

MIT License. See [LICENSE](LICENSE) for details.
