(() => {
  'use strict';

  const supportsDirectoryPicker = typeof window.showDirectoryPicker === 'function';

  const state = {
    videoFile: null,
    videoUrl: null,
    duration: 0,
    width: 0,
    height: 0,
    frames: [], // { index, time, blob, url, filename, size }
    selected: new Set(), // frame indices (0-based into state.frames)
    lastClickedIndex: null,
    saveDirHandle: null,
    extracting: false,
    cancelExtraction: false,
    saving: false,
    lightboxIndex: -1
  };

  // DOM refs
  const el = {
    videoFileInput: document.getElementById('videoFileInput'),
    headerFolderBtn: document.getElementById('headerFolderBtn'),
    headerFolderLabel: document.getElementById('headerFolderLabel'),
    newVideoBtn: document.getElementById('newVideoBtn'),
    fallbackNotice: document.getElementById('fallbackNotice'),
    uploadSection: document.getElementById('uploadSection'),
    dropzone: document.getElementById('dropzone'),
    browseVideoBtn: document.getElementById('browseVideoBtn'),
    workspaceSection: document.getElementById('workspaceSection'),
    previewVideo: document.getElementById('previewVideo'),
    videoDurationBadge: document.getElementById('videoDurationBadge'),
    videoFileName: document.getElementById('videoFileName'),
    videoFileSize: document.getElementById('videoFileSize'),
    videoDimensions: document.getElementById('videoDimensions'),
    videoDuration: document.getElementById('videoDuration'),
    estimatedFrames: document.getElementById('estimatedFrames'),
    panelFolderName: document.getElementById('panelFolderName'),
    extractMode: document.getElementById('extractMode'),
    customFpsWrap: document.getElementById('customFpsWrap'),
    customFpsInput: document.getElementById('customFpsInput'),
    intervalWrap: document.getElementById('intervalWrap'),
    intervalInput: document.getElementById('intervalInput'),
    outputFormat: document.getElementById('outputFormat'),
    qualityWrap: document.getElementById('qualityWrap'),
    qualityInput: document.getElementById('qualityInput'),
    qualityValue: document.getElementById('qualityValue'),
    rangeStart: document.getElementById('rangeStart'),
    rangeEnd: document.getElementById('rangeEnd'),
    filenamePrefix: document.getElementById('filenamePrefix'),
    estimateWarning: document.getElementById('estimateWarning'),
    extractBtn: document.getElementById('extractBtn'),
    extractBtnLabel: document.getElementById('extractBtnLabel'),
    cancelExtractBtn: document.getElementById('cancelExtractBtn'),
    progressBarWrap: document.getElementById('progressBarWrap'),
    progressTitle: document.getElementById('progressTitle'),
    progressStats: document.getElementById('progressStats'),
    progressFill: document.getElementById('progressFill'),
    framesToolbar: document.getElementById('framesToolbar'),
    selectedCount: document.getElementById('selectedCount'),
    totalCount: document.getElementById('totalCount'),
    selectAllBtn: document.getElementById('selectAllBtn'),
    clearSelectionBtn: document.getElementById('clearSelectionBtn'),
    invertSelectionBtn: document.getElementById('invertSelectionBtn'),
    quickSelectStep: document.getElementById('quickSelectStep'),
    thumbSizeSlider: document.getElementById('thumbSizeSlider'),
    toolbarFolderBtn: document.getElementById('toolbarFolderBtn'),
    toolbarFolderLabel: document.getElementById('toolbarFolderLabel'),
    saveSelectedBtn: document.getElementById('saveSelectedBtn'),
    saveSelectedLabel: document.getElementById('saveSelectedLabel'),
    saveAllBtn: document.getElementById('saveAllBtn'),
    saveAllLabel: document.getElementById('saveAllLabel'),
    downloadZipBtn: document.getElementById('downloadZipBtn'),
    framesGrid: document.getElementById('framesGrid'),
    preExtractHint: document.getElementById('preExtractHint'),
    lightbox: document.getElementById('lightbox'),
    lightboxFrameNum: document.getElementById('lightboxFrameNum'),
    lightboxTimestamp: document.getElementById('lightboxTimestamp'),
    lightboxFilename: document.getElementById('lightboxFilename'),
    lightboxSize: document.getElementById('lightboxSize'),
    lightboxSelectBtn: document.getElementById('lightboxSelectBtn'),
    lightboxSaveBtn: document.getElementById('lightboxSaveBtn'),
    lightboxCloseBtn: document.getElementById('lightboxCloseBtn'),
    lightboxPrevBtn: document.getElementById('lightboxPrevBtn'),
    lightboxNextBtn: document.getElementById('lightboxNextBtn'),
    lightboxImg: document.getElementById('lightboxImg'),
    toastStack: document.getElementById('toastStack'),
    extractorVideo: document.getElementById('extractorVideo'),
    extractorCanvas: document.getElementById('extractorCanvas')
  };

  // Show notice if File System Access API isn't supported
  if (!supportsDirectoryPicker) {
    el.fallbackNotice.classList.remove('hidden');
  }

  // Utilities
  function formatBytes(bytes) {
    if (!Number.isFinite(bytes) || bytes <= 0) return '0 B';
    const units = ['B', 'KB', 'MB', 'GB'];
    let i = 0;
    let val = bytes;
    while (val >= 1024 && i < units.length - 1) {
      val /= 1024;
      i++;
    }
    return `${val.toFixed(i === 0 ? 0 : 1)} ${units[i]}`;
  }

  function formatTime(seconds, showMs = false) {
    const s = Math.max(0, Number(seconds) || 0);
    const mins = Math.floor(s / 60);
    const secs = Math.floor(s % 60);
    if (!showMs) {
      return `${String(mins).padStart(2, '0')}:${String(secs).padStart(2, '0')}.${Math.floor((s % 1) * 10)}`;
    }
    const ms = Math.floor((s % 1) * 1000);
    return `${String(mins).padStart(2, '0')}:${String(secs).padStart(2, '0')}.${String(ms).padStart(3, '0')}`;
  }

  function getFormatExtension(mime) {
    if (mime === 'image/jpeg') return 'jpg';
    if (mime === 'image/webp') return 'webp';
    return 'png';
  }

  function sanitizePrefix(raw) {
    const cleaned = (raw || 'frame').trim().replace(/[^a-zA-Z0-9_-]+/g, '_');
    return cleaned || 'frame';
  }

  function showToast(message, type = 'info', duration = 3400) {
    const toast = document.createElement('div');
    toast.className = `toast ${type}`;
    toast.textContent = message;
    el.toastStack.appendChild(toast);
    setTimeout(() => {
      toast.style.opacity = '0';
      toast.style.transform = 'translateY(6px)';
      toast.style.transition = 'opacity 0.2s ease, transform 0.2s ease';
      setTimeout(() => toast.remove(), 220);
    }, duration);
  }

  function updateFolderUI() {
    if (state.saveDirHandle) {
      const name = state.saveDirHandle.name;
      el.headerFolderLabel.textContent = name;
      el.toolbarFolderLabel.textContent = name;
      el.panelFolderName.textContent = name;
      el.headerFolderBtn.classList.add('has-folder');
      el.toolbarFolderBtn.classList.add('has-folder');
    } else if (supportsDirectoryPicker) {
      el.headerFolderLabel.textContent = 'Select Save Folder';
      el.toolbarFolderLabel.textContent = 'Select Folder';
      el.panelFolderName.textContent = 'Not selected';
      el.headerFolderBtn.classList.remove('has-folder');
      el.toolbarFolderBtn.classList.remove('has-folder');
    } else {
      el.headerFolderLabel.textContent = 'ZIP Download Mode';
      el.toolbarFolderLabel.textContent = 'ZIP Mode';
      el.panelFolderName.textContent = 'Downloads (ZIP)';
    }
  }

  updateFolderUI();

  async function pickSaveFolder() {
    if (!supportsDirectoryPicker) {
      showToast('Direct folder selection requires Chrome or Edge on desktop. Frames will be saved as a ZIP file.', 'warning', 4200);
      return null;
    }

    try {
      const handle = await window.showDirectoryPicker({ mode: 'readwrite' });
      state.saveDirHandle = handle;
      updateFolderUI();
      showToast(`Save folder set to "${handle.name}"`, 'success');
      return handle;
    } catch (err) {
      if (err && err.name === 'AbortError') {
        return null;
      }
      if (err && err.name === 'SecurityError') {
        showToast('Folder picker is blocked in this embedded context. Saving as a ZIP file instead.', 'warning', 4500);
        return null;
      }
      showToast(`Could not select folder: ${err.message || err}`, 'error');
      return null;
    }
  }

  async function ensureFolderPermission(dirHandle) {
    if (!dirHandle) return false;
    try {
      if (typeof dirHandle.queryPermission === 'function') {
        const current = await dirHandle.queryPermission({ mode: 'readwrite' });
        if (current === 'granted') return true;
      }
      if (typeof dirHandle.requestPermission === 'function') {
        const requested = await dirHandle.requestPermission({ mode: 'readwrite' });
        return requested === 'granted';
      }
      return true;
    } catch {
      return false;
    }
  }

  function getExtractionSettings() {
    const mode = el.extractMode.value;
    let stepSeconds = 1 / 30;
    if (mode.startsWith('fps-')) {
      const fps = Number(mode.split('-')[1]) || 30;
      stepSeconds = 1 / fps;
    } else if (mode === 'custom-fps') {
      const fps = Math.max(0.1, Math.min(120, Number(el.customFpsInput.value) || 10));
      stepSeconds = 1 / fps;
    } else if (mode === 'interval') {
      stepSeconds = Math.max(0.05, Math.min(600, Number(el.intervalInput.value) || 1));
    }

    const start = Math.max(0, Math.min(state.duration, Number(el.rangeStart.value) || 0));
    let end = Number(el.rangeEnd.value);
    if (!Number.isFinite(end) || end <= 0 || end > state.duration) {
      end = state.duration;
    }
    if (end < start) {
      end = start;
    }

    const mime = el.outputFormat.value;
    const quality = Math.max(0.4, Math.min(1, (Number(el.qualityInput.value) || 92) / 100));
    const prefix = sanitizePrefix(el.filenamePrefix.value);

    return { stepSeconds, start, end, mime, quality, prefix };
  }

  function updateEstimate() {
    if (!state.duration) {
      el.estimatedFrames.textContent = '—';
      el.estimateWarning.classList.add('hidden');
      return;
    }
    const { stepSeconds, start, end } = getExtractionSettings();
    const span = Math.max(0, end - start);
    const count = Math.max(1, Math.floor(span / stepSeconds) + 1);
    el.estimatedFrames.textContent = count.toLocaleString();

    if (count > 800) {
      el.estimateWarning.textContent = `Heads up: ${count.toLocaleString()} frames may use significant browser memory. Consider lowering FPS or trimming the start/end range.`;
      el.estimateWarning.classList.remove('hidden');
    } else {
      el.estimateWarning.classList.add('hidden');
    }
  }

  function syncConditionalInputs() {
    const mode = el.extractMode.value;
    el.customFpsWrap.classList.toggle('hidden', mode !== 'custom-fps');
    el.intervalWrap.classList.toggle('hidden', mode !== 'interval');

    const mime = el.outputFormat.value;
    el.qualityWrap.classList.toggle('hidden', mime === 'image/png');
    el.qualityValue.textContent = `${el.qualityInput.value}%`;
    updateEstimate();
  }

  function clearExtractedFrames() {
    for (const frame of state.frames) {
      URL.revokeObjectURL(frame.url);
    }
    state.frames = [];
    state.selected.clear();
    state.lastClickedIndex = null;
    el.framesGrid.innerHTML = '';
    el.framesToolbar.classList.add('hidden');
    el.preExtractHint.classList.remove('hidden');
    updateSelectionUI();
  }

  function loadVideoFile(file) {
    if (!file || !file.type.startsWith('video/')) {
      showToast('Please select a valid video file (MP4, WebM, MOV, etc.).', 'error');
      return;
    }

    clearExtractedFrames();

    if (state.videoUrl) {
      URL.revokeObjectURL(state.videoUrl);
    }

    state.videoFile = file;
    state.videoUrl = URL.createObjectURL(file);

    el.videoFileName.textContent = file.name;
    el.videoFileSize.textContent = formatBytes(file.size);

    const basePrefix = file.name.replace(/\.[^.]+$/, '').slice(0, 24);
    el.filenamePrefix.value = sanitizePrefix(basePrefix || 'frame');

    el.previewVideo.src = state.videoUrl;
    el.extractorVideo.src = state.videoUrl;

    el.extractorVideo.onloadedmetadata = () => {
      state.duration = el.extractorVideo.duration || 0;
      state.width = el.extractorVideo.videoWidth || 0;
      state.height = el.extractorVideo.videoHeight || 0;

      el.videoDimensions.textContent = `${state.width}×${state.height}`;
      el.videoDuration.textContent = formatTime(state.duration, true);
      el.videoDurationBadge.textContent = formatTime(state.duration, false);

      el.rangeStart.value = '0';
      el.rangeStart.max = state.duration.toFixed(2);
      el.rangeEnd.value = state.duration.toFixed(2);
      el.rangeEnd.max = state.duration.toFixed(2);

      // Update grid aspect ratio dynamically
      el.uploadSection.classList.add('hidden');
      el.workspaceSection.classList.remove('hidden');
      el.newVideoBtn.classList.remove('hidden');
      el.extractBtnLabel.textContent = 'Extract Frames';

      updateEstimate();
      showToast(`Loaded "${file.name}" (${state.width}×${state.height})`, 'success', 2600);
    };

    el.extractorVideo.onerror = () => {
      showToast('Could not read this video file. Try a standard MP4 or WebM video.', 'error');
    };
  }

  function seekVideo(video, targetTime) {
    return new Promise((resolve, reject) => {
      const clamped = Math.max(0, Math.min(video.duration || 0, targetTime));
      if (Math.abs(video.currentTime - clamped) < 0.0005 && video.readyState >= 2) {
        resolve();
        return;
      }

      const onSeeked = () => {
        cleanup();
        resolve();
      };
      const onError = () => {
        cleanup();
        reject(new Error('Failed to seek video'));
      };
      const cleanup = () => {
        video.removeEventListener('seeked', onSeeked);
        video.removeEventListener('error', onError);
      };

      video.addEventListener('seeked', onSeeked, { once: true });
      video.addEventListener('error', onError, { once: true });
      video.currentTime = clamped;
    });
  }

  function canvasToBlob(canvas, mime, quality) {
    return new Promise((resolve, reject) => {
      canvas.toBlob(
        (blob) => {
          if (blob) resolve(blob);
          else reject(new Error('Canvas encoding failed'));
        },
        mime,
        mime === 'image/png' ? undefined : quality
      );
    });
  }

  function createFrameCard(frame) {
    const card = document.createElement('div');
    card.className = 'frame-card';
    card.dataset.index = String(frame.index);
    card.tabIndex = 0;
    card.setAttribute('role', 'checkbox');
    card.setAttribute('aria-checked', 'false');
    card.setAttribute('aria-label', `Frame ${frame.index + 1} at ${formatTime(frame.time, true)}`);

    const thumbWrap = document.createElement('div');
    thumbWrap.className = 'frame-thumb-wrap';
    if (state.width && state.height) {
      thumbWrap.style.aspectRatio = `${state.width} / ${state.height}`;
    }

    const img = document.createElement('img');
    img.src = frame.url;
    img.alt = frame.filename;
    img.loading = 'lazy';
    img.decoding = 'async';

    const check = document.createElement('div');
    check.className = 'frame-check';
    check.innerHTML = `
      <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="3" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
        <polyline points="20 6 9 17 4 12"></polyline>
      </svg>
    `;

    const quick = document.createElement('div');
    quick.className = 'frame-quick-actions';

    const zoomBtn = document.createElement('button');
    zoomBtn.type = 'button';
    zoomBtn.className = 'frame-action-btn';
    zoomBtn.title = 'Preview full frame';
    zoomBtn.setAttribute('aria-label', `Preview frame ${frame.index + 1}`);
    zoomBtn.innerHTML = `
      <svg width="13" height="13" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round">
        <circle cx="11" cy="11" r="7"></circle>
        <line x1="21" y1="21" x2="16.65" y2="16.65"></line>
        <line x1="11" y1="8" x2="11" y2="14"></line>
        <line x1="8" y1="11" x2="14" y2="11"></line>
      </svg>
    `;
    zoomBtn.addEventListener('click', (e) => {
      e.stopPropagation();
      openLightbox(frame.index);
    });

    const saveBtn = document.createElement('button');
    saveBtn.type = 'button';
    saveBtn.className = 'frame-action-btn';
    saveBtn.title = 'Save this frame';
    saveBtn.setAttribute('aria-label', `Save frame ${frame.index + 1}`);
    saveBtn.innerHTML = `
      <svg width="13" height="13" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round">
        <path d="M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4"></path>
        <polyline points="7 10 12 15 17 10"></polyline>
        <line x1="12" y1="15" x2="12" y2="3"></line>
      </svg>
    `;
    saveBtn.addEventListener('click', (e) => {
      e.stopPropagation();
      saveFrames([frame], `Saved ${frame.filename}`);
    });

    quick.append(zoomBtn, saveBtn);
    thumbWrap.append(img, check, quick);

    const footer = document.createElement('div');
    footer.className = 'frame-footer';
    footer.innerHTML = `
      <span class="frame-index">#${String(frame.index + 1).padStart(4, '0')}</span>
      <span class="frame-time">${formatTime(frame.time, true)}</span>
    `;

    card.append(thumbWrap, footer);

    card.addEventListener('click', (e) => {
      toggleFrameSelection(frame.index, e.shiftKey);
    });
    card.addEventListener('keydown', (e) => {
      if (e.key === ' ' || e.key === 'Enter') {
        e.preventDefault();
        toggleFrameSelection(frame.index, e.shiftKey);
      }
    });

    return card;
  }

  function updateSelectionUI() {
    const selectedCount = state.selected.size;
    const totalCount = state.frames.length;

    el.selectedCount.textContent = String(selectedCount);
    el.totalCount.textContent = String(totalCount);
    el.saveSelectedLabel.textContent = `Save Selected (${selectedCount})`;
    el.saveAllLabel.textContent = `Save All (${totalCount})`;
    el.saveSelectedBtn.disabled = selectedCount === 0 || state.saving;
    el.saveAllBtn.disabled = totalCount === 0 || state.saving;
    el.downloadZipBtn.disabled = totalCount === 0 || state.saving;

    const cards = el.framesGrid.children;
    for (let i = 0; i < cards.length; i++) {
      const card = cards[i];
      const idx = Number(card.dataset.index);
      const isSelected = state.selected.has(idx);
      card.classList.toggle('selected', isSelected);
      card.setAttribute('aria-checked', String(isSelected));
    }

    if (state.lightboxIndex >= 0 && state.frames[state.lightboxIndex]) {
      const isSelected = state.selected.has(state.lightboxIndex);
      el.lightboxSelectBtn.textContent = isSelected ? 'Deselect Frame' : 'Select Frame';
    }
  }

  function toggleFrameSelection(index, isShift) {
    if (isShift && state.lastClickedIndex !== null) {
      const start = Math.min(state.lastClickedIndex, index);
      const end = Math.max(state.lastClickedIndex, index);
      const shouldSelect = !state.selected.has(index);
      for (let i = start; i <= end; i++) {
        if (shouldSelect) state.selected.add(i);
        else state.selected.delete(i);
      }
    } else {
      if (state.selected.has(index)) {
        state.selected.delete(index);
      } else {
        state.selected.add(index);
      }
    }
    state.lastClickedIndex = index;
    updateSelectionUI();
  }

  async function extractFrames() {
    if (!state.videoFile || state.extracting) return;

    const { stepSeconds, start, end, mime, quality, prefix } = getExtractionSettings();
    const ext = getFormatExtension(mime);
    const timestamps = [];
    for (let t = start; t <= end + 0.0001; t += stepSeconds) {
      timestamps.push(Math.min(end, t));
      if (timestamps.length >= 5000) break; // safety guard
    }

    if (timestamps.length === 0) {
      showToast('No frames found in the selected time range.', 'warning');
      return;
    }

    clearExtractedFrames();
    state.extracting = true;
    state.cancelExtraction = false;

    el.extractBtn.disabled = true;
    el.cancelExtractBtn.classList.remove('hidden');
    el.preExtractHint.classList.add('hidden');
    el.framesToolbar.classList.remove('hidden');
    el.progressBarWrap.classList.remove('hidden');
    el.progressTitle.textContent = 'Extracting frames…';
    el.progressStats.textContent = `0 / ${timestamps.length}`;
    el.progressFill.style.width = '0%';

    const video = el.extractorVideo;
    const canvas = el.extractorCanvas;
    canvas.width = state.width;
    canvas.height = state.height;
    const ctx = canvas.getContext('2d', { alpha: false });

    const padLength = Math.max(4, String(timestamps.length).length);
    const batchFragment = document.createDocumentFragment();

    try {
      for (let i = 0; i < timestamps.length; i++) {
        if (state.cancelExtraction) {
          showToast(`Extraction stopped at ${i} frames.`, 'warning');
          break;
        }

        const time = timestamps[i];
        await seekVideo(video, time);
        ctx.drawImage(video, 0, 0, canvas.width, canvas.height);
        const blob = await canvasToBlob(canvas, mime, quality);
        const url = URL.createObjectURL(blob);
        const filename = `${prefix}_${String(i + 1).padStart(padLength, '0')}.${ext}`;

        const frame = {
          index: i,
          time,
          blob,
          url,
          filename,
          size: blob.size
        };

        state.frames.push(frame);
        batchFragment.appendChild(createFrameCard(frame));

        if (batchFragment.childNodes.length >= 6 || i === timestamps.length - 1) {
          el.framesGrid.appendChild(batchFragment);
        }

        const pct = Math.round(((i + 1) / timestamps.length) * 100);
        el.progressFill.style.width = `${pct}%`;
        el.progressStats.textContent = `${i + 1} / ${timestamps.length} (${pct}%)`;
        el.totalCount.textContent = String(state.frames.length);
        el.saveAllLabel.textContent = `Save All (${state.frames.length})`;
      }

      if (!state.cancelExtraction) {
        showToast(`Extracted ${state.frames.length} frames.`, 'success');
      }
    } catch (err) {
      showToast(`Extraction error: ${err.message || err}`, 'error');
    } finally {
      state.extracting = false;
      state.cancelExtraction = false;
      el.extractBtn.disabled = false;
      el.extractBtnLabel.textContent = 'Re-extract Frames';
      el.cancelExtractBtn.classList.add('hidden');
      el.progressBarWrap.classList.add('hidden');
      updateSelectionUI();
    }
  }

  function triggerDownload(blob, filename) {
    const a = document.createElement('a');
    const url = URL.createObjectURL(blob);
    a.href = url;
    a.download = filename;
    document.body.appendChild(a);
    a.click();
    a.remove();
    setTimeout(() => URL.revokeObjectURL(url), 1500);
  }

  async function saveAsZip(framesToSave) {
    if (!framesToSave.length) return;
    state.saving = true;
    updateSelectionUI();

    el.progressBarWrap.classList.remove('hidden');
    el.progressTitle.textContent = 'Building ZIP archive…';
    el.progressStats.textContent = `0 / ${framesToSave.length}`;
    el.progressFill.style.width = '0%';

    try {
      const zipBlob = await window.FrameCutZip.createZipBlob(
        framesToSave.map((f) => ({ name: f.filename, blob: f.blob })),
        (done, total) => {
          const pct = Math.round((done / total) * 100);
          el.progressFill.style.width = `${pct}%`;
          el.progressStats.textContent = `${done} / ${total} (${pct}%)`;
        }
      );

      const prefix = sanitizePrefix(el.filenamePrefix.value);
      const zipName = `${prefix}_${framesToSave.length}_frames.zip`;
      triggerDownload(zipBlob, zipName);
      showToast(`Downloaded "${zipName}" (${formatBytes(zipBlob.size)})`, 'success');
    } catch (err) {
      showToast(`Could not create ZIP: ${err.message || err}`, 'error');
    } finally {
      state.saving = false;
      el.progressBarWrap.classList.add('hidden');
      updateSelectionUI();
    }
  }

  async function saveFrames(framesToSave, customSuccessMsg) {
    if (!framesToSave || framesToSave.length === 0 || state.saving) return;

    // Single frame direct download fallback if no folder is picked and browser doesn't support folder picker
    if (!supportsDirectoryPicker) {
      if (framesToSave.length === 1) {
        triggerDownload(framesToSave[0].blob, framesToSave[0].filename);
        showToast(customSuccessMsg || `Saved ${framesToSave[0].filename}`, 'success');
      } else {
        await saveAsZip(framesToSave);
      }
      return;
    }

    // Prompt user to pick a folder if none is selected yet
    let dirHandle = state.saveDirHandle;
    if (!dirHandle) {
      dirHandle = await pickSaveFolder();
      if (!dirHandle) {
        // User cancelled or picker blocked — offer single file download or ZIP fallback
        if (framesToSave.length === 1) {
          triggerDownload(framesToSave[0].blob, framesToSave[0].filename);
        }
        return;
      }
    }

    const granted = await ensureFolderPermission(dirHandle);
    if (!granted) {
      showToast(`Write permission denied for "${dirHandle.name}". Choose a different folder or use ZIP.`, 'error', 4200);
      return;
    }

    state.saving = true;
    updateSelectionUI();

    el.progressBarWrap.classList.remove('hidden');
    el.progressTitle.textContent = `Saving to "${dirHandle.name}"…`;
    el.progressStats.textContent = `0 / ${framesToSave.length}`;
    el.progressFill.style.width = '0%';

    try {
      for (let i = 0; i < framesToSave.length; i++) {
        const frame = framesToSave[i];
        const fileHandle = await dirHandle.getFileHandle(frame.filename, { create: true });
        const writable = await fileHandle.createWritable();
        await writable.write(frame.blob);
        await writable.close();

        const pct = Math.round(((i + 1) / framesToSave.length) * 100);
        el.progressFill.style.width = `${pct}%`;
        el.progressStats.textContent = `${i + 1} / ${framesToSave.length} (${pct}%)`;
      }

      showToast(
        customSuccessMsg || `Saved ${framesToSave.length} frame${framesToSave.length === 1 ? '' : 's'} to "${dirHandle.name}"`,
        'success',
        3800
      );
    } catch (err) {
      showToast(`Save failed: ${err.message || err}`, 'error', 4500);
    } finally {
      state.saving = false;
      el.progressBarWrap.classList.add('hidden');
      updateSelectionUI();
    }
  }

  // Lightbox
  function openLightbox(index) {
    if (!state.frames[index]) return;
    state.lightboxIndex = index;
    renderLightbox();
    el.lightbox.classList.remove('hidden');
    document.body.style.overflow = 'hidden';
  }

  function closeLightbox() {
    el.lightbox.classList.add('hidden');
    state.lightboxIndex = -1;
    document.body.style.overflow = '';
  }

  function renderLightbox() {
    const frame = state.frames[state.lightboxIndex];
    if (!frame) return;
    el.lightboxImg.src = frame.url;
    el.lightboxFrameNum.textContent = `#${String(frame.index + 1).padStart(4, '0')}`;
    el.lightboxTimestamp.textContent = formatTime(frame.time, true);
    el.lightboxFilename.textContent = frame.filename;
    el.lightboxSize.textContent = formatBytes(frame.size);
    el.lightboxSelectBtn.textContent = state.selected.has(frame.index) ? 'Deselect Frame' : 'Select Frame';
    el.lightboxPrevBtn.disabled = state.lightboxIndex <= 0;
    el.lightboxNextBtn.disabled = state.lightboxIndex >= state.frames.length - 1;
  }

  // Event wiring
  el.browseVideoBtn.addEventListener('click', (e) => {
    e.stopPropagation();
    el.videoFileInput.click();
  });

  el.newVideoBtn.addEventListener('click', () => {
    el.videoFileInput.value = '';
    el.videoFileInput.click();
  });

  el.dropzone.addEventListener('click', () => el.videoFileInput.click());
  el.dropzone.addEventListener('keydown', (e) => {
    if (e.key === 'Enter' || e.key === ' ') {
      e.preventDefault();
      el.videoFileInput.click();
    }
  });

  ['dragenter', 'dragover'].forEach((evt) => {
    el.dropzone.addEventListener(evt, (e) => {
      e.preventDefault();
      el.dropzone.classList.add('drag-over');
    });
  });

  ['dragleave', 'drop'].forEach((evt) => {
    el.dropzone.addEventListener(evt, (e) => {
      e.preventDefault();
      el.dropzone.classList.remove('drag-over');
    });
  });

  el.dropzone.addEventListener('drop', (e) => {
    const file = e.dataTransfer?.files?.[0];
    if (file) loadVideoFile(file);
  });

  el.videoFileInput.addEventListener('change', (e) => {
    const file = e.target.files?.[0];
    if (file) loadVideoFile(file);
  });

  el.headerFolderBtn.addEventListener('click', pickSaveFolder);
  el.toolbarFolderBtn.addEventListener('click', pickSaveFolder);

  [el.extractMode, el.outputFormat, el.customFpsInput, el.intervalInput, el.rangeStart, el.rangeEnd, el.qualityInput].forEach((input) => {
    input.addEventListener('input', syncConditionalInputs);
    input.addEventListener('change', syncConditionalInputs);
  });

  el.extractBtn.addEventListener('click', extractFrames);
  el.cancelExtractBtn.addEventListener('click', () => {
    state.cancelExtraction = true;
  });

  el.selectAllBtn.addEventListener('click', () => {
    state.frames.forEach((f) => state.selected.add(f.index));
    updateSelectionUI();
  });

  el.clearSelectionBtn.addEventListener('click', () => {
    state.selected.clear();
    updateSelectionUI();
  });

  el.invertSelectionBtn.addEventListener('click', () => {
    state.frames.forEach((f) => {
      if (state.selected.has(f.index)) state.selected.delete(f.index);
      else state.selected.add(f.index);
    });
    updateSelectionUI();
  });

  el.quickSelectStep.addEventListener('change', () => {
    const step = Number(el.quickSelectStep.value);
    if (!step) return;
    state.selected.clear();
    for (let i = 0; i < state.frames.length; i += step) {
      state.selected.add(i);
    }
    el.quickSelectStep.value = '';
    updateSelectionUI();
    showToast(`Selected every ${step}${step === 2 ? 'nd' : step === 3 ? 'rd' : 'th'} frame (${state.selected.size} total)`, 'info', 2400);
  });

  el.thumbSizeSlider.addEventListener('input', () => {
    document.documentElement.style.setProperty('--thumb-min', `${el.thumbSizeSlider.value}px`);
  });

  el.saveSelectedBtn.addEventListener('click', () => {
    const framesToSave = Array.from(state.selected)
      .sort((a, b) => a - b)
      .map((idx) => state.frames[idx])
      .filter(Boolean);
    saveFrames(framesToSave);
  });

  el.saveAllBtn.addEventListener('click', () => {
    saveFrames(state.frames);
  });

  el.downloadZipBtn.addEventListener('click', () => {
    const framesToSave = state.selected.size > 0
      ? Array.from(state.selected).sort((a, b) => a - b).map((idx) => state.frames[idx]).filter(Boolean)
      : state.frames;
    saveAsZip(framesToSave);
  });

  // Lightbox controls
  el.lightboxCloseBtn.addEventListener('click', closeLightbox);
  el.lightbox.querySelector('.lightbox-backdrop').addEventListener('click', closeLightbox);

  el.lightboxPrevBtn.addEventListener('click', () => {
    if (state.lightboxIndex > 0) {
      state.lightboxIndex--;
      renderLightbox();
    }
  });

  el.lightboxNextBtn.addEventListener('click', () => {
    if (state.lightboxIndex < state.frames.length - 1) {
      state.lightboxIndex++;
      renderLightbox();
    }
  });

  el.lightboxSelectBtn.addEventListener('click', () => {
    if (state.lightboxIndex >= 0) {
      toggleFrameSelection(state.lightboxIndex, false);
    }
  });

  el.lightboxSaveBtn.addEventListener('click', () => {
    const frame = state.frames[state.lightboxIndex];
    if (frame) {
      saveFrames([frame], `Saved ${frame.filename}`);
    }
  });

  document.addEventListener('keydown', (e) => {
    if (el.lightbox.classList.contains('hidden')) return;
    if (e.key === 'Escape') {
      closeLightbox();
    } else if (e.key === 'ArrowLeft' && state.lightboxIndex > 0) {
      state.lightboxIndex--;
      renderLightbox();
    } else if (e.key === 'ArrowRight' && state.lightboxIndex < state.frames.length - 1) {
      state.lightboxIndex++;
      renderLightbox();
    } else if (e.key === ' ') {
      e.preventDefault();
      if (state.lightboxIndex >= 0) toggleFrameSelection(state.lightboxIndex, false);
    } else if (e.key.toLowerCase() === 's') {
      e.preventDefault();
      const frame = state.frames[state.lightboxIndex];
      if (frame) saveFrames([frame], `Saved ${frame.filename}`);
    }
  });

  syncConditionalInputs();
})();
