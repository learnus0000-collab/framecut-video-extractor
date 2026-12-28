package com.framecut.extractor;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.graphics.SurfaceTexture;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.util.LruCache;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.widget.Button;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.OutputStream;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

public class MainActivity extends Activity implements TextureView.SurfaceTextureListener {

    private static final int REQ_PICK_VIDEO = 1001;
    private static final int REQ_PICK_FOLDER = 1002;
    private static final String PREFS_NAME = "framecut_prefs";
    private static final String KEY_FOLDER_URI = "save_folder_uri";
    private static final String KEY_FORMAT = "output_format";
    private static final int THUMB_WIDTH = 160;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService metaExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService thumbExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService saveExecutor = Executors.newSingleThreadExecutor();
    private final AtomicInteger filmstripGen = new AtomicInteger(0);

    private final LruCache<Long, Bitmap> thumbCache = new LruCache<>(64);

    // State
    private Uri videoUri;
    private Uri saveFolderUri;
    private String videoName = "frame";
    private long durationMs = 0L;
    private int videoWidth = 0;
    private int videoHeight = 0;
    private float videoFps = 30f;
    private long totalFrames = 1L;
    private long currentFrameIndex = 0L; // 0-based
    private boolean isMuted = false;
    private boolean isPlaying = false;
    private boolean isUserScrubbing = false;
    private boolean pendingSaveAfterFolder = false;
    private boolean isSaving = false;
    private int formatIndex = 0; // 0=PNG, 1=JPG, 2=WEBP

    // Media
    private MediaPlayer mediaPlayer;
    private Surface videoSurface;
    private MediaMetadataRetriever thumbRetriever;
    private final Object thumbRetrieverLock = new Object();

    // Views
    private LinearLayout homeView;
    private LinearLayout captureView;
    private Button btnHomeFolder;
    private TextView txtHomeFolder;
    private TextView txtFpsBadge;
    private TextView btnFormatToggle;
    private ImageButton btnMute;
    private ImageButton btnPlayPause;
    private SeekBar seekBar;
    private TextView txtCurrentTime;
    private TextView txtTotalTime;
    private TextView txtFrameCounter;
    private TextureView videoTexture;
    private ProgressBar loadingSpinner;
    private TextView txtSaveBtn;
    private final ImageView[] thumbs = new ImageView[5];

    private final Runnable playbackTicker = new Runnable() {
        @Override
        public void run() {
            if (mediaPlayer != null && isPlaying && !isUserScrubbing) {
                try {
                    long posMs = mediaPlayer.getCurrentPosition();
                    updatePositionUI(posMs, false);
                } catch (Exception ignored) {
                }
                mainHandler.postDelayed(this, 60);
            }
        }
    };

    private final Runnable deferredFilmstripTask = this::loadFilmstripAroundCurrent;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        loadPreferences();
        bindViews();
        setupListeners();
        updateFolderUI();
        updateFormatUI();
    }

    private void loadPreferences() {
        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        formatIndex = prefs.getInt(KEY_FORMAT, 0);
        String saved = prefs.getString(KEY_FOLDER_URI, null);
        if (saved != null) {
            try {
                saveFolderUri = Uri.parse(saved);
            } catch (Exception ignored) {
                saveFolderUri = null;
            }
        }
    }

    private void bindViews() {
        homeView = findViewById(R.id.homeView);
        captureView = findViewById(R.id.captureView);
        btnHomeFolder = findViewById(R.id.btnHomeFolder);
        txtHomeFolder = findViewById(R.id.txtHomeFolder);
        txtFpsBadge = findViewById(R.id.txtFpsBadge);
        btnFormatToggle = findViewById(R.id.btnFormatToggle);
        btnMute = findViewById(R.id.btnMute);
        btnPlayPause = findViewById(R.id.btnPlayPause);
        seekBar = findViewById(R.id.seekBar);
        txtCurrentTime = findViewById(R.id.txtCurrentTime);
        txtTotalTime = findViewById(R.id.txtTotalTime);
        txtFrameCounter = findViewById(R.id.txtFrameCounter);
        videoTexture = findViewById(R.id.videoTexture);
        loadingSpinner = findViewById(R.id.loadingSpinner);
        txtSaveBtn = findViewById(R.id.txtSaveBtn);

        thumbs[0] = findViewById(R.id.thumb0);
        thumbs[1] = findViewById(R.id.thumb1);
        thumbs[2] = findViewById(R.id.thumb2);
        thumbs[3] = findViewById(R.id.thumb3);
        thumbs[4] = findViewById(R.id.thumb4);

        videoTexture.setSurfaceTextureListener(this);
    }

    private void setupListeners() {
        findViewById(R.id.btnSelectVideo).setOnClickListener(v -> openVideoPicker());
        btnHomeFolder.setOnClickListener(v -> openFolderPicker());
        findViewById(R.id.btnCaptureFolder).setOnClickListener(v -> openFolderPicker());
        findViewById(R.id.btnBack).setOnClickListener(v -> closeCaptureView());

        btnFormatToggle.setOnClickListener(v -> {
            formatIndex = (formatIndex + 1) % 3;
            getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit().putInt(KEY_FORMAT, formatIndex).apply();
            updateFormatUI();
            Toast.makeText(this, "Save format: " + getFormatLabel(), Toast.LENGTH_SHORT).show();
        });

        btnMute.setOnClickListener(v -> {
            isMuted = !isMuted;
            applyVolume();
            btnMute.setImageResource(isMuted ? R.drawable.ic_volume_off : R.drawable.ic_volume_on);
        });

        btnPlayPause.setOnClickListener(v -> togglePlayPause());
        findViewById(R.id.previewStage).setOnClickListener(v -> togglePlayPause());

        findViewById(R.id.btnPrevFrame).setOnClickListener(v -> stepFrame(-1));
        findViewById(R.id.btnNextFrame).setOnClickListener(v -> stepFrame(1));

        for (int i = 0; i < 5; i++) {
            final int offset = i - 2;
            thumbs[i].setOnClickListener(v -> {
                if (offset != 0) {
                    stepFrame(offset);
                }
            });
        }

        seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                if (!fromUser || durationMs <= 0) return;
                pausePlayback();
                long targetFrame = Math.max(0L, Math.min(totalFrames - 1, progress));
                currentFrameIndex = targetFrame;
                long targetMs = frameToMs(targetFrame);
                seekMediaPlayer(targetMs);
                updateLabelsForFrame(targetFrame, targetMs);
                scheduleFilmstripLoad(120);
            }

            @Override
            public void onStartTrackingTouch(SeekBar bar) {
                isUserScrubbing = true;
                pausePlayback();
            }

            @Override
            public void onStopTrackingTouch(SeekBar bar) {
                isUserScrubbing = false;
                scheduleFilmstripLoad(0);
            }
        });

        findViewById(R.id.btnSaveFrame).setOnClickListener(v -> onSaveClicked());
    }

    private void openVideoPicker() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("video/*");
        startActivityForResult(intent, REQ_PICK_VIDEO);
    }

    private void openFolderPicker() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
        startActivityForResult(intent, REQ_PICK_FOLDER);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) {
            pendingSaveAfterFolder = false;
            return;
        }

        Uri uri = data.getData();
        if (requestCode == REQ_PICK_VIDEO) {
            openVideo(uri);
        } else if (requestCode == REQ_PICK_FOLDER) {
            saveFolderUri = uri;
            int flags = data.getFlags() & (Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            try {
                getContentResolver().takePersistableUriPermission(uri, flags);
            } catch (Exception ignored) {
            }
            getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit().putString(KEY_FOLDER_URI, uri.toString()).apply();
            updateFolderUI();

            if (pendingSaveAfterFolder) {
                pendingSaveAfterFolder = false;
                saveCurrentFrame();
            } else {
                Toast.makeText(this, "Save folder updated!", Toast.LENGTH_SHORT).show();
            }
        }
    }

    private void updateFolderUI() {
        if (saveFolderUri != null) {
            String docId = DocumentsContract.getTreeDocumentId(saveFolderUri);
            String label = docId;
            int cut = Math.max(docId.lastIndexOf('/'), docId.lastIndexOf(':'));
            if (cut >= 0 && cut + 1 < docId.length()) {
                label = docId.substring(cut + 1);
            }
            btnHomeFolder.setText(label.length() > 14 ? label.substring(0, 14) + "\u2026" : label);
            btnHomeFolder.setBackgroundResource(R.drawable.bg_btn_folder_active);
            txtHomeFolder.setText("Save folder: " + label);
        } else {
            btnHomeFolder.setText(R.string.select_folder);
            btnHomeFolder.setBackgroundResource(R.drawable.bg_btn_secondary);
            txtHomeFolder.setText("Save folder: Tap above to choose");
        }
    }

    private String getFormatLabel() {
        if (formatIndex == 1) return "JPG";
        if (formatIndex == 2) return "WEBP";
        return "PNG";
    }

    private void updateFormatUI() {
        btnFormatToggle.setText(getFormatLabel());
    }

    private void openVideo(Uri uri) {
        releaseMedia();
        thumbCache.evictAll();
        videoUri = uri;
        videoName = queryDisplayName(uri);
        currentFrameIndex = 0L;
        isPlaying = false;
        btnPlayPause.setImageResource(R.drawable.ic_play);

        homeView.setVisibility(View.GONE);
        captureView.setVisibility(View.VISIBLE);
        loadingSpinner.setVisibility(View.VISIBLE);
        for (ImageView iv : thumbs) iv.setImageBitmap(null);

        // Fast metadata extraction (takes ~20-80ms even for 40+ minute videos!)
        metaExecutor.execute(() -> {
            long dur = 0L;
            int w = 0;
            int h = 0;
            float fps = 30f;

            MediaExtractor extractor = new MediaExtractor();
            try {
                extractor.setDataSource(this, uri, null);
                for (int i = 0; i < extractor.getTrackCount(); i++) {
                    MediaFormat format = extractor.getTrackFormat(i);
                    String mime = format.getString(MediaFormat.KEY_MIME);
                    if (mime != null && mime.startsWith("video/")) {
                        if (format.containsKey(MediaFormat.KEY_DURATION)) {
                            dur = format.getLong(MediaFormat.KEY_DURATION) / 1000L;
                        }
                        if (format.containsKey(MediaFormat.KEY_WIDTH)) {
                            w = format.getInteger(MediaFormat.KEY_WIDTH);
                        }
                        if (format.containsKey(MediaFormat.KEY_HEIGHT)) {
                            h = format.getInteger(MediaFormat.KEY_HEIGHT);
                        }
                        if (format.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                            int r = format.getInteger(MediaFormat.KEY_FRAME_RATE);
                            if (r > 0 && r <= 240) fps = r;
                        }
                        break;
                    }
                }
            } catch (Exception ignored) {
            } finally {
                try {
                    extractor.release();
                } catch (Exception ignored) {
                }
            }

            // Initialize reusable lazy retriever for thumbnails
            MediaMetadataRetriever ret = new MediaMetadataRetriever();
            try {
                ret.setDataSource(this, uri);
                if (dur <= 0) {
                    String ds = ret.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
                    if (ds != null) dur = Long.parseLong(ds);
                }
                if (w <= 0 || h <= 0) {
                    String ws = ret.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH);
                    String hs = ret.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT);
                    if (ws != null) w = Integer.parseInt(ws);
                    if (hs != null) h = Integer.parseInt(hs);
                }
                synchronized (thumbRetrieverLock) {
                    if (thumbRetriever != null) {
                        try {
                            thumbRetriever.release();
                        } catch (Exception ignored) {
                        }
                    }
                    thumbRetriever = ret;
                }
            } catch (Exception e) {
                try {
                    ret.release();
                } catch (Exception ignored) {
                }
            }

            final long fDur = Math.max(1L, dur);
            final int fW = w;
            final int fH = h;
            final float fFps = Math.max(1f, fps);
            final long fTotal = Math.max(1L, Math.round((fDur / 1000.0) * fFps));

            mainHandler.post(() -> {
                durationMs = fDur;
                videoWidth = fW;
                videoHeight = fH;
                videoFps = fFps;
                totalFrames = fTotal;

                txtFpsBadge.setText(Math.round(videoFps) + " FPS");
                txtTotalTime.setText(formatTotalTime(durationMs));
                seekBar.setMax((int) Math.min(Integer.MAX_VALUE, Math.max(1L, totalFrames - 1)));
                seekBar.setProgress(0);
                updateLabelsForFrame(0L, 0L);

                if (videoTexture.isAvailable()) {
                    initMediaPlayer();
                }
                scheduleFilmstripLoad(0);
            });
        });
    }

    private void initMediaPlayer() {
        if (videoUri == null || videoSurface == null) return;
        try {
            if (mediaPlayer != null) {
                mediaPlayer.release();
                mediaPlayer = null;
            }
            mediaPlayer = new MediaPlayer();
            mediaPlayer.setDataSource(this, videoUri);
            mediaPlayer.setSurface(videoSurface);
            mediaPlayer.setOnPreparedListener(mp -> {
                loadingSpinner.setVisibility(View.GONE);
                videoWidth = mp.getVideoWidth() > 0 ? mp.getVideoWidth() : videoWidth;
                videoHeight = mp.getVideoHeight() > 0 ? mp.getVideoHeight() : videoHeight;
                applyTextureTransform();
                applyVolume();
                seekMediaPlayer(frameToMs(currentFrameIndex));
            });
            mediaPlayer.setOnCompletionListener(mp -> {
                isPlaying = false;
                btnPlayPause.setImageResource(R.drawable.ic_play);
                updatePositionUI(durationMs, true);
            });
            mediaPlayer.prepareAsync();
        } catch (Exception e) {
            loadingSpinner.setVisibility(View.GONE);
            Toast.makeText(this, "Could not preview video: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void applyTextureTransform() {
        int viewW = videoTexture.getWidth();
        int viewH = videoTexture.getHeight();
        if (viewW <= 0 || viewH <= 0 || videoWidth <= 0 || videoHeight <= 0) return;

        float scaleX = 1f;
        float scaleY = 1f;
        float videoRatio = (float) videoWidth / videoHeight;
        float viewRatio = (float) viewW / viewH;

        if (videoRatio > viewRatio) {
            // Video is wider: fit width, letterbox height
            scaleY = viewRatio / videoRatio;
        } else {
            // Video is taller: fit height, pillarbox width
            scaleX = videoRatio / viewRatio;
        }

        Matrix matrix = new Matrix();
        matrix.setScale(scaleX, scaleY, viewW / 2f, viewH / 2f);
        videoTexture.setTransform(matrix);
    }

    private void applyVolume() {
        if (mediaPlayer != null) {
            float vol = isMuted ? 0f : 1f;
            try {
                mediaPlayer.setVolume(vol, vol);
            } catch (Exception ignored) {
            }
        }
    }

    private void togglePlayPause() {
        if (mediaPlayer == null) return;
        if (isPlaying) {
            pausePlayback();
            scheduleFilmstripLoad(0);
        } else {
            isPlaying = true;
            btnPlayPause.setImageResource(R.drawable.ic_pause);
            mediaPlayer.start();
            mainHandler.removeCallbacks(playbackTicker);
            mainHandler.post(playbackTicker);
        }
    }

    private void pausePlayback() {
        if (mediaPlayer != null && isPlaying) {
            try {
                mediaPlayer.pause();
            } catch (Exception ignored) {
            }
        }
        isPlaying = false;
        btnPlayPause.setImageResource(R.drawable.ic_play);
        mainHandler.removeCallbacks(playbackTicker);
    }

    private void stepFrame(int delta) {
        if (durationMs <= 0) return;
        pausePlayback();
        long target = Math.max(0L, Math.min(totalFrames - 1, currentFrameIndex + delta));
        currentFrameIndex = target;
        long ms = frameToMs(target);
        seekBar.setProgress((int) Math.min(seekBar.getMax(), target));
        seekMediaPlayer(ms);
        updateLabelsForFrame(target, ms);
        scheduleFilmstripLoad(40);
    }

    private void seekMediaPlayer(long ms) {
        if (mediaPlayer == null) return;
        try {
            long clamped = Math.max(0L, Math.min(durationMs, ms));
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                mediaPlayer.seekTo(clamped, MediaPlayer.SEEK_CLOSEST);
            } else {
                mediaPlayer.seekTo((int) clamped);
            }
        } catch (Exception ignored) {
        }
    }

    private void updatePositionUI(long posMs, boolean refreshStrip) {
        long clampedMs = Math.max(0L, Math.min(durationMs, posMs));
        long frameIdx = Math.max(0L, Math.min(totalFrames - 1, Math.round((clampedMs / 1000.0) * videoFps)));
        currentFrameIndex = frameIdx;
        seekBar.setProgress((int) Math.min(seekBar.getMax(), frameIdx));
        updateLabelsForFrame(frameIdx, clampedMs);
        if (refreshStrip) {
            scheduleFilmstripLoad(0);
        }
    }

    private void updateLabelsForFrame(long frameIdx, long ms) {
        txtCurrentTime.setText(formatCurrentTime(ms));
        txtFrameCounter.setText(String.format(Locale.US, "Frame %d of %d", frameIdx + 1, totalFrames));
    }

    private long frameToMs(long frameIdx) {
        return Math.max(0L, Math.min(durationMs, Math.round((frameIdx * 1000.0) / videoFps)));
    }

    private String formatCurrentTime(long ms) {
        long totalSec = ms / 1000L;
        long mins = totalSec / 60L;
        long secs = totalSec % 60L;
        long tenths = (ms % 1000L) / 100L;
        return String.format(Locale.US, "%02d:%02d.%d", mins, secs, tenths);
    }

    private String formatTotalTime(long ms) {
        long totalSec = ms / 1000L;
        long mins = totalSec / 60L;
        long secs = totalSec % 60L;
        return String.format(Locale.US, "%02d:%02d", mins, secs);
    }

    private void scheduleFilmstripLoad(long delayMs) {
        mainHandler.removeCallbacks(deferredFilmstripTask);
        mainHandler.postDelayed(deferredFilmstripTask, delayMs);
    }

    private void loadFilmstripAroundCurrent() {
        if (videoUri == null || durationMs <= 0) return;
        final int gen = filmstripGen.incrementAndGet();
        final long center = currentFrameIndex;

        // Immediately paint any cached thumbnails for zero-latency scrubbing
        for (int i = 0; i < 5; i++) {
            long fIdx = center + (i - 2);
            if (fIdx < 0 || fIdx >= totalFrames) {
                thumbs[i].setImageBitmap(null);
            } else {
                Bitmap cached = thumbCache.get(fIdx);
                if (cached != null && !cached.isRecycled()) {
                    thumbs[i].setImageBitmap(cached);
                }
            }
        }

        // Decode uncached thumbnails lazily on background thread
        thumbExecutor.execute(() -> {
            // Load center frame first so user sees active frame immediately
            int[] order = new int[]{2, 1, 3, 0, 4};
            for (int slot : order) {
                if (filmstripGen.get() != gen) return;
                final long fIdx = center + (slot - 2);
                if (fIdx < 0 || fIdx >= totalFrames) continue;
                if (thumbCache.get(fIdx) != null) continue;

                long timeUs = frameToMs(fIdx) * 1000L;
                Bitmap bmp = null;
                synchronized (thumbRetrieverLock) {
                    if (thumbRetriever == null) return;
                    try {
                        int opt = (slot == 2)
                                ? MediaMetadataRetriever.OPTION_CLOSEST
                                : MediaMetadataRetriever.OPTION_CLOSEST_SYNC;
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1 && videoWidth > 0 && videoHeight > 0) {
                            int th = Math.max(1, Math.round((float) videoHeight * THUMB_WIDTH / videoWidth));
                            bmp = thumbRetriever.getScaledFrameAtTime(timeUs, opt, THUMB_WIDTH, th);
                        } else {
                            Bitmap full = thumbRetriever.getFrameAtTime(timeUs, opt);
                            if (full != null) {
                                int th = Math.max(1, Math.round((float) full.getHeight() * THUMB_WIDTH / full.getWidth()));
                                bmp = Bitmap.createScaledBitmap(full, THUMB_WIDTH, th, true);
                                if (bmp != full) full.recycle();
                            }
                        }
                    } catch (Exception ignored) {
                    }
                }

                if (bmp != null) {
                    thumbCache.put(fIdx, bmp);
                    final Bitmap finalBmp = bmp;
                    mainHandler.post(() -> {
                        if (filmstripGen.get() == gen) {
                            thumbs[slot].setImageBitmap(finalBmp);
                        }
                    });
                }
            }
        });
    }

    private void onSaveClicked() {
        if (videoUri == null || isSaving) return;
        if (saveFolderUri == null) {
            pendingSaveAfterFolder = true;
            Toast.makeText(this, "Choose a folder to save your frame.", Toast.LENGTH_SHORT).show();
            openFolderPicker();
            return;
        }
        saveCurrentFrame();
    }

    private void saveCurrentFrame() {
        if (videoUri == null || saveFolderUri == null || isSaving) return;
        isSaving = true;
        txtSaveBtn.setText("Saving\u2026");

        final long targetFrame = currentFrameIndex;
        final long timeUs = frameToMs(targetFrame) * 1000L;
        final Uri vUri = videoUri;
        final Uri fUri = saveFolderUri;
        final int fmt = formatIndex;

        final String ext = (fmt == 1) ? "jpg" : (fmt == 2 ? "webp" : "png");
        final String mime = (fmt == 1) ? "image/jpeg" : (fmt == 2 ? "image/webp" : "image/png");
        final Bitmap.CompressFormat compress = (fmt == 1)
                ? Bitmap.CompressFormat.JPEG
                : (fmt == 2
                ? (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R ? Bitmap.CompressFormat.WEBP_LOSSY : Bitmap.CompressFormat.WEBP)
                : Bitmap.CompressFormat.PNG);
        final int quality = (fmt == 1) ? 95 : (fmt == 2 ? 92 : 100);

        String base = videoName.replaceAll("\\.[^.]+$", "").replaceAll("[^a-zA-Z0-9_-]+", "_");
        if (base.length() > 22) base = base.substring(0, 22);
        if (base.isEmpty()) base = "frame";
        final String filename = String.format(Locale.US, "%s_frame_%05d.%s", base, targetFrame + 1, ext);

        saveExecutor.execute(() -> {
            MediaMetadataRetriever retriever = new MediaMetadataRetriever();
            Bitmap full = null;
            try {
                retriever.setDataSource(this, vUri);
                full = retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST);
                if (full == null) {
                    full = retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
                }
                if (full == null) {
                    throw new IllegalStateException("Could not decode frame");
                }

                ContentResolver resolver = getContentResolver();
                Uri parentDoc = DocumentsContract.buildDocumentUriUsingTree(
                        fUri, DocumentsContract.getTreeDocumentId(fUri));
                Uri created = DocumentsContract.createDocument(resolver, parentDoc, mime, filename);
                if (created == null) {
                    throw new IllegalStateException("Could not create file in selected folder");
                }

                try (OutputStream out = resolver.openOutputStream(created)) {
                    if (out == null) throw new IllegalStateException("Could not open output stream");
                    full.compress(compress, quality, out);
                }

                mainHandler.post(() -> Toast.makeText(this, "Saved " + filename, Toast.LENGTH_SHORT).show());
            } catch (Exception e) {
                mainHandler.post(() -> Toast.makeText(this, "Save failed: " + e.getMessage(), Toast.LENGTH_LONG).show());
            } finally {
                if (full != null && !full.isRecycled()) {
                    full.recycle();
                }
                try {
                    retriever.release();
                } catch (Exception ignored) {
                }
                mainHandler.post(() -> {
                    isSaving = false;
                    txtSaveBtn.setText("Save");
                });
            }
        });
    }

    private String queryDisplayName(Uri uri) {
        String name = "video";
        try (Cursor cursor = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) name = cursor.getString(idx);
            }
        } catch (Exception ignored) {
        }
        return name;
    }

    private void closeCaptureView() {
        pausePlayback();
        releaseMedia();
        captureView.setVisibility(View.GONE);
        homeView.setVisibility(View.VISIBLE);
    }

    private void releaseMedia() {
        filmstripGen.incrementAndGet();
        mainHandler.removeCallbacks(playbackTicker);
        mainHandler.removeCallbacks(deferredFilmstripTask);
        if (mediaPlayer != null) {
            try {
                mediaPlayer.release();
            } catch (Exception ignored) {
            }
            mediaPlayer = null;
        }
        synchronized (thumbRetrieverLock) {
            if (thumbRetriever != null) {
                try {
                    thumbRetriever.release();
                } catch (Exception ignored) {
                }
                thumbRetriever = null;
            }
        }
    }

    @Override
    public void onSurfaceTextureAvailable(SurfaceTexture surface, int width, int height) {
        videoSurface = new Surface(surface);
        if (videoUri != null && mediaPlayer == null) {
            initMediaPlayer();
        }
    }

    @Override
    public void onSurfaceTextureSizeChanged(SurfaceTexture surface, int width, int height) {
        applyTextureTransform();
    }

    @Override
    public boolean onSurfaceTextureDestroyed(SurfaceTexture surface) {
        pausePlayback();
        if (videoSurface != null) {
            videoSurface.release();
            videoSurface = null;
        }
        return true;
    }

    @Override
    public void onSurfaceTextureUpdated(SurfaceTexture surface) {
    }

    @Override
    protected void onPause() {
        super.onPause();
        pausePlayback();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        releaseMedia();
        metaExecutor.shutdownNow();
        thumbExecutor.shutdownNow();
        saveExecutor.shutdownNow();
        thumbCache.evictAll();
    }
}
