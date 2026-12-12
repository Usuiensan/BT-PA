package jp.btpa;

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
        System.out.println("VoiceFilterTest passed");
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
