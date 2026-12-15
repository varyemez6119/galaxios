package com.kiriko.dash;

/**
 * Motorcycle lean angle from phone sensors.
 *
 * A phone only feels "apparent gravity" (gravity + centripetal acceleration). In a
 * steady turn that vector lines up with the bike, so an accelerometer/orientation based
 * angle reads close to 0° even at 40° of lean. This estimator instead:
 *  - integrates the gyroscope's roll rate about the bike's forward axis (fast, no lag),
 *  - corrects drift towards the kinematic lean atan(v·ω/g) while moving, where ω is the
 *    yaw rate about true vertical and v the GPS speed,
 *  - corrects towards the accelerometer angle only when (nearly) stopped.
 *
 * Phone frame: x right, y up, z out of the screen. {@link #calibrate} stores the bike's
 * "up" (gravity while upright) and "right" (the screen's right edge) directions.
 */
final class LeanEstimator {
    static final double G = 9.80665;
    private double[] up = {0, 1, 0};      // bike up, phone frame, unit
    private double[] right = {1, 0, 0};   // bike right, unit, orthogonal to up
    private double[] forward = cross(right, up);
    private double phi;                   // rotation about forward; positive = left lean
    private boolean started;

    void calibrate(double[] gravity, double[] screenRight) {
        double[] u = normalize(gravity);
        if (u == null) return;
        double[] r = sub(screenRight, scale(u, dot(screenRight, u)));
        r = normalize(r);
        if (r == null) return;
        up = u;
        right = r;
        forward = cross(right, up);
        phi = 0;
        started = true;
    }

    double[] up() { return up.clone(); }
    double[] right() { return right.clone(); }

    /** Accelerometer lean (valid only when not accelerating), positive = left. */
    double staticLean(double[] accel) {
        // Leaning left (phone turns counter-clockwise for the rider) makes world-up drift
        // towards the phone's right edge in phone coordinates.
        return Math.atan2(dot(accel, right), dot(accel, up));
    }

    /** World-vertical component of the rotation rate (rad/s), using the current lean. */
    double yawRate(double[] gyro) {
        double[] worldUp = add(scale(up, Math.cos(phi)), scale(right, Math.sin(phi)));
        return dot(gyro, worldUp);
    }

    /**
     * @param gyro  rad/s, phone frame
     * @param accel m/s² including gravity, phone frame
     * @param speed m/s from GPS, NaN when unknown
     * @param dt    seconds since previous call
     * @return lean in degrees, positive = right
     */
    /** Gravity mostly along the forward axis: more than ~60° of pitch from the zero position. */
    boolean tippedOver(double[] accel) {
        double planar = Math.hypot(dot(accel, up), dot(accel, right));
        return planar < 0.5 * Math.sqrt(dot(accel, accel));
    }

    double update(double[] gyro, double[] accel, double speed, double dt) {
        if (!started) { phi = tippedOver(accel) ? 0 : staticLean(accel); started = true; }
        dt = Math.max(0, Math.min(dt, 0.2));
        phi = wrap(phi + dot(gyro, forward) * dt);
        double reference, tau;
        if (Double.isFinite(speed) && speed > 4) {
            // Kinematic lean of a coordinated turn. Sign: turning left (positive yaw about
            // up) means leaning left (positive phi).
            reference = Math.atan(speed * yawRate(gyro) / G);
            tau = 2.0;
        } else if (Double.isFinite(speed) && speed > 1.5) {
            reference = phi;           // rolling slowly: trust the gyro only
            tau = 1;
        } else if (tippedOver(accel)) {
            // The phone is pitched more than ~60° away from its zero position (for example
            // calibrated upright, now lying flat). Lean about the forward axis is undefined
            // there and tiny tilts would read as 10–20°, so settle on 0 instead.
            reference = 0;
            tau = 0.5;
        } else {
            reference = staticLean(accel);
            tau = 0.5;
        }
        double k = dt / (tau + dt);
        // No upper limit: any rotation is shown, wrapped to ±180° (blend along the short way).
        phi = wrap(phi + wrap(reference - phi) * k);
        return -Math.toDegrees(phi);
    }

    static double wrap(double angle) {
        return Math.atan2(Math.sin(angle), Math.cos(angle));
    }

    static double dot(double[] a, double[] b) { return a[0] * b[0] + a[1] * b[1] + a[2] * b[2]; }
    static double[] cross(double[] a, double[] b) {
        return new double[]{a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]};
    }
    static double[] scale(double[] a, double s) { return new double[]{a[0] * s, a[1] * s, a[2] * s}; }
    static double[] add(double[] a, double[] b) { return new double[]{a[0] + b[0], a[1] + b[1], a[2] + b[2]}; }
    static double[] sub(double[] a, double[] b) { return new double[]{a[0] - b[0], a[1] - b[1], a[2] - b[2]}; }
    static double[] normalize(double[] a) {
        double n = Math.sqrt(dot(a, a));
        return n < 1e-6 ? null : scale(a, 1 / n);
    }
}
