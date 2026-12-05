package com.thecarlauncher.util;

/**
 * Motor sesi, the last stage before the speakers: makes the engine sound clean and bright in a car
 * with a subwoofer.
 *  1. sub cut: 2nd-order high-pass at 70 Hz — the recordings carry rumble below that which the
 *     Denon subwoofer turns into body shake ("araba titriyor"); an engine note does not need it
 *  2. bass: low shelf at 150 Hz, −9 … 0 dB (Az / Normal / Güçlü)
 *  3. brightness: high shelf at 2.5 kHz, 0 … +7 dB (the combustion edge that makes it read as an
 *     engine rather than a hum)
 *  4. soft limiter: tanh above −3 dBFS, so loud revs round off instead of crackling
 * Biquads after R. Bristow-Johnson's Audio EQ Cookbook. Pure Java, mono, per sample.
 */
public final class MotorTone {
    private final float sr;
    private final Biquad hp = new Biquad(), low = new Biquad(), high = new Biquad();
    private float lastBass = Float.NaN, lastBright = Float.NaN;

    public MotorTone(int sampleRate) {
        sr = sampleRate;
        hp.highPass(70, 0.7071, sr);
    }

    /** bass: 0.35 (Az) … 1.0 (Güçlü) as stored; bright: 0 … 1. */
    public void set(float bass, float bright) {
        if (bass != lastBass) { lastBass = bass; low.lowShelf(150, (float) (20 * Math.log10(Math.max(0.3, Math.min(1.0, bass)))), sr); }
        if (bright != lastBright) { lastBright = bright; high.highShelf(Math.min(2500, sr * 0.4f), 7f * Math.max(0, Math.min(1, bright)), sr); }
    }

    /** In place, raw sample units (±32768 full scale). */
    public void process(float[] x, int n, float vol) {
        final float full = 32767f, knee = 0.7f * full;
        for (int i = 0; i < n; i++) {
            float s = high.run(low.run(hp.run(x[i]))) * vol;
            float a = Math.abs(s);
            if (a > knee) {   // soft limiter above −3 dBFS
                float over = (a - knee) / (full - knee);
                float y = knee + (full - knee) * (float) Math.tanh(over);
                s = s < 0 ? -y : y;
            }
            x[i] = s;
        }
    }

    static final class Biquad {
        private float b0 = 1, b1, b2, a1, a2, z1, z2;

        float run(float x) {   // transposed direct form II
            float y = b0 * x + z1;
            z1 = b1 * x - a1 * y + z2;
            z2 = b2 * x - a2 * y;
            return y;
        }

        void highPass(double f, double q, double sr) {
            double w = 2 * Math.PI * f / sr, c = Math.cos(w), al = Math.sin(w) / (2 * q), a0 = 1 + al;
            set((1 + c) / 2, -(1 + c), (1 + c) / 2, a0, -2 * c, 1 - al);
        }

        void lowShelf(double f, double db, double sr) {
            double A = Math.pow(10, db / 40), w = 2 * Math.PI * f / sr, c = Math.cos(w), s = Math.sin(w), al = s / 2 * Math.sqrt(2), sq = 2 * Math.sqrt(A) * al;
            set(A * ((A + 1) - (A - 1) * c + sq), 2 * A * ((A - 1) - (A + 1) * c), A * ((A + 1) - (A - 1) * c - sq),
                (A + 1) + (A - 1) * c + sq, -2 * ((A - 1) + (A + 1) * c), (A + 1) + (A - 1) * c - sq);
        }

        void highShelf(double f, double db, double sr) {
            double A = Math.pow(10, db / 40), w = 2 * Math.PI * f / sr, c = Math.cos(w), s = Math.sin(w), al = s / 2 * Math.sqrt(2), sq = 2 * Math.sqrt(A) * al;
            set(A * ((A + 1) + (A - 1) * c + sq), -2 * A * ((A - 1) + (A + 1) * c), A * ((A + 1) + (A - 1) * c - sq),
                (A + 1) - (A - 1) * c + sq, 2 * ((A - 1) - (A + 1) * c), (A + 1) - (A - 1) * c - sq);
        }

        private void set(double nb0, double nb1, double nb2, double a0, double na1, double na2) {
            b0 = (float) (nb0 / a0); b1 = (float) (nb1 / a0); b2 = (float) (nb2 / a0); a1 = (float) (na1 / a0); a2 = (float) (na2 / a0);
        }
    }
}
