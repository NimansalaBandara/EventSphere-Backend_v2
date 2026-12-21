package com.eventsphere.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

/** Policy 2.2: WebSocket CONNECT needs a valid token of an ACTIVE user; SUBSCRIBE only to own topic. */
class StompAuthChannelInterceptorTest {

    private static final String USER_ID = "2f1c7c3e-0000-4000-8000-000000000001";

    private final JwtDecoder decoder = mock(JwtDecoder.class);
    private final SupabaseJwtAuthConverter converter = mock(SupabaseJwtAuthConverter.class);
    private final StompAuthChannelInterceptor interceptor = new StompAuthChannelInterceptor(decoder, converter);
    private final MessageChannel channel = mock(MessageChannel.class);

    private static Jwt jwt() {
        return Jwt.withTokenValue("good").header("alg", "ES256").subject(USER_ID).build();
    }

    private static StompHeaderAccessor connect(String authorization) {
        StompHeaderAccessor accessor = StompHeaderAccessor.create(StompCommand.CONNECT);
        if (authorization != null) {
            accessor.setNativeHeader("Authorization", authorization);
        }
        accessor.setLeaveMutable(true);
        return accessor;
    }

    private Message<?> send(StompHeaderAccessor accessor) {
        Message<byte[]> message = MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());
        return interceptor.preSend(message, channel);
    }

    @Test
    void activeUserWithValidTokenConnects() {
        Jwt jwt = jwt();
        when(decoder.decode("good")).thenReturn(jwt);
        when(converter.convert(jwt)).thenReturn(
                new JwtAuthenticationToken(jwt, List.of(new SimpleGrantedAuthority("ROLE_ATTENDEE")), USER_ID));

        StompHeaderAccessor accessor = connect("Bearer good");
        send(accessor);

        assertThat(accessor.getUser()).isNotNull();
        assertThat(accessor.getUser().getName()).isEqualTo(USER_ID);
    }

    @Test
    void invalidTokenIsRefused() {
        when(decoder.decode("forged")).thenThrow(new BadJwtException("signature invalid"));
        assertThatThrownBy(() -> send(connect("Bearer forged"))).isInstanceOf(BadCredentialsException.class);
    }

    @Test
    void missingTokenIsRefused() {
        assertThatThrownBy(() -> send(connect(null))).isInstanceOf(BadCredentialsException.class);
        assertThatThrownBy(() -> send(connect("Basic abc"))).isInstanceOf(BadCredentialsException.class);
    }

    @Test
    void suspendedUserIsRefused() {
        Jwt jwt = jwt();
        when(decoder.decode("good")).thenReturn(jwt);
        when(converter.convert(jwt)).thenReturn(
                new JwtAuthenticationToken(jwt, List.of(new SimpleGrantedAuthority("STATUS_SUSPENDED")), USER_ID));
        assertThatThrownBy(() -> send(connect("Bearer good"))).isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void userMaySubscribeOnlyToOwnNotificationTopic() {
        JwtAuthenticationToken me = new JwtAuthenticationToken(jwt(), List.of(), USER_ID);

        assertThatCode(() -> StompAuthChannelInterceptor.authorizeSubscription(
                me, "/topic/notifications/" + USER_ID)).doesNotThrowAnyException();
        assertThatThrownBy(() -> StompAuthChannelInterceptor.authorizeSubscription(
                me, "/topic/notifications/another-user")).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> StompAuthChannelInterceptor.authorizeSubscription(
                me, "/topic/notifications/" + USER_ID + "/../x")).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> StompAuthChannelInterceptor.authorizeSubscription(
                null, "/topic/notifications/" + USER_ID)).isInstanceOf(AccessDeniedException.class);
    }
}
