<img src="docs/icon.png" width="96" align="left" hspace="12" vspace="4">

# Serendipity

**[中文](README.zh-CN.md) · English**

A **local-only, network-free, dependency-free** Android gallery. Opens straight into an album wall —
browse photos and videos by album, move / copy / delete / crop, trim videos, and find the *exact same file*
by content hash.

**Hand-written Java + stock Android widgets, zero third-party dependencies** — no AndroidX, no Compose,
no Kotlin, no Glide, no ExoPlayer. No Gradle, no Android Studio: a single `build.sh` runs
`aapt2 → javac → d8 → zipalign → apksigner`. APK size: **~210 KB**.

> The UI is in Chinese. The codebase, comments and commit messages are in Chinese too.

---

## Versions

| Version | versionCode | Notes |
|---|---|---|
| **1.0** | 100 | Stable release, recommended |
| **1.0-beta** | 99 | Snapshot just before 1.0 (no rearrange mode / no viewer delete) |

Versioning was **renumbered on 2026-12-29**: internal iteration reached 5.0.4, public releases start at **1.0**.
Early internal builds (1.x–4.x) were experiments and are not published; their history lives in [CHANGELOG.md](CHANGELOG.md).
Mapping: `5.0.4 → 1.0`, `4.6 → 1.0-beta`.

Package name `com.serendipity.gallery`, stable signing key, so **1.0-beta upgrades to 1.0 in place** (no uninstall).

---

## Features

**Browsing**

- Two levels only: album wall → album grid. No timeline, no feed, no "discover" page
- Pinch to change the column count (default **2 per row**)
- Thumbnail disk + memory cache; the fast scroller is just a track and a thumb, no date bubble
- **Same content**: tap `相同` at the bottom of the fullscreen viewer, or long-press in the grid →
  `相同内容`. It pre-filters candidates by **file size** and then compares the **full SHA-256**, so it is
  instant for a single file. Results are one row per file with **the folder it lives in**;
  tapping a folder jumps to that album and **scrolls to that exact item**
- **Similar**: a toggle in the album header that keeps only files inside *this* album whose content
  matches another file there. Results are sorted **by hash**, so duplicates sit next to each other

**Video**

- Plays as soon as it lands on screen, returns to the poster frame when finished, swipe to page
- Controls appear on tap; loop, rotation lock, **A-B loop** (in-place seek, no clip cutting),
  pinch to zoom up to 500%

**Management**

- Move / copy (in-app album picker only, never the system file tree), rename, edit capture date
- Delete: **`删除` in the fullscreen viewer** (trash / delete permanently / cancel; auto-advances to the
  next item; works for videos too) or multi-select from the grid
- System trash (Android 11+) with restore
- Like / "liked only", set as wallpaper, album cover, hide album (does not touch files on disk)
- **Rearrange mode**: album wall → `⋯` → `整理模式`. Long-press a card to drag it; dragging near the top or
  bottom edge auto-scrolls continuously; **back = confirm**. Outside this mode long-press shows the album menu
- Per-album sort (header `排序`, affects only that album) and a global default (`⋯` → `排序方式`)
- Duplicate scan (whole library, cached hash index — the second scan takes a second or two) with
  one-tap dedupe (two-step confirmation, always keeps at least one per group)

**Safety net**

- On a crash, the stack trace is rendered on screen (`CrashActivity`) instead of a silent exit

---

## Privacy

- **`INTERNET` permission is not even declared** — uploading anything is impossible at the OS level
- Everything stays on device; thumbnail cache and hash index live in app-private storage and can be
  cleared from the storage screen
- No analytics, no tracking

---

## Requirements

- Android 7.0 (API 24)+, `targetSdk 34`
- Trash requires Android 11+
- Rename / edit capture date require the Android 11+ write grant
- Format support depends on the system decoders: WebP everywhere, HEIF needs API 28+, AVIF needs API 31+

---

## Build from source

Only **JDK 11** and **Android SDK** (build-tools 34.0.0 + platform android-34) are needed. No Gradle:

```bash
export JAVA_HOME=/path/to/jdk-11
export ANDROID_HOME=/path/to/android-sdk     # must contain build-tools/34.0.0 and platforms/android-34
./build.sh                                    # output: build/Serendipity-1.0.apk
```

Signing uses a **local debug keystore** that is generated on demand (`keystore/debug.keystore`, **never committed**).
To use your own key:

```bash
export SERENDIPITY_KS=/path/to/my.keystore
export SERENDIPITY_KS_PASS=******
export SERENDIPITY_KS_ALIAS=myalias
./build.sh
```

> ⚠️ **Changing the signing key breaks in-place upgrades** — existing installs must be uninstalled first.
> Keep the same keystore forever.

---

## Version numbering

`versionCode = major × 100 + minor × 10 + patch`:

| Version | versionCode |
|---|---|
| 1.0-beta | 99 |
| **1.0** | **100** |
| 1.0.1 | 101 |
| 1.1 | 110 |
| 2.0 | 200 |

---

## Project layout

```
app/
  AndroidManifest.xml
  res/                          a few icons + theme (the entire UI is drawn in code)
  java/com/serendipity/gallery/
    AlbumListActivity.java      album wall (rearrange mode / hide / share / cover)
    PhotoGridActivity.java      album grid (multi-select, long-press menu, liked-only, similar, per-album sort)
    ViewerActivity.java         fullscreen photo + video (paging, custom controller, A-B loop, delete)
    DuplicatesActivity.java     duplicate / same-content result screen
    DupScan.java                content hashing (size pre-filter + SHA-256 + cached index)
    EditActivity.java           crop / export at 2K·4K
    VideoTrimActivity.java      lossless video trim
    StorageActivity.java        cache and storage stats
    ImageStore.java             MediaStore index (singleton + observer, scanned once per app run)
    ThumbLoader / ThumbDisk     thumbnail decode + memory/disk cache
    GridCellView / RoundedThumbView / ZoomImageView / PhotoPagerView / CropView / FastBar / PinchGridView
    MediaOps.java               delete / move / copy / trash / save copy
    Sorter.java Prefs.java Ui.java Decoder.java Perm.java ...
build.sh                        full pipeline (aapt2 → javac → d8 → zipalign → apksigner)
tools/                          icon generator, APK archiving helper
docs/                           early specs, format notes, cloud research, version history
.github/workflows/build.yml     builds the APK on every push to main (artifact only, not signed into the repo)
```

---

## Design decisions

This is a **personal** project. Many choices favour "what works for me" over "what scales for everyone":

- Crash stack traces are shown in-app instead of a silent exit — far faster to debug alone
- The album long-press menu **deliberately has no "delete album"** (too easy to hit by accident)
- Video autoplays on page change — no battery or data considerations
- No dependency libraries at all; the media controller and layouts are hand-written
- The album wall is **manually ordered only** (`⋯` → `整理模式`); there is no date/name sorting for albums

---

## Known limitations

1. **Single-item deletion always needs one confirmation** (our dialog + the system trash prompt).
   Three "zero-confirmation" approaches were attempted and all are blocked by Android: the system trash only
   accepts an explicit `createTrashRequest`; mutating `IS_TRASHED` as a third-party app is rejected by
   MediaProvider; and a self-managed trash folder needs "All files access", which some OEM ROMs never
   actually grant.
2. **No date/name sorting for the album wall** — order is whatever you dragged in rearrange mode; new albums
   are appended at the end.
3. **"Similar" inside "All photos" is a whole-library comparison** — slow on the first run.
4. Video uses system `MediaPlayer` + `TextureView`; no frame stepping, A-B accuracy is "millisecond seek +
   `SEEK_CLOSEST`".
5. "Edit capture date" changes the MediaStore value (affects sorting and what other apps see); it does **not**
   rewrite EXIF bytes inside the file.
6. Sharing a whole album caps at 100 items (system Intent size limit).
7. No network or cloud features at all (research: [docs/cloud-research.md](docs/cloud-research.md)).

---

## Not planned

- **Localization / non-Chinese UI**: all UI strings are hard-coded in Java (~452 literals). Extracting them into
  resources and translating is a 1–2 day refactor, and every new feature would have to be translated twice.
  This is a personal project, so it is **not planned** — forks are welcome to do it.
- Cloud sync, AI tagging, face recognition, map view, filters/collages, video wallpapers, in-file rotation.
- "Is this AI-generated?" detection: only declarative metadata (C2PA / XMP / PNG parameters) is verifiable
  locally, and screenshots strip it — a confident answer would be misleading, so there is none.

## Name

`Serendipity` is an ordinary English word. There is a 2001 film and a New York restaurant with the same
name, but in unrelated categories — as a software name it is dictionary-word usage. Fine for a personal
project; do a trademark search yourself before commercial use.

## Icon

Drawn in code (`tools/make_icon.py`, Pillow): gradient background, two overlapping photos, a four-point star.

```bash
python3 tools/make_icon.py     # regenerates every mipmap-* size + docs/icon.png
```

## License

[MIT](LICENSE)
