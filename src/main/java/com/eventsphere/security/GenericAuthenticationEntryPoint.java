package com.eventsphere.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;

/**
 * Policy 2.2 statement 7: authentication failures return a generic 401.
 *
 * <p>Spring's default bearer-token entry point puts the decoder's reason into the
 * {@code WWW-Authenticate} header (for example "Jwt expired at ..." or the failed claim).
 * This entry point sends only {@code WWW-Authenticate: Bearer} and a fixed JSON body,
 * so an attacker learns nothing about why a forged or stolen token was refused.
 */
public class GenericAuthenticationEntryPoint implements AuthenticationEntryPoint {

    static final String BODY = "{\"status\":401,\"error\":\"Unauthorized\",\"message\":\"Authentication required\"}";

    @Override
    public void commence(HttpServletRequest request, HttpServletResponse response,
                         AuthenticationException authException) throws IOException {
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getWriter().write(BODY);
    }
}
