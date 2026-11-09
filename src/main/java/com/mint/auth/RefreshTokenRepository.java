package com.mint.auth;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

/**
 * Spring Data repository for refresh token persistence, family tracking, and revocation.
 */
@Repository
public interface RefreshTokenRepository extends JpaRepository<RefreshToken, UUID> {

    /**
     * Looks up a refresh token record by its token string.
     */
    Optional<RefreshToken> findByToken(String token);

    /**
     * Deletes a refresh token record (e.g. during logout).
     */
    void deleteByToken(String token);

    /**
     * Deletes all refresh tokens for a specific user.
     */
    void deleteByUser(User user);

    /**
     * Revokes all refresh tokens belonging to a specific token family.
     * Triggered during Token Reuse Detection (RFC 6819) to neutralize stolen session lineages.
     */
    @Modifying(clearAutomatically = true)
    @Query("UPDATE RefreshToken r SET r.revoked = true WHERE r.familyId = :familyId")
    void revokeFamily(@Param("familyId") UUID familyId);

    /**
     * Deletes all refresh tokens belonging to a specific token family.
     */
    void deleteByFamilyId(UUID familyId);
}
