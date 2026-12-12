package jp.btpa;

import java.util.Arrays;

public final class VoiceFilterTest {
    private static final int RATE = 48000;

    public static void main(String[] args) {
        double low = outputRms(30, 6000, false);
        double voice = outputRms(900, 6000, false);
        require(voice > 3700, "The high-pass filter should preserve speech frequencies");
        require(low < voice * 0.32, "The high-pass filter should attenuate engine rumble");

        double quiet = outputRms(900, 150, true);
        double unprocessedQuiet = outputRms(900, 150, false);
        require(quiet < unprocessedQuiet * 0.35, "Fallback should attenuate quiet background noise");
        require(outputRms(900, 6000, true) > voice * 0.95, "Fallback should preserve clear speech");
        checkVoiceGate();
        System.out.println("VoiceFilterTest passed");
    }

    private static void checkVoiceGate() {
        VoiceGate gate = new VoiceGate(RATE);
        short[] block = new short[RATE / 200];
        require(!gate.apply(fill(block, 800)) && block[0] == 0, "Quiet input should be muted in standby");
        require(gate.apply(fill(block, 1600)) && block[0] == 1600, "The first loud block should play immediately");
        require(gate.apply(fill(block, 800)) && block[0] == 800, "The open gate should use a lower threshold");
        for (int i = 0; i < 49; i++) {
            require(gate.apply(fill(block, 200)) && block[0] == 200, "Short gaps should stay audible");
        }
        require(!gate.apply(fill(block, 200)) && block[0] == 0, "The gate should mute after 250 ms of quiet");
        require(gate.apply(fill(block, 1600)) && block[0] == 1600, "The next loud block should reopen the gate");
    }

    private static short[] fill(short[] block, int value) {
        Arrays.fill(block, (short) value);
        return block;
    }

    private static double outputRms(int frequency, int amplitude, boolean fallback) {
        VoiceFilter filter = new VoiceFilter(RATE, fallback);
        short[] samples = new short[480];
        double squares = 0;
        for (int offset = 0; offset < RATE; offset += samples.length) {
            for (int i = 0; i < samples.length; i++) {
                samples[i] = (short) (amplitude * Math.sin(2 * Math.PI * frequency * (offset + i) / RATE));
            }
            filter.apply(samples, samples.length);
            if (offset >= RATE / 2) {
                for (short sample : samples) {
                    squares += sample * sample;
                }
            }
        }
        return Math.sqrt(squares / (RATE / 2));
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
