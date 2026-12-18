package uk.gov.companieshouse.strikeoffpartnerobjectionsapi.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.headerDoesNotExist;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.ResponseCreator;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import uk.gov.companieshouse.strikeoffpartnerobjectionsapi.config.HmrcOAuthProperties;
import uk.gov.companieshouse.strikeoffpartnerobjectionsapi.exception.HmrcAuthenticationTokenProviderException;
import uk.gov.companieshouse.strikeoffpartnerobjectionsapi.model.HmrcOAuthTokenResponse;

@Tag("unit-test")
class HmrcAccessTokenProviderTest {

    private static final String TOKEN_URL = "https://hmrc.test/oauth/token";
    private static final String CLIENT_ID = "client-id-SHOULD-NOT-APPEAR";
    private static final String CLIENT_SECRET = "client-secret-SHOULD-NOT-APPEAR";
    private static final String ACCESS_TOKEN = "access-token-SHOULD-NOT-APPEAR";
    private static final String REPLACEMENT_TOKEN = "replacement-access-token";
    private static final String CLIENT_CREDENTIALS_GRANT = "client_credentials";
    private static final String BEARER_TOKEN_TYPE = "bearer";
    private static final long TOKEN_LIFETIME_SECONDS = 3600;
    private static final long EXPIRY_SKEW_SECONDS = 60;
    private static final long SECONDS_BEFORE_REFRESH = TOKEN_LIFETIME_SECONDS - EXPIRY_SKEW_SECONDS - 1;
    private static final long SECONDS_UNTIL_REFRESH = TOKEN_LIFETIME_SECONDS - EXPIRY_SKEW_SECONDS;
    private static final Instant INITIAL_TIME = Instant.parse("2026-10-21T10:00:00Z");
    private static final String TOKEN_REQUEST_FAILED = "Failed to obtain HMRC OAuth access token";
    private static final String INVALID_TOKEN_RESPONSE = "HMRC OAuth token endpoint returned an invalid response";
    private static final String INVALID_CONFIGURATION = "HMRC OAuth configuration is incomplete";

    private MockRestServiceServer server;
    private MutableClock clock;
    private HmrcOAuthProperties properties;
    private HmrcAccessTokenProvider tokenProvider;

    @BeforeEach
    void setUp() {
        RestClient.Builder restClientBuilder = RestClient.builder();
        server = MockRestServiceServer.bindTo(restClientBuilder).build();
        clock = new MutableClock(INITIAL_TIME);
        properties = new HmrcOAuthProperties(
                TOKEN_URL, CLIENT_ID, CLIENT_SECRET, CLIENT_CREDENTIALS_GRANT, EXPIRY_SKEW_SECONDS);
        tokenProvider = new HmrcAccessTokenProvider(restClientBuilder.build(), properties, clock);
    }

    @Test
    void getAccessTokenSendsConfirmedClientCredentialsForm() {
        MultiValueMap<String, String> expectedForm = new LinkedMultiValueMap<>();
        expectedForm.add("grant_type", CLIENT_CREDENTIALS_GRANT);
        expectedForm.add("client_id", CLIENT_ID);
        expectedForm.add("client_secret", CLIENT_SECRET);
        server.expect(once(), requestTo(TOKEN_URL))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_FORM_URLENCODED))
                .andExpect(headerDoesNotExist(HttpHeaders.AUTHORIZATION))
                .andExpect(content().formData(expectedForm))
                .andRespond(tokenResponse(ACCESS_TOKEN));

        String result = tokenProvider.getAccessToken();

        assertThat(result).isEqualTo(ACCESS_TOKEN);
        server.verify();
    }

    @Test
    void getAccessTokenReusesTokenUntilRefreshTime() {
        expectTokenRequest(tokenResponse(ACCESS_TOKEN));

        assertThat(tokenProvider.getAccessToken()).isEqualTo(ACCESS_TOKEN);
        clock.advanceSeconds(SECONDS_BEFORE_REFRESH);
        assertThat(tokenProvider.getAccessToken()).isEqualTo(ACCESS_TOKEN);

        server.verify();
    }

    @Test
    void getAccessTokenReplacesTokenAtConfiguredRefreshTime() {
        expectTokenRequest(tokenResponse(ACCESS_TOKEN));
        expectTokenRequest(tokenResponse(REPLACEMENT_TOKEN));

        assertThat(tokenProvider.getAccessToken()).isEqualTo(ACCESS_TOKEN);
        clock.advanceSeconds(SECONDS_UNTIL_REFRESH);

        assertThat(tokenProvider.getAccessToken()).isEqualTo(REPLACEMENT_TOKEN);
        server.verify();
    }

    @Test
    void invalidateRejectedTokenObtainsReplacementWithoutInvalidatingNewerToken() {
        expectTokenRequest(tokenResponse(ACCESS_TOKEN));
        expectTokenRequest(tokenResponse(REPLACEMENT_TOKEN));

        assertThat(tokenProvider.getAccessToken()).isEqualTo(ACCESS_TOKEN);
        tokenProvider.invalidate(ACCESS_TOKEN);
        assertThat(tokenProvider.getAccessToken()).isEqualTo(REPLACEMENT_TOKEN);
        tokenProvider.invalidate(ACCESS_TOKEN);

        assertThat(tokenProvider.getAccessToken()).isEqualTo(REPLACEMENT_TOKEN);
        server.verify();
    }

    @Test
    void getAccessTokenSanitizesEndpointFailure() {
        String sensitiveResponse = CLIENT_SECRET + " " + ACCESS_TOKEN;
        expectTokenRequest(withStatus(HttpStatus.UNAUTHORIZED).body(sensitiveResponse));

        assertThatThrownBy(tokenProvider::getAccessToken)
                .isInstanceOf(HmrcAuthenticationTokenProviderException.class)
                .hasMessage(TOKEN_REQUEST_FAILED + ": statusCode=401")
                .hasMessageNotContaining(CLIENT_ID)
                .hasMessageNotContaining(CLIENT_SECRET)
                .hasMessageNotContaining(ACCESS_TOKEN)
                .hasCauseInstanceOf(HttpClientErrorException.Unauthorized.class);
    }

    @Test
    void getAccessTokenSanitizesTransportFailure() {
        expectTokenRequest(withException(new IOException(CLIENT_SECRET)));

        assertThatThrownBy(tokenProvider::getAccessToken)
                .isInstanceOf(HmrcAuthenticationTokenProviderException.class)
                .hasMessage(TOKEN_REQUEST_FAILED)
                .hasMessageNotContaining(CLIENT_SECRET)
                .hasCauseInstanceOf(ResourceAccessException.class);
    }

    @Test
    void getAccessTokenRejectsMissingResponseBody() {
        expectTokenRequest(withSuccess());

        assertThatThrownBy(tokenProvider::getAccessToken)
                .isInstanceOf(HmrcAuthenticationTokenProviderException.class)
                .hasMessage(INVALID_TOKEN_RESPONSE);
    }

    @ParameterizedTest
    @CsvSource({
            "' ', bearer, 3600",
            "access-token, mac, 3600",
            "access-token, bearer, 0"
    })
    void getAccessTokenRejectsInvalidTokenResponse(String token, String tokenType, long expiresIn) {
        expectTokenRequest(tokenResponse(token, tokenType, expiresIn));

        assertThatThrownBy(tokenProvider::getAccessToken)
                .isInstanceOf(HmrcAuthenticationTokenProviderException.class)
                .hasMessage(INVALID_TOKEN_RESPONSE);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   "})
    void getAccessTokenRejectsIncompleteConfiguration(String clientSecret) {
        HmrcOAuthProperties incompleteProperties = new HmrcOAuthProperties(
                TOKEN_URL, CLIENT_ID, clientSecret, CLIENT_CREDENTIALS_GRANT, EXPIRY_SKEW_SECONDS);
        HmrcAccessTokenProvider misconfiguredProvider =
                new HmrcAccessTokenProvider(RestClient.create(), incompleteProperties, clock);

        assertThatThrownBy(misconfiguredProvider::getAccessToken)
                .isInstanceOf(HmrcAuthenticationTokenProviderException.class)
                .hasMessage(INVALID_CONFIGURATION);
    }

    @Test
    void sensitiveConfigurationAndResponseModelsDoNotExposeValuesThroughToString() {
        HmrcOAuthTokenResponse response =
                new HmrcOAuthTokenResponse(ACCESS_TOKEN, BEARER_TOKEN_TYPE, TOKEN_LIFETIME_SECONDS);

        assertThat(properties.toString()).doesNotContain(CLIENT_ID, CLIENT_SECRET);
        assertThat(response.toString()).doesNotContain(ACCESS_TOKEN);
    }

    private void expectTokenRequest(ResponseCreator responseCreator) {
        server.expect(once(), requestTo(TOKEN_URL))
                .andExpect(method(HttpMethod.POST))
                .andRespond(responseCreator);
    }

    private static ResponseCreator tokenResponse(String token) {
        return tokenResponse(token, BEARER_TOKEN_TYPE, TOKEN_LIFETIME_SECONDS);
    }

    private static ResponseCreator tokenResponse(String token, String tokenType, long expiresIn) {
        String json = """
                {"access_token":"%s","token_type":"%s","expires_in":%d}
                """.formatted(token, tokenType, expiresIn);
        return withSuccess(json, MediaType.APPLICATION_JSON);
    }

    private static final class MutableClock extends Clock {

        private Instant currentTime;

        private MutableClock(Instant currentTime) {
            this.currentTime = currentTime;
        }

        private void advanceSeconds(long seconds) {
            currentTime = currentTime.plusSeconds(seconds);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return currentTime;
        }
    }
}
