package org.xd.activity;

import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CheckinValidationTest {
    @Test
    void distancesAreInMetersAndHandleTheInternationalDateLine() {
        assertEquals(0, CheckinService.distanceMeters(34, 108, 34, 108));
        assertEquals(111.195, CheckinService.distanceMeters(34, 108, 34.001, 108), .01);
        assertEquals(222.39, CheckinService.distanceMeters(0, 179.999, 0, -179.999), .01);
        assertEquals(20_015_087, CheckinService.distanceMeters(0, 0, 0, 180), 1);
    }

    @Test
    void coordinatesMustBePresentFiniteAndInRange() {
        CheckinService.validateCoordinates(90d, -180d);
        CheckinService.validateCoordinates(-90d, 180d);
        for (Double n : new Double[]{null, Double.NaN, Double.POSITIVE_INFINITY, -181d, 181d}) {
            assertThrows(ActivityProblem.class, () -> CheckinService.validateCoordinates(n, 0d));
            assertThrows(ActivityProblem.class, () -> CheckinService.validateCoordinates(0d, n));
        }
        assertThrows(ActivityProblem.class, () -> CheckinService.validateCoordinates(-90.00001, 0d));
    }

    @Test
    void screensShareOneCodeForThirtySecondsAndNeverExtendItByPolling() {
        var codes = new CheckinCodes();
        var time = LocalDateTime.of(2026, 12, 16, 9, 5, 7, 555_000_000);
        var close = time.plusSeconds(45);
        var first = codes.display(1, 1, time, close, 30);
        assertEquals(time.plusSeconds(30), first.expiresAt());
        assertEquals(first, codes.display(1, 1, time.plusSeconds(29), close, 30));
        assertTrue(codes.matches(1, 1, first.code(), first.expiresAt().minusNanos(1)));
        assertFalse(codes.matches(1, 1, first.code(), first.expiresAt()));
        assertFalse(codes.matches(2, 1, first.code(), time));
        var second = codes.display(1, 1, first.expiresAt(), close, 30);
        assertNotEquals(first.code(), second.code());
        assertEquals(close, second.expiresAt());
        assertFalse(codes.matches(1, 2, second.code(), time.plusSeconds(31)));
        var rescheduled = codes.display(1, 2, time.plusSeconds(31), close, 30);
        assertNotEquals(second.code(), rescheduled.code());
        assertTrue(codes.matches(1, 2, rescheduled.code(), time.plusSeconds(31)));
    }
}
