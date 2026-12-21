package com.eventsphere.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;

/** Policy 2.2 statement 5: issuer, audience and expiry checks on Supabase access tokens (RSK-02). */
class SupabaseJwtConfigTest {

    private static final String ISSUER = "https://project.supabase.co/auth/v1";
    private final OAuth2TokenValidator<Jwt> validator = SupabaseJwtConfig.supabaseTokenValidator(ISSUER);

    private Jwt.Builder token() {
        Instant now = Instant.now();
        return Jwt.withTokenValue("token")
                .header("alg", "ES256")
                .subject("2f1c7c3e-0000-4000-8000-000000000001")
                .issuer(ISSUER)
                .audience(List.of("authenticated"))
                .issuedAt(now.minusSeconds(60))
                .expiresAt(now.plusSeconds(900));
    }

    private OAuth2TokenValidatorResult validate(Jwt jwt) {
        return validator.validate(jwt);
    }

    @Test
    void acceptsValidSupabaseToken() {
        assertThat(validate(token().build()).hasErrors()).isFalse();
    }

    @Test
    void rejectsWrongAudience() {
        assertThat(validate(token().audience(List.of("anon")).build()).hasErrors()).isTrue();
    }

    @Test
    void rejectsMissingAudience() {
        Jwt jwt = token().claims(c -> c.remove("aud")).build();
        assertThat(validate(jwt).hasErrors()).isTrue();
    }

    @Test
    void rejectsForeignIssuer() {
        assertThat(validate(token().issuer("https://evil.example/auth/v1").build()).hasErrors()).isTrue();
    }

    @Test
    void rejectsTokenExpiredBeyondClockSkew() {
        Instant now = Instant.now();
        Jwt jwt = token().issuedAt(now.minusSeconds(3600)).expiresAt(now.minusSeconds(120)).build();
        assertThat(validate(jwt).hasErrors()).isTrue();
    }

    @Test
    void toleratesExpiryWithinSixtySecondSkew() {
        Instant now = Instant.now();
        Jwt jwt = token().issuedAt(now.minusSeconds(3600)).expiresAt(now.minusSeconds(20)).build();
        assertThat(validate(jwt).hasErrors()).isFalse();
    }

    @Test
    void audienceCheckAcceptsStringOrList() {
        assertThat(SupabaseJwtConfig.hasRequiredAudience("authenticated")).isTrue();
        assertThat(SupabaseJwtConfig.hasRequiredAudience(List.of("other", "authenticated"))).isTrue();
        assertThat(SupabaseJwtConfig.hasRequiredAudience("service_role")).isFalse();
        assertThat(SupabaseJwtConfig.hasRequiredAudience(null)).isFalse();
    }
}
