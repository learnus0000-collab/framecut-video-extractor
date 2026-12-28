# FrameCut — Video Frame Extractor

A fast, privacy-first web app that separates every frame from a video locally in your browser. Select individual frames, ranges, or all frames, choose any destination folder on your device, and export them directly.

## Features

- **100% Local Processing** — Videos never leave your device. Extraction runs directly in the browser using HTML5 `<video>` and `<canvas>`.
- **Flexible Frame Extraction** — Choose `24 / 25 / 30 / 60 fps`, custom FPS, or every `N` seconds, plus optional start/end trimming.
- **Output Formats** — Export as **PNG** (lossless), **JPEG** (compact with quality slider), or **WebP** (balanced with quality slider).
- **Easy Selection** — Click to toggle frames, **Shift + Click** to select a range, or use **Select All**, **Clear**, **Invert**, and **Every Nth frame**.
- **Choose Any Save Folder** — Uses the File System Access API (`window.showDirectoryPicker`) to save selected or all frames directly to a folder on your device (with a built-in zero-dependency **ZIP download** fallback for browsers without folder picker support).
- **Full-Resolution Preview** — Lightbox viewer with keyboard shortcuts (`←` / `→` navigate, `Space` select/deselect, `S` save frame, `Esc` close).

## Running Locally

Requires **Node.js 18+** (no external npm dependencies needed).

```bash
npm start
```

Then open `http://localhost:8080` in Chrome or Edge for full direct-to-folder support.

## Project Structure

- `server.js` — Lightweight zero-dependency Node.js static server
- `public/index.html` — App layout and controls
- `public/styles.css` — Responsive darkroom-studio styling
- `public/app.js` — Video frame extraction, selection, folder saving, and lightbox logic
- `public/zip.js` — Zero-dependency pure-JS ZIP archive builder for fallback downloads
