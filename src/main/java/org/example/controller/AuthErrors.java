package org.example.controller;

import io.github.resilience4j.bulkhead.BulkheadFullException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.example.service.AuthFailure;
import org.example.service.DuplicateAccountException;
import org.example.service.LoginStoreUnavailableException;
import org.example.common.ApiError;
import org.example.common.GlobalErrors;
import org.example.platform.security.LoginRateLimiter;

@Order(Ordered.HIGHEST_PRECEDENCE)
@RestControllerAdvice(assignableTypes = AuthController.class)
public class AuthErrors {
    @ExceptionHandler(AuthFailure.class)
    ResponseEntity<ApiError> auth(AuthFailure e, HttpServletRequest r) {
        int status = switch (e.code()) {
            case "INVALID_CREDENTIALS" -> 401;
            case "ACCOUNT_NOT_ACTIVE" -> 403;
            default -> 400;
        };
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore())
            .body(new ApiError(status, e.code(), e.getMessage(), r.getRequestURI(), e.fields()));
    }

    @ExceptionHandler(DuplicateAccountException.class)
    ResponseEntity<ApiError> duplicate(HttpServletRequest r) {
        return GlobalErrors.error(r, 409, "ACCOUNT_CONFLICT", "Thông tin tài khoản đã được sử dụng.");
    }

    @ExceptionHandler(LoginRateLimiter.LimitExceeded.class)
    ResponseEntity<ApiError> quota(LoginRateLimiter.LimitExceeded e, HttpServletRequest r) {
        return ResponseEntity.status(429).header("Retry-After", Long.toString(e.retryAfter())).cacheControl(CacheControl.noStore())
            .body(new ApiError(429, "LOGIN_RATE_LIMITED", "Vượt giới hạn đăng nhập.", r.getRequestURI()));
    }

    @ExceptionHandler(BulkheadFullException.class)
    ResponseEntity<ApiError> loginBusy(HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .header(HttpHeaders.RETRY_AFTER, "1").cacheControl(CacheControl.noStore())
                .body(new ApiError(503, "LOGIN_BUSY", "Đăng nhập đang quá tải, vui lòng thử lại.", request.getRequestURI()));
    }

    @ExceptionHandler(LoginStoreUnavailableException.class)
    ResponseEntity<ApiError> loginUnavailable(HttpServletRequest request) {
        return GlobalErrors.error(request, 503, "LOGIN_UNAVAILABLE", "Tạm thời không thể đăng nhập, vui lòng thử lại.");
    }
}
