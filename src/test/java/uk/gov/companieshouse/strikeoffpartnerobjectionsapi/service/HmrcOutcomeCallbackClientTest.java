package uk.gov.companieshouse.strikeoffpartnerobjectionsapi.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.ExpectedCount.twice;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withUnauthorizedRequest;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpRequest;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.ResponseCreator;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import uk.gov.companieshouse.api.objections.model.CallbackResourceKind;
import uk.gov.companieshouse.strikeoffpartnerobjectionsapi.exception.HmrcAuthenticationTokenProviderException;
import uk.gov.companieshouse.strikeoffpartnerobjectionsapi.model.HmrcCallbackPayload;

@Tag("unit-test")
@ExtendWith(MockitoExtension.class)
class HmrcOutcomeCallbackClientTest {

    private static final String CALLBACK_ENDPOINT_URL = "https://hmrc-callback.test/notify";
    private static final String OBJECTION_ID = "objection-123";
    private static final String COMPANY_NUMBER = "12345678";
    private static final String OBJECTION_URI = "/company/12345678/objections/objection-123";
    private static final String ACCESS_TOKEN = "test-access-token";
    private static final String REPLACEMENT_ACCESS_TOKEN = "replacement-access-token";
    private static final String CORRELATION_ID_HEADER = "X-Correlation-ID";
    private static final String BEARER_PREFIX = "Bearer ";
    private static final String CALLBACK_FAILED_MESSAGE = "HMRC callback failed";

    @Mock
    private HmrcAccessTokenProvider accessTokenProvider;

    private MockRestServiceServer server;
    private HmrcOutcomeCallbackClient callbackClient;
    private HmrcCallbackPayload payload;
    private List<ClientHttpRequest> sentRequests;

    @BeforeEach
    void setUp() {
        RestClient.Builder restClientBuilder = RestClient.builder();
        server = MockRestServiceServer.bindTo(restClientBuilder).build();
        callbackClient = new HmrcOutcomeCallbackClient(restClientBuilder.build(), accessTokenProvider);
        payload = new HmrcCallbackPayload(
                CallbackResourceKind.STRIKE_OFF_PARTNER_OBJECTION_OBJECTION,
                OBJECTION_ID,
                COMPANY_NUMBER,
                OBJECTION_URI);
        sentRequests = new ArrayList<>();
        lenient().when(accessTokenProvider.getAccessToken()).thenReturn(ACCESS_TOKEN);
    }

    @Test
    void sendCallbackSendsAuthenticatedJsonPayload() {
        server.expect(once(), requestTo(CALLBACK_ENDPOINT_URL))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().contentType(MediaType.APPLICATION_JSON))
                .andExpect(header(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE))
                .andExpect(header(HttpHeaders.AUTHORIZATION, BEARER_PREFIX + ACCESS_TOKEN))
                .andExpect(jsonPath("$.resource_id").value(OBJECTION_ID))
                .andExpect(jsonPath("$.company_number").value(COMPANY_NUMBER))
                .andExpect(jsonPath("$.resource_uri").value(OBJECTION_URI))
                .andExpect(jsonPath("$.resource_kind").exists())
                .andExpect(sentRequests::add)
                .andRespond(withSuccess());

        String correlationId = callbackClient.sendCallback(CALLBACK_ENDPOINT_URL, payload);

        server.verify();
        assertThat(UUID.fromString(correlationId)).hasToString(correlationId);
        HttpHeaders headers = sentRequests.getFirst().getHeaders();
        assertThat(headers.getFirst(CORRELATION_ID_HEADER)).isEqualTo(correlationId);
        assertThat(headers.getFirst(HttpHeaders.DATE)).isNotBlank();
    }

    @Test
    void sendCallbackGeneratesUniqueCorrelationIds() {
        server.expect(twice(), requestTo(CALLBACK_ENDPOINT_URL)).andRespond(withSuccess());

        String firstCorrelationId = callbackClient.sendCallback(CALLBACK_ENDPOINT_URL, payload);
        String secondCorrelationId = callbackClient.sendCallback(CALLBACK_ENDPOINT_URL, payload);

        assertThat(firstCorrelationId).isNotEqualTo(secondCorrelationId);
        server.verify();
    }

    @Test
    void sendCallbackPropagatesTransportFailure() {
        expectCallback(withException(new IOException("Connection timeout")));

        assertThatThrownBy(() -> callbackClient.sendCallback(CALLBACK_ENDPOINT_URL, payload))
                .isInstanceOf(ResourceAccessException.class);
    }

    @ParameterizedTest
    @ValueSource(ints = {400, 403, 404, 405, 500, 502, 503})
    void sendCallbackPropagatesErrorStatusCodes(int statusCode) {
        expectCallback(withStatus(HttpStatus.valueOf(statusCode)));

        assertThatThrownBy(() -> callbackClient.sendCallback(CALLBACK_ENDPOINT_URL, payload))
                .isInstanceOfSatisfying(RestClientResponseException.class,
                        exception -> assertThat(exception.getStatusCode().value()).isEqualTo(statusCode));
    }

    @ParameterizedTest
    @ValueSource(ints = {301, 302, 303})
    void sendCallbackRejectsNonSuccessfulNonErrorStatusCodes(int statusCode) {
        expectCallback(withStatus(HttpStatus.valueOf(statusCode)));

        assertThatThrownBy(() -> callbackClient.sendCallback(CALLBACK_ENDPOINT_URL, payload))
                .isExactlyInstanceOf(RestClientException.class)
                .hasMessageStartingWith(CALLBACK_FAILED_MESSAGE);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   "})
    void sendCallbackRejectsMissingEndpointUrl(String invalidUrl) {
        assertThatThrownBy(() -> callbackClient.sendCallback(invalidUrl, payload))
                .isInstanceOf(IllegalArgumentException.class);

        server.verify();
    }

    @Test
    void sendCallbackReplacesRejectedTokenAndContinuesCallback() {
        when(accessTokenProvider.getAccessToken()).thenReturn(ACCESS_TOKEN, REPLACEMENT_ACCESS_TOKEN);
        expectCallback(withUnauthorizedRequest());
        expectCallback(withSuccess());

        String correlationId = callbackClient.sendCallback(CALLBACK_ENDPOINT_URL, payload);

        server.verify();
        verify(accessTokenProvider).invalidate(ACCESS_TOKEN);
        verify(accessTokenProvider, times(2)).getAccessToken();
        assertThat(sentRequests)
                .extracting(request -> request.getHeaders().getFirst(CORRELATION_ID_HEADER))
                .containsOnly(correlationId);
        assertThat(sentRequests)
                .extracting(request -> request.getHeaders().getFirst(HttpHeaders.AUTHORIZATION))
                .containsExactly(BEARER_PREFIX + ACCESS_TOKEN, BEARER_PREFIX + REPLACEMENT_ACCESS_TOKEN);
    }

    @Test
    void sendCallbackPropagatesSecondUnauthorizedResponse() {
        when(accessTokenProvider.getAccessToken()).thenReturn(ACCESS_TOKEN, REPLACEMENT_ACCESS_TOKEN);
        expectCallback(withUnauthorizedRequest());
        expectCallback(withUnauthorizedRequest());

        assertThatThrownBy(() -> callbackClient.sendCallback(CALLBACK_ENDPOINT_URL, payload))
                .isInstanceOf(HttpClientErrorException.Unauthorized.class);

        server.verify();
        verify(accessTokenProvider).invalidate(ACCESS_TOKEN);
    }

    @Test
    void sendCallbackPropagatesTokenAcquisitionFailureToExistingRetryMechanism() {
        HmrcAuthenticationTokenProviderException authenticationException =
                new HmrcAuthenticationTokenProviderException("Failed to obtain HMRC OAuth access token");
        when(accessTokenProvider.getAccessToken()).thenThrow(authenticationException);

        assertThatThrownBy(() -> callbackClient.sendCallback(CALLBACK_ENDPOINT_URL, payload))
                .isSameAs(authenticationException);

        server.verify();
    }

    private void expectCallback(ResponseCreator responseCreator) {
        server.expect(once(), requestTo(CALLBACK_ENDPOINT_URL))
                .andExpect(method(HttpMethod.POST))
                .andExpect(sentRequests::add)
                .andRespond(responseCreator);
    }
}
