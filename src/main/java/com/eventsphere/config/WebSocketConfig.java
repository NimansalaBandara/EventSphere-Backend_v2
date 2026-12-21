package com.eventsphere.config;

import com.eventsphere.security.StompAuthChannelInterceptor;
import com.eventsphere.security.SupabaseJwtAuthConverter;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.messaging.simp.config.ChannelRegistration;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;

@Configuration
@EnableWebSocketMessageBroker
@Order(Ordered.HIGHEST_PRECEDENCE + 99)
public class WebSocketConfig implements WebSocketMessageBrokerConfigurer {

    /** Same origins as the REST CORS configuration; "*" allowed any website to open a socket. */
    static final String[] ALLOWED_ORIGINS = {
            "http://localhost:3000", "http://localhost:5173", "https://eventsphere-ashy.vercel.app"};

    private final JwtDecoder jwtDecoder;
    private final SupabaseJwtAuthConverter authConverter;

    public WebSocketConfig(JwtDecoder jwtDecoder, SupabaseJwtAuthConverter authConverter) {
        this.jwtDecoder = jwtDecoder;
        this.authConverter = authConverter;
    }

    @Override
    public void configureMessageBroker(MessageBrokerRegistry config) {
        config.enableSimpleBroker("/topic");
        config.setApplicationDestinationPrefixes("/app");
    }

    @Override
    public void registerStompEndpoints(StompEndpointRegistry registry) {
        registry.addEndpoint("/ws")
                .setAllowedOrigins(ALLOWED_ORIGINS)
                .withSockJS();
    }

    @Override
    public void configureClientInboundChannel(ChannelRegistration registration) {
        // Policy 2.2: verify the JWT and ACTIVE status on CONNECT; own topic only on SUBSCRIBE.
        registration.interceptors(new StompAuthChannelInterceptor(jwtDecoder, authConverter));
    }
}
