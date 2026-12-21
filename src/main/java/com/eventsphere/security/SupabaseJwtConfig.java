package com.eventsphere.security;

import java.time.Duration;
import java.util.Collection;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

/**
 * Policy 2.2 statement 5 (RSK-02): cryptographic token verification.
 *
 * <p>A Supabase access token is accepted only if
 * <ol>
 *   <li>its signature verifies against the Supabase JWKS with ES256 or RS256
 *       ({@code alg: none}, HS256 and every other algorithm are rejected),</li>
 *   <li>its issuer is this project's Supabase Auth URL,</li>
 *   <li>its audience is {@code authenticated}, and</li>
 *   <li>it has not expired, allowing at most 60 seconds of clock skew.</li>
 * </ol>
 * The ACTIVE-account check (statement 5d) is done per request in {@link SupabaseJwtAuthConverter}.
 *
 * <p>The issuer and JWKS URI come from the standard Spring properties, so the DAST workflow
 * can point them at its mock issuer through environment variables.
 */
@Configuration
public class SupabaseJwtConfig {

    static final String REQUIRED_AUDIENCE = "authenticated";
    static final Duration MAX_CLOCK_SKEW = Duration.ofSeconds(60);

    @Bean
    public JwtDecoder jwtDecoder(
            @Value("${spring.security.oauth2.resourceserver.jwt.jwk-set-uri}") String jwkSetUri,
            @Value("${spring.security.oauth2.resourceserver.jwt.issuer-uri}") String issuer) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(jwkSetUri)
                .jwsAlgorithm(SignatureAlgorithm.ES256)
                .jwsAlgorithm(SignatureAlgorithm.RS256)
                .build();
        decoder.setJwtValidator(supabaseTokenValidator(issuer));
        return decoder;
    }

    /** Issuer, audience and expiry checks applied after the signature has been verified. */
    public static OAuth2TokenValidator<Jwt> supabaseTokenValidator(String issuer) {
        return new DelegatingOAuth2TokenValidator<>(
                new JwtTimestampValidator(MAX_CLOCK_SKEW),
                new JwtIssuerValidator(issuer),
                new JwtClaimValidator<Object>(JwtClaimNames.AUD, SupabaseJwtConfig::hasRequiredAudience));
    }

    static boolean hasRequiredAudience(Object aud) {
        if (aud instanceof Collection<?> values) {
            return values.contains(REQUIRED_AUDIENCE);
        }
        return REQUIRED_AUDIENCE.equals(aud);
    }
}
