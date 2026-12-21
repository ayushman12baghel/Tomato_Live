package com.tomato.common;

public final class GeoUtils {

    private static final double EARTH_RADIUS_METERS = 6_371_000.0;

    private GeoUtils() {
    }

    public static double haversineMeters(double lat1, double lng1, double lat2, double lng2) {
        double dLat = Math.toRadians(lat2 - lat1);
        double dLng = Math.toRadians(lng2 - lng1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLng / 2) * Math.sin(dLng / 2);
        double c = 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
        return EARTH_RADIUS_METERS * c;
    }

    public static double[] offsetPoint(double lat, double lng, double northMeters, double eastMeters) {
        double newLat = lat + Math.toDegrees(northMeters / EARTH_RADIUS_METERS);
        double cosLat = Math.max(0.01, Math.cos(Math.toRadians(lat)));
        double newLng = lng + Math.toDegrees(eastMeters / (EARTH_RADIUS_METERS * cosLat));
        return new double[]{clamp(newLat, -90.0, 90.0), clamp(newLng, -180.0, 180.0)};
    }

    private static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }
}
