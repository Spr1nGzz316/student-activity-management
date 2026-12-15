package org.xd.activity;

import org.springframework.http.HttpStatus;

// 只有业务提示可以原样显示给使用者。
final class ActivityProblem extends RuntimeException {
    final HttpStatus status;

    ActivityProblem(HttpStatus status, String message) {
        super(message);
        this.status = status;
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
