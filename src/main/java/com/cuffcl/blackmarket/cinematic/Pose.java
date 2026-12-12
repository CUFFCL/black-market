package com.cuffcl.blackmarket.cinematic;

import java.util.Locale;

/**
 * A camera position and the direction it looks, in Minecraft's angles: yaw 0 looks to +z (south) and grows
 * when turning right, pitch is positive looking down. Yaw is not wrapped, so a path of poses can turn
 * past 180 degrees without jumping. Pure value, no Bukkit types.
 */
public record Pose(double x, double y, double z, double yaw, double pitch) {

    public static Pose of(double x, double y, double z, double yaw, double pitch) {
        return new Pose(x, y, z, yaw, pitch);
    }

    /** The pose at a point looking at another point. */
    public static Pose looking(double x, double y, double z, double tx, double ty, double tz) {
        double[] r = lookAngles(x, y, z, tx, ty, tz);
        return new Pose(x, y, z, r[0], r[1]);
    }

    /** {yaw, pitch} to look from one point at another. */
    public static double[] lookAngles(double x, double y, double z, double tx, double ty, double tz) {
        double dx = tx - x;
        double dy = ty - y;
        double dz = tz - z;
        double yaw = Math.toDegrees(Math.atan2(-dx, dz));
        double pitch = -Math.toDegrees(Math.atan2(dy, Math.hypot(dx, dz)));
        return new double[] {yaw, clampPitch(pitch)};
    }

    public Pose withRotation(double newYaw, double newPitch) {
        return new Pose(x, y, z, newYaw, clampPitch(newPitch));
    }

    public Pose withPosition(double nx, double ny, double nz) {
        return new Pose(nx, ny, nz, yaw, pitch);
    }

    /** The same direction, looking at a point. */
    public Pose lookingAt(double tx, double ty, double tz) {
        double[] r = lookAngles(x, y, z, tx, ty, tz);
        return new Pose(x, y, z, r[0], r[1]);
    }

    /** Unit vector of the view direction. */
    public double[] direction() {
        double ry = Math.toRadians(yaw);
        double rp = Math.toRadians(pitch);
        double h = Math.cos(rp);
        return new double[] {-Math.sin(ry) * h, -Math.sin(rp), Math.cos(ry) * h};
    }

    /**
     * Moved relative to where it looks: {@code forward} along the view direction (pitch included), {@code right}
     * to the right on the horizontal plane, {@code up} straight up.
     */
    public Pose offset(double forward, double up, double right) {
        double[] d = direction();
        double ry = Math.toRadians(yaw);
        // right of a yaw: turning right by 90 degrees
        double rx = -Math.sin(ry + Math.PI / 2);
        double rz = Math.cos(ry + Math.PI / 2);
        return new Pose(x + d[0] * forward + rx * right, y + d[1] * forward + up, z + d[2] * forward + rz * right, yaw, pitch);
    }

    public double distance(Pose o) {
        return Math.sqrt(distanceSquared(o.x, o.y, o.z));
    }

    public double distanceSquared(double ox, double oy, double oz) {
        double dx = x - ox;
        double dy = y - oy;
        double dz = z - oz;
        return dx * dx + dy * dy + dz * dz;
    }

    /** The angle between this view and another, in degrees (yaw and pitch combined). */
    public double angleTo(Pose o) {
        double[] a = direction();
        double[] b = o.direction();
        double dot = Math.max(-1, Math.min(1, a[0] * b[0] + a[1] * b[1] + a[2] * b[2]));
        return Math.toDegrees(Math.acos(dot));
    }

    /** -180 (exclusive) .. 180. */
    public static double wrap(double degrees) {
        double d = degrees % 360.0;
        if (d >= 180) {
            d -= 360;
        } else if (d < -180) {
            d += 360;
        }
        return d;
    }

    public static double clampPitch(double pitch) {
        return Math.max(-89.5, Math.min(89.5, pitch));
    }

    @Override
    public String toString() {
        return String.format(Locale.ROOT, "%.2f %.2f %.2f %.1f %.1f", x, y, z, yaw, pitch);
    }
}
