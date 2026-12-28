package com.framecut.extractor;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.util.LruCache;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.OverScroller;

public class FrameStripView extends View {

    public interface OnScrollListener {
        void onFrameScrolled(long frameIndex, boolean isSettled);
    }

    public interface ThumbnailProvider {
        Bitmap getCachedThumbnail(long frameIndex);
        void requestThumbnails(long centerFrame, int halfWindow, boolean exactCenter);
    }

    private final OverScroller scroller;
    private final int touchSlop;
    private final int minFlingVelocity;
    private final int maxFlingVelocity;

    private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint placeholderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bitmapPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint dimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tickPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Rect srcRect = new Rect();
    private final Rect dstRect = new Rect();
    private final RectF borderRect = new RectF();

    private long totalFrames = 1L;
    private double scrollFramePos = 0.0; // Continuous float frame index centered in the view
    private long lastReportedFrame = -1L;

    private float itemWidthPx;
    private float itemGapPx;
    private float stepPx;
    private float cornerRadiusPx;

    private VelocityTracker velocityTracker;
    private float downX;
    private float lastX;
    private boolean isDragging = false;
    private boolean isFlinging = false;
    private long lastScrollNotifyTime = 0L;

    private OnScrollListener scrollListener;
    private ThumbnailProvider thumbnailProvider;

    public FrameStripView(Context context) {
        this(context, null);
    }

    public FrameStripView(Context context, AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public FrameStripView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        float density = context.getResources().getDisplayMetrics().density;
        itemWidthPx = 56f * density;
        itemGapPx = 3f * density;
        stepPx = itemWidthPx + itemGapPx;
        cornerRadiusPx = 7f * density;

        scroller = new OverScroller(context);
        ViewConfiguration vc = ViewConfiguration.get(context);
        touchSlop = vc.getScaledTouchSlop();
        minFlingVelocity = vc.getScaledMinimumFlingVelocity();
        maxFlingVelocity = vc.getScaledMaximumFlingVelocity();

        bgPaint.setColor(0x00000000);
        placeholderPaint.setColor(0xFF132238);
        dimPaint.setColor(0x55060E1A);

        borderPaint.setColor(0xFF22C3E6);
        borderPaint.setStyle(Paint.Style.STROKE);
        borderPaint.setStrokeWidth(2.6f * density);

        tickPaint.setColor(0x8822C3E6);
        tickPaint.setStrokeWidth(1.5f * density);
    }

    public void setOnScrollListener(OnScrollListener listener) {
        this.scrollListener = listener;
    }

    public void setThumbnailProvider(ThumbnailProvider provider) {
        this.thumbnailProvider = provider;
    }

    public void setTotalFrames(long total) {
        this.totalFrames = Math.max(1L, total);
        this.scrollFramePos = clampFrame(this.scrollFramePos);
        this.lastReportedFrame = -1L;
        invalidate();
    }

    public void setCurrentFrame(long frameIndex, boolean notify) {
        if (!scroller.isFinished()) {
            scroller.abortAnimation();
            isFlinging = false;
        }
        double clamped = clampFrame(frameIndex);
        this.scrollFramePos = clamped;
        long rounded = Math.round(clamped);
        lastReportedFrame = rounded;
        invalidate();
        if (thumbnailProvider != null) {
            thumbnailProvider.requestThumbnails(rounded, getHalfVisibleCount() + 2, true);
        }
        if (notify && scrollListener != null) {
            scrollListener.onFrameScrolled(rounded, true);
        }
    }

    public void refreshThumbnails() {
        invalidate();
    }

    public long getCurrentFrame() {
        return Math.round(clampFrame(scrollFramePos));
    }

    private double clampFrame(double pos) {
        return Math.max(0.0, Math.min(Math.max(0L, totalFrames - 1L), pos));
    }

    private int getHalfVisibleCount() {
        int w = getWidth();
        if (w <= 0) return 4;
        return (int) Math.ceil((w / 2.0) / stepPx) + 1;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int width = getWidth();
        int height = getHeight();
        if (width <= 0 || height <= 0) return;

        float centerX = width / 2f;
        float topPad = height * 0.08f;
        float bottomPad = height * 0.08f;
        float activePad = height * 0.03f;

        long centerFrame = Math.round(scrollFramePos);
        int halfVisible = getHalfVisibleCount();
        long start = Math.max(0L, centerFrame - halfVisible);
        long end = Math.min(totalFrames - 1L, centerFrame + halfVisible);

        // Draw non-center thumbnails first
        for (long f = start; f <= end; f++) {
            float dx = (float) ((f - scrollFramePos) * stepPx);
            float left = centerX + dx - (itemWidthPx / 2f);
            float right = left + itemWidthPx;
            if (right < 0 || left > width) continue;

            boolean isCenter = (f == centerFrame);
            if (isCenter) continue;

            drawThumbnail(canvas, f, left, topPad, right, height - bottomPad, false);
        }

        // Draw center thumbnail slightly larger & un-dimmed
        if (centerFrame >= 0 && centerFrame < totalFrames) {
            float dx = (float) ((centerFrame - scrollFramePos) * stepPx);
            float halfW = (itemWidthPx * 1.09f) / 2f;
            float left = centerX + dx - halfW;
            float right = centerX + dx + halfW;
            drawThumbnail(canvas, centerFrame, left, activePad, right, height - activePad, true);
        }

        // Stationary cyan selection box centered in the strip
        float boxHalfW = (itemWidthPx * 1.12f) / 2f;
        float strokeInset = borderPaint.getStrokeWidth() / 2f;
        borderRect.set(
                centerX - boxHalfW + strokeInset,
                activePad + strokeInset,
                centerX + boxHalfW - strokeInset,
                height - activePad - strokeInset
        );
        canvas.drawRoundRect(borderRect, cornerRadiusPx, cornerRadiusPx, borderPaint);
    }

    private void drawThumbnail(Canvas canvas, long frameIndex, float left, float top, float right, float bottom, boolean isCenter) {
        int iLeft = Math.round(left);
        int iTop = Math.round(top);
        int iRight = Math.round(right);
        int iBottom = Math.round(bottom);
        dstRect.set(iLeft, iTop, iRight, iBottom);

        Bitmap bmp = (thumbnailProvider != null) ? thumbnailProvider.getCachedThumbnail(frameIndex) : null;
        if (bmp != null && !bmp.isRecycled()) {
            // Center-crop bitmap into thumbnail slot
            int bw = bmp.getWidth();
            int bh = bmp.getHeight();
            int dw = Math.max(1, iRight - iLeft);
            int dh = Math.max(1, iBottom - iTop);
            float bRatio = (float) bw / bh;
            float dRatio = (float) dw / dh;

            if (bRatio > dRatio) {
                int cropW = Math.max(1, Math.round(bh * dRatio));
                int sx = (bw - cropW) / 2;
                srcRect.set(sx, 0, sx + cropW, bh);
            } else {
                int cropH = Math.max(1, Math.round(bw / dRatio));
                int sy = (bh - cropH) / 2;
                srcRect.set(0, sy, bw, sy + cropH);
            }
            canvas.drawBitmap(bmp, srcRect, dstRect, bitmapPaint);
        } else {
            canvas.drawRect(dstRect, placeholderPaint);
        }

        if (!isCenter) {
            canvas.drawRect(dstRect, dimPaint);
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (totalFrames <= 1) return false;

        if (velocityTracker == null) {
            velocityTracker = VelocityTracker.obtain();
        }
        velocityTracker.addMovement(event);

        int action = event.getActionMasked();
        switch (action) {
            case MotionEvent.ACTION_DOWN:
                if (!scroller.isFinished()) {
                    scroller.abortAnimation();
                }
                isFlinging = false;
                isDragging = false;
                downX = event.getX();
                lastX = downX;
                if (getParent() != null) {
                    getParent().requestDisallowInterceptTouchEvent(true);
                }
                return true;

            case MotionEvent.ACTION_MOVE:
                float x = event.getX();
                float dx = x - lastX;
                if (!isDragging && Math.abs(x - downX) > touchSlop) {
                    isDragging = true;
                }
                if (isDragging) {
                    lastX = x;
                    double deltaFrames = -dx / stepPx;
                    scrollFramePos = clampFrame(scrollFramePos + deltaFrames);
                    notifyScroll(false);
                    invalidate();
                }
                return true;

            case MotionEvent.ACTION_UP:
                if (isDragging) {
                    velocityTracker.computeCurrentVelocity(1000, maxFlingVelocity);
                    float vx = velocityTracker.getXVelocity();
                    if (Math.abs(vx) > minFlingVelocity) {
                        // Scale fling smoothly so a quick swipe glides across ~10-120 frames
                        int startX = (int) Math.round(scrollFramePos * stepPx);
                        int maxScrollX = (int) Math.min(Integer.MAX_VALUE / 2, (totalFrames - 1L) * stepPx);
                        int flingVx = (int) Math.round(-vx * 1.15f);
                        scroller.fling(startX, 0, flingVx, 0, 0, maxScrollX, 0, 0);
                        isFlinging = true;
                        postInvalidateOnAnimation();
                    } else {
                        snapToNearestFrame();
                    }
                } else {
                    // Single tap jumps to tapped thumbnail
                    float centerX = getWidth() / 2f;
                    double tappedOffset = (event.getX() - centerX) / stepPx;
                    long target = Math.round(clampFrame(scrollFramePos + tappedOffset));
                    smoothScrollToFrame(target);
                }
                recycleVelocityTracker();
                isDragging = false;
                return true;

            case MotionEvent.ACTION_CANCEL:
                if (isDragging) {
                    snapToNearestFrame();
                }
                recycleVelocityTracker();
                isDragging = false;
                return true;
        }
        return super.onTouchEvent(event);
    }

    private void smoothScrollToFrame(long targetFrame) {
        long current = Math.round(scrollFramePos);
        if (targetFrame == current) return;
        int startX = (int) Math.round(scrollFramePos * stepPx);
        int endX = (int) Math.round(targetFrame * stepPx);
        scroller.startScroll(startX, 0, endX - startX, 0, 180);
        isFlinging = true;
        postInvalidateOnAnimation();
    }

    private void snapToNearestFrame() {
        long target = Math.round(clampFrame(scrollFramePos));
        scrollFramePos = target;
        invalidate();
        notifyScroll(true);
    }

    @Override
    public void computeScroll() {
        if (scroller.computeScrollOffset()) {
            double newPos = clampFrame(scroller.getCurrX() / stepPx);
            scrollFramePos = newPos;
            notifyScroll(false);
            postInvalidateOnAnimation();
        } else if (isFlinging) {
            isFlinging = false;
            snapToNearestFrame();
        }
    }

    private void notifyScroll(boolean isSettled) {
        long frame = Math.round(scrollFramePos);
        long now = android.os.SystemClock.uptimeMillis();

        if (isSettled) {
            lastReportedFrame = frame;
            lastScrollNotifyTime = now;
            if (thumbnailProvider != null) {
                thumbnailProvider.requestThumbnails(frame, getHalfVisibleCount() + 2, true);
            }
            if (scrollListener != null) {
                scrollListener.onFrameScrolled(frame, true);
            }
            return;
        }

        if (frame != lastReportedFrame) {
            lastReportedFrame = frame;
            if (scrollListener != null) {
                scrollListener.onFrameScrolled(frame, false);
            }
            if (thumbnailProvider != null && (now - lastScrollNotifyTime > 55)) {
                lastScrollNotifyTime = now;
                thumbnailProvider.requestThumbnails(frame, getHalfVisibleCount() + 1, false);
            }
        }
    }

    private void recycleVelocityTracker() {
        if (velocityTracker != null) {
            velocityTracker.recycle();
            velocityTracker = null;
        }
    }
}
