package com.mint.auth.dto;

/**
 * Optional logout body. When the refresh token is included, the server revokes it (and its whole
 * rotation family) so it cannot be used after logout.
 */
public class LogoutRequest {

    private String refreshToken;

    public LogoutRequest() {
    }

    public LogoutRequest(String refreshToken) {
        this.refreshToken = refreshToken;
    }

    public String getRefreshToken() {
        return refreshToken;
    }

    public void setRefreshToken(String refreshToken) {
        this.refreshToken = refreshToken;
    }
}
