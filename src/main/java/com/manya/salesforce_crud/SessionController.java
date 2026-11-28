package com.manya.salesforce_crud;

import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class SessionController {
    private final OAuth2AuthorizedClientService authorizedClients;

    public SessionController(OAuth2AuthorizedClientService authorizedClients) {
        this.authorizedClients = authorizedClients;
    }

    @GetMapping("/api/session")
    public ResponseEntity<Map<String, Object>> session(Authentication authentication,
                                                     CsrfToken csrfToken) {
        boolean authenticated = authentication instanceof OAuth2AuthenticationToken oauth
            && authorizedClients.loadAuthorizedClient(
                oauth.getAuthorizedClientRegistrationId(), oauth.getName()) != null;
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Map.of(
            "authenticated", authenticated,
            "csrfToken", csrfToken.getToken(),
            "csrfHeaderName", csrfToken.getHeaderName(),
            "csrfParameterName", csrfToken.getParameterName()));
    }
}
