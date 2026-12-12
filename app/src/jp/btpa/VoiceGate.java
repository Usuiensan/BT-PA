package jp.btpa;

import java.util.Arrays;

final class VoiceGate {
    // Approx. -30 dBFS to open and -34 dBFS to stay open, measured as RMS.
    private static final int OPEN_RMS = 1036;
    private static final int HOLD_RMS = 654;

    private final int hangoverFrames;
    private int remaining;

    VoiceGate(int sampleRate) {
        hangoverFrames = sampleRate / 4;
    }

    boolean apply(short[] block) {
        long squares = 0;
        for (int sample : block) squares += sample * sample;
        int threshold = remaining > 0 ? HOLD_RMS : OPEN_RMS;
        if (squares >= (long) threshold * threshold * block.length) {
            remaining = hangoverFrames;
        } else {
            remaining = Math.max(0, remaining - block.length);
        }
        if (remaining == 0) Arrays.fill(block, (short) 0);
        return remaining > 0;
    }
}
