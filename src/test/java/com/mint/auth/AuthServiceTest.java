package com.mint.auth;

import com.mint.common.exception.InvalidCredentialsException;
import com.mint.common.exception.AccountLockedException;
import com.mint.auth.dto.RegisterRequest;
import com.mint.auth.dto.LoginRequest;
import com.mint.auth.dto.AuthResponse;
import com.mint.auth.dto.RefreshTokenRequest;
import com.mint.common.exception.InvalidTokenException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import com.mint.common.SecurityAuditLog;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * Unit tests for AuthService, focusing on Refresh Token Family Tracking
 * and Automatic Reuse Detection (RFC 6819).
 */
@ExtendWith(MockitoExtension.class)
class AuthServiceTest {

    @Mock
    private UserRepository userRepository;

    @Mock
    private RefreshTokenRepository refreshTokenRepository;

    @Mock
    private PasswordEncoder passwordEncoder;

    @Mock
    private JwtTokenProvider jwtTokenProvider;

    @Mock
    private TokenBlacklistService tokenBlacklistService;

    @Mock
    private LoginAttemptService loginAttemptService;

    @Mock
    private SecurityAuditLog auditLog;

    private AuthService authService;

    private User testUser;
    private UUID familyId;

    @BeforeEach
    void setUp() {
        authService = new AuthService(
                userRepository,
                refreshTokenRepository,
                passwordEncoder,
                jwtTokenProvider,
                tokenBlacklistService,
                loginAttemptService,
                auditLog,
                604800000L // 7 days
        );

        testUser = new User(
                UUID.randomUUID(),
                "test@mint.internal",
                "hashedPassword",
                "Test User",
                "ROLE_USER"
        );
        familyId = UUID.randomUUID();
    }

    @Test
    @DisplayName("refreshToken rotates successfully and preserves token familyId")
    void shouldRotateTokenSuccessfullyInSameFamily() {
        RefreshToken storedToken = new RefreshToken(
                UUID.randomUUID(),
                "valid-refresh-token",
                testUser,
                Instant.now().plusSeconds(3600),
                familyId
        );

        when(refreshTokenRepository.findByTokenHash(RefreshTokenCodec.hash("valid-refresh-token"))).thenReturn(Optional.of(storedToken));
        when(jwtTokenProvider.generateAccessToken(any(), any(), any())).thenReturn("new-jwt-token");
        when(jwtTokenProvider.getTokenValidityInMilliseconds()).thenReturn(900000L);

        RefreshTokenRequest request = new RefreshTokenRequest("valid-refresh-token");
        AuthResponse response = authService.refreshToken(request);

        assertThat(response).isNotNull();
        assertThat(response.getAccessToken()).isEqualTo("new-jwt-token");
        assertThat(response.getRefreshToken()).isNotEqualTo("valid-refresh-token");

        // Old token must be marked as used (not deleted) for reuse detection
        assertThat(storedToken.isUsed()).isTrue();

        // New token must belong to the exact same family
        ArgumentCaptor<RefreshToken> captor = ArgumentCaptor.forClass(RefreshToken.class);
        verify(refreshTokenRepository, atLeastOnce()).save(captor.capture());

        RefreshToken newlySavedToken = captor.getAllValues().get(captor.getAllValues().size() - 1);
        assertThat(newlySavedToken.getFamilyId()).isEqualTo(familyId);
        assertThat(newlySavedToken.isUsed()).isFalse();
        assertThat(newlySavedToken.isRevoked()).isFalse();
    }

    @Test
    @DisplayName("RFC 6819: Reusing an already-used refresh token revokes the entire token family")
    void shouldDetectReuseAndRevokeEntireFamily() {
        RefreshToken alreadyUsedToken = new RefreshToken(
                UUID.randomUUID(),
                "stolen-used-token",
                testUser,
                Instant.now().plusSeconds(3600),
                familyId
        );
        alreadyUsedToken.setUsed(true); // Token was previously rotated

        when(refreshTokenRepository.findByTokenHash(RefreshTokenCodec.hash("stolen-used-token"))).thenReturn(Optional.of(alreadyUsedToken));

        RefreshTokenRequest request = new RefreshTokenRequest("stolen-used-token");

        assertThatThrownBy(() -> authService.refreshToken(request))
                .isInstanceOf(InvalidTokenException.class)
                .hasMessageContaining("reuse detected");

        // System must immediately revoke the ENTIRE family to cut off the attacker
        verify(refreshTokenRepository).revokeFamily(eq(familyId));
    }

    @Test
    @DisplayName("RFC 6819: Presenting a revoked token revokes the entire token family")
    void shouldRevokeFamilyWhenRevokedTokenIsPresented() {
        RefreshToken revokedToken = new RefreshToken(
                UUID.randomUUID(),
                "revoked-token",
                testUser,
                Instant.now().plusSeconds(3600),
                familyId
        );
        revokedToken.setRevoked(true);

        when(refreshTokenRepository.findByTokenHash(RefreshTokenCodec.hash("revoked-token"))).thenReturn(Optional.of(revokedToken));

        RefreshTokenRequest request = new RefreshTokenRequest("revoked-token");

        assertThatThrownBy(() -> authService.refreshToken(request))
                .isInstanceOf(InvalidTokenException.class)
                .hasMessageContaining("reuse detected");

        verify(refreshTokenRepository).revokeFamily(eq(familyId));
    }

    @Test
    @DisplayName("Expired refresh token is rejected and marked revoked")
    void shouldRejectExpiredRefreshToken() {
        RefreshToken expiredToken = new RefreshToken(
                UUID.randomUUID(),
                "expired-token",
                testUser,
                Instant.now().minusSeconds(10),
                familyId
        );

        when(refreshTokenRepository.findByTokenHash(RefreshTokenCodec.hash("expired-token"))).thenReturn(Optional.of(expiredToken));

        RefreshTokenRequest request = new RefreshTokenRequest("expired-token");

        assertThatThrownBy(() -> authService.refreshToken(request))
                .isInstanceOf(InvalidTokenException.class)
                .hasMessageContaining("expired");

        assertThat(expiredToken.isRevoked()).isTrue();
        verify(refreshTokenRepository).save(expiredToken);
    }

    @Test
    @DisplayName("logout extracts token and calls tokenBlacklistService with remaining TTL")
    void shouldBlacklistTokenOnLogout() {
        when(jwtTokenProvider.validateToken("valid-jwt-token")).thenReturn(true);
        when(jwtTokenProvider.getRemainingExpirationMs("valid-jwt-token")).thenReturn(500000L);

        authService.logout("Bearer valid-jwt-token", null);

        verify(tokenBlacklistService).blacklistToken("valid-jwt-token", 500000L);
    }

    @Test
    @DisplayName("Refresh tokens are stored only as a SHA-256 hash; the client gets the raw token")
    void storesOnlyHashOfRefreshToken() {
        when(userRepository.existsByEmail("new@mint.internal")).thenReturn(false);
        when(passwordEncoder.encode("correct-horse-battery")).thenReturn("bcrypt-hash");
        when(userRepository.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));
        when(jwtTokenProvider.getTokenValidityInMilliseconds()).thenReturn(900000L);

        AuthResponse response = authService.register(
                new RegisterRequest("new@mint.internal", "correct-horse-battery", "New User"));

        ArgumentCaptor<RefreshToken> captor = ArgumentCaptor.forClass(RefreshToken.class);
        verify(refreshTokenRepository).save(captor.capture());
        String stored = captor.getValue().getTokenHash();
        assertThat(stored).isNotEqualTo(response.getRefreshToken());
        assertThat(stored).isEqualTo(RefreshTokenCodec.hash(response.getRefreshToken()));
    }

    @Test
    @DisplayName("Login for an unknown email still runs a BCrypt check, so timing does not reveal registered emails")
    void unknownEmailStillComparesAgainstDummyHash() {
        when(userRepository.findByEmail("ghost@mint.internal")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> authService.login(new LoginRequest("ghost@mint.internal", "whatever-password")))
                .isInstanceOf(InvalidCredentialsException.class)
                .hasMessage("Invalid email or password");

        verify(passwordEncoder).matches(eq("whatever-password"), any());
        verify(loginAttemptService).recordFailure("ghost@mint.internal");
    }

    @Test
    @DisplayName("Wrong password is counted towards lockout and audited; success resets the counter")
    void countsFailuresAndResetsOnSuccess() {
        when(userRepository.findByEmail(testUser.getEmail())).thenReturn(Optional.of(testUser));
        when(passwordEncoder.matches("wrong-password", "hashedPassword")).thenReturn(false);
        when(passwordEncoder.matches("right-password", "hashedPassword")).thenReturn(true);
        when(jwtTokenProvider.getTokenValidityInMilliseconds()).thenReturn(900000L);

        assertThatThrownBy(() -> authService.login(new LoginRequest(testUser.getEmail(), "wrong-password")))
                .isInstanceOf(InvalidCredentialsException.class);
        verify(loginAttemptService).recordFailure(testUser.getEmail());
        verify(auditLog).event(eq("LOGIN_FAILURE"), any());

        authService.login(new LoginRequest(testUser.getEmail(), "right-password"));
        verify(loginAttemptService).recordSuccess(testUser.getEmail());
        verify(auditLog).event(eq("LOGIN_SUCCESS"), any());
    }

    @Test
    @DisplayName("A locked email is refused before the password is even checked")
    void lockedEmailIsRefusedBeforePasswordCheck() {
        doThrow(new AccountLockedException(600)).when(loginAttemptService).assertNotLocked(testUser.getEmail());

        assertThatThrownBy(() -> authService.login(new LoginRequest(testUser.getEmail(), "right-password")))
                .isInstanceOf(AccountLockedException.class);

        verify(passwordEncoder, never()).matches(eq("right-password"), any());
        verify(auditLog).event(eq("LOGIN_REJECTED_LOCKED"), any());
    }

    @Test
    @DisplayName("A password over 72 bytes never matches, even if BCrypt would accept its first 72 bytes (CVE-2025-22228)")
    void overlongPasswordNeverMatches() {
        when(userRepository.findByEmail(testUser.getEmail())).thenReturn(Optional.of(testUser));
        when(passwordEncoder.matches(any(), eq("hashedPassword"))).thenReturn(true);

        assertThatThrownBy(() -> authService.login(new LoginRequest(testUser.getEmail(), "a".repeat(73))))
                .isInstanceOf(InvalidCredentialsException.class);
    }

    @Test
    @DisplayName("Logout with the refresh token revokes that session's whole refresh-token family")
    void logoutRevokesRefreshTokenFamily() {
        RefreshToken stored = new RefreshToken(UUID.randomUUID(), RefreshTokenCodec.hash("my-refresh"),
                testUser, Instant.now().plusSeconds(3600), familyId);
        when(refreshTokenRepository.findByTokenHash(RefreshTokenCodec.hash("my-refresh"))).thenReturn(Optional.of(stored));

        authService.logout(null, "my-refresh");

        verify(refreshTokenRepository).revokeFamily(familyId);
    }

    @Test
    @DisplayName("Logout with an expired or forged access token does not throw")
    void logoutToleratesInvalidAccessToken() {
        when(jwtTokenProvider.validateToken("garbage")).thenReturn(false);

        authService.logout("Bearer garbage", null);

        verify(tokenBlacklistService, never()).blacklistToken(any(), anyLong());
    }
}
