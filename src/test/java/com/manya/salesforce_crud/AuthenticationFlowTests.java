package com.manya.salesforce_crud;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2RefreshToken;
import org.springframework.security.oauth2.core.user.DefaultOAuth2User;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.core.context.SecurityContextImpl;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AuthenticationFlowTests {
    private static final AtomicInteger upstreamStatus = new AtomicInteger(200);
    private static final AtomicInteger tokenStatus = new AtomicInteger(200);
    private static final AtomicInteger apiCalls = new AtomicInteger();
    private static final AtomicReference<String> lastQuery = new AtomicReference<>("");
    private static final AtomicReference<String> lastTokenBody = new AtomicReference<>("");
    private static final HttpServer salesforce = mockSalesforce();
    private static final JsonMapper json = JsonMapper.builder().build();
    private static final String RECORD_ID = "001000000000001AAA";
    @Autowired MockMvc mvc;
    @Autowired OAuth2AuthorizedClientService clients;
    @Autowired ClientRegistrationRepository registrations;

    static HttpServer mockSalesforce() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", exchange -> {
                String path = exchange.getRequestURI().getPath();
                int status;
                String body;
                if (path.equals("/token")) {
                    lastTokenBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                    status = tokenStatus.get();
                    body = status == 200
                        ? "{\"access_token\":\"test-access\",\"token_type\":\"Bearer\",\"expires_in\":3600,\"refresh_token\":\"test-refresh\"}"
                        : "{\"error\":\"invalid_grant\",\"error_description\":\"Test refresh revoked\"}";
                } else if (path.equals("/userinfo")) {
                    status = 200;
                    body = "{\"user_id\":\"test-user\",\"name\":\"Test User\"}";
                } else {
                    apiCalls.incrementAndGet();
                    lastQuery.set(URLDecoder.decode(exchange.getRequestURI().getRawQuery() == null
                        ? "" : exchange.getRequestURI().getRawQuery(), StandardCharsets.UTF_8));
                    status = upstreamStatus.get();
                    body = status >= 400 ? "[{\"errorCode\":\"TEST_ERROR\",\"message\":\"Test Salesforce error\"}]"
                        : path.endsWith("/query") ? "{\"records\":[{\"Id\":\"" + RECORD_ID + "\",\"Name\":\"Test record\"}],\"done\":true}"
                        : "{\"id\":\"" + RECORD_ID + "\",\"success\":true}";
                    if (status < 400 && exchange.getRequestMethod().equals("POST")) status = 201;
                    if (status < 400 && List.of("PATCH", "DELETE").contains(exchange.getRequestMethod())) status = 204;
                }
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(status, status == 204 ? -1 : bytes.length);
                if (status != 204) exchange.getResponseBody().write(bytes);
                exchange.close();
            });
            server.start();
            return server;
        } catch (Exception exception) { throw new IllegalStateException(exception); }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        String base = "http://127.0.0.1:" + salesforce.getAddress().getPort();
        registry.add("salesforce.instance-url", () -> base);
        registry.add("spring.security.oauth2.client.provider.salesforce.token-uri", () -> base + "/token");
        registry.add("spring.security.oauth2.client.provider.salesforce.user-info-uri", () -> base + "/userinfo");
    }

    @BeforeEach void reset() {
        upstreamStatus.set(200); tokenStatus.set(200); apiCalls.set(0);
        lastTokenBody.set(""); lastQuery.set("");
        clients.removeAuthorizedClient("salesforce", "test-user");
    }

    private MockHttpSession authenticatedSession(boolean expired) {
        var user = new DefaultOAuth2User(List.of(new SimpleGrantedAuthority("ROLE_USER")),
            Map.of("user_id", "test-user"), "user_id");
        var auth = new OAuth2AuthenticationToken(user, user.getAuthorities(), "salesforce");
        var access = new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, "test-access",
            Instant.now().minusSeconds(600), Instant.now().plusSeconds(expired ? -120 : 3600));
        clients.saveAuthorizedClient(new OAuth2AuthorizedClient(registrations.findByRegistrationId("salesforce"),
            auth.getName(), access, new OAuth2RefreshToken("test-refresh", Instant.now())), auth);
        var session = new MockHttpSession();
        session.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY,
            new SecurityContextImpl(auth));
        return session;
    }

    @Test void signedOutBootstrapHasCsrfButNoTokens() throws Exception {
        mvc.perform(get("/api/session")).andExpect(status().isOk())
            .andExpect(jsonPath("$.authenticated").value(false))
            .andExpect(jsonPath("$.csrfToken").isString())
            .andExpect(jsonPath("$.access_token").doesNotExist())
            .andExpect(header().string("Cache-Control", "no-store"));
    }

    @Test void unauthenticatedApiIsJson401WithoutRedirect() throws Exception {
        mvc.perform(get("/api/salesforce/records/Account").accept("application/json"))
            .andExpect(status().isUnauthorized()).andExpect(header().doesNotExist("Location"))
            .andExpect(jsonPath("$.code").value("AUTHENTICATION_REQUIRED"));
        assertEquals(0, apiCalls.get());
    }

    @Test void unauthenticatedWriteAlsoReturns401() throws Exception {
        mvc.perform(post("/api/salesforce/records/Account").contentType("application/json").content("{}"))
            .andExpect(status().isUnauthorized()).andExpect(header().doesNotExist("Location"));
    }

    @Test void csrfProtectsAuthenticatedMutations() throws Exception {
        mvc.perform(post("/api/salesforce/records/Account").session(authenticatedSession(false))
                .contentType("application/json").content("{}"))
            .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("CSRF_INVALID"));
        assertEquals(0, apiCalls.get());
    }

    @Test void loginCallbackPreservesProductionRedirectThenLogoutAndRelogin() throws Exception {
        var session = completeLogin();
        assertTrue(lastTokenBody.get().contains("redirect_uri=https%3A%2F%2Fsalesforce-crud-61no.onrender.com%2Flogin%2Foauth2%2Fcode%2Fsalesforce"));
        mvc.perform(get("/api/session").session(session)).andExpect(jsonPath("$.authenticated").value(true));
        mvc.perform(get("/api/salesforce/records/Account").session(session)).andExpect(status().isOk());
        mvc.perform(post("/logout").session(session).with(csrf())).andExpect(status().is3xxRedirection())
            .andExpect(redirectedUrl("/?logout")).andExpect(cookie().maxAge("JSESSIONID", 0));
        assertTrue(session.isInvalid());
        assertNull(clients.loadAuthorizedClient("salesforce", "test-user"));
        mvc.perform(get("/api/salesforce/records/Account")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/salesforce/records/Account").session(completeLogin())).andExpect(status().isOk());
    }

    private MockHttpSession completeLogin() throws Exception {
        MvcResult start = mvc.perform(get("/oauth2/authorization/salesforce"))
            .andExpect(status().is3xxRedirection()).andReturn();
        String location = start.getResponse().getRedirectedUrl();
        assertTrue(location.startsWith("https://login.salesforce.com/services/oauth2/authorize?"));
        var params = java.util.Arrays.stream(URI.create(location).getRawQuery().split("&"))
            .map(part -> part.split("=", 2)).collect(java.util.stream.Collectors.toMap(
                part -> part[0], part -> URLDecoder.decode(part[1], StandardCharsets.UTF_8)));
        assertEquals("https://salesforce-crud-61no.onrender.com/login/oauth2/code/salesforce", params.get("redirect_uri"));
        var session = (MockHttpSession) start.getRequest().getSession(false);
        mvc.perform(get("/login/oauth2/code/salesforce").session(session)
                .param("code", "test-code").param("state", params.get("state")))
            .andExpect(status().is3xxRedirection()).andExpect(redirectedUrl("/"));
        return session;
    }

    @Test void incorrectOAuthStateFailsCleanly() throws Exception {
        var result = mvc.perform(get("/oauth2/authorization/salesforce")).andReturn();
        mvc.perform(get("/login/oauth2/code/salesforce")
                .session((MockHttpSession) result.getRequest().getSession(false))
                .param("code", "test-code").param("state", "wrong-state"))
            .andExpect(redirectedUrl("/?loginError"));
        assertEquals("", lastTokenBody.get());
    }

    @Test void missingAuthorizedClientReturns401WithoutRedirect() throws Exception {
        var session = authenticatedSession(false);
        clients.removeAuthorizedClient("salesforce", "test-user");
        mvc.perform(get("/api/salesforce/records/Account").session(session))
            .andExpect(status().isUnauthorized()).andExpect(header().doesNotExist("Location"));
    }

    @Test void logoutRequiresValidCsrf() throws Exception {
        var session = authenticatedSession(false);
        mvc.perform(post("/logout").session(session)).andExpect(status().isForbidden());
        assertFalse(session.isInvalid());
    }

    @Test void realBootstrapCsrfWorksForCreateAndLogout() throws Exception {
        var session = authenticatedSession(false);
        var result = mvc.perform(get("/api/session").session(session)).andReturn();
        var data = json.readTree(result.getResponse().getContentAsString());
        String token = data.get("csrfToken").asText();
        String header = data.get("csrfHeaderName").asText();
        mvc.perform(post("/api/salesforce/records/Account").session(session).header(header, token)
                .contentType("application/json").content("{\"Name\":\"Demo\"}"))
            .andExpect(status().isCreated());
        mvc.perform(post("/logout").session(session).param(data.get("csrfParameterName").asText(), token))
            .andExpect(redirectedUrl("/?logout"));
    }

    @ParameterizedTest @ValueSource(strings = {"Account", "Contact", "Lead", "Opportunity", "Case"})
    void allFiveObjectsKeepCrudOperations(String object) throws Exception {
        var session = authenticatedSession(false);
        String url = "/api/salesforce/records/" + object;
        mvc.perform(get(url).session(session).param("limit", "20").param("offset", "20"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.records[0].Id").value(RECORD_ID));
        assertTrue(lastQuery.get().contains("FROM " + object + " ORDER BY Id LIMIT 20 OFFSET 20"));
        mvc.perform(post(url).session(session).with(csrf()).contentType("application/json").content("{}"))
            .andExpect(status().isCreated());
        mvc.perform(patch(url + "/" + RECORD_ID).session(session).with(csrf()).contentType("application/json").content("{}"))
            .andExpect(status().isNoContent());
        mvc.perform(delete(url + "/" + RECORD_ID).session(session).with(csrf()))
            .andExpect(status().isNoContent());
    }

    @Test void expiredAccessTokenRefreshesBeforeRecordsLoad() throws Exception {
        mvc.perform(get("/api/salesforce/records/Account").session(authenticatedSession(true)))
            .andExpect(status().isOk());
        assertTrue(lastTokenBody.get().contains("grant_type=refresh_token"));
    }

    @Test void revokedRefreshTokenReturns401InsteadOfHtmlOr500() throws Exception {
        var session = authenticatedSession(true);
        tokenStatus.set(400);
        mvc.perform(get("/api/salesforce/records/Account").session(session))
            .andExpect(status().isUnauthorized()).andExpect(header().doesNotExist("Location"))
            .andExpect(jsonPath("$.code").value("AUTHENTICATION_REQUIRED"));
        assertTrue(session.isInvalid());
    }

    @ParameterizedTest @ValueSource(strings = {"GET", "POST", "PATCH", "DELETE"})
    void upstream401HasConsistentSessionHandling(String method) throws Exception {
        var session = authenticatedSession(false);
        upstreamStatus.set(401);
        String url = "/api/salesforce/records/Account" + (List.of("PATCH", "DELETE").contains(method) ? "/" + RECORD_ID : "");
        mvc.perform(request(org.springframework.http.HttpMethod.valueOf(method), url).session(session)
                .with(csrf()).contentType("application/json").content("{}"))
            .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("AUTHENTICATION_REQUIRED"));
        assertTrue(session.isInvalid());
    }

    @Test void salesforceValidationMessageIsPreserved() throws Exception {
        var session = authenticatedSession(false);
        upstreamStatus.set(400);
        mvc.perform(post("/api/salesforce/records/Account").session(session).with(csrf())
                .contentType("application/json").content("{}"))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$[0].message").value("Test Salesforce error"));
        assertFalse(session.isInvalid());
    }

    @Test void unsupportedObjectAndMalformedIdAreRejectedBeforeUpstream() throws Exception {
        var session = authenticatedSession(false);
        mvc.perform(get("/api/salesforce/records/User").session(session)).andExpect(status().isBadRequest());
        mvc.perform(delete("/api/salesforce/records/Account/1234567890123456").session(session).with(csrf()))
            .andExpect(status().isBadRequest());
        assertEquals(0, apiCalls.get());
    }
}
