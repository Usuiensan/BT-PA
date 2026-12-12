package jp.btpa;

import java.util.Arrays;

final class VoiceGate {
    static final int MAX_SENSITIVITY = 20;
    static final int DEFAULT_SENSITIVITY = 8;

    private final int hangoverFrames;
    private int remaining;
    private int rms;

    VoiceGate(int sampleRate) {
        hangoverFrames = sampleRate / 4;
    }

    static int thresholdFor(int sensitivity) {
        return (int) Math.round(32768 * Math.pow(10, (-32 - sensitivity) / 20.0));
    }

    boolean apply(short[] block, int openThreshold) {
        long squares = 0;
        for (int sample : block) squares += sample * sample;
        rms = (int) Math.sqrt((double) squares / block.length);
        int threshold = remaining > 0 ? openThreshold * 63 / 100 : openThreshold;
        if (rms >= threshold) {
            remaining = hangoverFrames;
        } else {
            remaining = Math.max(0, remaining - block.length);
        }
        if (remaining == 0) Arrays.fill(block, (short) 0);
        return remaining > 0;
    }

    int level() {
        if (rms == 0) return 0;
        return Math.max(0, 60 + (int) Math.round(20 * Math.log10(rms / 32768.0)));
    }
}
