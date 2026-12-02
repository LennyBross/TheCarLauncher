package com.thecarlauncher.util;

/**
 * Motor sesi, control side: turns the car's sparse OBD readings (rpm arrives 4–8 times a second,
 * sometimes late, sometimes not at all) into a smooth rpm and load for the voice, every audio block.
 *
 * Why: the voice used to chase each new reading with a one-pole filter, so a 5 Hz rpm became a
 * staircase you could hear as small pitch steps, and losing OBD muted the engine at once. Racing
 * games feed their engine audio from physics at 60+ Hz; we only have the ECU, so this class
 * rebuilds a continuous curve from it:
 *  - each reading also gives a rate (rpm/s); between readings the curve keeps that rate for a short
 *    while (at most PREDICT seconds) instead of standing still;
 *  - a critically damped spring follows that target: no overshoot, no corners, ~60 ms behind;
 *  - load (gas) rises fast and falls a bit slower, like a real intake; a quick drop of the revs at
 *    speed counts as lifting off;
 *  - when readings stop, the engine settles toward idle and fades out only after a few seconds;
 *    a reading under 300 rpm means the engine is off.
 *
 * Pure Java (no Android): the same code renders the comparison samples on a desktop.
 */
public final class MotorDrive {
    public static final float PREDICT = 0.15f;      // s of rate carried past the last reading
    public static final float HOLD = 0.6f;          // s without readings before easing to idle
    public static final float SILENCE = 6f;         // s without readings before fading out

    // car side (diesel) and voice side (chosen engine) ranges
    private float carIdle = 780, carMax = 4300, idle = 900, red = 9000, curve = 0.85f;

    // last readings
    private long lastAt = -1;
    private float lastRpm = -1, rate, demand, lastStep;
    // outputs
    private float rpm = -1, vel, load, vol;
    private boolean off = true;

    public void range(float carIdle, float carMax, float idle, float red, float curve) {
        this.carIdle = carIdle; this.carMax = Math.max(carIdle + 500, carMax);
        this.idle = idle; this.red = red; this.curve = curve;
    }

    /** A new reading from the car: real rpm and the driver's demand 0…1 (pedal / load / estimate). */
    public void reading(long atMs, float carRpm, float demand01) {
        if (carRpm < 0) return;
        float r = toVoice(carRpm);
        lastStep = lastRpm < 0 ? 0 : Math.abs(r - lastRpm);
        if (lastAt > 0 && atMs > lastAt && atMs - lastAt < 1500) {
            float rr = (r - lastRpm) * 1000f / (atMs - lastAt);
            rr = Math.max(-6000, Math.min(6000, rr));
            rate += (rr - rate) * 0.6f;
        } else rate = 0;
        // lifting off at speed: revs falling fast with the engine well above idle
        float d = demand01;
        if (rate < -900 && r > idle * 1.6f) d = Math.min(d, 0.05f);
        demand = Math.max(0, Math.min(1, d));
        off = carRpm < 300;
        lastAt = atMs; lastRpm = r;
        if (rpm < 0) rpm = r;
    }

    /** Car rpm → the voice's rpm: the diesel's band stretched over the engine's idle…redline. */
    public float toVoice(float carRpm) {
        float f = (carRpm - carIdle) / (carMax - carIdle);
        f = Math.max(0, Math.min(1.03f, f));
        return idle + (float) Math.pow(f, curve) * (red * 0.97f - idle);
    }

    /** Advances dt seconds (one audio block) at time nowMs. */
    public void step(float dt, long nowMs) {
        if (lastAt < 0) { vol += (0 - vol) * Math.min(1, dt / 0.3f); return; }
        float age = (nowMs - lastAt) / 1000f;
        float target, wantLoad = demand, wantVol = off ? 0 : 1;
        if (age <= HOLD) {
            // carry the rate a little past the reading, but never further than half the last step
            // (a single jump must not be extrapolated into an overshoot)
            float ahead = rate * Math.min(age, PREDICT), cap = 0.5f * lastStep;
            target = lastRpm + Math.max(-cap, Math.min(cap, ahead));
        } else {
            // no news: settle toward idle, gently, and forget the gas
            float k = 1 - (float) Math.exp(-(age - HOLD) / 1.5f);
            target = lastRpm + (idle - lastRpm) * k;
            wantLoad = 0;
            if (age > SILENCE) wantVol = 0;
        }
        target = Math.max(idle * 0.92f, Math.min(red, target));
        // critically damped spring, ω = 22 rad/s (≈ 60 ms to settle most of a step)
        float w = 22f;
        if (rpm < 0) rpm = target;
        float acc = w * w * (target - rpm) - 2 * w * vel;
        vel += acc * dt;
        rpm += vel * dt;
        // gas: in ~50 ms, out ~180 ms
        float tau = wantLoad > load ? 0.05f : 0.18f;
        load += (wantLoad - load) * Math.min(1, dt / tau);
        // volume: on in 0.3 s, off in 1 s
        float tv = wantVol > vol ? 0.3f : 1.0f;
        vol += (wantVol - vol) * Math.min(1, dt / tv);
    }

    public float rpm() { return Math.max(idle * 0.9f, rpm); }
    public float load() { return load; }
    public float volume() { return vol; }
    public boolean hasData() { return lastAt > 0; }
}
