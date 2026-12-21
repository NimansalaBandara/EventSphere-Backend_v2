package com.eventsphere.security;

import java.security.Principal;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;

/**
 * Policy 2.2 (RSK-02): authentication and authorization for STOMP over WebSocket.
 *
 * <ul>
 *   <li>CONNECT: the bearer token is verified by the same hardened {@link JwtDecoder} as the REST API,
 *       and the account must be ACTIVE (authorities come from {@link SupabaseJwtAuthConverter}).</li>
 *   <li>SUBSCRIBE: a user may only subscribe to their own notification topic
 *       ({@code /topic/notifications/{own user id}}); all other destinations are refused.</li>
 * </ul>
 * Before this change any signed-in user could subscribe to another user's notifications.
 */
public class StompAuthChannelInterceptor implements ChannelInterceptor {

    static final String NOTIFICATION_PREFIX = "/topic/notifications/";
    private static final Logger log = LoggerFactory.getLogger(StompAuthChannelInterceptor.class);

    private final JwtDecoder jwtDecoder;
    private final SupabaseJwtAuthConverter authConverter;

    public StompAuthChannelInterceptor(JwtDecoder jwtDecoder, SupabaseJwtAuthConverter authConverter) {
        this.jwtDecoder = jwtDecoder;
        this.authConverter = authConverter;
    }

    @Override
    public Message<?> preSend(Message<?> message, MessageChannel channel) {
        StompHeaderAccessor accessor = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
        if (accessor == null || accessor.getCommand() == null) {
            return message;
        }
        if (StompCommand.CONNECT.equals(accessor.getCommand())) {
            accessor.setUser(authenticate(accessor.getNativeHeader("Authorization")));
        } else if (StompCommand.SUBSCRIBE.equals(accessor.getCommand())) {
            authorizeSubscription(accessor.getUser(), accessor.getDestination());
        }
        return message;
    }

    private AbstractAuthenticationToken authenticate(List<String> authorization) {
        if (authorization == null || authorization.isEmpty() || !authorization.get(0).startsWith("Bearer ")) {
            throw new BadCredentialsException("Authentication required");
        }
        Jwt jwt;
        try {
            jwt = jwtDecoder.decode(authorization.get(0).substring(7));
        } catch (JwtException e) {
            // Generic message: no token details are logged or returned (Policy 2.2 statement 7).
            log.warn("Rejected STOMP CONNECT: invalid token");
            throw new BadCredentialsException("Authentication required");
        }
        AbstractAuthenticationToken authentication = authConverter.convert(jwt);
        if (!hasActiveRole(authentication)) {
            log.warn("Rejected STOMP CONNECT: account is not active");
            throw new AccessDeniedException("Forbidden");
        }
        return authentication;
    }

    private static boolean hasActiveRole(AbstractAuthenticationToken authentication) {
        return authentication != null && authentication.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .anyMatch(a -> a.startsWith("ROLE_"));
    }

    static void authorizeSubscription(Principal user, String destination) {
        if (user == null || destination == null
                || !destination.equals(NOTIFICATION_PREFIX + user.getName())) {
            throw new AccessDeniedException("Forbidden");
        }
    }
}
