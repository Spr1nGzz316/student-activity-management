package org.xd.activity;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.*;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;

@RestControllerAdvice
public class ActivityErrors {
    private static final Logger log = LoggerFactory.getLogger(ActivityErrors.class);

    public record Notice(String message) {}
    public record VersionNotice(String code, String message) {}

    @ExceptionHandler(ActivityProblem.class)
    ResponseEntity<?> businessError(ActivityProblem error) {
        return ResponseEntity.status(error.status).body(error.code == null ? new Notice(error.getMessage())
                : new VersionNotice(error.code, error.getMessage()));
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class,
            MissingServletRequestPartException.class})
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    Notice formatError() {
        return new Notice("输入格式有误，请检查数字和日期");
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    @ResponseStatus(HttpStatus.PAYLOAD_TOO_LARGE)
    Notice fileTooLarge() {
        return new Notice("单个附件不能超过 5 MB，每场最多 4 个附件");
    }

    @ExceptionHandler(org.springframework.dao.DataAccessException.class)
    @ResponseStatus(HttpStatus.INTERNAL_SERVER_ERROR)
    Notice databaseError(Exception ex) {
        log.error("Activity data access failed", ex);
        return new Notice("暂时无法完成操作，请稍后重试");
    }
}
