package jp.btpa;

final class VoiceFilter {
    private final float highPass;
    private final float attack;
    private final float release;
    private final boolean useGate;
    private float previousInput;
    private float previousOutput;
    private float envelope;

    VoiceFilter(int sampleRate, boolean useGate) {
        highPass = (float) Math.exp(-2 * Math.PI * 120 / sampleRate);
        attack = (float) (1 - Math.exp(-1.0 / (sampleRate * 0.004)));
        release = (float) (1 - Math.exp(-1.0 / (sampleRate * 0.120)));
        this.useGate = useGate;
    }

    void apply(short[] samples, int count) {
        for (int i = 0; i < count; i++) {
            float input = samples[i];
            float output = highPass * (previousOutput + input - previousInput);
            previousInput = input;
            previousOutput = output;
            if (useGate) {
                float level = Math.abs(output);
                envelope += (level - envelope) * (level > envelope ? attack : release);
                float gain = Math.max(0.25f, Math.min(1f, envelope / 700f));
                output *= gain;
            }
            samples[i] = (short) Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, output));
        }
    }
}
