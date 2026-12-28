package com.framecut.extractor;

import android.app.Activity;
import android.app.Dialog;
import android.content.ContentResolver;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.view.View;
import android.view.Window;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public class MainActivity extends Activity {

    private static final int REQ_PICK_VIDEO = 1001;
    private static final int REQ_PICK_FOLDER = 1002;
    private static final int THUMB_MAX_WIDTH = 280;

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final List<FrameItem> frames = new ArrayList<>();
    private final AtomicBoolean cancelRequested = new AtomicBoolean(false);

    private FrameAdapter adapter;
    private Uri selectedVideoUri;
    private Uri saveFolderTreeUri;
    private String videoDisplayName = "video";
    private long videoDurationMs = 0L;
    private int videoWidth = 0;
    private int videoHeight = 0;
    private boolean isBusy = false;
    private List<FrameItem> pendingSaveList = null;

    // Views
    private LinearLayout emptyState;
    private LinearLayout workspace;
    private LinearLayout progressWrap;
    private LinearLayout selectionBar;
    private LinearLayout saveBar;
    private Button btnSelectFolder;
    private Button btnExtract;
    private Button btnStop;
    private Button btnSaveSelected;
    private Button btnSaveAll;
    private TextView txtVideoName;
    private TextView txtVideoMeta;
    private TextView txtFolderStatus;
    private TextView txtProgress;
    private TextView txtSelectionCount;
    private ProgressBar progressBar;
    private Spinner spinnerFps;
    private Spinner spinnerFormat;
    private GridView gridFrames;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        bindViews();
        setupSpinners();
        setupListeners();
    }

    private void bindViews() {
        emptyState = findViewById(R.id.emptyState);
        workspace = findViewById(R.id.workspace);
        progressWrap = findViewById(R.id.progressWrap);
        selectionBar = findViewById(R.id.selectionBar);
        saveBar = findViewById(R.id.saveBar);
        btnSelectFolder = findViewById(R.id.btnSelectFolder);
        btnExtract = findViewById(R.id.btnExtract);
        btnStop = findViewById(R.id.btnStop);
        btnSaveSelected = findViewById(R.id.btnSaveSelected);
        btnSaveAll = findViewById(R.id.btnSaveAll);
        txtVideoName = findViewById(R.id.txtVideoName);
        txtVideoMeta = findViewById(R.id.txtVideoMeta);
        txtFolderStatus = findViewById(R.id.txtFolderStatus);
        txtProgress = findViewById(R.id.txtProgress);
        txtSelectionCount = findViewById(R.id.txtSelectionCount);
        progressBar = findViewById(R.id.progressBar);
        spinnerFps = findViewById(R.id.spinnerFps);
        spinnerFormat = findViewById(R.id.spinnerFormat);
        gridFrames = findViewById(R.id.gridFrames);

        adapter = new FrameAdapter(this, frames, this::showPreviewDialog);
        gridFrames.setAdapter(adapter);
    }

    private void setupSpinners() {
        String[] fpsOptions = new String[]{
                "1 fps", "2 fps", "5 fps", "10 fps", "15 fps", "24 fps (All)", "30 fps (All)", "Every 2 sec"
        };
        ArrayAdapter<String> fpsAdapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, fpsOptions);
        fpsAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinnerFps.setAdapter(fpsAdapter);
        spinnerFps.setSelection(1); // default 2 fps on mobile for instant speed; user can pick 24/30 fps

        String[] formatOptions = new String[]{"PNG (Lossless)", "JPEG (92%)", "WebP (90%)"};
        ArrayAdapter<String> fmtAdapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, formatOptions);
        fmtAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinnerFormat.setAdapter(fmtAdapter);
        spinnerFormat.setSelection(0);
    }

    private void setupListeners() {
        findViewById(R.id.btnChooseVideo).setOnClickListener(v -> openVideoPicker());
        findViewById(R.id.btnPickVideoTop).setOnClickListener(v -> openVideoPicker());
        btnSelectFolder.setOnClickListener(v -> openFolderPicker());

        btnExtract.setOnClickListener(v -> startExtraction());
        btnStop.setOnClickListener(v -> {
            cancelRequested.set(true);
            btnStop.setEnabled(false);
        });

        gridFrames.setOnItemClickListener((parent, view, position, id) -> {
            if (position >= 0 && position < frames.size()) {
                FrameItem item = frames.get(position);
                item.selected = !item.selected;
                adapter.notifyDataSetChanged();
                updateSelectionUI();
            }
        });

        findViewById(R.id.btnSelectAll).setOnClickListener(v -> {
            for (FrameItem item : frames) item.selected = true;
            adapter.notifyDataSetChanged();
            updateSelectionUI();
        });

        findViewById(R.id.btnClear).setOnClickListener(v -> {
            for (FrameItem item : frames) item.selected = false;
            adapter.notifyDataSetChanged();
            updateSelectionUI();
        });

        findViewById(R.id.btnInvert).setOnClickListener(v -> {
            for (FrameItem item : frames) item.selected = !item.selected;
            adapter.notifyDataSetChanged();
            updateSelectionUI();
        });

        btnSaveSelected.setOnClickListener(v -> {
            List<FrameItem> selected = new ArrayList<>();
            for (FrameItem item : frames) {
                if (item.selected) selected.add(item);
            }
            if (!selected.isEmpty()) {
                requestSaveFrames(selected);
            }
        });

        btnSaveAll.setOnClickListener(v -> {
            if (!frames.isEmpty()) {
                requestSaveFrames(new ArrayList<>(frames));
            }
        });
    }

    private void openVideoPicker() {
        if (isBusy) {
            Toast.makeText(this, "Please wait for the current task to finish.", Toast.LENGTH_SHORT).show();
            return;
        }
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
            pendingSaveList = null;
            return;
        }

        Uri uri = data.getData();
        if (requestCode == REQ_PICK_VIDEO) {
            loadVideo(uri);
        } else if (requestCode == REQ_PICK_FOLDER) {
            saveFolderTreeUri = uri;
            int flags = data.getFlags() & (Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            try {
                getContentResolver().takePersistableUriPermission(uri, flags);
            } catch (Exception ignored) {
            }
            updateFolderUI();
            if (pendingSaveList != null && !pendingSaveList.isEmpty()) {
                List<FrameItem> toSave = pendingSaveList;
                pendingSaveList = null;
                saveFramesToFolder(toSave);
            } else {
                Toast.makeText(this, "Save folder selected!", Toast.LENGTH_SHORT).show();
            }
        }
    }

    private void updateFolderUI() {
        if (saveFolderTreeUri != null) {
            String docId = DocumentsContract.getTreeDocumentId(saveFolderTreeUri);
            String label = docId;
            int slash = docId.lastIndexOf('/');
            int colon = docId.lastIndexOf(':');
            int cut = Math.max(slash, colon);
            if (cut >= 0 && cut + 1 < docId.length()) {
                label = docId.substring(cut + 1);
            }
            btnSelectFolder.setBackgroundResource(R.drawable.bg_btn_folder_active);
            btnSelectFolder.setText(label.length() > 12 ? label.substring(0, 12) + "\u2026" : label);
            txtFolderStatus.setText("Save folder: " + label);
        } else {
            btnSelectFolder.setBackgroundResource(R.drawable.bg_btn_secondary);
            btnSelectFolder.setText(R.string.select_folder);
            txtFolderStatus.setText("Save folder: Not selected");
        }
    }

    private String queryDisplayName(Uri uri) {
        String name = "video";
        try (Cursor cursor = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) {
                    name = cursor.getString(idx);
                }
            }
        } catch (Exception ignored) {
        }
        return name;
    }

    private void loadVideo(Uri uri) {
        clearFrames();
        selectedVideoUri = uri;
        videoDisplayName = queryDisplayName(uri);
        txtVideoName.setText(videoDisplayName);
        txtVideoMeta.setText("Reading video info\u2026");

        emptyState.setVisibility(View.GONE);
        workspace.setVisibility(View.VISIBLE);

        executor.execute(() -> {
            MediaMetadataRetriever retriever = new MediaMetadataRetriever();
            try {
                retriever.setDataSource(this, uri);
                String durStr = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
                String wStr = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH);
                String hStr = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT);
                videoDurationMs = durStr != null ? Long.parseLong(durStr) : 0L;
                videoWidth = wStr != null ? Integer.parseInt(wStr) : 0;
                videoHeight = hStr != null ? Integer.parseInt(hStr) : 0;

                mainHandler.post(() -> {
                    String meta = String.format("%d\u00D7%d  \u2022  %.1f sec", videoWidth, videoHeight, videoDurationMs / 1000.0);
                    txtVideoMeta.setText(meta);
                });
            } catch (Exception e) {
                mainHandler.post(() -> {
                    txtVideoMeta.setText("Could not read metadata");
                    Toast.makeText(this, "Error reading video: " + e.getMessage(), Toast.LENGTH_LONG).show();
                });
            } finally {
                try {
                    retriever.release();
                } catch (Exception ignored) {
                }
            }
        });
    }

    private long getStepMs() {
        switch (spinnerFps.getSelectedItemPosition()) {
            case 0: return 1000L;  // 1 fps
            case 1: return 500L;   // 2 fps
            case 2: return 200L;   // 5 fps
            case 3: return 100L;   // 10 fps
            case 4: return 67L;    // 15 fps
            case 5: return 42L;    // 24 fps
            case 6: return 33L;    // 30 fps
            case 7: return 2000L;  // every 2 sec
            default: return 500L;
        }
    }

    private String getFormatMime() {
        switch (spinnerFormat.getSelectedItemPosition()) {
            case 1: return "image/jpeg";
            case 2: return "image/webp";
            default: return "image/png";
        }
    }

    private String getFormatExtension() {
        switch (spinnerFormat.getSelectedItemPosition()) {
            case 1: return "jpg";
            case 2: return "webp";
            default: return "png";
        }
    }

    private Bitmap.CompressFormat getCompressFormat() {
        switch (spinnerFormat.getSelectedItemPosition()) {
            case 1: return Bitmap.CompressFormat.JPEG;
            case 2:
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    return Bitmap.CompressFormat.WEBP_LOSSY;
                } else {
                    return Bitmap.CompressFormat.WEBP;
                }
            default: return Bitmap.CompressFormat.PNG;
        }
    }

    private int getCompressQuality() {
        switch (spinnerFormat.getSelectedItemPosition()) {
            case 1: return 92;
            case 2: return 90;
            default: return 100;
        }
    }

    private String getPrefix() {
        String base = videoDisplayName.replaceAll("\\.[^.]+$", "");
        base = base.replaceAll("[^a-zA-Z0-9_-]+", "_");
        if (base.length() > 20) base = base.substring(0, 20);
        return base.isEmpty() ? "frame" : base;
    }

    private void clearFrames() {
        for (FrameItem item : frames) {
            if (item.thumb != null && !item.thumb.isRecycled()) {
                item.thumb.recycle();
            }
            if (item.file != null && item.file.exists()) {
                item.file.delete();
            }
        }
        frames.clear();
        if (adapter != null) {
            adapter.notifyDataSetChanged();
        }
        selectionBar.setVisibility(View.GONE);
        saveBar.setVisibility(View.GONE);
        updateSelectionUI();
    }

    private void startExtraction() {
        if (selectedVideoUri == null || isBusy) return;

        clearFrames();
        cancelRequested.set(false);
        isBusy = true;

        btnExtract.setEnabled(false);
        btnStop.setVisibility(View.VISIBLE);
        btnStop.setEnabled(true);
        progressWrap.setVisibility(View.VISIBLE);
        selectionBar.setVisibility(View.VISIBLE);
        saveBar.setVisibility(View.VISIBLE);
        progressBar.setProgress(0);

        final long stepMs = getStepMs();
        final String mime = getFormatMime();
        final String ext = getFormatExtension();
        final Bitmap.CompressFormat compressFormat = getCompressFormat();
        final int quality = getCompressQuality();
        final String prefix = getPrefix();

        final File cacheDir = new File(getCacheDir(), "frames");
        if (!cacheDir.exists()) cacheDir.mkdirs();

        executor.execute(() -> {
            MediaMetadataRetriever retriever = new MediaMetadataRetriever();
            try {
                retriever.setDataSource(this, selectedVideoUri);
                long dur = videoDurationMs;
                if (dur <= 0) {
                    String durStr = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
                    dur = durStr != null ? Long.parseLong(durStr) : 0L;
                }
                if (dur <= 0) {
                    mainHandler.post(() -> Toast.makeText(this, "Could not determine video duration.", Toast.LENGTH_LONG).show());
                    return;
                }

                List<Long> timestampsUs = new ArrayList<>();
                for (long ms = 0; ms <= dur; ms += stepMs) {
                    timestampsUs.add(ms * 1000L);
                    if (timestampsUs.size() >= 1200) break;
                }

                int total = timestampsUs.size();
                for (int i = 0; i < total; i++) {
                    if (cancelRequested.get()) break;

                    long timeUs = timestampsUs.get(i);
                    Bitmap full = retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST);
                    if (full == null) {
                        full = retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
                    }
                    if (full == null) continue;

                    String filename = String.format("%s_%04d.%s", prefix, i + 1, ext);
                    File outFile = new File(cacheDir, filename);
                    try (FileOutputStream fos = new FileOutputStream(outFile)) {
                        full.compress(compressFormat, quality, fos);
                    }

                    int thumbW = Math.min(THUMB_MAX_WIDTH, full.getWidth());
                    int thumbH = Math.max(1, Math.round((float) full.getHeight() * thumbW / full.getWidth()));
                    Bitmap thumb = Bitmap.createScaledBitmap(full, thumbW, thumbH, true);
                    if (thumb != full) {
                        full.recycle();
                    }

                    FrameItem item = new FrameItem(i, timeUs, outFile, filename, mime, thumb);
                    int done = i + 1;
                    int pct = Math.round((done * 100f) / total);

                    mainHandler.post(() -> {
                        frames.add(item);
                        adapter.notifyDataSetChanged();
                        progressBar.setProgress(pct);
                        txtProgress.setText("Extracting frame " + done + " / " + total + " (" + pct + "%)");
                        updateSelectionUI();
                    });
                }

                boolean stopped = cancelRequested.get();
                mainHandler.post(() -> {
                    String msg = stopped ? "Stopped at " + frames.size() + " frames." : "Extracted " + frames.size() + " frames!";
                    Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
                });
            } catch (Exception e) {
                mainHandler.post(() -> Toast.makeText(this, "Extraction error: " + e.getMessage(), Toast.LENGTH_LONG).show());
            } finally {
                try {
                    retriever.release();
                } catch (Exception ignored) {
                }
                mainHandler.post(() -> {
                    isBusy = false;
                    btnExtract.setEnabled(true);
                    btnStop.setVisibility(View.GONE);
                    progressWrap.setVisibility(View.GONE);
                    updateSelectionUI();
                });
            }
        });
    }

    private void updateSelectionUI() {
        int selectedCount = 0;
        for (FrameItem item : frames) {
            if (item.selected) selectedCount++;
        }
        int total = frames.size();
        txtSelectionCount.setText(selectedCount + " of " + total + " selected");
        btnSaveSelected.setText("Save Selected (" + selectedCount + ")");
        btnSaveAll.setText("Save All (" + total + ")");
        btnSaveSelected.setEnabled(selectedCount > 0 && !isBusy);
        btnSaveAll.setEnabled(total > 0 && !isBusy);
    }

    private void requestSaveFrames(List<FrameItem> list) {
        if (isBusy) return;
        if (saveFolderTreeUri == null) {
            pendingSaveList = list;
            Toast.makeText(this, "Choose a folder to save your frames.", Toast.LENGTH_SHORT).show();
            openFolderPicker();
            return;
        }
        saveFramesToFolder(list);
    }

    private void saveFramesToFolder(List<FrameItem> list) {
        if (saveFolderTreeUri == null || list.isEmpty()) return;

        isBusy = true;
        progressWrap.setVisibility(View.VISIBLE);
        progressBar.setProgress(0);
        updateSelectionUI();

        executor.execute(() -> {
            int saved = 0;
            int total = list.size();
            try {
                ContentResolver resolver = getContentResolver();
                Uri parentDocUri = DocumentsContract.buildDocumentUriUsingTree(
                        saveFolderTreeUri,
                        DocumentsContract.getTreeDocumentId(saveFolderTreeUri)
                );

                byte[] buffer = new byte[16384];
                for (int i = 0; i < total; i++) {
                    FrameItem item = list.get(i);
                    Uri created = DocumentsContract.createDocument(resolver, parentDocUri, item.mimeType, item.filename);
                    if (created == null) {
                        throw new IllegalStateException("Could not create " + item.filename);
                    }
                    try (InputStream in = new FileInputStream(item.file);
                         OutputStream out = resolver.openOutputStream(created)) {
                        if (out == null) throw new IllegalStateException("Could not write " + item.filename);
                        int read;
                        while ((read = in.read(buffer)) != -1) {
                            out.write(buffer, 0, read);
                        }
                    }
                    saved++;
                    int pct = Math.round((saved * 100f) / total);
                    int done = saved;
                    mainHandler.post(() -> {
                        progressBar.setProgress(pct);
                        txtProgress.setText("Saving " + done + " / " + total + " (" + pct + "%)");
                    });
                }

                int finalSaved = saved;
                mainHandler.post(() -> Toast.makeText(this, "Saved " + finalSaved + " frame(s) to selected folder!", Toast.LENGTH_LONG).show());
            } catch (Exception e) {
                mainHandler.post(() -> Toast.makeText(this, "Save failed: " + e.getMessage(), Toast.LENGTH_LONG).show());
            } finally {
                mainHandler.post(() -> {
                    isBusy = false;
                    progressWrap.setVisibility(View.GONE);
                    updateSelectionUI();
                });
            }
        });
    }

    private void showPreviewDialog(FrameItem item) {
        Dialog dialog = new Dialog(this);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setContentView(R.layout.dialog_preview);

        TextView title = dialog.findViewById(R.id.txtPreviewTitle);
        ImageView img = dialog.findViewById(R.id.imgPreview);
        Button btnToggle = dialog.findViewById(R.id.btnPreviewToggle);
        Button btnSave = dialog.findViewById(R.id.btnPreviewSave);
        Button btnClose = dialog.findViewById(R.id.btnClosePreview);

        title.setText(item.getFormattedIndex() + "  \u2022  " + item.getFormattedTime());
        Bitmap full = BitmapFactory.decodeFile(item.file.getAbsolutePath());
        img.setImageBitmap(full != null ? full : item.thumb);
        btnToggle.setText(item.selected ? "Deselect Frame" : "Select Frame");

        btnToggle.setOnClickListener(v -> {
            item.selected = !item.selected;
            btnToggle.setText(item.selected ? "Deselect Frame" : "Select Frame");
            adapter.notifyDataSetChanged();
            updateSelectionUI();
        });

        btnSave.setOnClickListener(v -> {
            List<FrameItem> single = new ArrayList<>();
            single.add(item);
            dialog.dismiss();
            requestSaveFrames(single);
        });

        btnClose.setOnClickListener(v -> dialog.dismiss());
        dialog.show();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        cancelRequested.set(true);
        executor.shutdownNow();
        clearFrames();
    }
}
