package com.mint.auth;

import com.mint.common.ClientIpResolver;
import com.mint.common.SecurityAuditLog;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mint.auth.dto.AuthResponse;
import com.mint.auth.dto.LoginRequest;
import com.mint.auth.dto.RegisterRequest;
import com.mint.auth.dto.UserResponse;
import com.mint.common.GlobalExceptionHandler;
import com.mint.config.SecurityConfig;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Controller-layer test for AuthController.
 * Uses MockMvc to test HTTP request/response serialization, validation, and status codes.
 */
@WebMvcTest(AuthController.class)
@Import({SecurityConfig.class, GlobalExceptionHandler.class, SecurityAuditLog.class, ClientIpResolver.class})
class AuthControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @MockBean
    private AuthService authService;

    @MockBean
    private UserRepository userRepository;

    @MockBean
    private JwtTokenProvider jwtTokenProvider;

    @MockBean
    private TokenBlacklistService tokenBlacklistService;

    @MockBean
    private com.mint.ratelimit.RateLimiterService rateLimiterService;

    @org.junit.jupiter.api.BeforeEach
    void setUp() {
        when(rateLimiterService.checkRateLimit(any(), anyInt(), anyInt()))
                .thenReturn(new com.mint.ratelimit.RateLimiterService.RateLimitResult(true, 1, 9, 60, 10));
    }

    @Test
    @DisplayName("POST /api/v1/auth/register returns 201 Created on valid input")
    void shouldRegisterUserSuccessfully() throws Exception {
        RegisterRequest request = new RegisterRequest("alice@example.com", "correct-horse-battery", "Alice Smith");

        UserResponse userResponse = new UserResponse(
                UUID.randomUUID(),
                request.getEmail(),
                request.getFullName(),
                "ROLE_USER",
                Instant.now()
        );
        AuthResponse authResponse = new AuthResponse("mock-access-token", "mock-refresh-token", 900, userResponse);

        when(authService.register(any(RegisterRequest.class))).thenReturn(authResponse);

        mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.accessToken").value("mock-access-token"))
                .andExpect(jsonPath("$.refreshToken").value("mock-refresh-token"))
                .andExpect(jsonPath("$.user.email").value("alice@example.com"));
    }

    @Test
    @DisplayName("POST /api/v1/auth/register returns 400 Bad Request on invalid email")
    void shouldFailRegisterWhenEmailIsInvalid() throws Exception {
        RegisterRequest invalidRequest = new RegisterRequest("not-an-email", "correct-horse-battery", "Alice Smith");

        mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(invalidRequest)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    @Test
    @DisplayName("POST /api/v1/auth/login returns 200 OK on valid credentials")
    void shouldLoginSuccessfully() throws Exception {
        LoginRequest request = new LoginRequest("alice@example.com", "password123");

        UserResponse userResponse = new UserResponse(
                UUID.randomUUID(),
                request.getEmail(),
                "Alice Smith",
                "ROLE_USER",
                Instant.now()
        );
        AuthResponse authResponse = new AuthResponse("mock-access-token", "mock-refresh-token", 900, userResponse);

        when(authService.login(any(LoginRequest.class))).thenReturn(authResponse);

        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").value("mock-access-token"))
                .andExpect(jsonPath("$.tokenType").value("Bearer"));
    }

    @Test
    @DisplayName("POST /api/v1/auth/logout revokes access token and returns 204 No Content")
    void shouldLogoutSuccessfully() throws Exception {
        mockMvc.perform(post("/api/v1/auth/logout")
                        .header("Authorization", "Bearer sample-jwt-token"))
                .andExpect(status().isNoContent());

        org.mockito.Mockito.verify(authService).logout("Bearer sample-jwt-token", null);
    }

    @Test
    @DisplayName("POST /api/v1/auth/register rejects a common password with 400")
    void shouldRejectCommonPassword() throws Exception {
        RegisterRequest weak = new RegisterRequest("alice@example.com", "password123", "Alice Smith");

        mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(weak)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    @Test
    @DisplayName("CORS: a preflight from an unknown website is refused")
    void corsRejectsUnknownOrigin() throws Exception {
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .options("/api/v1/auth/login")
                        .header("Origin", "https://evil.example")
                        .header("Access-Control-Request-Method", "POST"))
                .andExpect(status().isForbidden())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .header().doesNotExist("Access-Control-Allow-Origin"));
    }

    @Test
    @DisplayName("CORS: the configured front-end origin is allowed, without credentials")
    void corsAllowsConfiguredOrigin() throws Exception {
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .options("/api/v1/auth/login")
                        .header("Origin", "http://localhost:5173")
                        .header("Access-Control-Request-Method", "POST"))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .header().string("Access-Control-Allow-Origin", "http://localhost:5173"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .header().doesNotExist("Access-Control-Allow-Credentials"));
    }

    @Test
    @DisplayName("Responses carry anti-framing, no-sniff and CSP headers")
    void sendsSecurityHeaders() throws Exception {
        mockMvc.perform(post("/api/v1/auth/logout"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .header().string("X-Frame-Options", "DENY"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .header().string("Content-Security-Policy", "default-src 'none'; frame-ancestors 'none'"));
    }

    @Test
    @DisplayName("Wrong HTTP method returns 405, not 500 (found by OWASP ZAP)")
    void wrongMethodIsMethodNotAllowed() throws Exception {
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/v1/auth/login"))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(jsonPath("$.code").value("METHOD_NOT_ALLOWED"));
    }

    @Test
    @DisplayName("Unknown path returns 404, not 500 (found by OWASP ZAP)")
    void unknownPathIsNotFound() throws Exception {
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/v1/auth/nope"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }
}
