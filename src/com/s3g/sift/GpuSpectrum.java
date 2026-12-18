package com.s3g.sift;

import android.content.Context;
import android.graphics.SurfaceTexture;
import android.os.*;
import android.util.Log;
import android.view.*;

/** Android owns the two displays. wgpu presents only to this plot-sized texture. */
final class GpuSpectrum extends TextureView implements TextureView.SurfaceTextureListener {
    private static native long create(Surface surface);
    private static native void destroy(long handle);
    private static native boolean upload(long handle, int slot, byte[] data, int w, int h);
    private static native int draw(long handle, int w, int h, float[] params);

    private final FieldView field;
    private final HandlerThread thread = new HandlerThread("SIFT Vulkan");
    private final Handler worker;
    private boolean closed;
    boolean failed;
    private int generation;
    private Frame requested;
    volatile Frame presented;
    long textureFrames;
    // Access only from the render thread.
    private long handle;
    private SpectrumTiles.Image resident;
    private Occurrences.Search residentSearch;
    private Frame lookup;
    private static final byte[] EMPTY_HITS = {0, 0}, FULL_SHAPE = {(byte)255};
    static final class Frame {
        final SpectrumTiles.Image image;
        final SpectrumViewRange view;
        final Occurrences.Search search;
        final StereoLens lens;
        final int cutoff, revision, width, height;
        Frame(SpectrumTiles.Image image, SpectrumViewRange view, Occurrences.Search search, int cutoff, int w, int h, StereoLens lens) {
            this.lens = lens;
            this.image = image;
            this.view = view;
            this.search = search;
            this.cutoff = cutoff;
            revision = search == null ? 0 : search.reviewVersion;
            width = w;
            height = h;
        }
    }
    GpuSpectrum(Context c, FieldView field) {
        super(c);
        this.field = field;
        thread.start();
        worker = new Handler(thread.getLooper());
        setOpaque(true);
        try {
            System.loadLibrary("sift_gpu");
            setSurfaceTextureListener(this);
        } catch (UnsatisfiedLinkError ex) {
            failed = true;
            Log.w("SiftGPU", "Using Canvas", ex);
        }
    }
    private void reset() {
        if (handle != 0) destroy(handle);
        handle = 0;
        resident = null;
        residentSearch = null;
        lookup = null;
    }
    public void onSurfaceTextureAvailable(SurfaceTexture texture, int w, int h) {
        if (closed) return;
        textureFrames = 0;
        int token = ++generation;
        Surface surface = new Surface(texture);
        worker.post(() -> {
            reset();
            try { handle = create(surface); }
            finally { surface.release(); }
            boolean ok = handle != 0;
            post(() -> {
                if (closed || generation != token) return;
                failed = !ok;
                requested = null;
                if (!ok) field.gpuFailed();
                else field.invalidate();
            });
        });
    }
    public boolean onSurfaceTextureDestroyed(SurfaceTexture texture) {
        generation++;
        requested = null;
        presented = null;
        if (closed) return true;
        worker.post(() -> {
            reset();
            texture.release();
        });
        return false;
    }
    public void onSurfaceTextureSizeChanged(SurfaceTexture t, int w, int h) {
        requested = null;
        field.invalidate();
    }
    public void onSurfaceTextureUpdated(SurfaceTexture t) {
        textureFrames++;
        field.invalidate();
    }
    void close() {
        closed = true;
        generation++;
        worker.removeCallbacksAndMessages(DRAW);
        worker.post(this::reset);
        thread.quitSafely();
    }
    void clearFrame() {
        requested = null;
        presented = null;
        worker.removeCallbacksAndMessages(DRAW);
    }
    private static final Object DRAW = new Object();
    boolean present(SpectrumTiles.Image image, SpectrumViewRange view, Occurrences.Search search, int cutoff, StereoLens lens) {
        if (failed || closed || !isAvailable() || getWidth() <= 0 || getHeight() <= 0) return false;
        Frame old = requested;
        if (old == null || old.image != image || old.view != view || old.search != search || old.cutoff != cutoff || old.lens != lens
            || old.revision != (search == null ? 0 : search.reviewVersion)
            || old.width != getWidth() || old.height != getHeight()) {
            int token = generation;
            Frame next = new Frame(image, view, search, cutoff, getWidth(), getHeight(), lens);
            requested = next;
            worker.removeCallbacksAndMessages(DRAW);
            worker.postAtTime(() -> {
                if (handle == 0) return;
                int status = render(next);
                post(() -> {
                    if (closed || generation != token || requested != next) return;
                    if (status < 0) {
                        failed = true;
                        field.gpuFailed();
                    } else if (status == 0) {
                        requested = null;
                        field.postInvalidateDelayed(20);
                    } else {
                        presented = next;
                        field.invalidate();
                    }
                });
            }, DRAW, SystemClock.uptimeMillis());
        }
        Frame front = presented;
        return textureFrames > 0 && front != null && front.image == image;
    }
    private int render(Frame f) {
        SpectrumTiles.Image im = f.image;
        if (im != resident) {
            if (!upload(handle,0,im.data,im.bins,im.columns)) return -1;
            resident = im;
        }
        Occurrences.Search search = f.search;
        if (lookup == null || search != residentSearch) {
            int size = search == null ? 1 : search.maskSize;
            if (!upload(handle,2,search == null ? FULL_SHAPE : search.mask,size,size)) return -1;
        }
        if (lookup == null || search != residentSearch || (search != null &&
            (f.view.from != lookup.view.from || f.view.to != lookup.view.to || f.width != lookup.width ||
            f.revision != lookup.revision || f.lens.filters() != lookup.lens.filters()))) {
            byte[] columns = search == null ? EMPTY_HITS : search.columns(f.view,f.width,f.lens.filters());
            if (!upload(handle,1,columns,columns.length / 2,1)) return -1;
        }
        lookup = f;
        residentSearch = search;
        SpectralRegion shape = search == null ? null : search.shape;
        return draw(handle,f.width,f.height,new float[]{
            (f.view.from - im.center) / im.step, (f.view.to - f.view.from) / (float)im.step,
            (float)f.view.low, (float)(f.view.high - f.view.low), f.width, f.height,
            shape == null ? 0 : shape.low, shape == null ? 1 : shape.high, f.cutoff, 0, im.mode.ordinal(), f.lens.low * 128 + f.lens.high
        });
    }
}
