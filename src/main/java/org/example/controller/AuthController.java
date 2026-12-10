package org.example.controller;

import jakarta.servlet.http.HttpServletResponse;
import java.util.concurrent.CompletionStage;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.example.dto.*;
import org.example.service.*;
import org.example.platform.security.LoginBulkhead;
import org.example.platform.security.LoginRateLimiter;

@RestController
public class AuthController {
    private final RegisterService register;
    private final LoginBulkhead login;
    private final LoginRateLimiter limiter;

    public AuthController(RegisterService register, LoginBulkhead login, LoginRateLimiter limiter) {
        this.register = register;
        this.login = login;
        this.limiter = limiter;
    }

    @PostMapping(path = "/api/auth/register", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<AccountRecord> register(@RequestBody RegisterRequest request) {
        var result = register.register(new RegisterCommand(request.fullName(), request.email(), request.phone(), request.password(), request.confirmPassword()));
        return ResponseEntity.status(201).cacheControl(CacheControl.noStore()).body(result);
    }

    @PostMapping(path = "/api/auth/token", produces = MediaType.APPLICATION_JSON_VALUE)
    public CompletionStage<ResponseEntity<TokenResponse>> login(@RequestBody LoginRequest request,
                                                                HttpServletResponse response) {
        String email = AuthValidation.email(request.email());
        AuthValidation.password(request.password(), "password", 1);
        limiter.email(email);
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        return login.login(new LoginCommand(email, request.password()))
                .thenApply(result -> ResponseEntity.ok(new TokenResponse(result.token().value(), "Bearer",
                        result.token().expiresIn(), result.user())));
    }
}
