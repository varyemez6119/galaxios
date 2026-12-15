package com.kiriko.dash;

/**
 * Artificial horizon roll/pitch, ported unchanged from KIRIKO SENSOR PRO
 * (Attitude.kt mountedTilt + its filtering) so both apps show the same numbers.
 *
 * Without a reference the angles come straight from SensorManager.getOrientation.
 * "Yapay ufku sıfırla" stores the current rotation matrix as the level reference; after
 * that the tilt is measured relative to it, keeping the mount's heading as forward.
 */
final class Horizon {
    private Horizon() {}

    /** @return {roll, pitch} in degrees. */
    static float[] mountedTilt(float[] reference, float[] current) {
        float x = projected(reference, current, 0);
        float y = projected(reference, current, 1);
        float z = projected(reference, current, 2);
        // Preserve the vehicle's initial heading as its forward axis while levelling the mount.
        double heading = Math.hypot(reference[1], reference[4]) > 0.08f
                ? Math.atan2(reference[1], reference[4])
                : Math.atan2(-reference[3], reference[0]);
        double right = x * Math.cos(heading) - y * Math.sin(heading);
        double forward = x * Math.sin(heading) + y * Math.cos(heading);
        return new float[]{
                (float) Math.toDegrees(Math.atan2(-right, z)),
                (float) Math.toDegrees(Math.asin(-Math.max(-1, Math.min(1, forward))))};
    }

    // Project the measured up vector onto the original world axes of the mount.
    private static float projected(float[] reference, float[] current, int row) {
        return current[6] * reference[row * 3] + current[7] * reference[row * 3 + 1]
                + current[8] * reference[row * 3 + 2];
    }

    static float wrap(float value) {
        return ((value + 180f) % 360f + 360f) % 360f - 180f;
    }
}
