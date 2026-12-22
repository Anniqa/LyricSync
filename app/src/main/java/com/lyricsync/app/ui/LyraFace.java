package com.lyricsync.app.ui;

import android.content.Context;
import android.graphics.ImageDecoder;
import android.graphics.drawable.Animatable;
import android.graphics.drawable.AnimatedImageDrawable;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.view.View;
import android.widget.ImageView;

import androidx.annotation.Nullable;

import com.lyricsync.app.R;
import com.lyricsync.app.util.AppLog;
import com.lyricsync.app.util.Haptics;

/**
 * Lyra's DeepSeek-chan face on any {@link ImageView}.
 * <p>
 * Drives the layered 60fps {@link LyraMascotDrawable} (real-time blinking, breathing,
 * secondary-motion hair/ear springs, music playback groove, AI streaming lip-sync, and
 * interactive poke reactions) on API 26+. Automatically starts and stops its vsync ticker
 * across window attach/detach transitions so detached overlays and minimized bubbles consume
 * zero CPU and always resume moving when re-attached.
 * <p>
 * If a personal build overrides {@code res/raw/lyra_anim_<mood>} (e.g. via {@code app/src/local/res}),
 * that animated WebP is honored on API 28+; otherwise the layered rig is used everywhere.
 */
public final class LyraFace {
    public static final int ANNOYED = LyraMascotState.MOOD_ANNOYED;
    public static final int PROUD = LyraMascotState.MOOD_PROUD;
    public static final int SMUG = LyraMascotState.MOOD_SMUG;
    public static final int THINKING = LyraMascotState.MOOD_THINKING;
    public static final int SLEEPY = LyraMascotState.MOOD_SLEEPY;
    public static final int ERROR = LyraMascotState.MOOD_ERROR;

    private static final String[] NAMES = {"annoyed", "proud", "smug", "thinking", "sleepy", "error"};
    private static final int[] STILLS = {
            R.drawable.ls_mascot,
            R.drawable.ls_mascot_proud,
            R.drawable.ls_mascot_smug,
            R.drawable.ls_mascot,
            R.drawable.ls_mascot,
            R.drawable.ls_mascot
    };
    private static final long FADE_MS = 160;

    private static final View.OnAttachStateChangeListener LIFECYCLE_LISTENER =
            new View.OnAttachStateChangeListener() {
                @Override
                public void onViewAttachedToWindow(View v) {
                    if (v instanceof ImageView) {
                        Drawable d = ((ImageView) v).getDrawable();
                        if (d instanceof Animatable) ((Animatable) d).start();
                    }
                }

                @Override
                public void onViewDetachedFromWindow(View v) {
                    if (v instanceof ImageView) {
                        Drawable d = ((ImageView) v).getDrawable();
                        if (d instanceof Animatable) ((Animatable) d).stop();
                    }
                }
            };

    private LyraFace() {}

    /** Shows {@code mood} on {@code view}, smoothly transitioning expressions and springs. */
    public static void set(@Nullable ImageView view, int mood) {
        if (view == null || mood < 0 || mood >= NAMES.length) return;
        ensureLifecycleListener(view);

        // Optional personal-build raw override (app/src/local/res/raw/lyra_anim_<mood>.webp).
        Drawable rawOverride = loadRawOverride(view.getContext(), mood);
        if (rawOverride != null) {
            setRawOverride(view, mood, rawOverride);
            return;
        }

        LyraMascotDrawable live = ensureLiveDrawable(view);
        if (live != null) {
            view.setTag(R.id.lyra_face_mood, mood);
            live.setMood(mood);
            if (view.isAttachedToWindow() && !live.isRunning()) {
                live.start();
            }
            return;
        }

        // Fallback if bitmap decoding failed (e.g. out-of-memory or headless test env).
        Object shown = view.getTag(R.id.lyra_face_mood);
        if (shown instanceof Integer && (Integer) shown == mood) return;
        view.setTag(R.id.lyra_face_mood, mood);
        Drawable still = androidx.appcompat.content.res.AppCompatResources.getDrawable(view.getContext(), STILLS[mood]);
        showDrawable(view, still);
    }

    /** Updates whether music is actively playing so DeepSeek-chan grooves to the rhythm. */
    public static void setPlaying(@Nullable ImageView view, boolean playing) {
        if (view == null) return;
        LyraMascotDrawable live = drawableOf(view);
        if (live != null) {
            live.setPlaying(playing);
        }
    }

    /** Nudges DeepSeek-chan gently when a new active lyric line begins during playback. */
    public static void onLyricLine(@Nullable ImageView view, @Nullable String lineText) {
        if (view == null) return;
        LyraMascotDrawable live = drawableOf(view);
        if (live != null) {
            live.onLyricLine(lineText);
        }
    }

    /** Drives live vowel lip-sync while Lyra streams an AI response. */
    public static void pulseTalk(@Nullable ImageView view, @Nullable String textDelta) {
        if (view == null || textDelta == null || textDelta.isEmpty()) return;
        LyraMascotDrawable live = drawableOf(view);
        if (live != null) {
            live.pulseTalk(textDelta);
        }
    }

    /** Triggers a springy bounce and cycling cute reaction when the user taps DeepSeek-chan. */
    public static void poke(@Nullable ImageView view) {
        if (view == null) return;
        LyraMascotDrawable live = ensureLiveDrawable(view);
        if (live != null) {
            live.poke();
            if (view.isAttachedToWindow() && !live.isRunning()) {
                live.start();
            }
        }
    }

    /** Makes a portrait ImageView respond to direct taps with haptics and poke animations. */
    public static void makeInteractive(@Nullable ImageView view) {
        if (view == null) return;
        view.setClickable(true);
        view.setOnClickListener(v -> {
            Haptics.tick(v);
            poke(view);
        });
    }

    @Nullable
    private static LyraMascotDrawable drawableOf(ImageView view) {
        Drawable d = view.getDrawable();
        return (d instanceof LyraMascotDrawable) ? (LyraMascotDrawable) d : null;
    }

    @Nullable
    private static LyraMascotDrawable ensureLiveDrawable(ImageView view) {
        LyraMascotDrawable existing = drawableOf(view);
        if (existing != null) return existing;
        LyraRigAssets assets = LyraRigAssets.get(view.getContext());
        if (assets == null) return null;
        int seed = System.identityHashCode(view) ^ 0x517CC1B7;
        LyraMascotDrawable created = new LyraMascotDrawable(assets, seed);
        showDrawable(view, created);
        return created;
    }

    private static void ensureLifecycleListener(ImageView view) {
        if (Boolean.TRUE.equals(view.getTag(R.id.lyra_face_attached))) return;
        view.setTag(R.id.lyra_face_attached, Boolean.TRUE);
        view.addOnAttachStateChangeListener(LIFECYCLE_LISTENER);
    }

    private static void setRawOverride(ImageView view, int mood, Drawable next) {
        Object shown = view.getTag(R.id.lyra_face_mood);
        if (shown instanceof Integer && (Integer) shown == mood) {
            Drawable current = view.getDrawable();
            if (view.isAttachedToWindow() && current instanceof Animatable && !((Animatable) current).isRunning()) {
                ((Animatable) current).start();
            }
            return;
        }
        view.setTag(R.id.lyra_face_mood, mood);
        if (shown == null) {
            showDrawable(view, next);
            return;
        }
        view.animate().cancel();
        view.animate().alpha(0f).setDuration(FADE_MS).withEndAction(() -> {
            showDrawable(view, next);
            view.animate().alpha(1f).setDuration(FADE_MS).start();
        }).start();
    }

    private static void showDrawable(ImageView view, @Nullable Drawable d) {
        Drawable old = view.getDrawable();
        if (old instanceof Animatable) ((Animatable) old).stop();
        view.setImageDrawable(d);
        if (d instanceof Animatable && view.isAttachedToWindow()) {
            ((Animatable) d).start();
        }
    }

    @Nullable
    private static Drawable loadRawOverride(Context c, int mood) {
        if (Build.VERSION.SDK_INT < 28) return null;
        // Looked up by name (kept by values/keep.xml) for optional local-only mascot overrides.
        int raw = c.getResources().getIdentifier("lyra_anim_" + NAMES[mood], "raw", c.getPackageName());
        if (raw == 0) return null;
        try {
            Drawable d = ImageDecoder.decodeDrawable(ImageDecoder.createSource(c.getResources(), raw));
            if (d instanceof AnimatedImageDrawable) {
                ((AnimatedImageDrawable) d).setRepeatCount(AnimatedImageDrawable.REPEAT_INFINITE);
            }
            return d;
        } catch (Exception e) {
            AppLog.w("LyraFace", "Animated face override " + NAMES[mood] + " failed: " + e.getMessage());
            return null;
        }
    }
}
