package org.example;

import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import org.example.platform.security.CircuitBreakingLoginLookup;
import org.example.repository.AccountRepository;
import org.example.service.AccountPersistenceException;
import org.example.service.LoginStoreUnavailableException;
import org.junit.jupiter.api.Test;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.transaction.CannotCreateTransactionException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CircuitBreakingLoginLookupTest {
    private static final String EMAIL = "customer@example.test";
    private static final Instant START = Instant.parse("2026-12-08T00:00:00Z");

    @Test
    void rejectsCallsWhileOpenAndRecoversAfterAProbe() {
        var repository = mock(AccountRepository.class);
        var clock = mock(Clock.class);
        when(clock.instant()).thenReturn(START);
        var lookup = new CircuitBreakingLoginLookup(repository, clock, 10);
        when(repository.findCredentialByEmail(EMAIL))
                .thenThrow(new AccountPersistenceException(new SQLException("connection lost", "08006")))
                .thenThrow(new CannotCreateTransactionException("database unavailable"))
                .thenThrow(new QueryTimeoutException("lookup timed out"))
                .thenThrow(new CannotCreateTransactionException("probe failed"))
                .thenReturn(Optional.empty());

        for (int attempt = 0; attempt < 3; attempt++) {
            assertThrows(LoginStoreUnavailableException.class, () -> lookup.findCredentialByEmail(EMAIL));
        }
        assertThrows(LoginStoreUnavailableException.class, () -> lookup.findCredentialByEmail(EMAIL));
        verify(repository, times(3)).findCredentialByEmail(EMAIL);

        when(clock.instant()).thenReturn(START.plusSeconds(11));
        assertThrows(LoginStoreUnavailableException.class, () -> lookup.findCredentialByEmail(EMAIL));
        assertThrows(LoginStoreUnavailableException.class, () -> lookup.findCredentialByEmail(EMAIL));
        verify(repository, times(4)).findCredentialByEmail(EMAIL);

        when(clock.instant()).thenReturn(START.plusSeconds(22));
        assertTrue(lookup.findCredentialByEmail(EMAIL).isEmpty());
        assertTrue(lookup.findCredentialByEmail(EMAIL).isEmpty());
        verify(repository, times(6)).findCredentialByEmail(EMAIL);
    }

    @Test
    void doesNotOpenForInvalidAccountData() {
        var repository = mock(AccountRepository.class);
        var lookup = new CircuitBreakingLoginLookup(repository, Clock.systemUTC(), 10);
        var invalidData = new AccountPersistenceException(new IllegalArgumentException("invalid account status"));
        when(repository.findCredentialByEmail(EMAIL))
                .thenThrow(invalidData).thenThrow(invalidData).thenThrow(invalidData)
                .thenReturn(Optional.empty());

        for (int attempt = 0; attempt < 3; attempt++) {
            assertSame(invalidData, assertThrows(AccountPersistenceException.class,
                    () -> lookup.findCredentialByEmail(EMAIL)));
        }
        assertTrue(lookup.findCredentialByEmail(EMAIL).isEmpty());
        verify(repository, times(4)).findCredentialByEmail(EMAIL);
    }
}
