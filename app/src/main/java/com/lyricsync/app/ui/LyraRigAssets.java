package com.lyricsync.app.ui;

import android.content.Context;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Rect;
import android.graphics.RectF;

import com.lyricsync.app.R;
import com.lyricsync.app.util.AppLog;

/**
 * Shared decoded rig textures for the layered DeepSeek-chan mascot.
 * <p>
 * Decoded once per process at 1:1 pixel resolution from {@code drawable-nodpi/} and shared
 * across every mascot surface (overlay button, floating bubble, chat header, greeting
 * portrait, full-screen pill, and Lyra sheet). Geometry constants live in 256×256 virtual
 * portrait coordinates matching the generated WebP layers from {@code kenq1145/deepSeek-pet}.
 */
final class LyraRigAssets {

    private static final String TAG = "LyraRigAssets";

    static final float CANVAS_SIZE = 256f;

    // ── Expression atlas layout (6 columns × 5 rows of 144×152 px cells) ─────
    static final int ATLAS_COLS = 6;
    static final int ATLAS_CELL_W = 144;
    static final int ATLAS_CELL_H = 152;

    // ── Part destination rects in 256×256 portrait space ─────────────────────
    static final RectF RECT_BACK_HAIR_L = new RectF(127f, 17f, 277f, 277f);
    static final RectF RECT_BACK_HAIR_R = new RectF(-8f, 17f, 132f, 277f);
    static final RectF RECT_BODY = new RectF(79f, 152f, 178f, 277f);
    static final RectF RECT_HEADWEAR = new RectF(-13f, 7f, 277f, 173f);
    static final RectF RECT_FACE = new RectF(62.13f, 61.38f, 196.12f, 203.60f);
    static final RectF RECT_FRONT_HAIR = new RectF(27f, 32f, 218f, 191f);

    // ── Skeletal pivot points in 256×256 portrait space ──────────────────────
    static final float PIVOT_NECK_X = 128.0f;
    static final float PIVOT_NECK_Y = 197.61f;
    static final float PIVOT_HAIR_L_X = 157.94f;
    static final float PIVOT_HAIR_L_Y = 77.10f;
    static final float PIVOT_HAIR_R_X = 98.06f;
    static final float PIVOT_HAIR_R_Y = 77.10f;
    static final float PIVOT_EAR_X = 128.0f;
    static final float PIVOT_EAR_Y = 62.13f;

    private static volatile LyraRigAssets instance;

    final Bitmap backHairL;
    final Bitmap backHairR;
    final Bitmap body;
    final Bitmap headwear;
    final Bitmap frontHair;
    final Bitmap faceAtlas;

    private LyraRigAssets(Bitmap backHairL, Bitmap backHairR, Bitmap body,
                          Bitmap headwear, Bitmap frontHair, Bitmap faceAtlas) {
        this.backHairL = backHairL;
        this.backHairR = backHairR;
        this.body = body;
        this.headwear = headwear;
        this.frontHair = frontHair;
        this.faceAtlas = faceAtlas;
    }

    static LyraRigAssets get(Context context) {
        LyraRigAssets cached = instance;
        if (cached != null && cached.isValid()) return cached;
        synchronized (LyraRigAssets.class) {
            cached = instance;
            if (cached != null && cached.isValid()) return cached;
            cached = load(context.getApplicationContext().getResources());
            instance = cached;
            return cached;
        }
    }

    boolean isValid() {
        return ok(backHairL) && ok(backHairR) && ok(body)
                && ok(headwear) && ok(frontHair) && ok(faceAtlas);
    }

    static void cellRect(int exprIndex, Rect out) {
        int clamped = (exprIndex >= 0 && exprIndex < LyraMascotState.EXPR_COUNT) ? exprIndex : 0;
        int col = clamped % ATLAS_COLS;
        int row = clamped / ATLAS_COLS;
        int left = col * ATLAS_CELL_W;
        int top = row * ATLAS_CELL_H;
        out.set(left, top, left + ATLAS_CELL_W, top + ATLAS_CELL_H);
    }

    private static LyraRigAssets load(Resources res) {
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inScaled = false;
        opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
        try {
            Bitmap bhl = BitmapFactory.decodeResource(res, R.drawable.lyra_part_back_hair_l, opts);
            Bitmap bhr = BitmapFactory.decodeResource(res, R.drawable.lyra_part_back_hair_r, opts);
            Bitmap bd = BitmapFactory.decodeResource(res, R.drawable.lyra_part_body, opts);
            Bitmap hw = BitmapFactory.decodeResource(res, R.drawable.lyra_part_headwear, opts);
            Bitmap fh = BitmapFactory.decodeResource(res, R.drawable.lyra_part_front_hair, opts);
            Bitmap fa = BitmapFactory.decodeResource(res, R.drawable.lyra_face_atlas, opts);
            LyraRigAssets assets = new LyraRigAssets(bhl, bhr, bd, hw, fh, fa);
            return assets.isValid() ? assets : null;
        } catch (Throwable t) {
            AppLog.w(TAG, "Failed to decode DeepSeek-chan rig assets: " + t.getMessage());
            return null;
        }
    }

    private static boolean ok(Bitmap b) {
        return b != null && !b.isRecycled();
    }
}
