package com.mint.config;

import com.mint.auth.JwtAuthenticationFilter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.http.HttpStatus;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.util.List;

/**
 * Spring Security Configuration.
 * Configures stateless JWT-based authentication and public vs. protected endpoints.
 */

//Spring Boot has a default security config called Filter Chain, we want to override it and make it custom
// @Configuration tells that this class will configure new Beans
// @EnableWebSecurity allows overriding with a custom security filter chain
// @EnableMethodSecurity helps to give methods special security features (annotations)
@Configuration
@EnableWebSecurity
@EnableMethodSecurity
public class SecurityConfig {

    private final JwtAuthenticationFilter jwtAuthenticationFilter;
    private final List<String> allowedOrigins;

    public SecurityConfig(JwtAuthenticationFilter jwtAuthenticationFilter,
                          @Value("${mint.cors.allowed-origins:http://localhost:5173}") List<String> allowedOrigins) {
        this.jwtAuthenticationFilter = jwtAuthenticationFilter;
        this.allowedOrigins = allowedOrigins;
    }

    /**
     * Password encoder bean using standard BCrypt algorithm with automatic salting.
     */
    // since we cannot write annotations like @Service on Spring Boot library code,
    // we use @Bean to tell IoC to create instances
    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    /**
     * Defines the HTTP security filter chain.
     */

    // CSRF -> using attached cookies to try to make malicious requests
    // but we dont use cookies, we use JWT directly in auth header, so no need for csrf

    // CORS -> allows JS to know which functionalities are allowed to interact across origins (different ports)
    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        http
                // Disable CSRF because our API is stateless and authenticates via Bearer tokens (not cookies)
                //stateless because JWT verification on every request, no HTTP session info stored
                .csrf(AbstractHttpConfigurer::disable)

                // CORS restricted to an explicit list of front-end origins (see corsConfigurationSource)
                .cors(cors -> cors.configurationSource(corsConfigurationSource()))

                // Response headers for a JSON API: nothing may be framed (clickjacking), sniffed as
                // another content type, or loaded as script/style; no Referer leaks to other sites.
                // Spring Security also sends X-Content-Type-Options, Cache-Control: no-store, and
                // HSTS on HTTPS requests by default.
                .headers(headers -> headers
                        .contentSecurityPolicy(csp -> csp.policyDirectives("default-src 'none'; frame-ancestors 'none'"))
                        .frameOptions(frame -> frame.deny())
                        .referrerPolicy(referrer -> referrer.policy(ReferrerPolicyHeaderWriter.ReferrerPolicy.NO_REFERRER)))

                // Stateless sessions: server never stores session cookies in memory
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))

                // Endpoint authorization rules
                .authorizeHttpRequests(auth -> auth
                        // /me lives under /auth but is NOT public: without this line an anonymous call
                        // fell through to the controller and returned 404 instead of being refused
                        .requestMatchers("/api/v1/auth/me").authenticated()
                        // Public endpoints: registration, login, token refresh, logout
                        .requestMatchers("/api/v1/auth/**").permitAll() // public access
                        // Error dispatch must stay reachable so failures render as JSON
                        .requestMatchers("/error").permitAll()
                        // All other endpoints require a valid JWT
                        .anyRequest().authenticated() // no access public
                )

                // Missing or invalid token is 401 Unauthorized ("who are you?"), not Spring's default
                // 403 Forbidden ("I know who you are, and no"). Keeps authn and authz failures distinct.
                .exceptionHandling(ex -> ex.authenticationEntryPoint(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)))

                // Insert our JWT filter before Spring's default username/password filter
                .addFilterBefore(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class);

        return http.build();
    }

    /**
     * CORS: only the configured front-end origins (CORS_ALLOWED_ORIGINS, comma-separated) may call the
     * API from a browser. The old setup allowed every origin and also allowed credentials, which lets
     * any website a logged-in user visits make authenticated calls if cookies are ever introduced.
     * Credentials stay off because the API authenticates with a Bearer header, not cookies.
     */
    @Bean
    public CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration config = new CorsConfiguration();
        config.setAllowedOrigins(allowedOrigins);
        config.setAllowedMethods(List.of("GET", "POST", "OPTIONS"));
        config.setAllowedHeaders(List.of("Authorization", "Content-Type", "Idempotency-Key"));
        config.setExposedHeaders(List.of("Idempotency-Key", "Retry-After",
                "X-RateLimit-Limit", "X-RateLimit-Remaining", "X-RateLimit-Reset"));
        config.setAllowCredentials(false);
        config.setMaxAge(3600L);

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", config);
        return source;
    }
}
