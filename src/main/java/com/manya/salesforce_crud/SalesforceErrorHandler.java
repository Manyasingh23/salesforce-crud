package com.manya.salesforce_crud;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.core.OAuth2AuthorizationException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientResponseException;

@RestControllerAdvice(assignableTypes = SalesforceApiController.class)
public class SalesforceErrorHandler {
    private final OAuth2AuthorizedClientService authorizedClients;

    public SalesforceErrorHandler(OAuth2AuthorizedClientService authorizedClients) {
        this.authorizedClients = authorizedClients;
    }

    @ExceptionHandler(RestClientResponseException.class)
    ResponseEntity<?> salesforceFailure(RestClientResponseException exception,
                                       HttpServletRequest request) {
        if (exception.getStatusCode().value() == 401) return signInAgain(request);
        // Keep Salesforce validation/permission errors available to the existing UI.
        return ResponseEntity.status(exception.getStatusCode())
            .header("Cache-Control", "no-store")
            .header("Content-Type", "application/json")
            .body(exception.getResponseBodyAsString());
    }

    @ExceptionHandler(OAuth2AuthorizationException.class)
    ResponseEntity<?> authorizationFailure(OAuth2AuthorizationException exception,
                                          HttpServletRequest request) {
        // Invalid/revoked refresh tokens require a fresh interactive login, not a 500.
        return signInAgain(request);
    }

    @ExceptionHandler(ResourceAccessException.class)
    ResponseEntity<?> unavailable() {
        return ResponseEntity.status(502).body(Map.of("code", "SALESFORCE_UNAVAILABLE",
            "message", "Salesforce could not be reached. Please try again."));
    }

    private ResponseEntity<?> signInAgain(HttpServletRequest request) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication instanceof OAuth2AuthenticationToken oauth) {
            authorizedClients.removeAuthorizedClient(
                oauth.getAuthorizedClientRegistrationId(), oauth.getName());
        }
        if (request.getSession(false) != null) request.getSession(false).invalidate();
        SecurityContextHolder.clearContext();
        return ResponseEntity.status(401).header("Cache-Control", "no-store").body(Map.of(
            "code", "AUTHENTICATION_REQUIRED",
            "message", "Salesforce session expired. Sign in again to continue."));
    }
}
