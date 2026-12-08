package org.example.platform.security;

import io.github.resilience4j.bulkhead.ThreadPoolBulkhead;
import io.github.resilience4j.bulkhead.ThreadPoolBulkheadConfig;
import jakarta.annotation.PreDestroy;
import java.util.concurrent.CompletionStage;
import org.example.dto.LoginCommand;
import org.example.dto.LoginResult;
import org.example.service.LoginService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class LoginBulkhead {
    private final LoginService loginService;
    private final ThreadPoolBulkhead bulkhead;

    public LoginBulkhead(LoginService loginService,
                         @Value("${auth.login.bulkhead.threads}") int threads,
                         @Value("${auth.login.bulkhead.queue-capacity}") int queueCapacity) {
        this.loginService = loginService;
        this.bulkhead = ThreadPoolBulkhead.of("login", ThreadPoolBulkheadConfig.custom()
                .coreThreadPoolSize(threads)
                .maxThreadPoolSize(threads)
                .queueCapacity(queueCapacity)
                .writableStackTraceEnabled(false)
                .build());
    }

    public CompletionStage<LoginResult> login(LoginCommand command) {
        return bulkhead.executeSupplier(() -> loginService.login(command));
    }

    @PreDestroy
    void close() throws Exception {
        bulkhead.close();
    }
}
