# OpenNotes

OpenNotes is a native Android handwriting and note-taking app for tablets and phones. The editor uses AndroidX Ink for in-progress, pressure-aware stylus strokes and stores the editable stroke inputs locally rather than saving page screenshots.

## Implemented in this repository

- A responsive notebook library with notebook creation, rename, title search, page previews, and offline storage.
- Dotted, ruled, graph, and blank paper templates; multi-page notebooks; tablet page rail and compact page navigation.
- AndroidX Ink pressure-pen/highlighter capture and rendering, pen colors and size controls, a stylus-first input gate, optional finger writing, and cancellation-safe stroke handling.
- Whole-stroke erasing, lasso selection/deletion, and undo/redo for ink additions and removals.
- SQLite persistence for notebooks, pages, brush metadata, and compressed AndroidX Ink `StrokeInputBatch` data. Stroke writes are queued off the UI thread; destructive/history snapshots use transactions. A failed save is surfaced in the editor and the current session retains a recovery copy.
- PDF import through Android's document picker. The source file is copied into the app's private storage; each imported PDF page becomes an annotatable notebook page.
- PDF export, Save As, and Android sharing. Export renders page backgrounds and ink into a PDF. Imported PDF backgrounds are rasterized in exported files; strokes remain editable in OpenNotes, not in the flattened export.

## Deliberately not claimed as complete

This is an early, usable foundation, not the full research specification. Partial-stroke erasing, stroke transforms/move, text recognition/search inside handwriting, audio, shapes, images/camera, stickers, templates beyond the four paper styles, cloud sync, and a dedicated backup/restore flow are not implemented. Erasing removes whole strokes. PDF output is flattened. Palm mitigation is app-local stylus/finger arbitration plus Android cancellation handling; Android does not provide an API to suppress touch globally, and this does not guarantee perfect palm rejection.

## Build

Requirements: JDK 17 or newer, Android SDK platform 37, and Android build tools installed. The Gradle wrapper is pinned to Gradle 9.9.3; Android Gradle Plugin 9.5.3 and AndroidX Ink 1.1.0-alpha14 are pinned in the project. The Ink authoring dependency is an alpha release, so upgrade it deliberately and re-check its API and license.

```sh
./gradlew assembleDebug
./gradlew testDebugUnitTest
```

The debug APK, when a successful build is available, is written to `app/build/outputs/apk/debug/app-debug.apk`.

## Hardware validation still required

An emulator can exercise library, database, templates, undo/redo, and PDF flows, but cannot establish physical EMR latency, pressure curves, hover behavior, or hardware palm rejection. Test stylus response and long writing sessions on real Android tablets, including at least one supported S Pen device, before making hardware-performance claims.

See [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) for dependency/license notes.
