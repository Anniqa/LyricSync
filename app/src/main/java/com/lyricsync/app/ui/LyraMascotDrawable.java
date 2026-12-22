package com.lyricsync.app.ui;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.drawable.Animatable;
import android.graphics.drawable.Drawable;
import android.view.Choreographer;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * 60fps layered Canvas {@link Drawable} rendering DeepSeek-chan with real-time
 * secondary-motion physics, blinking, expression crossfades, lip-sync, music groove,
 * and ambient effects. Works on API 26+ inside any standard {@link android.widget.ImageView}.
 */
public final class LyraMascotDrawable extends Drawable implements Animatable {

    private final LyraRigAssets assets;
    private final LyraMascotState state;

    private final Paint bmpPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint crossfadePaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fxPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fxTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path clipPath = new Path();
    private final Path fxPath = new Path();
    private final Rect srcPrev = new Rect();
    private final Rect srcCurr = new Rect();

    private int backdropMood = -1;
    private int masterAlpha = 255;
    private boolean running;
    private long lastFrameNs;

    private final Choreographer.FrameCallback frameCallback = new Choreographer.FrameCallback() {
        @Override
        public void doFrame(long frameTimeNanos) {
            if (!running) return;
            if (lastFrameNs != 0L) {
                float dt = (frameTimeNanos - lastFrameNs) * 1e-9f;
                state.step(dt);
            }
            lastFrameNs = frameTimeNanos;
            invalidateSelf();
            if (running) {
                Choreographer.getInstance().postFrameCallback(this);
            }
        }
    };

    LyraMascotDrawable(LyraRigAssets assets, int seed) {
        this.assets = assets;
        this.state = new LyraMascotState(seed);

        rimPaint.setStyle(Paint.Style.STROKE);
        rimPaint.setStrokeWidth(3.5f);
        rimPaint.setColor(0x36FFFFFF);

        fxTextPaint.setTextAlign(Paint.Align.CENTER);
        fxTextPaint.setFakeBoldText(true);

        clipPath.addCircle(128f, 128f, 127f, Path.Direction.CW);
        updateBackdrop(state.mood());
    }

    public int getMood() {
        return state.mood();
    }

    public void setMood(int mood) {
        state.setMood(mood);
        updateBackdrop(state.mood());
        invalidateSelf();
    }

    public void setPlaying(boolean playing) {
        state.setPlaying(playing);
    }

    public void onLyricLine(@Nullable String lineText) {
        state.onLyricLine(lineText);
    }

    public void pulseTalk(@Nullable String textChunk) {
        state.pulseTalk(textChunk);
    }

    public void poke() {
        state.poke();
        invalidateSelf();
    }

    @Override
    public void start() {
        if (running) return;
        running = true;
        lastFrameNs = 0L;
        Choreographer.getInstance().postFrameCallback(frameCallback);
    }

    @Override
    public void stop() {
        if (!running) return;
        running = false;
        lastFrameNs = 0L;
        Choreographer.getInstance().removeFrameCallback(frameCallback);
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public boolean setVisible(boolean visible, boolean restart) {
        boolean changed = super.setVisible(visible, restart);
        if (visible) {
            if (restart || !running) start();
        } else {
            stop();
        }
        return changed;
    }

    @Override
    public int getIntrinsicWidth() {
        return 256;
    }

    @Override
    public int getIntrinsicHeight() {
        return 256;
    }

    @Override
    public void draw(@NonNull Canvas canvas) {
        if (!assets.isValid() || masterAlpha <= 0) return;
        Rect b = getBounds();
        int w = b.width();
        int h = b.height();
        if (w <= 0 || h <= 0) return;

        float size = Math.min(w, h);
        float dx = b.left + (w - size) * 0.5f;
        float dy = b.top + (h - size) * 0.5f;
        float scale = size / LyraRigAssets.CANVAS_SIZE;

        updateBackdrop(state.mood());

        int outerSave = canvas.save();
        canvas.translate(dx, dy);
        canvas.scale(scale, scale);
        canvas.clipPath(clipPath);

        // 1. Mood-tinted radial ocean backdrop
        bgPaint.setAlpha(masterAlpha);
        canvas.drawCircle(128f, 128f, 128f, bgPaint);

        bmpPaint.setAlpha(masterAlpha);

        // 2. Back hair left & right with trailing secondary-motion spring sway
        canvas.save();
        canvas.translate(state.outHeadX * 0.55f, state.outHeadY * 0.65f);
        canvas.rotate(state.outHairRotLDeg, LyraRigAssets.PIVOT_HAIR_L_X, LyraRigAssets.PIVOT_HAIR_L_Y);
        canvas.drawBitmap(assets.backHairL, null, LyraRigAssets.RECT_BACK_HAIR_L, bmpPaint);
        canvas.restore();

        canvas.save();
        canvas.translate(state.outHeadX * 0.55f, state.outHeadY * 0.65f);
        canvas.rotate(state.outHairRotRDeg, LyraRigAssets.PIVOT_HAIR_R_X, LyraRigAssets.PIVOT_HAIR_R_Y);
        canvas.drawBitmap(assets.backHairR, null, LyraRigAssets.RECT_BACK_HAIR_R, bmpPaint);
        canvas.restore();

        // 3. Upper torso / collar with organic breathing
        canvas.save();
        canvas.scale(1f, state.outBodyScaleY, 128f, 256f);
        canvas.drawBitmap(assets.body, null, LyraRigAssets.RECT_BODY, bmpPaint);
        canvas.restore();

        // 4. Head group: translation, tilt around neck pivot, squash-and-stretch
        canvas.save();
        canvas.translate(state.outHeadX, state.outHeadY);
        canvas.rotate(state.outHeadRotDeg, LyraRigAssets.PIVOT_NECK_X, LyraRigAssets.PIVOT_NECK_Y);
        canvas.scale(state.outHeadScaleX, state.outHeadScaleY, LyraRigAssets.PIVOT_NECK_X, LyraRigAssets.PIVOT_NECK_Y);

        // 4a. Maid headband & whale-fin ears with subtle elastic lag
        canvas.save();
        canvas.translate(0f, state.outEarOffsetY);
        canvas.rotate(state.outEarRotDeg, LyraRigAssets.PIVOT_EAR_X, LyraRigAssets.PIVOT_EAR_Y);
        canvas.drawBitmap(assets.headwear, null, LyraRigAssets.RECT_HEADWEAR, bmpPaint);
        canvas.restore();

        // 4b. Face expression from atlas (smooth alpha crossfade between previous & current)
        float blend = state.expressionBlend();
        int currExpr = state.currentExpression();
        int prevExpr = state.previousExpression();
        if (blend < 0.99f && prevExpr != currExpr) {
            LyraRigAssets.cellRect(prevExpr, srcPrev);
            canvas.drawBitmap(assets.faceAtlas, srcPrev, LyraRigAssets.RECT_FACE, bmpPaint);
            LyraRigAssets.cellRect(currExpr, srcCurr);
            crossfadePaint.setAlpha(Math.round(masterAlpha * blend));
            canvas.drawBitmap(assets.faceAtlas, srcCurr, LyraRigAssets.RECT_FACE, crossfadePaint);
        } else {
            LyraRigAssets.cellRect(currExpr, srcCurr);
            canvas.drawBitmap(assets.faceAtlas, srcCurr, LyraRigAssets.RECT_FACE, bmpPaint);
        }

        // 4c. Front bangs layered cleanly over eyes/brows with gentle inertia sway
        canvas.save();
        canvas.translate(state.outBangsOffsetX, state.outEarOffsetY * 0.35f);
        canvas.drawBitmap(assets.frontHair, null, LyraRigAssets.RECT_FRONT_HAIR, bmpPaint);
        canvas.restore();

        canvas.restore(); // end head group

        // 5. Ambient reactive FX (music notes, thinking sparks, smug gleam, heart, sweat, sleep Z)
        drawFx(canvas);

        // 6. Subtle inner rim highlight
        rimPaint.setAlpha(Math.round(54 * (masterAlpha / 255f)));
        canvas.drawCircle(128f, 128f, 125.5f, rimPaint);

        canvas.restoreToCount(outerSave);
    }

    private void drawFx(Canvas canvas) {
        int kind = state.outFxKind;
        float alpha = state.outFxAlpha * (masterAlpha / 255f);
        if (kind == LyraMascotState.FX_NONE || alpha <= 0.02f) return;
        float t = state.outFxPhase;

        switch (kind) {
            case LyraMascotState.FX_MUSIC_NOTES: {
                // Two soft cyan-mint musical notes drifting gently upward near top-right/left
                for (int i = 0; i < 2; i++) {
                    float cycle = (t * 0.55f + i * 0.5f) % 1f;
                    float fade = (float) Math.sin(cycle * Math.PI);
                    float nx = (i == 0 ? 208f : 48f) + (float) Math.sin(cycle * 5f + i) * 7f;
                    float ny = 94f - cycle * 56f;
                    fxTextPaint.setColor(i == 0 ? 0xFF7CE8FF : 0xFF6CF2B8);
                    fxTextPaint.setAlpha(Math.round(230 * fade * alpha));
                    fxTextPaint.setTextSize(i == 0 ? 28f : 24f);
                    canvas.drawText(i == 0 ? "\u266A" : "\u266B", nx, ny, fxTextPaint);
                }
                break;
            }
            case LyraMascotState.FX_THINKING_DOTS: {
                // Three glowing pulsing dots arcing softly above the upper-right temple
                for (int i = 0; i < 3; i++) {
                    float wave = (float) Math.sin(t * 4.5f - i * 1.1f);
                    float r = 5.5f + 2.2f * wave;
                    float px = 192f + i * 16f;
                    float py = 54f - i * 11f - wave * 3.5f;
                    fxPaint.setStyle(Paint.Style.FILL);
                    fxPaint.setColor(0xFF7CE8FF);
                    fxPaint.setAlpha(Math.round((150 + 95 * Math.max(0f, wave)) * alpha));
                    canvas.drawCircle(px, py, r, fxPaint);
                }
                break;
            }
            case LyraMascotState.FX_SPARKLE: {
                // Twinkling 4-point sparkles on upper-right & upper-left
                float s1 = 0.65f + 0.35f * (float) Math.sin(t * 5.2f);
                float s2 = 0.65f + 0.35f * (float) Math.cos(t * 4.6f + 1.1f);
                drawSparkle(canvas, 206f, 62f, 15f * s1, 0xFFFFE57F, Math.round(235 * s1 * alpha));
                drawSparkle(canvas, 50f, 76f, 10f * s2, 0xFF9BE7FF, Math.round(210 * s2 * alpha));
                break;
            }
            case LyraMascotState.FX_HEART: {
                float pulse = 1f + 0.14f * (float) Math.sin(t * 9f);
                float lift = (float) Math.sin(t * 4.5f) * 5f;
                drawHeart(canvas, 204f, 66f - lift, 15f * pulse, Math.round(240 * alpha));
                drawHeart(canvas, 54f, 82f + lift * 0.6f, 10f * pulse, Math.round(200 * alpha));
                break;
            }
            case LyraMascotState.FX_SWEAT: {
                // Classic anime blue sweat-drop sliding down upper-right temple
                float drop = (t * 0.9f) % 1f;
                float fade = drop < 0.8f ? 1f : (1f - drop) / 0.2f;
                drawSweatDrop(canvas, 204f, 62f + drop * 26f, 12f, Math.round(230 * fade * alpha));
                break;
            }
            case LyraMascotState.FX_SLEEP_Z: {
                for (int i = 0; i < 2; i++) {
                    float cycle = (t * 0.35f + i * 0.5f) % 1f;
                    float fade = (float) Math.sin(cycle * Math.PI);
                    float zx = 194f + cycle * 24f;
                    float zy = 84f - cycle * 44f;
                    fxTextPaint.setColor(0xFFB3D9FF);
                    fxTextPaint.setAlpha(Math.round(215 * fade * alpha));
                    fxTextPaint.setTextSize(18f + cycle * 12f);
                    canvas.drawText(i == 0 ? "z" : "Z", zx, zy, fxTextPaint);
                }
                break;
            }
            default:
                break;
        }
    }

    private void drawSparkle(Canvas canvas, float cx, float cy, float r, int color, int a) {
        if (r <= 1f || a <= 4) return;
        float inner = r * 0.26f;
        fxPath.reset();
        fxPath.moveTo(cx, cy - r);
        fxPath.lineTo(cx + inner, cy - inner);
        fxPath.lineTo(cx + r, cy);
        fxPath.lineTo(cx + inner, cy + inner);
        fxPath.lineTo(cx, cy + r);
        fxPath.lineTo(cx - inner, cy + inner);
        fxPath.lineTo(cx - r, cy);
        fxPath.lineTo(cx - inner, cy - inner);
        fxPath.close();
        fxPaint.setStyle(Paint.Style.FILL);
        fxPaint.setColor(color);
        fxPaint.setAlpha(a);
        canvas.drawPath(fxPath, fxPaint);
    }

    private void drawHeart(Canvas canvas, float cx, float cy, float r, int a) {
        if (r <= 1f || a <= 4) return;
        fxPath.reset();
        fxPath.moveTo(cx, cy + r * 0.85f);
        fxPath.cubicTo(cx - r * 1.15f, cy + r * 0.1f, cx - r * 0.95f, cy - r * 0.95f, cx, cy - r * 0.3f);
        fxPath.cubicTo(cx + r * 0.95f, cy - r * 0.95f, cx + r * 1.15f, cy + r * 0.1f, cx, cy + r * 0.85f);
        fxPath.close();
        fxPaint.setStyle(Paint.Style.FILL);
        fxPaint.setColor(0xFFFF6B9D);
        fxPaint.setAlpha(a);
        canvas.drawPath(fxPath, fxPaint);
    }

    private void drawSweatDrop(Canvas canvas, float cx, float cy, float r, int a) {
        if (r <= 1f || a <= 4) return;
        fxPath.reset();
        fxPath.moveTo(cx, cy - r);
        fxPath.cubicTo(cx + r * 0.9f, cy + r * 0.2f, cx + r * 0.7f, cy + r, cx, cy + r);
        fxPath.cubicTo(cx - r * 0.7f, cy + r, cx - r * 0.9f, cy + r * 0.2f, cx, cy - r);
        fxPath.close();
        fxPaint.setStyle(Paint.Style.FILL);
        fxPaint.setColor(0xFF74D4FF);
        fxPaint.setAlpha(a);
        canvas.drawPath(fxPath, fxPaint);
    }

    private void updateBackdrop(int mood) {
        if (mood == backdropMood) return;
        backdropMood = mood;
        int center, edge;
        switch (mood) {
            case LyraMascotState.MOOD_SMUG:
                center = 0xFF284878;
                edge = 0xFF101D38;
                break;
            case LyraMascotState.MOOD_THINKING:
                center = 0xFF283E7D;
                edge = 0xFF101630;
                break;
            case LyraMascotState.MOOD_ERROR:
                center = 0xFF472A48;
                edge = 0xFF191224;
                break;
            case LyraMascotState.MOOD_SLEEPY:
                center = 0xFF1E2D52;
                edge = 0xFF0B1224;
                break;
            case LyraMascotState.MOOD_ANNOYED:
                center = 0xFF2A3B66;
                edge = 0xFF121A30;
                break;
            case LyraMascotState.MOOD_PROUD:
            default:
                center = 0xFF234378;
                edge = 0xFF0E1B36;
                break;
        }
        bgPaint.setShader(new RadialGradient(128f, 114f, 134f, center, edge, Shader.TileMode.CLAMP));
    }

    @Override
    public void setAlpha(int alpha) {
        masterAlpha = alpha;
        invalidateSelf();
    }

    @Override
    public void setColorFilter(@Nullable ColorFilter colorFilter) {
        bmpPaint.setColorFilter(colorFilter);
        crossfadePaint.setColorFilter(colorFilter);
        invalidateSelf();
    }

    @Override
    @SuppressWarnings("deprecation")
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }
}
