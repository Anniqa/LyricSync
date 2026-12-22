package com.lyricsync.app.ui;

/**
 * Pure-Java 60fps animation & expression state machine for the DeepSeek-chan mascot.
 * <p>
 * Drives organic breathing, natural blinking and eye glances, secondary-motion spring
 * physics (head bob/tilt, squash-and-stretch, trailing blue hair strands, bouncy whale
 * ears and bangs), music playback groove, real-time vowel lip-sync during AI streaming,
 * and interactive poke reactions.
 * <p>
 * Has zero Android framework dependencies so every transition and physics invariant can
 * be verified deterministically in plain JVM unit tests.
 */
public final class LyraMascotState {

    // ── Moods (kept aligned with LyraFace constants) ─────────────────────────
    public static final int MOOD_ANNOYED = 0;
    public static final int MOOD_PROUD = 1;
    public static final int MOOD_SMUG = 2;
    public static final int MOOD_THINKING = 3;
    public static final int MOOD_SLEEPY = 4;
    public static final int MOOD_ERROR = 5;

    // ── Expression cell indices in lyra_face_atlas.webp (6×5 grid) ───────────
    public static final int EXPR_NEUTRAL = 0;
    public static final int EXPR_BLINK = 1;
    public static final int EXPR_BLINK_LEFT = 2;
    public static final int EXPR_BLINK_RIGHT = 3;
    public static final int EXPR_GENTLE = 4;
    public static final int EXPR_HAPPY = 5;

    public static final int EXPR_CHEERFUL = 6;
    public static final int EXPR_SMUG = 7;
    public static final int EXPR_AFFECTION = 8;
    public static final int EXPR_SHY = 9;
    public static final int EXPR_RELAXED = 10;
    public static final int EXPR_SLEEPY = 11;

    public static final int EXPR_FOCUSED = 12;
    public static final int EXPR_CONFUSED = 13;
    public static final int EXPR_LOOK_UP = 14;
    public static final int EXPR_LOOK_LEFT = 15;
    public static final int EXPR_LOOK_RIGHT = 16;
    public static final int EXPR_SHOCKED = 17;

    public static final int EXPR_POUTY = 18;
    public static final int EXPR_HURT = 19;
    public static final int EXPR_AA = 20;
    public static final int EXPR_IH = 21;
    public static final int EXPR_OU = 22;
    public static final int EXPR_EE = 23;

    public static final int EXPR_ANGRY = 24;
    public static final int EXPR_PANIC = 25;
    public static final int EXPR_OH = 26;
    public static final int EXPR_SAD = 27;
    public static final int EXPR_LOOK_DOWN = 28;
    public static final int EXPR_SURPRISED = 29;
    public static final int EXPR_COUNT = 30;

    // ── Ambient overlay FX kinds ─────────────────────────────────────────────
    public static final int FX_NONE = 0;
    public static final int FX_MUSIC_NOTES = 1;
    public static final int FX_THINKING_DOTS = 2;
    public static final int FX_SPARKLE = 3;
    public static final int FX_HEART = 4;
    public static final int FX_SWEAT = 5;
    public static final int FX_SLEEP_Z = 6;

    // ── Tuning constants ─────────────────────────────────────────────────────
    private static final float MAX_DT = 0.05f;
    private static final float BLINK_DURATION = 0.13f;
    private static final float POKE_LEASE = 1.25f;
    private static final float POKE_STREAK_WINDOW = 4.5f;
    private static final float TALK_DECAY = 0.28f;
    private static final float TALK_PHONEME_STEP = 0.095f;
    private static final float SING_LEASE = 0.42f;

    // ── Input state ──────────────────────────────────────────────────────────
    private int mood = MOOD_PROUD;
    private boolean playing;

    // ── Clocks & PRNG ────────────────────────────────────────────────────────
    private float time;
    private float grooveBlend;
    private float groovePhase;
    private int rngState;

    // ── Expression & crossfade ───────────────────────────────────────────────
    private int currExpr = EXPR_CHEERFUL;
    private int prevExpr = EXPR_CHEERFUL;
    private float exprBlend = 1f;
    private float exprBlendDuration = 0.12f;

    // ── Blink & gaze timers ──────────────────────────────────────────────────
    private float blinkCooldown;
    private float blinkTimer;
    private boolean doubleBlinkPending;
    private float gazeCooldown;
    private float gazeTimer;
    private int gazeExpr = EXPR_NEUTRAL;

    // ── Talking (AI stream) & lyric singing pulses ───────────────────────────
    private float talkRemaining;
    private float talkPhonemeTimer;
    private int talkVowelExpr = EXPR_AA;
    private int talkStepCount;
    private float singRemaining;
    private int singVowelExpr = EXPR_CHEERFUL;

    // ── Poke interaction ─────────────────────────────────────────────────────
    private float pokeRemaining;
    private float timeSinceLastPoke = 99f;
    private int pokeStreak;
    private int pokeExpr = EXPR_HAPPY;
    private int pokeFx = FX_SPARKLE;

    // ── 2nd-order damped spring physics (256-space virtual units / degrees) ──
    private float headY, headVelY;
    private float headRot, headVelRot;
    private float squash, squashVel;
    private float hairRotL, hairVelL;
    private float hairRotR, hairVelR;
    private float earY, earVelY;
    private float bangsX, bangsVelX;

    // ── Computed per-frame render pose outputs ───────────────────────────────
    public float outBodyScaleY = 1f;
    public float outHeadX;
    public float outHeadY;
    public float outHeadRotDeg;
    public float outHeadScaleX = 1f;
    public float outHeadScaleY = 1f;
    public float outHairRotLDeg;
    public float outHairRotRDeg;
    public float outEarOffsetY;
    public float outEarRotDeg;
    public float outBangsOffsetX;
    public int outFxKind = FX_NONE;
    public float outFxPhase;
    public float outFxAlpha;

    public LyraMascotState() {
        this(0x5EED1234);
    }

    public LyraMascotState(int seed) {
        this.rngState = seed == 0 ? 0x5EED1234 : seed;
        this.blinkCooldown = nextRange(1.6f, 3.6f);
        this.gazeCooldown = nextRange(2.2f, 4.8f);
        this.currExpr = baseMoodExpr(MOOD_PROUD);
        this.prevExpr = this.currExpr;
    }

    public int mood() {
        return mood;
    }

    public boolean isPlaying() {
        return playing;
    }

    public int currentExpression() {
        return currExpr;
    }

    public int previousExpression() {
        return prevExpr;
    }

    public float expressionBlend() {
        return exprBlend;
    }

    public int pokeStreak() {
        return pokeStreak;
    }

    public boolean isTalking() {
        return talkRemaining > 0f;
    }

    /** Switches mood with a spring impulse appropriate for the emotion. */
    public void setMood(int newMood) {
        int clamped = clampMood(newMood);
        if (clamped == this.mood) return;
        this.mood = clamped;
        this.pokeRemaining = 0f;
        if (clamped != MOOD_THINKING) {
            this.talkRemaining = 0f;
        }
        switch (clamped) {
            case MOOD_PROUD:
                headVelY -= 26f;
                squashVel += 1.4f;
                break;
            case MOOD_SMUG:
                headVelY -= 16f;
                headVelRot += 22f;
                squashVel += 0.9f;
                break;
            case MOOD_THINKING:
                headVelRot -= 24f;
                gazeCooldown = 0.35f;
                break;
            case MOOD_ANNOYED:
                headVelRot -= 30f;
                squashVel -= 1.2f;
                break;
            case MOOD_ERROR:
                headVelY -= 32f;
                headVelRot += 42f;
                squashVel -= 1.8f;
                break;
            case MOOD_SLEEPY:
                headVelY += 12f;
                break;
            default:
                break;
        }
        refreshExpression(0.14f);
    }

    /** Enables or disables rhythmic music-playback groove. */
    public void setPlaying(boolean nowPlaying) {
        if (this.playing == nowPlaying) return;
        this.playing = nowPlaying;
        if (nowPlaying && (mood == MOOD_PROUD || mood == MOOD_SMUG)) {
            headVelY -= 14f;
            squashVel += 0.7f;
        }
    }

    /**
     * Gentle beat & vocal cue when a new active lyric line begins during playback.
     * Ignored while thinking, talking, or showing an error.
     */
    public void onLyricLine(String lineText) {
        if (!playing || mood == MOOD_THINKING || mood == MOOD_ERROR || talkRemaining > 0f || pokeRemaining > 0f) {
            return;
        }
        headVelY -= 18f;
        earVelY -= 16f;
        squashVel += 0.75f;
        headVelRot += ((nextFloat() < 0.5f) ? -1f : 1f) * 14f;
        if (mood == MOOD_PROUD) {
            singVowelExpr = pickLyricCueExpr(lineText);
            singRemaining = SING_LEASE;
            refreshExpression(0.08f);
        }
    }

    /**
     * Real-time lip-sync pulse driven by streaming AI text chunks ({@code onDelta}).
     * Extracts a representative vowel mouth shape so DeepSeek-chan visibly speaks.
     */
    public void pulseTalk(String textChunk) {
        if (textChunk == null || textChunk.isEmpty()) return;
        boolean hasSpeechChar = false;
        int picked = -1;
        for (int i = 0; i < textChunk.length(); i++) {
            char c = textChunk.charAt(i);
            if (Character.isLetterOrDigit(c) || c >= 0x3000) {
                hasSpeechChar = true;
            }
            int v = vowelForChar(c);
            if (v >= 0) {
                picked = v;
                break;
            }
        }
        if (!hasSpeechChar) return;
        talkRemaining = TALK_DECAY;
        if (talkPhonemeTimer <= 0f) {
            talkVowelExpr = picked >= 0 ? picked : nextSyllableVowel();
            talkPhonemeTimer = TALK_PHONEME_STEP;
            headVelY -= 6f;
            refreshExpression(0.055f);
        }
    }

    /**
     * Interactive tap/poke reaction: bouncy squash-and-stretch impulse plus cycling
     * adorable expressions (happy -> affection -> shy -> surprised -> pouty).
     */
    public void poke() {
        if (timeSinceLastPoke > POKE_STREAK_WINDOW) {
            pokeStreak = 0;
        }
        pokeStreak++;
        timeSinceLastPoke = 0f;
        pokeRemaining = POKE_LEASE;

        float dir = (pokeStreak % 2 == 0) ? 1f : -1f;
        headVelY -= 40f;
        earVelY -= 32f;
        squashVel += 2.3f;
        headVelRot += dir * 36f;

        switch (pokeStreak) {
            case 1:
                pokeExpr = EXPR_HAPPY;
                pokeFx = FX_SPARKLE;
                break;
            case 2:
                pokeExpr = EXPR_AFFECTION;
                pokeFx = FX_HEART;
                break;
            case 3:
                pokeExpr = EXPR_SHY;
                pokeFx = FX_NONE;
                break;
            case 4:
                pokeExpr = EXPR_SHOCKED;
                pokeFx = FX_SWEAT;
                break;
            default:
                pokeExpr = (pokeStreak % 2 == 1) ? EXPR_POUTY : EXPR_ANGRY;
                pokeFx = FX_SWEAT;
                break;
        }
        refreshExpression(0.07f);
    }

    /** Advances simulation by {@code dtSeconds} (clamped to prevent jumps after pause). */
    public void step(float dtSeconds) {
        if (dtSeconds <= 0f) return;
        float dt = Math.min(dtSeconds, MAX_DT);
        time += dt;
        timeSinceLastPoke += dt;

        // 1. Timers: poke lease, talking lip-sync, singing cue
        if (pokeRemaining > 0f) {
            pokeRemaining = Math.max(0f, pokeRemaining - dt);
        }
        if (talkRemaining > 0f) {
            talkRemaining = Math.max(0f, talkRemaining - dt);
            talkPhonemeTimer -= dt;
            if (talkRemaining > 0f && talkPhonemeTimer <= 0f) {
                talkVowelExpr = nextSyllableVowel();
                talkPhonemeTimer = TALK_PHONEME_STEP;
            }
        }
        if (singRemaining > 0f) {
            singRemaining = Math.max(0f, singRemaining - dt);
        }

        // 2. Smooth music groove blend
        boolean grooveActive = playing && mood != MOOD_THINKING && mood != MOOD_ERROR && mood != MOOD_SLEEPY;
        float targetGroove = grooveActive ? 1f : 0f;
        grooveBlend += (targetGroove - grooveBlend) * Math.min(1f, dt * 5.5f);
        if (grooveBlend > 0.005f) {
            // ~1.85 beats/sec gentle rhythmic sway (111 BPM feel)
            groovePhase += dt * (float) (Math.PI * 2.0 * 0.925);
        }

        // 3. Natural blinking & occasional eye glances
        stepBlink(dt);
        stepGaze(dt);

        // 4. Resolve desired expression & advance crossfade
        int desired = resolveExpression();
        if (desired != currExpr) {
            float dur = (desired == EXPR_BLINK || currExpr == EXPR_BLINK)
                    ? 0.045f
                    : (talkRemaining > 0f ? 0.06f : 0.13f);
            transitionTo(desired, dur);
        }
        if (exprBlend < 1f) {
            exprBlend = Math.min(1f, exprBlend + dt / Math.max(0.01f, exprBlendDuration));
        }

        // 5. Compute target pose from breathing + mood + music groove
        float breath = (float) Math.sin(time * 2.2f);
        float breathLag = (float) Math.sin(time * 2.2f - 0.55f);

        float targetHeadY = breathLag * 2.2f;
        float targetHeadRot = (float) Math.sin(time * 1.15f) * 1.4f;

        if (mood == MOOD_THINKING) {
            targetHeadRot += 5.5f + (float) Math.sin(time * 1.9f) * 2.2f;
            targetHeadY += (float) Math.sin(time * 3.1f) * 1.3f;
        } else if (mood == MOOD_SLEEPY) {
            targetHeadY += 3.2f + breath * 1.4f;
            targetHeadRot += -3.5f + (float) Math.sin(time * 0.7f) * 1.8f;
        } else if (mood == MOOD_ANNOYED) {
            targetHeadRot += -2.8f + (float) Math.sin(time * 2.6f) * 1.2f;
        } else if (mood == MOOD_ERROR) {
            targetHeadRot += (float) Math.sin(time * 14f) * 1.6f * Math.max(0f, 1f - timeSinceMoodOrZero());
        }

        if (grooveBlend > 0.005f) {
            // Double-frequency vertical bounce (peaks twice per sway cycle = classic music bob!)
            float sway = (float) Math.sin(groovePhase);
            float bounce = (float) Math.abs(Math.sin(groovePhase));
            targetHeadRot += sway * 4.6f * grooveBlend;
            targetHeadY += (-4.2f * bounce + 1.4f) * grooveBlend;
        }

        if (talkRemaining > 0f) {
            targetHeadY += (float) Math.sin(time * 18f) * 1.2f;
        }

        // 6. Integrate damped 2nd-order springs
        float prevHeadY = headY;
        float prevHeadRot = headRot;

        headVelY += ((targetHeadY - headY) * 170f - headVelY * 14f) * dt;
        headY += headVelY * dt;

        headVelRot += ((targetHeadRot - headRot) * 150f - headVelRot * 13f) * dt;
        headRot += headVelRot * dt;

        squashVel += ((0f - squash) * 220f - squashVel * 15f) * dt;
        squash += squashVel * dt;

        float headAccY = (headY - prevHeadY) / dt;
        float headAccRot = (headRot - prevHeadRot) / dt;

        // Secondary motion: hair strands trail head rotation and flare slightly on bounce
        float targetHairL = -headRot * 0.65f - headAccRot * 0.045f + (float) Math.sin(time * 2.2f - 1.0f) * 1.6f
                + Math.max(-4f, Math.min(4f, -headAccY * 0.06f));
        float targetHairR = -headRot * 0.65f - headAccRot * 0.045f - (float) Math.sin(time * 2.2f - 1.2f) * 1.6f
                - Math.max(-4f, Math.min(4f, -headAccY * 0.06f));

        hairVelL += ((targetHairL - hairRotL) * 95f - hairVelL * 9.5f) * dt;
        hairRotL += hairVelL * dt;

        hairVelR += ((targetHairR - hairRotR) * 95f - hairVelR * 9.5f) * dt;
        hairRotR += hairVelR * dt;

        // Whale-fin ears / headband vertical lag & gentle elasticity
        float targetEarY = -headAccY * 0.055f + (grooveBlend > 0.05f ? (float) Math.sin(groovePhase * 2f - 0.8f) * 1.5f * grooveBlend : 0f);
        earVelY += ((targetEarY - earY) * 180f - earVelY * 12f) * dt;
        earY += earVelY * dt;

        // Front bangs subtle horizontal inertia
        float targetBangsX = -headRot * 0.24f - headAccRot * 0.015f;
        bangsVelX += ((targetBangsX - bangsX) * 160f - bangsVelX * 13f) * dt;
        bangsX += bangsVelX * dt;

        // 7. Clamp & publish render outputs
        outBodyScaleY = 1f + breath * 0.014f + (grooveBlend * 0.016f * (float) Math.abs(Math.sin(groovePhase)));
        outHeadX = clamp(headRot * 0.35f, -5.5f, 5.5f);
        outHeadY = clamp(headY, -9f, 8f);
        outHeadRotDeg = clamp(headRot, -11f, 11f);

        float sq = clamp(squash * 0.08f, -0.09f, 0.11f);
        outHeadScaleX = 1f - sq * 0.65f;
        outHeadScaleY = 1f + sq;

        outHairRotLDeg = clamp(hairRotL, -10f, 10f);
        outHairRotRDeg = clamp(hairRotR, -10f, 10f);
        outEarOffsetY = clamp(earY, -4.5f, 4.5f);
        outEarRotDeg = clamp(-headAccRot * 0.03f, -4f, 4f);
        outBangsOffsetX = clamp(bangsX, -4f, 4f);

        // 8. Ambient FX output
        updateFxOutput();
    }

    private float timeSinceMoodOrZero() {
        return Math.min(1f, time * 0.25f);
    }

    private void stepBlink(float dt) {
        if (blinkTimer > 0f) {
            blinkTimer -= dt;
            if (blinkTimer <= 0f) {
                blinkTimer = 0f;
                if (doubleBlinkPending) {
                    doubleBlinkPending = false;
                    blinkCooldown = 0.14f;
                } else {
                    blinkCooldown = nextRange(2.5f, 5.2f);
                }
            }
            return;
        }
        blinkCooldown -= dt;
        if (blinkCooldown <= 0f) {
            blinkTimer = BLINK_DURATION;
            if (!doubleBlinkPending && nextFloat() < 0.20f) {
                doubleBlinkPending = true;
            }
        }
    }

    private void stepGaze(float dt) {
        if (gazeTimer > 0f) {
            gazeTimer -= dt;
            if (gazeTimer <= 0f) {
                gazeTimer = 0f;
                gazeCooldown = mood == MOOD_THINKING ? nextRange(0.9f, 2.0f) : nextRange(3.2f, 6.8f);
            }
            return;
        }
        gazeCooldown -= dt;
        if (gazeCooldown <= 0f) {
            float r = nextFloat();
            if (mood == MOOD_THINKING) {
                if (r < 0.35f) gazeExpr = EXPR_LOOK_UP;
                else if (r < 0.60f) gazeExpr = EXPR_LOOK_LEFT;
                else if (r < 0.85f) gazeExpr = EXPR_LOOK_RIGHT;
                else gazeExpr = EXPR_CONFUSED;
                gazeTimer = nextRange(0.75f, 1.35f);
            } else if (mood == MOOD_PROUD && !playing) {
                if (r < 0.4f) gazeExpr = EXPR_LOOK_LEFT;
                else if (r < 0.8f) gazeExpr = EXPR_LOOK_RIGHT;
                else gazeExpr = EXPR_BLINK_LEFT; // occasional playful wink!
                gazeTimer = nextRange(0.55f, 0.95f);
            } else {
                gazeCooldown = nextRange(2.5f, 5.0f);
            }
        }
    }

    private int resolveExpression() {
        // Priority 1: interactive poke reaction
        if (pokeRemaining > 0f) {
            if (blinkTimer > 0f && pokeExpr != EXPR_HAPPY && pokeExpr != EXPR_AFFECTION) {
                return EXPR_BLINK;
            }
            return pokeExpr;
        }
        // Priority 2: live AI streaming lip-sync
        if (talkRemaining > 0f) {
            return blinkTimer > 0f ? EXPR_BLINK : talkVowelExpr;
        }
        // Priority 3: brief lyric line sing/hum pulse during playback
        if (singRemaining > 0f && mood == MOOD_PROUD && playing) {
            return blinkTimer > 0f ? EXPR_BLINK : singVowelExpr;
        }
        // Priority 4: thinking glances
        if (mood == MOOD_THINKING) {
            if (blinkTimer > 0f) return EXPR_BLINK;
            return gazeTimer > 0f ? gazeExpr : EXPR_FOCUSED;
        }
        // Priority 5: sleepy stays peacefully closed-eye
        if (mood == MOOD_SLEEPY) {
            return EXPR_SLEEPY;
        }
        // Priority 6: base mood + natural blink + gentle idle glance
        if (blinkTimer > 0f) {
            return EXPR_BLINK;
        }
        if (gazeTimer > 0f && mood == MOOD_PROUD && !playing) {
            return gazeExpr;
        }
        if (mood == MOOD_PROUD && playing) {
            // Subtle joyful shift between cheerful and gentle while music plays
            return ((int) (time / 4.5f) % 2 == 0) ? EXPR_CHEERFUL : EXPR_GENTLE;
        }
        return baseMoodExpr(mood);
    }

    private static int baseMoodExpr(int mood) {
        switch (mood) {
            case MOOD_ANNOYED:
                return EXPR_POUTY;
            case MOOD_SMUG:
                return EXPR_SMUG;
            case MOOD_THINKING:
                return EXPR_FOCUSED;
            case MOOD_SLEEPY:
                return EXPR_SLEEPY;
            case MOOD_ERROR:
                return EXPR_HURT;
            case MOOD_PROUD:
            default:
                return EXPR_GENTLE;
        }
    }

    private void updateFxOutput() {
        outFxPhase = time;
        if (pokeRemaining > 0f && pokeFx != FX_NONE) {
            outFxKind = pokeFx;
            outFxAlpha = clamp(pokeRemaining / 0.35f, 0f, 1f);
        } else if (mood == MOOD_THINKING) {
            outFxKind = FX_THINKING_DOTS;
            outFxAlpha = 1f;
        } else if (mood == MOOD_ERROR) {
            outFxKind = FX_SWEAT;
            outFxAlpha = 0.95f;
        } else if (mood == MOOD_SLEEPY) {
            outFxKind = FX_SLEEP_Z;
            outFxAlpha = 0.85f;
        } else if (mood == MOOD_SMUG) {
            outFxKind = FX_SPARKLE;
            outFxAlpha = 0.9f;
        } else if (grooveBlend > 0.25f) {
            outFxKind = FX_MUSIC_NOTES;
            outFxAlpha = grooveBlend;
        } else {
            outFxKind = FX_NONE;
            outFxAlpha = 0f;
        }
    }

    private void refreshExpression(float duration) {
        int next = resolveExpression();
        if (next != currExpr) {
            transitionTo(next, duration);
        }
    }

    private void transitionTo(int next, float duration) {
        prevExpr = currExpr;
        currExpr = next;
        exprBlend = 0f;
        exprBlendDuration = duration;
    }

    private int nextSyllableVowel() {
        talkStepCount++;
        switch (talkStepCount % 5) {
            case 0: return EXPR_AA;
            case 1: return EXPR_IH;
            case 2: return EXPR_OU;
            case 3: return EXPR_EE;
            default: return EXPR_OH;
        }
    }

    private int pickLyricCueExpr(String lineText) {
        if (lineText != null) {
            for (int i = 0; i < lineText.length(); i++) {
                int v = vowelForChar(lineText.charAt(i));
                if (v >= 0) return v;
            }
        }
        return EXPR_CHEERFUL;
    }

    static int vowelForChar(char raw) {
        switch (Character.toLowerCase(raw)) {
            case 'a': case 'á': case 'à': case 'â': case 'ä': case 'あ': case 'ア':
                return EXPR_AA;
            case 'i': case 'í': case 'ì': case 'î': case 'ï': case 'い': case 'イ':
                return EXPR_IH;
            case 'u': case 'ú': case 'ù': case 'û': case 'ü': case 'う': case 'ウ':
                return EXPR_OU;
            case 'e': case 'é': case 'è': case 'ê': case 'ë': case 'え': case 'エ':
                return EXPR_EE;
            case 'o': case 'ó': case 'ò': case 'ô': case 'ö': case 'お': case 'オ':
                return EXPR_OH;
            default:
                return -1;
        }
    }

    private static int clampMood(int m) {
        return (m >= MOOD_ANNOYED && m <= MOOD_ERROR) ? m : MOOD_PROUD;
    }

    private static float clamp(float v, float lo, float hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    // Simple deterministic xorshift32 PRNG (no allocations, reproducible in tests).
    private float nextFloat() {
        int x = rngState;
        x ^= (x << 13);
        x ^= (x >>> 17);
        x ^= (x << 5);
        rngState = x == 0 ? 0x13579BDF : x;
        return (x & 0x7FFFFFFF) / (float) 0x7FFFFFFF;
    }

    private float nextRange(float lo, float hi) {
        return lo + nextFloat() * (hi - lo);
    }
}
