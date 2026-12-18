package org.xd.activity;

import org.springframework.http.HttpStatus;

// 只有业务提示可以原样显示给使用者。
final class ActivityProblem extends RuntimeException {
    final HttpStatus status;
    final String code;

    ActivityProblem(HttpStatus status, String message) {
        this(status, null, message);
    }

    private ActivityProblem(HttpStatus status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    static long requireVersion(Long version, long minimum) {
        if (version == null || version < minimum) throw invalid("缺少有效版本，请重新打开表单");
        return version;
    }

    static ActivityProblem activityVersion() {
        return new ActivityProblem(HttpStatus.CONFLICT, "ACTIVITY_VERSION_CONFLICT",
                "活动已被其他窗口修改，请查看最新值后再保存");
    }

    static ActivityProblem checkinVersion() {
        return new ActivityProblem(HttpStatus.CONFLICT, "CHECKIN_VERSION_CONFLICT",
                "签到设置或活动已被其他窗口修改，请查看最新值后再保存");
    }

    static ActivityProblem invalid(String message) {
        return new ActivityProblem(HttpStatus.BAD_REQUEST, message);
    }

    static ActivityProblem conflict(String message) {
        return new ActivityProblem(HttpStatus.CONFLICT, message);
    }

    static ActivityProblem missing() {
        return new ActivityProblem(HttpStatus.NOT_FOUND, "活动不存在或已删除");
    }
}
