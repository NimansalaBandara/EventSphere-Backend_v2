package com.eventsphere.security;

import com.eventsphere.identity.entity.UserStatus;
import com.eventsphere.identity.repository.UserRepository;
import java.util.Collection;
import java.util.Collections;
import java.util.Objects;
import java.util.UUID;
import org.springframework.core.convert.converter.Converter;
import org.springframework.lang.NonNull;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Maps a Supabase {@link Jwt} to a {@link JwtAuthenticationToken}.
 *
 * <p>Reads the subject as the user UUID, queries the local database via
 * {@link UserRepository}, and creates authorities strictly based on the database
 * role. It entirely ignores roles embedded in the JWT claims to ensure the
 * database acts as the single source of truth for authorization.
 */
@Component
public class SupabaseJwtAuthConverter implements Converter<Jwt, AbstractAuthenticationToken> {

    private final UserRepository userRepository;

    public SupabaseJwtAuthConverter(UserRepository userRepository) {
        this.userRepository = userRepository;
    }

    @Override
    @Transactional(readOnly = true)
    public AbstractAuthenticationToken convert(@NonNull Jwt jwt) {
        String principal = Objects.requireNonNullElse(jwt.getSubject(), "");
        // Policy 2.2: tokens and user identifiers are never printed to standard output.
        Collection<GrantedAuthority> authorities = extractAuthorities(principal);
        return new JwtAuthenticationToken(jwt, authorities, principal);
    }

    private Collection<GrantedAuthority> extractAuthorities(String subject) {
        if (subject.isBlank()) {
            return Collections.emptyList();
        }

        try {
            UUID userId = UUID.fromString(subject);
            return userRepository.findById(userId)
                    .map(user -> {
                        // Policy 2.1 statement 6: only ACTIVE accounts receive role authorities.
                        // PENDING, REJECTED and SUSPENDED users stay authenticated (so they can finish
                        // sign-up or read their own profile) but match no role zone or @PreAuthorize rule.
                        if (user.getStatus() != UserStatus.ACTIVE) {
                            return Collections.<GrantedAuthority>singletonList(
                                    new SimpleGrantedAuthority("STATUS_" + user.getStatus().name()));
                        }
                        String role = user.getRole().name();
                        if (!role.startsWith("ROLE_")) {
                            role = "ROLE_" + role;
                        }
                        return Collections.<GrantedAuthority>singletonList(new SimpleGrantedAuthority(role));
                    })
                    .orElseGet(Collections::emptyList);
        } catch (IllegalArgumentException e) {
            // Subject is not a valid UUID
            return Collections.emptyList();
        }
    }
}
