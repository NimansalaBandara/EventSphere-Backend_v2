package com.eventsphere.security;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.ConsumptionProbe;
import io.github.bucket4j.Refill;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.MediaType;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

@Component
public class ApiRateLimitInterceptor implements HandlerInterceptor {

    private static final Pattern EVENT_UPLOAD_PATH =
            Pattern.compile("^/api/v1/organizers/[^/]+/events(?:/[^/]+)?$");
    private static final Pattern RECEIPT_ATTACHMENT_PATH =
            Pattern.compile("^/api/v1/organizers/bookings/[^/]+/dispatch-receipt$");
    private static final Pattern ATTENDEE_BOOKING_PATH =
            Pattern.compile("^/api/v1/attendee/events/[^/]+/bookings$");

    private final Cache<String, Bucket> buckets = Caffeine.newBuilder()
            .maximumSize(10_000)
            .expireAfterAccess(Duration.ofHours(2))
            .build();

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws IOException {
        String path = request.getServletPath();

        if (path.startsWith("/api/public/")) {
            String ip = ipKey(request);
            if (!consume("public:" + ip, 120, Duration.ofHours(1), response)) {
                return false;
            }
            if (isContactSubmission(path)
                    && !consume("contact:" + ip, 5, Duration.ofHours(1), response)) {
                return false;
            }
            return true;
        }

        if (isUploadRequest(request.getMethod(), path)) {
            return consume("upload:" + clientKey(request), 10, Duration.ofHours(1), response);
        }

        if (isBookingRequest(request.getMethod(), path)) {
            return consume("booking:" + clientKey(request), 10, Duration.ofMinutes(1), response);
        }

        return true;
    }

    private boolean consume(String key, long capacity, Duration period, HttpServletResponse response)
            throws IOException {
        Bucket bucket = buckets.get(key, ignored -> Bucket.builder()
                .addLimit(Bandwidth.classic(capacity, Refill.intervally(capacity, period)))
                .build());

        ConsumptionProbe probe = bucket.tryConsumeAndReturnRemaining(1);
        if (probe.isConsumed()) {
            return true;
        }

        long retryAfterSeconds = Math.max(1,
                TimeUnit.NANOSECONDS.toSeconds(probe.getNanosToWaitForRefill()));
        if (TimeUnit.SECONDS.toNanos(retryAfterSeconds) < probe.getNanosToWaitForRefill()) {
            retryAfterSeconds++;
        }
        response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
        response.setHeader("Retry-After", Long.toString(retryAfterSeconds));
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getWriter().write("{\"error\":\"Too many requests\"}");
        return false;
    }

    private String clientKey(HttpServletRequest request) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.isAuthenticated()
                && !(authentication instanceof AnonymousAuthenticationToken)) {
            return "user:" + authentication.getName();
        }
        return ipKey(request);
    }

    private String ipKey(HttpServletRequest request) {
        return "ip:" + request.getRemoteAddr();
    }

    private boolean isContactSubmission(String path) {
        return "/api/public/contact".equals(path)
                || "/api/public/contact/partnership".equals(path);
    }

    private boolean isUploadRequest(String method, String path) {
        return (("POST".equals(method) || "PUT".equals(method))
                        && EVENT_UPLOAD_PATH.matcher(path).matches())
                || ("POST".equals(method) && "/api/v1/attendee/profile/complete".equals(path))
                || ("PUT".equals(method) && "/api/v1/tenantadmin/customization".equals(path))
                || ("POST".equals(method) && "/api/v1/superadmin/tenants".equals(path))
                || ("POST".equals(method) && RECEIPT_ATTACHMENT_PATH.matcher(path).matches());
    }

    private boolean isBookingRequest(String method, String path) {
        return "POST".equals(method)
                && (ATTENDEE_BOOKING_PATH.matcher(path).matches()
                || "/api/v1/organizers/bookings".equals(path)
                || "/api/v1/attendee/bookings/confirm".equals(path));
    }
}
