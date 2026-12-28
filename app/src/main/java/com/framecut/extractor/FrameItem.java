package com.framecut.extractor;

import android.graphics.Bitmap;
import java.io.File;

public class FrameItem {
    public final int index;
    public final long timeUs;
    public final File file;
    public final String filename;
    public final String mimeType;
    public final Bitmap thumb;
    public boolean selected;

    public FrameItem(int index, long timeUs, File file, String filename, String mimeType, Bitmap thumb) {
        this.index = index;
        this.timeUs = timeUs;
        this.file = file;
        this.filename = filename;
        this.mimeType = mimeType;
        this.thumb = thumb;
        this.selected = false;
    }

    public String getFormattedTime() {
        long totalMs = Math.max(0L, timeUs / 1000L);
        long minutes = totalMs / 60000L;
        long seconds = (totalMs % 60000L) / 1000L;
        long ms = totalMs % 1000L;
        return String.format("%02d:%02d.%03d", minutes, seconds, ms);
    }

    public String getFormattedIndex() {
        return String.format("#%04d", index + 1);
    }
}
