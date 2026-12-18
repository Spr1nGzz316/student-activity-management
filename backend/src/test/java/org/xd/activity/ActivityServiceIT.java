package org.xd.activity;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.xd.activity.Activity.*;
import static org.junit.jupiter.api.Assertions.*;

// 使用已初始化的本机 MySQL。每个测试单独开启事务，完成后由 Spring 回滚。
@SpringBootTest
@Transactional
class ActivityServiceIT {
    @Autowired ActivityService service;
    @Autowired ActivityMapper mapper;
    @Autowired JdbcTemplate jdbc;
    @Autowired org.apache.ibatis.session.SqlSession sqlSession;

    private final String tag = "验收-" + UUID.randomUUID().toString().substring(0, 8);
    private final LocalDateTime start = LocalDateTime.now(ZoneId.of("Asia/Shanghai"))
            .plusDays(3).withHour(13).withMinute(0).withSecond(0).withNano(0);
    private final Registration entry = new Registration("验收同学", "13900001000", "软件学院");

    private Form form(String name, LocalDateTime time, int capacity) {
        return new Form(name, service.types().get(0).id(), "演示", time, time.plusHours(2), "G324",
                time.minusHours(1), capacity, null, null, List.of(), null);
    }

    private Activity create(String name, LocalDateTime time) {
        return service.create("admin", form(name, time, 10), List.of()).activity();
    }

    private long version(long id) {
        return service.detail(id).activity().version();
    }

    private Detail publish(long id) {
        return service.publish(id, new Publication(null, version(id)));
    }

    private static Form withVersion(Form f, long version) {
        return new Form(f.name(), f.typeId(), f.description(), f.startTime(), f.endTime(), f.location(),
                f.registrationDeadline(), f.capacity(), f.liveUrl(), f.pageExpiresAt(), f.removeAttachmentIds(), version);
    }

    @Test
    void statusChangesAtExactDeadlineAndEndTime() {
        long id = create(tag, start).id();
        assertEquals(Status.UNPUBLISHED, mapper.find(id, start.plusDays(1)).status());
        Activity row = publish(id).activity();
        assertEquals(row.endTime(), row.pageExpiresAt());
        assertEquals(Status.OPEN, mapper.find(id, row.registrationDeadline().minusSeconds(1)).status());
        assertEquals(Status.CLOSED, mapper.find(id, row.registrationDeadline()).status());
        assertEquals(Status.ENDED, mapper.find(id, row.endTime()).status());
    }

    @Test
    void filtersIncludeLastDayAndTheFinalEmptyPageFallsBack() {
        var date = start.toLocalDate();
        long first = create(tag + " 0", start.withHour(23).withMinute(59)).id();
        for (int i = 1; i < 9; i++) create(tag + " " + i, start);
        create(tag + " 次日", start.plusDays(1));
        long type = service.types().get(0).id();
        Search second = new Search(tag, type, Status.UNPUBLISHED, date, date, 2);
        Page result = service.search(second);
        assertEquals(9, result.total());
        assertEquals(1, result.items().size());
        assertEquals(first, result.items().get(0).id());
        service.delete(first, version(first));
        assertEquals(1, service.search(second).page());
        assertEquals(8, service.search(second).total());
        assertThrows(ActivityProblem.class, () -> service.search(
                new Search(tag, null, null, date, date.minusDays(1), 1)));
    }

    @Test
    void expirationIsSeparateFromDeadlineAndRevokesBothPublicOperations() {
        long id = create(tag, start).id();
        String code = publish(id).activity().publicCode();
        jdbc.update("UPDATE activity SET page_expires_at = NOW() - INTERVAL 1 MINUTE WHERE id=?", id);
        // 手动 SQL 在同一测试事务内绕过了 MyBatis。清理一级缓存，模拟下一次请求。
        sqlSession.clearCache();
        Activity refreshed = service.detail(id).activity();
        assertTrue(refreshed.pageExpiresAt().isBefore(LocalDateTime.now(ZoneId.of("Asia/Shanghai"))));
        assertEquals(Status.OPEN, refreshed.status());
        assertEquals(410, assertThrows(ActivityProblem.class, () -> service.publicDetail(code)).status.value());
        assertEquals(410, assertThrows(ActivityProblem.class, () -> service.register(code, entry)).status.value());
        assertEquals(0, service.detail(id).activity().registeredCount());
    }

    @Test
    void publishedLinkAndRegistrationSurviveEditsIncludingPastActivities() {
        long id = create(tag, start).id();
        String code = publish(id).activity().publicCode();
        service.register(code, entry);
        var past = form(tag + " 已结束", start.minusDays(6), 5);
        var edited = service.edit(id, withVersion(past, version(id)), List.of()).activity();
        assertEquals(Status.ENDED, edited.status());
        assertEquals(code, edited.publicCode());
        assertEquals(past.name(), service.publicDetail(code).activity().name());
        assertEquals(1, edited.registeredCount());
        assertEquals(409, assertThrows(ActivityProblem.class, () -> service.register(code, entry)).status.value());
        service.delete(id, version(id));
        assertThrows(ActivityProblem.class, () -> service.publicDetail(code));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM registration WHERE activity_id=?", Integer.class, id));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM activity WHERE id=? AND deleted_at IS NOT NULL", Integer.class, id));
    }

    @Test
    void rosterIsPrivateToOneActivitySearchableAndMasked() {
        long id = create(tag, start).id();
        String code = publish(id).activity().publicCode();
        long otherId = create(tag + " 另一场", start).id();
        String otherCode = publish(otherId).activity().publicCode();
        service.register(otherCode, new Registration("其他场次", "13900001000", "软件学院"));
        service.register(code, entry);
        service.register(code, new Registration("验收同学", "13900002001", "通信学院"));
        service.register(code, new Registration("另一个人", "13800001000", "通信学院"));

        Roster all = service.roster(id, "", 1);
        assertEquals(3, all.total());
        assertEquals(3, all.registeredCount());
        assertEquals(10, all.capacity());
        assertEquals("138****1000", all.items().get(0).maskedPhone());
        assertTrue(all.items().stream().allMatch(p -> p.maskedPhone().matches("[0-9]{3}[*]{4}[0-9]{4}")));
        assertEquals(2, service.roster(id, "验收同学", 1).total());
        assertEquals(2, service.roster(id, "通信", 1).total());
        assertEquals(2, service.roster(id, "1000", 1).total());
        Roster result = service.roster(id, " 139-0000-1000 ", 1);
        assertEquals(1, result.total());
        assertEquals("软件学院", result.items().get(0).college());
        assertEquals(3, result.registeredCount());
        assertEquals(0, service.roster(id, "其他场次", 1).total());
        assertEquals(0, service.roster(id, "%", 1).total());
        assertEquals(0, service.roster(id, "000010", 1).total());
    }

    @Test
    void rosterSupportsEmptyPagePagingAndDeletedActivity() {
        long id = create(tag, start).id();
        String code = publish(id).activity().publicCode();
        assertTrue(service.roster(id, null, 1).items().isEmpty());
        for (int i = 0; i < 9; i++) {
            service.register(code, new Registration("参与人" + i, "1390000100" + i, "软件学院"));
        }
        Roster second = service.roster(id, "学院", 10);
        assertEquals(2, second.page());
        assertEquals(1, second.items().size());
        assertEquals("参与人0", second.items().get(0).name());
        assertEquals(8, service.roster(id, "", 1).items().size());
        service.delete(id, version(id));
        assertEquals(404, assertThrows(ActivityProblem.class, () -> service.roster(id, null, 1)).status.value());
    }

    @Test
    void rosterCannotBeOpenedBeforePublishing() {
        long id = create(tag, start).id();
        assertEquals(409, assertThrows(ActivityProblem.class, () -> service.roster(id, "", 1)).status.value());
    }

    @Test
    void rosterRejectsInvalidSearch() {
        assertEquals(400, assertThrows(ActivityProblem.class, () -> service.roster(1, null, 0)).status.value());
        assertEquals(400, assertThrows(ActivityProblem.class, () -> service.roster(1, "长".repeat(101), 1)).status.value());
    }
}
