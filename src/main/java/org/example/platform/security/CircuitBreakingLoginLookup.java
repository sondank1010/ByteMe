package org.example.platform.security;

import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;
import java.time.Clock;
import java.time.Duration;
import java.util.Optional;
import org.example.dto.AccountCredential;
import org.example.repository.AccountRepository;
import org.example.service.LoginAccountLookup;
import org.example.service.LoginStoreUnavailableException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.TransactionTimedOutException;

@Component
public class CircuitBreakingLoginLookup implements LoginAccountLookup {
    private final AccountRepository accounts;
    private final CircuitBreaker breaker;

    public CircuitBreakingLoginLookup(AccountRepository accounts, Clock clock,
                                      @Value("${auth.login.breaker.open-seconds}") long openSeconds) {
        this.accounts = accounts;
        this.breaker = CircuitBreaker.of("login-account-lookup", CircuitBreakerConfig.custom()
                .slidingWindowSize(3)
                .minimumNumberOfCalls(3)
                .failureRateThreshold(100)
                .waitDurationInOpenState(Duration.ofSeconds(openSeconds))
                .permittedNumberOfCallsInHalfOpenState(1)
                .ignoreException(error -> !isDatabaseUnavailable(error))
                .clock(clock)
                .build());
    }

    @Override
    public Optional<AccountCredential> findCredentialByEmail(String email) {
        try {
            return breaker.executeSupplier(() -> accounts.findCredentialByEmail(email));
        } catch (CallNotPermittedException error) {
            throw new LoginStoreUnavailableException(error);
        } catch (RuntimeException error) {
            if (isDatabaseUnavailable(error)) {
                throw new LoginStoreUnavailableException(error);
            }
            throw error;
        }
    }

    private static boolean isDatabaseUnavailable(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof CannotCreateTransactionException
                    || cause instanceof DataAccessResourceFailureException
                    || cause instanceof TransientDataAccessResourceException
                    || cause instanceof QueryTimeoutException
                    || cause instanceof TransactionTimedOutException
                    || cause instanceof SQLTransientConnectionException
                    || (cause instanceof SQLException sql && sql.getSQLState() != null
                            && sql.getSQLState().startsWith("08"))) {
                return true;
            }
        }
        return false;
    }
}
