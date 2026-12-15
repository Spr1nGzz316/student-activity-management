package org.xd.activity;

import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ActivityValidationTest {
    @Test
    void liveLinksAreOptionalAndMustBeHttpWebAddresses() {
        assertNull(ActivityService.validateLiveUrl("  "));
        String url = "https://live.example.org/watch?event=1";
        assertEquals(url, ActivityService.validateLiveUrl(" " + url + " "));
        for (String invalid : new String[]{"https://", "not a link", "javascript:alert(1)",
                "http://user@example.org", "https://example.org:90000", "//example.org"}) {
            assertThrows(ActivityProblem.class, () -> ActivityService.validateLiveUrl(invalid));
        }
    }

    @Test
    void blankAndOversizedFieldsAreRejected() {
        assertEquals("讲座", ActivityService.required(" 讲座 ", "名称", 2));
        assertThrows(ActivityProblem.class, () -> ActivityService.required(null, "名称", 2));
        assertThrows(ActivityProblem.class, () -> ActivityService.required("　", "名称", 2));
        assertThrows(ActivityProblem.class, () -> ActivityService.required("超出长度", "名称", 2));
    }

    @Test
    void timestampsUseDatabasePrecision() {
        LocalDateTime time = LocalDateTime.of(2026, 12, 15, 12, 30, 1, 200000);
        assertEquals(time.withNano(0), ActivityService.validTime(time, "开始时间"));
        assertThrows(ActivityProblem.class, () -> ActivityService.validTime(null, "结束时间"));
        assertThrows(ActivityProblem.class, () -> ActivityService.validTime(time.withYear(900), "开始时间"));
    }
}
