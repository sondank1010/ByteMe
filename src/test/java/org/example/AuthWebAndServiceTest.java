package org.example;

import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.example.controller.AuthController;
import org.example.dto.*;
import org.example.entity.AccountStatus;
import org.example.repository.AccountRepository;
import org.example.service.*;
import org.example.config.SecurityConfiguration;
import org.example.platform.security.LoginBulkhead;
import org.example.platform.security.LoginRateLimiter;
import org.example.shared.api.Role;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(AuthController.class)
@ActiveProfiles("test")
@Import({SecurityConfiguration.class, LoginBulkhead.class})
@TestPropertySource(properties = {"auth.login.bulkhead.threads=1", "auth.login.bulkhead.queue-capacity=1"})
class AuthWebAndServiceTest {

    @Autowired MockMvc http;
    @Autowired ObjectMapper mapper;
    @MockitoBean RegisterService registerService;
    @MockitoBean LoginService loginService;
    @MockitoBean LoginRateLimiter limiter;
    @MockitoBean JwtDecoder decoder;

    AccountRepository repository;
    PasswordHasher passwords;
    TokenIssuer tokens;
    LoginService realLoginService;
    RegisterService realRegisterService;

    @BeforeEach
    void setUp() {
        repository = mock(AccountRepository.class);
        passwords = mock(PasswordHasher.class);
        tokens = mock(TokenIssuer.class);
        when(passwords.hash(anyString())).thenReturn("hashed-pass");
        when(passwords.matches(eq("Secret123!"), eq("hashed-pass"))).thenReturn(true);
        when(passwords.matches(eq("WrongPass"), eq("hashed-pass"))).thenReturn(false);

        realLoginService = new LoginService(repository::findCredentialByEmail, passwords, tokens);
        realRegisterService = new RegisterService(repository, passwords);
    }

    @Test
    void registerServiceSuccess() {
        when(repository.existsByEmailOrPhone("user@example.com", "0900000001")).thenReturn(false);
        var expected = new AccountRecord("1", "Nguyen Van A", "user@example.com", "0900000001", Role.CUSTOMER, AccountStatus.ACTIVE);
        when(repository.createCustomer(any())).thenReturn(expected);

        var result = realRegisterService.register(new RegisterCommand("Nguyen Van A", "user@example.com", "0900000001", "Secret123!", "Secret123!"));
        assertEquals("1", result.id());
        assertEquals("user@example.com", result.email());
        assertEquals(Role.CUSTOMER, result.role());
    }

    @Test
    void registerServicePasswordMismatch() {
        var ex = assertThrows(AuthFailure.class, () ->
            realRegisterService.register(new RegisterCommand("Nguyen Van A", "user@example.com", "0900000001", "Secret123!", "Mismatch!"))
        );
        assertEquals("PASSWORD_MISMATCH", ex.code());
    }

    @Test
    void registerServiceDuplicateAccount() {
        when(repository.existsByEmailOrPhone("dup@example.com", "0900000002")).thenReturn(true);
        assertThrows(DuplicateAccountException.class, () ->
            realRegisterService.register(new RegisterCommand("Nguyen Van A", "dup@example.com", "0900000002", "Secret123!", "Secret123!"))
        );
    }

    @Test
    void loginServiceSuccess() {
        var user = new AccountRecord("10", "User Ten", "ten@example.com", "0900000010", Role.CUSTOMER, AccountStatus.ACTIVE);
        when(repository.findCredentialByEmail("ten@example.com"))
                .thenReturn(Optional.of(new AccountCredential(user, "hashed-pass")));
        when(tokens.issue(any())).thenReturn(new AccessToken("mock-token", 5400, java.time.Instant.now().plusSeconds(5400)));

        var result = realLoginService.login(new LoginCommand("ten@example.com", "Secret123!"));
        assertEquals("mock-token", result.token().value());
        assertEquals("User Ten", result.user().fullName());
    }

    @Test
    void loginServiceInvalidCredentials() {
        var user = new AccountRecord("10", "User Ten", "ten@example.com", "0900000010", Role.CUSTOMER, AccountStatus.ACTIVE);
        when(repository.findCredentialByEmail("ten@example.com"))
                .thenReturn(Optional.of(new AccountCredential(user, "hashed-pass")));

        var ex = assertThrows(AuthFailure.class, () ->
            realLoginService.login(new LoginCommand("ten@example.com", "WrongPass"))
        );
        assertEquals("INVALID_CREDENTIALS", ex.code());
    }

    @Test
    void loginServiceAccountLocked() {
        var user = new AccountRecord("10", "User Ten", "ten@example.com", "0900000010", Role.CUSTOMER, AccountStatus.LOCKED);
        when(repository.findCredentialByEmail("ten@example.com"))
                .thenReturn(Optional.of(new AccountCredential(user, "hashed-pass")));

        var ex = assertThrows(AuthFailure.class, () ->
            realLoginService.login(new LoginCommand("ten@example.com", "Secret123!"))
        );
        assertEquals("ACCOUNT_NOT_ACTIVE", ex.code());
    }

    @Test
    void webRegisterEndpoint() throws Exception {
        var user = new AccountRecord("1", "Nguyen Van A", "a@example.com", "0900000001", Role.CUSTOMER, AccountStatus.ACTIVE);
        when(registerService.register(any())).thenReturn(user);

        http.perform(post("/api/auth/register")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {
                            "fullName": "Nguyen Van A",
                            "email": "a@example.com",
                            "phone": "0900000001",
                            "password": "Password123!",
                            "confirmPassword": "Password123!"
                        }
                        """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value("1"))
                .andExpect(jsonPath("$.email").value("a@example.com"))
                .andExpect(jsonPath("$.role").value("CUSTOMER"));
    }

    @Test
    void webLoginEndpoint() throws Exception {
        when(loginService.login(any())).thenReturn(successfulLogin());

        var pending = http.perform(loginRequest()).andExpect(request().asyncStarted()).andReturn();
        http.perform(asyncDispatch(pending))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").value("jwt-token-abc"))
                .andExpect(jsonPath("$.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.expiresIn").value(5400))
                .andExpect(jsonPath("$.user.id").value("1"));
    }

    @Test
    void loginReturns503WhenWorkerAndQueueAreFull() throws Exception {
        var workerStarted = new CountDownLatch(1);
        var releaseWorker = new CountDownLatch(1);
        when(loginService.login(any())).thenAnswer(invocation -> {
            workerStarted.countDown();
            if (!releaseWorker.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Test did not release the login worker");
            }
            return successfulLogin();
        });

        var running = http.perform(loginRequest()).andExpect(request().asyncStarted()).andReturn();
        MvcResult queued;
        try {
            assertTrue(workerStarted.await(5, TimeUnit.SECONDS));
            queued = http.perform(loginRequest()).andExpect(request().asyncStarted()).andReturn();
            http.perform(loginRequest())
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(header().string("Retry-After", "1"))
                    .andExpect(header().string("Cache-Control", "no-store"))
                    .andExpect(jsonPath("$.code").value("LOGIN_BUSY"));
            verify(loginService, times(1)).login(any());
        } finally {
            releaseWorker.countDown();
        }
        http.perform(asyncDispatch(running)).andExpect(status().isOk());
        http.perform(asyncDispatch(queued)).andExpect(status().isOk());
    }

    private static MockHttpServletRequestBuilder loginRequest() {
        return post("/api/auth/token").contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"email":"a@example.com","password":"Password123!"}
                        """);
    }

    @Test
    void loginDatabaseUnavailableReturns503() throws Exception {
        when(loginService.login(any())).thenThrow(new LoginStoreUnavailableException(new IllegalStateException()));

        var pending = http.perform(loginRequest()).andExpect(request().asyncStarted()).andReturn();
        http.perform(asyncDispatch(pending))
                .andExpect(status().isServiceUnavailable())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value("LOGIN_UNAVAILABLE"));
    }

    private static LoginResult successfulLogin() {
        var user = new AccountRecord("1", "Nguyen Van A", "a@example.com", "0900000001", Role.CUSTOMER, AccountStatus.ACTIVE);
        var token = new AccessToken("jwt-token-abc", 5400, java.time.Instant.now().plusSeconds(5400));
        return new LoginResult(token, user);
    }
}
