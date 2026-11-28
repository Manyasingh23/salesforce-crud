
package com.manya.salesforce_crud;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.web.savedrequest.NullRequestCache;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.DefaultOAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
public class SecurityConfig {
    private static final Logger log = LoggerFactory.getLogger(SecurityConfig.class);

    @Bean
    public SecurityFilterChain securityFilterChain(
            HttpSecurity http,
            ClientRegistrationRepository clientRegistrationRepository,
            OAuth2AuthorizedClientService authorizedClients)
            throws Exception {

        DefaultOAuth2AuthorizationRequestResolver delegate =
                new DefaultOAuth2AuthorizationRequestResolver(
                        clientRegistrationRepository,
                        "/oauth2/authorization"
                );

        OAuth2AuthorizationRequestResolver resolver =
                new OAuth2AuthorizationRequestResolver() {

            @Override
            public OAuth2AuthorizationRequest resolve(
                    HttpServletRequest request) {
                return fixRedirectUri(delegate.resolve(request));
            }

            @Override
            public OAuth2AuthorizationRequest resolve(
                    HttpServletRequest request, String clientRegistrationId) {
                return fixRedirectUri(
                        delegate.resolve(request, clientRegistrationId)
                );
            }

            private OAuth2AuthorizationRequest fixRedirectUri(
                    OAuth2AuthorizationRequest request) {

                if (request == null) {
                    return null;
                }

                String uri = request.getAuthorizationRequestUri();

                uri = uri.replace(
         "redirect_uri=https://salesforce-crud-61no.onrender.com/login/oauth2/code/salesforce",
                    "redirect_uri=https%3A%2F%2Fsalesforce-crud-61no.onrender.com%2Flogin%2Foauth2%2Fcode%2Fsalesforce"
                );

                return OAuth2AuthorizationRequest.from(request)
                        .authorizationRequestUri(uri)
                        .build();
            }
        };

        http
            .authorizeHttpRequests(auth -> auth
                .requestMatchers(
                    "/", "/index.html", "/favicon.ico", "/api/session", "/error"
                ).permitAll()
                .anyRequest().authenticated()
            )
            // APIs must not redirect a fetch into Salesforce's cross-origin login page.
            .exceptionHandling(errors -> errors
                .defaultAuthenticationEntryPointFor(
                    (request, response, exception) -> writeError(response, 401,
                        "AUTHENTICATION_REQUIRED", "Sign in to Salesforce to continue."),
                    request -> request.getRequestURI().substring(request.getContextPath().length()).startsWith("/api/"))
                .accessDeniedHandler((request, response, exception) -> {
                    var authentication = SecurityContextHolder.getContext().getAuthentication();
                    boolean signedIn = authentication != null && authentication.isAuthenticated()
                        && !(authentication instanceof AnonymousAuthenticationToken);
                    writeError(response, signedIn ? 403 : 401,
                        signedIn ? "CSRF_INVALID" : "AUTHENTICATION_REQUIRED",
                        signedIn ? "Security token expired. Reload the page and try again."
                            : "Sign in to Salesforce to continue.");
                })
            )
            .requestCache(cache -> cache.requestCache(new NullRequestCache()))
            .oauth2Login(oauth -> oauth
                .authorizationEndpoint(endpoint ->
                    endpoint.authorizationRequestResolver(resolver)
                )
                .defaultSuccessUrl("/", true)
                .failureHandler((request, response, exception) -> {
                    // Log only the error code, never credentials, codes or tokens.
                    String code = exception instanceof OAuth2AuthenticationException oauthError
                        ? oauthError.getError().getErrorCode() : "authentication_failed";
                    log.warn("Salesforce OAuth login failed: {}", code);
                    response.sendRedirect("/?loginError");
                })
            )
.logout(logout -> logout
    .logoutSuccessUrl("/?logout")
    .addLogoutHandler((request, response, authentication) -> {
        if (authentication instanceof OAuth2AuthenticationToken oauth) {
            authorizedClients.removeAuthorizedClient(
                oauth.getAuthorizedClientRegistrationId(), oauth.getName());
        }
    })
    .invalidateHttpSession(true)
    .clearAuthentication(true)
    .deleteCookies("JSESSIONID")
);

        return http.build();
    }

    private static void writeError(HttpServletResponse response, int status,
                                   String code, String message) throws java.io.IOException {
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setHeader("Cache-Control", "no-store");
        response.getWriter().write("{\"code\":\"" + code
            + "\",\"message\":\"" + message + "\"}");
    }
}
