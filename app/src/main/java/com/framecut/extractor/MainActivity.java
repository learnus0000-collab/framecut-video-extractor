package com.framecut.extractor;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Insets;
import android.graphics.Matrix;
import android.graphics.SurfaceTexture;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;
import android.media.MediaPlayer;
import android.media.PlaybackParams;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.util.LruCache;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.ImageButton;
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
    private static final int THUMB_WIDTH = 148;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService metaExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService thumbExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService saveExecutor = Executors.newSingleThreadExecutor();
    private final AtomicInteger filmstripGen = new AtomicInteger(0);

    private final LruCache<Long, Bitmap> thumbCache = new LruCache<>(96);

    // State
    private Uri videoUri;
    private Uri saveFolderUri;
    private String videoName = "frame";
    private long durationMs = 0L;
    private int videoWidth = 0;
    private int videoHeight = 0;
    private float videoFps = 30f;
    private long totalFrames = 1L;
    private long currentFrameIndex = 0L;
    private boolean isMuted = false;
    private boolean isPlaying = false;
    private boolean isUserScrubbing = false;
    private boolean pendingSaveAfterFolder = false;
    private boolean isSaving = false;
    private int formatIndex = 0; // 0=PNG, 1=JPG, 2=WEBP
    private long lastPreviewSeekAt = 0L;
    private boolean isSeeking = false;
    private long pendingSeekMs = -1L;
    private float selectedSpeed = 1.0f;
    private boolean isHold2x = false;
    private boolean wasPlayingBeforeHold = false;

    private final Runnable hold2xTask = new Runnable() {
        @Override
        public void run() {
            if (mediaPlayer == null || durationMs <= 0) return;
            isHold2x = true;
            wasPlayingBeforeHold = isPlaying;
            if (txtHold2xBadge != null) {
                txtHold2xBadge.setVisibility(View.VISIBLE);
            }
            startPlaybackWithSpeed(2.0f);
        }
    };

    // Hold-to-repeat state
    private int holdDelta = 0;
    private int holdTicks = 0;
    private final Runnable holdRepeatTask = new Runnable() {
        @Override
        public void run() {
            if (holdDelta == 0) return;
            holdTicks++;
            int step = holdTicks > 18 ? 3 : (holdTicks > 8 ? 2 : 1);
            stepFrame(holdDelta * step, false);
            long delay = holdTicks > 18 ? 45L : (holdTicks > 8 ? 70L : 110L);
            mainHandler.postDelayed(this, delay);
        }
    };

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
    private TextView txtHold2xBadge;
    private ProgressBar loadingSpinner;
    private TextView txtSaveBtn;
    private FrameStripView frameStripView;
    private final TextView[] speedButtons = new TextView[4];
    private static final float[] SPEED_VALUES = new float[]{0.25f, 0.5f, 0.75f, 1.0f};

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

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        applySystemBarInsets();
        loadPreferences();
        bindViews();
        setupListeners();
        updateFolderUI();
        updateFormatUI();
    }

    private void applySystemBarInsets() {
        View root = findViewById(R.id.rootLayout);
        if (root == null) return;
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            } else {
                v.setPadding(
                        insets.getSystemWindowInsetLeft(),
                        insets.getSystemWindowInsetTop(),
                        insets.getSystemWindowInsetRight(),
                        insets.getSystemWindowInsetBottom()
                );
            }
            return insets;
        });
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
        txtHold2xBadge = findViewById(R.id.txtHold2xBadge);
        loadingSpinner = findViewById(R.id.loadingSpinner);
        txtSaveBtn = findViewById(R.id.txtSaveBtn);
        frameStripView = findViewById(R.id.frameStripView);

        speedButtons[0] = findViewById(R.id.btnSpeed025);
        speedButtons[1] = findViewById(R.id.btnSpeed050);
        speedButtons[2] = findViewById(R.id.btnSpeed075);
        speedButtons[3] = findViewById(R.id.btnSpeed100);
        updateSpeedUI();

        videoTexture.setSurfaceTextureListener(this);

        frameStripView.setThumbnailProvider(new FrameStripView.ThumbnailProvider() {
            @Override
            public Bitmap getCachedThumbnail(long frameIndex) {
                return thumbCache.get(frameIndex);
            }

            @Override
            public void requestThumbnails(long centerFrame, int halfWindow, boolean exactCenter) {
                loadFilmstripThumbnails(centerFrame, halfWindow, exactCenter);
            }
        });

        frameStripView.setOnScrollListener((frameIndex, isSettled) -> {
            pausePlayback();
            currentFrameIndex = frameIndex;
            long targetMs = frameToMs(frameIndex);
            seekBar.setProgress((int) Math.min(seekBar.getMax(), frameIndex));
            updateLabelsForFrame(frameIndex, targetMs);

            long now = SystemClock.uptimeMillis();
            if (isSettled) {
                lastPreviewSeekAt = now;
                seekMediaPlayer(targetMs, true);
            } else if (now - lastPreviewSeekAt >= 55L) {
                lastPreviewSeekAt = now;
                seekMediaPlayer(targetMs, false);
            }
        });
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

        for (int i = 0; i < speedButtons.length; i++) {
            final float speed = SPEED_VALUES[i];
            speedButtons[i].setOnClickListener(v -> selectSpeed(speed));
        }

        btnPlayPause.setOnClickListener(v -> togglePlayPause());
        setupPreviewTouch();

        setupStepButton(findViewById(R.id.btnPrevFrame), -1);
        setupStepButton(findViewById(R.id.btnNextFrame), 1);

        seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                if (!fromUser || durationMs <= 0) return;
                pausePlayback();
                long targetFrame = Math.max(0L, Math.min(totalFrames - 1, progress));
                currentFrameIndex = targetFrame;
                long targetMs = frameToMs(targetFrame);
                updateLabelsForFrame(targetFrame, targetMs);
                frameStripView.setCurrentFrame(targetFrame, false);

                long now = SystemClock.uptimeMillis();
                if (now - lastPreviewSeekAt >= 55L) {
                    lastPreviewSeekAt = now;
                    seekMediaPlayer(targetMs, false);
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar bar) {
                isUserScrubbing = true;
                pausePlayback();
            }

            @Override
            public void onStopTrackingTouch(SeekBar bar) {
                isUserScrubbing = false;
                long targetMs = frameToMs(currentFrameIndex);
                seekMediaPlayer(targetMs, true);
                loadFilmstripThumbnails(currentFrameIndex, 5, true);
            }
        });

        findViewById(R.id.btnSaveFrame).setOnClickListener(v -> onSaveClicked());
    }

    private void setupPreviewTouch() {
        View stage = findViewById(R.id.previewStage);
        stage.setOnTouchListener((v, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    mainHandler.removeCallbacks(hold2xTask);
                    mainHandler.postDelayed(hold2xTask, 220L);
                    return true;
                case MotionEvent.ACTION_UP:
                    mainHandler.removeCallbacks(hold2xTask);
                    if (isHold2x) {
                        endHold2x(true);
                    } else {
                        togglePlayPause();
                    }
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    mainHandler.removeCallbacks(hold2xTask);
                    if (isHold2x) {
                        endHold2x(true);
                    }
                    return true;
            }
            return false;
        });
    }

    private void selectSpeed(float speed) {
        selectedSpeed = speed;
        updateSpeedUI();
        if (mediaPlayer != null && isPlaying && !isHold2x) {
            applyPlaybackSpeed(selectedSpeed);
        }
    }

    private void updateSpeedUI() {
        for (int i = 0; i < speedButtons.length; i++) {
            TextView btn = speedButtons[i];
            if (btn == null) continue;
            boolean active = Math.abs(SPEED_VALUES[i] - selectedSpeed) < 0.01f;
            btn.setBackgroundResource(active ? R.drawable.bg_speed_active : R.drawable.bg_speed_idle);
            btn.setTextColor(getResources().getColor(active ? R.color.accent_text : R.color.text_secondary, getTheme()));
        }
    }

    private void setupStepButton(View button, int delta) {
        button.setOnTouchListener((v, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    v.setPressed(true);
                    pausePlayback();
                    stepFrame(delta, true);
                    holdDelta = delta;
                    holdTicks = 0;
                    mainHandler.removeCallbacks(holdRepeatTask);
                    mainHandler.postDelayed(holdRepeatTask, 320L);
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    v.setPressed(false);
                    holdDelta = 0;
                    holdTicks = 0;
                    mainHandler.removeCallbacks(holdRepeatTask);
                    seekMediaPlayer(frameToMs(currentFrameIndex), true);
                    loadFilmstripThumbnails(currentFrameIndex, 5, true);
                    return true;
            }
            return false;
        });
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
                frameStripView.setTotalFrames(totalFrames);
                frameStripView.setCurrentFrame(0L, false);
                updateLabelsForFrame(0L, 0L);

                if (videoTexture.isAvailable()) {
                    initMediaPlayer();
                }
                loadFilmstripThumbnails(0L, 5, true);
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
            isSeeking = false;
            pendingSeekMs = -1L;
            mediaPlayer = new MediaPlayer();
            mediaPlayer.setDataSource(this, videoUri);
            mediaPlayer.setSurface(videoSurface);
            mediaPlayer.setOnSeekCompleteListener(mp -> {
                if (pendingSeekMs >= 0L) {
                    long nextMs = pendingSeekMs;
                    pendingSeekMs = -1L;
                    dispatchExactSeek(nextMs);
                } else {
                    isSeeking = false;
                }
            });
            mediaPlayer.setOnPreparedListener(mp -> {
                loadingSpinner.setVisibility(View.GONE);
                videoWidth = mp.getVideoWidth() > 0 ? mp.getVideoWidth() : videoWidth;
                videoHeight = mp.getVideoHeight() > 0 ? mp.getVideoHeight() : videoHeight;
                applyTextureTransform();
                applyVolume();
                seekMediaPlayer(frameToMs(currentFrameIndex), true);
            });
            mediaPlayer.setOnCompletionListener(mp -> {
                endHold2x(false);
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
            scaleY = viewRatio / videoRatio;
        } else {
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
            loadFilmstripThumbnails(currentFrameIndex, 5, true);
        } else {
            startPlaybackWithSpeed(selectedSpeed);
        }
    }

    private void startPlaybackWithSpeed(float speed) {
        if (mediaPlayer == null) return;
        try {
            if (!isPlaying) {
                mediaPlayer.start();
                isPlaying = true;
                btnPlayPause.setImageResource(R.drawable.ic_pause);
            }
            applyPlaybackSpeed(speed);
            mainHandler.removeCallbacks(playbackTicker);
            mainHandler.post(playbackTicker);
        } catch (Exception ignored) {
        }
    }

    private void applyPlaybackSpeed(float speed) {
        if (mediaPlayer == null) return;
        try {
            boolean shouldBePlaying = isPlaying;
            PlaybackParams params = mediaPlayer.getPlaybackParams();
            if (params == null) {
                params = new PlaybackParams();
            }
            params.setSpeed(speed);
            mediaPlayer.setPlaybackParams(params);
            // Guard against Android OEM MediaPlayers that auto-resume on setPlaybackParams
            if (!shouldBePlaying && mediaPlayer.isPlaying()) {
                mediaPlayer.pause();
            }
        } catch (Exception ignored) {
        }
    }

    private void endHold2x(boolean syncFrame) {
        mainHandler.removeCallbacks(hold2xTask);
        if (!isHold2x) return;
        isHold2x = false;
        if (txtHold2xBadge != null) {
            txtHold2xBadge.setVisibility(View.GONE);
        }
        if (wasPlayingBeforeHold) {
            applyPlaybackSpeed(selectedSpeed);
        } else {
            pausePlayback();
            if (syncFrame && mediaPlayer != null) {
                try {
                    long posMs = mediaPlayer.getCurrentPosition();
                    updatePositionUI(posMs, true);
                } catch (Exception ignored) {
                }
            }
        }
        wasPlayingBeforeHold = false;
    }

    private void pausePlayback() {
        mainHandler.removeCallbacks(hold2xTask);
        if (isHold2x) {
            isHold2x = false;
            wasPlayingBeforeHold = false;
            if (txtHold2xBadge != null) {
                txtHold2xBadge.setVisibility(View.GONE);
            }
        }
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

    private void stepFrame(int delta, boolean exactSeek) {
        if (durationMs <= 0) return;
        long target = Math.max(0L, Math.min(totalFrames - 1, currentFrameIndex + delta));
        currentFrameIndex = target;
        long ms = frameToMs(target);
        seekBar.setProgress((int) Math.min(seekBar.getMax(), target));
        frameStripView.setCurrentFrame(target, false);
        seekMediaPlayer(ms, exactSeek);
        updateLabelsForFrame(target, ms);
    }

    private void seekMediaPlayer(long ms, boolean exact) {
        if (mediaPlayer == null) return;
        long clamped = Math.max(0L, Math.min(durationMs, ms));
        if (isSeeking) {
            // Coalesce overlapping seeks: always keep only the latest target frame
            pendingSeekMs = clamped;
            return;
        }
        dispatchExactSeek(clamped);
    }

    private void dispatchExactSeek(long clampedMs) {
        if (mediaPlayer == null) {
            isSeeking = false;
            return;
        }
        try {
            isSeeking = true;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                // Always use SEEK_CLOSEST so preview never jumps 1-2s to a distant keyframe
                mediaPlayer.seekTo(clampedMs, MediaPlayer.SEEK_CLOSEST);
            } else {
                mediaPlayer.seekTo((int) clampedMs);
            }
        } catch (Exception ignored) {
            isSeeking = false;
        }
    }

    private void updatePositionUI(long posMs, boolean refreshExact) {
        long clampedMs = Math.max(0L, Math.min(durationMs, posMs));
        long frameIdx = Math.max(0L, Math.min(totalFrames - 1, Math.round((clampedMs / 1000.0) * videoFps)));
        currentFrameIndex = frameIdx;
        seekBar.setProgress((int) Math.min(seekBar.getMax(), frameIdx));
        frameStripView.setCurrentFrame(frameIdx, false);
        updateLabelsForFrame(frameIdx, clampedMs);
        if (refreshExact) {
            loadFilmstripThumbnails(frameIdx, 5, true);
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

    private void loadFilmstripThumbnails(long centerFrame, int halfWindow, boolean exactCenter) {
        if (videoUri == null || durationMs <= 0) return;
        final int gen = filmstripGen.incrementAndGet();

        thumbExecutor.execute(() -> {
            // Decode outward from center so visible active frame always paints first
            for (int dist = 0; dist <= halfWindow; dist++) {
                if (filmstripGen.get() != gen) return;
                if (dist == 0) {
                    decodeAndCacheThumb(centerFrame, exactCenter, gen);
                } else {
                    decodeAndCacheThumb(centerFrame - dist, false, gen);
                    if (filmstripGen.get() != gen) return;
                    decodeAndCacheThumb(centerFrame + dist, false, gen);
                }
            }
        });
    }

    private void decodeAndCacheThumb(long fIdx, boolean exact, int gen) {
        if (fIdx < 0 || fIdx >= totalFrames) return;
        if (!exact && thumbCache.get(fIdx) != null) return;

        long timeUs = frameToMs(fIdx) * 1000L;
        Bitmap bmp = null;
        synchronized (thumbRetrieverLock) {
            if (thumbRetriever == null) return;
            try {
                int opt = exact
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
            mainHandler.post(() -> {
                if (filmstripGen.get() == gen) {
                    frameStripView.refreshThumbnails();
                }
            });
        }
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
        holdDelta = 0;
        isSeeking = false;
        pendingSeekMs = -1L;
        isHold2x = false;
        wasPlayingBeforeHold = false;
        if (txtHold2xBadge != null) {
            txtHold2xBadge.setVisibility(View.GONE);
        }
        filmstripGen.incrementAndGet();
        mainHandler.removeCallbacks(hold2xTask);
        mainHandler.removeCallbacks(playbackTicker);
        mainHandler.removeCallbacks(holdRepeatTask);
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
