package com.mint.ratelimit;

import com.mint.common.ClientIpResolver;
import com.mint.common.exception.RateLimitExceededException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.lang.NonNull;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

import java.security.Principal;

/**
 * Spring MVC Interceptor that inspects @RateLimited annotations on controller methods
 * and coordinates with RateLimiterService to throttle requests via Redis.
 */
@Component
public class RateLimitInterceptor implements HandlerInterceptor {

    private final RateLimiterService rateLimiterService;
    private final ClientIpResolver clientIpResolver;
    private final boolean enabled;

    public RateLimitInterceptor(RateLimiterService rateLimiterService,
                                ClientIpResolver clientIpResolver,
                                @Value("${mint.rate-limit.enabled:true}") boolean enabled) {
        this.rateLimiterService = rateLimiterService;
        this.clientIpResolver = clientIpResolver;
        this.enabled = enabled;
    }

    @Override
    public boolean preHandle(
            @NonNull HttpServletRequest request,
            @NonNull HttpServletResponse response,
            @NonNull Object handler) {

        if (!enabled || !(handler instanceof HandlerMethod handlerMethod)) {
            return true;
        }

        RateLimited rateLimited = handlerMethod.getMethodAnnotation(RateLimited.class);
        if (rateLimited == null) {
            return true;
        }

        // Identify client: authenticated user email, or fallback to client IP.
        // The IP comes from ClientIpResolver, which ignores the client-controlled X-Forwarded-For header
        // unless we are behind our own proxy. Trusting it blindly let an attacker send a new fake IP on
        // every login attempt and never hit the limit.
        Principal principal = request.getUserPrincipal();
        String identifier = principal != null && principal.getName() != null
                ? principal.getName()
                : clientIpResolver.resolve(request);

        String prefix = !rateLimited.keyPrefix().isEmpty()
                ? rateLimited.keyPrefix()
                : handlerMethod.getMethod().getName();

        String key = prefix + ":" + identifier;

        RateLimiterService.RateLimitResult result = rateLimiterService.checkRateLimit(
                key,
                rateLimited.limit(),
                rateLimited.windowSeconds()
        );

        response.setHeader("X-RateLimit-Limit", String.valueOf(result.maxLimit()));
        response.setHeader("X-RateLimit-Remaining", String.valueOf(result.remaining()));
        response.setHeader("X-RateLimit-Reset", String.valueOf(result.resetSeconds()));

        if (!result.allowed()) {
            throw new RateLimitExceededException(
                    "Rate limit exceeded. Please retry in " + result.resetSeconds() + " seconds.",
                    result.resetSeconds()
            );
        }

        return true;
    }
}

