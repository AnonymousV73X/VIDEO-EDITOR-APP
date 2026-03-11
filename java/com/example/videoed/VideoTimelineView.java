package com.example.videoed;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.MotionEvent;
import android.view.View;

import java.util.ArrayList;
import java.util.List;

public class VideoTimelineView extends View {

    // Handle is a vertical bar. Its INNER edge defines start/end time.
    // LEFT  handle:  outer=0,        inner=hW      at rest → 0 ms
    // RIGHT handle:  inner=W-hW,     outer=W       at rest → durMs
    // Thumbnails fill [hW .. W-hW]
    // startInner and endInner are the inner edges (where selection begins/ends).

    private static final float HW_DP = 18f;  // handle width
    private static final float CR_DP =  7f;  // corner radius
    private static final float MIN_INNER_GAP_DP = 4f; // absolute minimum px between inner edges

    private float hW, cR, minGap;

    private float startInner = -1; // inner-right edge of left handle
    private float endInner   = -1; // inner-left  edge of right handle
    private float playX      = -1;

    private int dragging = 0; // 1=left 2=right 3=play
    private int durMs    = 0;

    private List<Bitmap> thumbs = new ArrayList<>();

    private final Paint pBg  = new Paint(), pDim = new Paint(),
            pBar = new Paint(Paint.ANTI_ALIAS_FLAG),
            pGrip= new Paint(Paint.ANTI_ALIAS_FLAG),
            pBmp = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Path  path = new Path();
    private final RectF rD   = new RectF(), rC = new RectF();

    public interface OnTimelineChangeListener {
        void onTimeChanged(int startMs, int endMs, int playMs,
                           boolean draggingHandles, boolean draggingPlayhead);
    }
    private OnTimelineChangeListener listener;

    public VideoTimelineView(Context ctx, AttributeSet attrs) {
        super(ctx, attrs);
        float dp = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 1,
                ctx.getResources().getDisplayMetrics());
        hW     = HW_DP             * dp;
        cR     = CR_DP             * dp;
        minGap = MIN_INNER_GAP_DP  * dp;

        pBg.setColor(0xFF1A1A1A);  pBg.setStyle(Paint.Style.FILL);
        pDim.setColor(0xBB000000); pDim.setStyle(Paint.Style.FILL);
        pBar.setColor(0xFFFFFFFF); pBar.setStyle(Paint.Style.FILL);
        pGrip.setColor(0xFF888888);pGrip.setStyle(Paint.Style.STROKE);
        pGrip.setStrokeWidth(2 * dp); pGrip.setStrokeCap(Paint.Cap.ROUND);
        setLayerType(LAYER_TYPE_HARDWARE, null);
    }

    // Called once when view size is known
    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        if (w > 0 && startInner < 0) {
            startInner = hW;
            endInner   = w - hW;
            playX      = w / 2f;
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth(), h = getHeight();
        if (w == 0 || h == 0) return;

        canvas.drawRect(0, 0, w, h, pBg);

        // Thumbnails: only between the two inner edges at rest [hW .. W-hW]
        if (!thumbs.isEmpty()) {
            float thumbL = hW, thumbR = w - hW, stripW = thumbR - thumbL;
            float cw = stripW / thumbs.size();
            for (int i = 0; i < thumbs.size(); i++) {
                Bitmap b = thumbs.get(i);
                if (b == null || b.isRecycled()) continue;
                float cl = thumbL + i * cw;
                float sc = Math.max(cw / b.getWidth(), (float) h / b.getHeight());
                float dw = b.getWidth() * sc, dh = b.getHeight() * sc;
                rD.set(cl+(cw-dw)/2f, (h-dh)/2f, cl+(cw+dw)/2f, (h+dh)/2f);
                rC.set(cl, 0, cl+cw, h);
                canvas.save(); canvas.clipRect(rC);
                canvas.drawBitmap(b, null, rD, pBmp);
                canvas.restore();
            }
        }

        // Dim: left of selection inner edge, right of selection inner edge
        if (startInner > hW)    canvas.drawRect(hW, 0, startInner, h, pDim);
        if (endInner   < w-hW)  canvas.drawRect(endInner, 0, w-hW, h, pDim);

        // Left handle: from (startInner-hW) to startInner, rounded outer-left corners
        drawBar(canvas, startInner - hW, startInner, h, true);

        // Right handle: from endInner to (endInner+hW), rounded outer-right corners
        drawBar(canvas, endInner, endInner + hW, h, false);
    }

    private void drawBar(Canvas canvas, float l, float r, int h, boolean roundLeft) {
        path.reset();
        if (roundLeft) {
            // rounded top-left, bottom-left; square top-right, bottom-right
            path.moveTo(l + cR, 0);
            path.lineTo(r, 0); path.lineTo(r, h); path.lineTo(l + cR, h);
            path.quadTo(l, h, l, h - cR);
            path.lineTo(l, cR);
            path.quadTo(l, 0, l + cR, 0);
        } else {
            // square top-left, bottom-left; rounded top-right, bottom-right
            path.moveTo(l, 0);
            path.lineTo(r - cR, 0); path.quadTo(r, 0, r, cR);
            path.lineTo(r, h - cR); path.quadTo(r, h, r - cR, h);
            path.lineTo(l, h);
        }
        path.close();
        canvas.drawPath(path, pBar);
        // Grip lines
        float cx = (l+r)/2f, cy = h/2f, lw = hW*0.30f, gap = hW*0.28f;
        for (int i = -1; i <= 1; i++)
            canvas.drawLine(cx-lw, cy+i*gap, cx+lw, cy+i*gap, pGrip);
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        if (!isEnabled()) return true;
        int   w = getWidth();
        float x = Math.max(0, Math.min(ev.getX(), w));

        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                float dL = Math.abs(x - startInner); // distance to left handle inner edge
                float dR = Math.abs(x - endInner);   // distance to right handle inner edge
                float zone = hW * 2f;
                if (dL < zone && dL <= dR)     dragging = 1;
                else if (dR < zone)            dragging = 2;
                else { dragging = 3; playX = clampPlay(x); }
                fire(); invalidate();
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                if (dragging == 1) {
                    startInner = Math.max(hW, Math.min(x, endInner - minGap));
                    playX = clampPlay(playX);
                } else if (dragging == 2) {
                    endInner = Math.max(startInner + minGap, Math.min(x, w - hW));
                    playX = clampPlay(playX);
                } else if (dragging == 3) {
                    playX = clampPlay(x);
                }
                fire(); invalidate();
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                dragging = 0; invalidate();
                return true;
        }
        return false;
    }

    private float clampPlay(float x) {
        return Math.max(startInner, Math.min(x, endInner));
    }

    // ── Public API ────────────────────────────────────────────────────

    public void setDuration(int ms) {
        durMs = ms;
        int w = getWidth();
        if (w > 0) {
            startInner = hW;
            endInner   = w - hW;
            playX      = w / 2f;
        } else {
            startInner = -1; endInner = -1; playX = -1;
        }
        fire(); invalidate();
    }

    public void setThumbnails(List<Bitmap> list) {
        thumbs = list;
        invalidate();
    }

    public void setOnTimelineChangeListener(OnTimelineChangeListener l) { listener = l; }

    // Time getters — map inner edges of strip [hW .. W-hW] to [0 .. durMs]
    public int getStartTimeMs()    { return innerToMs(startInner); }
    public int getEndTimeMs()      { int w=getWidth(); return (endInner>=w-hW) ? durMs : innerToMs(endInner); }
    public int getPlayheadTimeMs() { return innerToMs(playX); }

    private int innerToMs(float px) {
        int w = getWidth(); if (w<=0||durMs==0) return 0;
        float strip = w - 2*hW;
        return (int) Math.max(0, Math.min((px - hW) / strip * durMs, durMs));
    }

    public void setPlayheadMs(int ms) {
        int w = getWidth(); if (w<=0||durMs==0) return;
        float strip = w - 2*hW;
        playX = clampPlay(hW + (float)ms/durMs*strip);
        invalidate();
    }

    public void snapStartToPlayhead() {
        startInner = Math.max(hW, Math.min(playX, endInner - minGap));
        fire(); invalidate();
    }

    public void snapEndToPlayhead() {
        int w = getWidth();
        endInner = Math.max(startInner + minGap, Math.min(playX, w - hW));
        fire(); invalidate();
    }

    public void nudgeStart(int ms) {
        int w = getWidth(); if (w<=0||durMs==0) return;
        float strip = w - 2*hW;
        startInner = Math.max(hW, Math.min(startInner + (float)ms/durMs*strip, endInner - minGap));
        fire(); invalidate();
    }

    public void nudgeEnd(int ms) {
        int w = getWidth(); if (w<=0||durMs==0) return;
        float strip = w - 2*hW;
        endInner = Math.max(startInner + minGap, Math.min(endInner + (float)ms/durMs*strip, w - hW));
        fire(); invalidate();
    }

    private void fire() {
        if (listener != null)
            listener.onTimeChanged(getStartTimeMs(), getEndTimeMs(), getPlayheadTimeMs(),
                    dragging==1||dragging==2, dragging==3);
    }
}