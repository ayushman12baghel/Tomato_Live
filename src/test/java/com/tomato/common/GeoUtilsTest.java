package com.tomato.common;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class GeoUtilsTest {

    @Test
    void zeroDistanceForSamePoint() {
        assertEquals(0.0, GeoUtils.haversineMeters(12.9716, 77.5946, 12.9716, 77.5946), 1e-6);
    }

    @Test
    void oneDegreeLatitudeIsRoughly111Km() {
        double dist = GeoUtils.haversineMeters(12.0, 77.0, 13.0, 77.0);
        assertTrue(dist > 111_000 && dist < 111_400, "Unexpected distance: " + dist);
    }

    @Test
    void offsetPointMovesExpectedDistance() {
        double[] moved = GeoUtils.offsetPoint(12.9716, 77.5946, 300.0, 400.0);
        double dist = GeoUtils.haversineMeters(12.9716, 77.5946, moved[0], moved[1]);
        assertEquals(500.0, dist, 5.0);
    }
}
