package com.lyricsync.app.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class LyraMascotStateTest {

    @Test
    public void moodTransitionsAndFxKinds() {
        LyraMascotState s = new LyraMascotState(42);

        s.setMood(LyraMascotState.MOOD_ANNOYED);
        s.step(0.016f);
        assertEquals(LyraMascotState.EXPR_POUTY, s.currentExpression());

        s.setMood(LyraMascotState.MOOD_SMUG);
        s.step(0.016f);
        assertEquals(LyraMascotState.EXPR_SMUG, s.currentExpression());
        assertEquals(LyraMascotState.FX_SPARKLE, s.outFxKind);

        s.setMood(LyraMascotState.MOOD_THINKING);
        s.step(0.016f);
        assertEquals(LyraMascotState.FX_THINKING_DOTS, s.outFxKind);

        s.setMood(LyraMascotState.MOOD_SLEEPY);
        s.step(0.016f);
        assertEquals(LyraMascotState.EXPR_SLEEPY, s.currentExpression());
        assertEquals(LyraMascotState.FX_SLEEP_Z, s.outFxKind);

        s.setMood(LyraMascotState.MOOD_ERROR);
        s.step(0.016f);
        assertEquals(LyraMascotState.EXPR_HURT, s.currentExpression());
        assertEquals(LyraMascotState.FX_SWEAT, s.outFxKind);
    }

    @Test
    public void naturalBlinkOccursWhenAwakeAndNeverWhenSleepy() {
        LyraMascotState awake = new LyraMascotState(7);
        awake.setMood(LyraMascotState.MOOD_PROUD);
        boolean sawBlink = false;
        boolean sawOpenAfterBlink = false;
        for (int i = 0; i < 600; i++) { // 10 seconds at 60fps
            awake.step(1f / 60f);
            if (awake.currentExpression() == LyraMascotState.EXPR_BLINK) {
                sawBlink = true;
            } else if (sawBlink) {
                sawOpenAfterBlink = true;
                break;
            }
        }
        assertTrue("Expected natural blink within 10s", sawBlink);
        assertTrue("Expected eyes to reopen after blink", sawOpenAfterBlink);

        LyraMascotState sleepy = new LyraMascotState(7);
        sleepy.setMood(LyraMascotState.MOOD_SLEEPY);
        for (int i = 0; i < 600; i++) {
            sleepy.step(1f / 60f);
            assertEquals(LyraMascotState.EXPR_SLEEPY, sleepy.currentExpression());
        }
    }

    @Test
    public void thinkingCyclesCuriousGlances() {
        LyraMascotState s = new LyraMascotState(123);
        s.setMood(LyraMascotState.MOOD_THINKING);
        boolean sawGlance = false;
        for (int i = 0; i < 360; i++) {
            s.step(1f / 60f);
            int e = s.currentExpression();
            if (e == LyraMascotState.EXPR_LOOK_UP
                    || e == LyraMascotState.EXPR_LOOK_LEFT
                    || e == LyraMascotState.EXPR_LOOK_RIGHT
                    || e == LyraMascotState.EXPR_CONFUSED) {
                sawGlance = true;
                break;
            }
        }
        assertTrue("Expected thinking state to glance around", sawGlance);
    }

    @Test
    public void musicGrooveDrivesNotesAndHairSway() {
        LyraMascotState s = new LyraMascotState(99);
        s.setMood(LyraMascotState.MOOD_PROUD);
        s.setPlaying(true);

        float maxHeadRot = 0f;
        float maxHairRot = 0f;
        boolean sawNotes = false;
        for (int i = 0; i < 180; i++) {
            s.step(1f / 60f);
            maxHeadRot = Math.max(maxHeadRot, Math.abs(s.outHeadRotDeg));
            maxHairRot = Math.max(maxHairRot, Math.abs(s.outHairRotLDeg));
            if (s.outFxKind == LyraMascotState.FX_MUSIC_NOTES) sawNotes = true;
        }
        assertTrue("Expected rhythmic head sway while playing", maxHeadRot > 2.5f);
        assertTrue("Expected trailing hair motion while playing", maxHairRot > 1.5f);
        assertTrue("Expected floating music notes while playing", sawNotes);

        s.onLyricLine("Aoi sora");
        s.step(0.016f);
        assertEquals(LyraMascotState.EXPR_AA, s.currentExpression());

        // Pausing smoothly removes music notes
        s.setPlaying(false);
        for (int i = 0; i < 120; i++) s.step(1f / 60f);
        assertEquals(LyraMascotState.FX_NONE, s.outFxKind);
    }

    @Test
    public void talkingLipSyncExtractsVowelsAndDecays() {
        LyraMascotState s = new LyraMascotState(55);
        s.setMood(LyraMascotState.MOOD_THINKING);

        assertEquals(LyraMascotState.EXPR_AA, LyraMascotState.vowelForChar('A'));
        assertEquals(LyraMascotState.EXPR_IH, LyraMascotState.vowelForChar('i'));
        assertEquals(LyraMascotState.EXPR_OU, LyraMascotState.vowelForChar('u'));
        assertEquals(LyraMascotState.EXPR_EE, LyraMascotState.vowelForChar('e'));
        assertEquals(LyraMascotState.EXPR_OH, LyraMascotState.vowelForChar('o'));
        assertEquals(LyraMascotState.EXPR_AA, LyraMascotState.vowelForChar('あ'));

        s.pulseTalk("oh!");
        assertTrue(s.isTalking());
        assertEquals(LyraMascotState.EXPR_OH, s.currentExpression());

        // After ~0.4s without new chunks, talking settles cleanly
        for (int i = 0; i < 30; i++) s.step(1f / 60f);
        assertFalse(s.isTalking());
    }

    @Test
    public void pokeCyclesReactionsAndResetsAfterPause() {
        LyraMascotState s = new LyraMascotState(17);

        s.poke();
        assertEquals(1, s.pokeStreak());
        assertEquals(LyraMascotState.EXPR_HAPPY, s.currentExpression());

        s.poke();
        assertEquals(2, s.pokeStreak());
        assertEquals(LyraMascotState.EXPR_AFFECTION, s.currentExpression());
        s.step(0.016f);
        assertEquals(LyraMascotState.FX_HEART, s.outFxKind);

        s.poke();
        assertEquals(3, s.pokeStreak());
        assertEquals(LyraMascotState.EXPR_SHY, s.currentExpression());

        s.poke();
        assertEquals(4, s.pokeStreak());
        assertEquals(LyraMascotState.EXPR_SHOCKED, s.currentExpression());

        s.poke();
        assertEquals(5, s.pokeStreak());
        assertEquals(LyraMascotState.EXPR_POUTY, s.currentExpression());

        // Wait > 5 seconds: poke lease expires and streak resets on next poke
        for (int i = 0; i < 320; i++) s.step(1f / 60f);
        s.poke();
        assertEquals(1, s.pokeStreak());
        assertEquals(LyraMascotState.EXPR_HAPPY, s.currentExpression());
    }

    @Test
    public void physicsStayBoundedEvenAfterHugeDtSpike() {
        LyraMascotState s = new LyraMascotState(31);
        s.setPlaying(true);
        s.poke();
        for (int i = 0; i < 20; i++) {
            s.step(5.0f); // extreme dt spike (clamped internally)
            assertFalse(Float.isNaN(s.outHeadY));
            assertFalse(Float.isNaN(s.outHeadRotDeg));
            assertFalse(Float.isNaN(s.outHairRotLDeg));
            assertTrue(s.outHeadY >= -9.1f && s.outHeadY <= 8.1f);
            assertTrue(s.outHeadRotDeg >= -11.1f && s.outHeadRotDeg <= 11.1f);
            assertTrue(s.currentExpression() >= 0 && s.currentExpression() < LyraMascotState.EXPR_COUNT);
        }
    }
}
