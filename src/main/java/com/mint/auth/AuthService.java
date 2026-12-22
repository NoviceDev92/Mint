package com.mint.auth;

import com.mint.auth.dto.*;
import com.mint.common.SecurityAuditLog;
import com.mint.common.exception.InvalidCredentialsException;
import com.mint.common.exception.InvalidTokenException;
import com.mint.common.exception.UserAlreadyExistsException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Service managing user authentication, registration, and token rotation.
 */
@Service //tells IoC to create only a singleton Bean and keep in memory for whole app lifetime
public class AuthService {

    private final UserRepository userRepository;
    private final RefreshTokenRepository refreshTokenRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtTokenProvider jwtTokenProvider;
    private final TokenBlacklistService tokenBlacklistService;
    private final LoginAttemptService loginAttemptService;
    private final SecurityAuditLog auditLog;
    private final long refreshExpirationMs;

    // A real BCrypt hash of a random string. Login checks the password against it when the email does
    // not exist, so "unknown email" takes as long as "wrong password" and response timing cannot be
    // used to find out which emails are registered.
    private final String dummyPasswordHash;

    public AuthService(
            UserRepository userRepository,
            RefreshTokenRepository refreshTokenRepository,
            PasswordEncoder passwordEncoder,
            JwtTokenProvider jwtTokenProvider,
            TokenBlacklistService tokenBlacklistService,
            LoginAttemptService loginAttemptService,
            SecurityAuditLog auditLog,
            //@Value is used here to make a default incase required key not found
            @Value("${mint.jwt.refresh-expiration-ms:604800000}") long refreshExpirationMs) {
        this.userRepository = userRepository;
        this.refreshTokenRepository = refreshTokenRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtTokenProvider = jwtTokenProvider;
        this.tokenBlacklistService = tokenBlacklistService;
        this.loginAttemptService = loginAttemptService;
        this.auditLog = auditLog;
        this.refreshExpirationMs = refreshExpirationMs;
        this.dummyPasswordHash = passwordEncoder.encode(RefreshTokenCodec.newToken());
    }

    /**
     * Registers a new user account with hashed password and generates initial tokens.
     */
    // @Transactional part of Aspect Oriented Programming, auth, business, etc separated from main logic
    // ensures that all transactions are atomic and ACID compliant
    @Transactional
    public AuthResponse register(RegisterRequest request) {
        // 1. Guard against duplicate registrations
        if (userRepository.existsByEmail(request.getEmail())) {
            // Do not echo the email back: the response should not reflect attacker-controlled input
            throw new UserAlreadyExistsException("An account with this email already exists");
        }

        // 2. Hash the raw password using BCrypt (never store plain passwords in the database!)
        String hashedPassword = passwordEncoder.encode(request.getPassword());

        // 3. Save new User record
        User user = new User(
                UUID.randomUUID(),
                request.getEmail(),
                hashedPassword,
                request.getFullName(),
                "ROLE_USER"
        );
        user = userRepository.save(user);

        // 4. Generate access token and persistent refresh token
        return generateAuthResponse(user);
    }

    /**
     * Authenticates an existing user by verifying their password and issuing new tokens.
     */
    @Transactional
    public AuthResponse login(LoginRequest request) {
        String email = request.getEmail();

        // 1. Refuse early if this email is locked after repeated failures (any IP)
        try {
            loginAttemptService.assertNotLocked(email);
        } catch (RuntimeException locked) {
            auditLog.event("LOGIN_REJECTED_LOCKED", Map.of("email", email));
            throw locked;
        }

        // 2. Look up user by email
        Optional<User> user = userRepository.findByEmail(email);

        // 3. Always run one BCrypt comparison, against the dummy hash when the user does not exist,
        //    so both failure cases cost the same time and return the same message
        String hashToCheck = user.map(User::getPasswordHash).orElse(dummyPasswordHash);
        //    Input over BCrypt's 72-byte limit never matches: BCrypt would ignore the extra bytes, and
        //    Spring Security before 6.3.8 wrongly accepted such passwords (CVE-2025-22228)
        String password = request.getPassword();
        boolean tooLong = password.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 72;
        boolean passwordMatches = passwordEncoder.matches(tooLong ? "" : password, hashToCheck) && !tooLong;

        if (user.isEmpty() || !passwordMatches) {
            boolean nowLocked = loginAttemptService.recordFailure(email);
            auditLog.event("LOGIN_FAILURE", Map.of("email", email, "knownAccount", user.isPresent()));
            if (nowLocked) {
                auditLog.event("LOGIN_LOCKED", Map.of("email", email, "lockSeconds", loginAttemptService.getLockSeconds()));
            }
            throw new InvalidCredentialsException("Invalid email or password");
        }

        // 4. Success: reset the failure counter and issue fresh tokens
        loginAttemptService.recordSuccess(email);
        auditLog.event("LOGIN_SUCCESS", Map.of("userId", user.get().getId()));
        return generateAuthResponse(user.get());
    }

    /**
     * Rotates tokens using an existing valid refresh token.
     * Implements Automatic Token Reuse Detection (RFC 6819 / OAuth 2.0 BCP §4.14.2):
     * If an already-used or revoked refresh token is presented, the entire token family
     * is revoked immediately to neutralize potential token theft.
     */
    // noRollbackFor is essential: the reuse and expiry branches write a revocation and then throw.
    // Without it the exception rolls the revocation back, and reuse detection silently does nothing.
    @Transactional(noRollbackFor = InvalidTokenException.class)
    public AuthResponse refreshToken(RefreshTokenRequest request) {
        // 1. Locate refresh token in DB by the hash of what the client sent
        RefreshToken storedToken = refreshTokenRepository.findByTokenHash(RefreshTokenCodec.hash(request.getRefreshToken()))
                .orElseThrow(() -> new InvalidTokenException("Invalid refresh token"));

        // 2. AUTOMATIC REUSE DETECTION (RFC 6819):
        // If an already-used or revoked token is presented, token compromise has occurred!
        // Either an attacker or legitimate user is attempting to reuse an already-rotated token.
        // Immediately revoke the ENTIRE token family so the attacker cannot continue refreshing.
        if (storedToken.isUsed() || storedToken.isRevoked()) {
            refreshTokenRepository.revokeFamily(storedToken.getFamilyId());
            auditLog.event("REFRESH_TOKEN_REUSE", Map.of(
                    "userId", storedToken.getUser().getId(),
                    "familyId", storedToken.getFamilyId()));
            throw new InvalidTokenException("Security alert: Refresh token reuse detected. All sessions in this family have been revoked.");
        }

        // 3. Expiration Check
        if (storedToken.isExpired()) {
            storedToken.setRevoked(true);
            refreshTokenRepository.save(storedToken);
            throw new InvalidTokenException("Refresh token has expired. Please log in again");
        }

        User user = storedToken.getUser();

        // 4. Invalidate the current token by marking it as used
        // DO NOT delete it! Retaining it allows the system to detect subsequent reuse attempts.
        storedToken.setUsed(true);
        refreshTokenRepository.save(storedToken);

        // 5. Issue a new access token and a replacement refresh token in the SAME family
        return generateAuthResponse(user, storedToken.getFamilyId());
    }

    /**
     * Ends a session: blacklists the access token in Redis until its natural expiry, and revokes the
     * refresh token's whole family so a stolen refresh token stops working too. Without the second step
     * a "logged out" refresh token stays usable for its full 7-day lifetime.
     */
    @Transactional
    public void logout(String authHeader, String refreshToken) {
        if (authHeader != null && authHeader.startsWith("Bearer ")) {
            String token = authHeader.substring(7);
            // An expired or forged token needs no blacklisting, and must not turn logout into a 500
            if (jwtTokenProvider.validateToken(token)) {
                long remainingMs = jwtTokenProvider.getRemainingExpirationMs(token);
                tokenBlacklistService.blacklistToken(token, remainingMs);
            }
        }

        if (refreshToken != null && !refreshToken.isBlank()) {
            refreshTokenRepository.findByTokenHash(RefreshTokenCodec.hash(refreshToken))
                    .ifPresent(stored -> {
                        refreshTokenRepository.revokeFamily(stored.getFamilyId());
                        auditLog.event("LOGOUT", Map.of("userId", stored.getUser().getId()));
                    });
        }
    }

    /**
     * Helper method to generate access token + new refresh token pair for a user with a new token family.
     */
    private AuthResponse generateAuthResponse(User user) {
        return generateAuthResponse(user, UUID.randomUUID());
    }

    /**
     * Helper method to generate access token + new refresh token pair within an existing token family.
     */
    private AuthResponse generateAuthResponse(User user, UUID familyId) {
        // Create short-lived access token (JWT)
        String accessToken = jwtTokenProvider.generateAccessToken(
                user.getId(),
                user.getEmail(),
                user.getRole()
        );

        // Create long-lived refresh token: 256 random bits for the client, only its hash in Postgres
        String refreshTokenString = RefreshTokenCodec.newToken();
        Instant expiresAt = Instant.now().plusMillis(this.refreshExpirationMs);

        RefreshToken refreshToken = new RefreshToken(
                UUID.randomUUID(),
                RefreshTokenCodec.hash(refreshTokenString),
                user,
                expiresAt,
                familyId
        );
        refreshTokenRepository.save(refreshToken);

        return new AuthResponse(
                accessToken,
                refreshTokenString,
                jwtTokenProvider.getTokenValidityInMilliseconds() / 1000, // in seconds
                UserResponse.fromEntity(user)
        );
    }
}
