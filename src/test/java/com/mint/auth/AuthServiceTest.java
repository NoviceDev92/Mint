package com.mint.auth;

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

        when(refreshTokenRepository.findByToken("valid-refresh-token")).thenReturn(Optional.of(storedToken));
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

        when(refreshTokenRepository.findByToken("stolen-used-token")).thenReturn(Optional.of(alreadyUsedToken));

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

        when(refreshTokenRepository.findByToken("revoked-token")).thenReturn(Optional.of(revokedToken));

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

        when(refreshTokenRepository.findByToken("expired-token")).thenReturn(Optional.of(expiredToken));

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
        when(jwtTokenProvider.getRemainingExpirationMs("valid-jwt-token")).thenReturn(500000L);

        authService.logout("Bearer valid-jwt-token");

        verify(tokenBlacklistService).blacklistToken("valid-jwt-token", 500000L);
    }
}

