package com.eventsphere.security;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;

/** Policy 2.2 statement 7: a refused token gets a generic 401 with no token details. */
class GenericAuthenticationEntryPointTest {

    @Test
    void hidesTheReasonTheTokenWasRejected() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        OAuth2AuthenticationException ex = new OAuth2AuthenticationException(
                new OAuth2Error("invalid_token", "Jwt expired at 2026-12-21T06:00:00Z", null));

        new GenericAuthenticationEntryPoint().commence(new MockHttpServletRequest(), response, ex);

        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getHeader("WWW-Authenticate")).isEqualTo("Bearer");
        assertThat(response.getContentAsString())
                .isEqualTo(GenericAuthenticationEntryPoint.BODY)
                .doesNotContain("expired")
                .doesNotContain("invalid_token");
    }
}
