package uk.gov.companieshouse.strikeoffpartnerobjectionsapi.interceptor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static uk.gov.companieshouse.strikeoffpartnerobjectionsapi.utils.StrikeoffPartnerObjectionsUtils.ERIC_PARTNER_ORGANISATION_HEADER;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.util.stream.Stream;

@Tag("unit-test")
@ExtendWith(MockitoExtension.class)
class AuthenticationInterceptorTest {

    private static final String ERIC_IDENTITY_TYPE_HEADER = "ERIC-Identity-Type";
    private static final String ERIC_IDENTITY_HEADER = "ERIC-Identity";
    private static final String X_REQUEST_ID_HEADER = "X-Request-Id";
    private static final String ERIC_PERMISSIONS_HEADER = "ERIC-Authorised-Application-Permissions";
    private static final String REQUEST_ID = "test-request-id-123";
    private static final String VALID_IDENTITY_TYPE = "key";
    private static final String VALID_API_KEY = "test-api-key-123";
    private static final String VALID_PERMISSION = "strike-off-partner-objections";
    private static final String VALID_PARTNER_ORG = "HMRC";
    private static final String JSON_CONTENT_TYPE = "application/json";
    private static final String FORBIDDEN_STATUS = "FORBIDDEN";
    private static final String FORBIDDEN_ERROR = "Forbidden";
    private static final String UNAUTHORIZED_STATUS = "UNAUTHORIZED";
    private static final String UNAUTHORIZED_ERROR = "Unauthorized";
    private static final String INVALID_IDENTITY_TYPE_MESSAGE = "Missing or invalid ERIC-Identity-Type header";
    private static final String INVALID_API_KEY_MESSAGE = "Invalid API key";
    private static final String MISSING_PERMISSION_MESSAGE = "Missing required permission: " + VALID_PERMISSION;
    private static final String MISSING_PARTNER_ORG_MESSAGE = "Missing required header: " + ERIC_PARTNER_ORGANISATION_HEADER;
    private static final TypeReference<Map<String, Object>> JSON_OBJECT_TYPE = new TypeReference<>() {
    };

    @Mock
    private HttpServletRequest request;

    @Mock
    private HttpServletResponse response;

    private AuthenticationInterceptor authenticationInterceptor;
    private Object handler;
    private StringWriter responseBody;

    @BeforeEach
    void setUp() {
        authenticationInterceptor = new AuthenticationInterceptor();
        handler = new Object();
    }

    @Test
    void preHandle_whenAllHeadersAreValid_allowsRequest() {
        setupValidHeaders();

        boolean result = authenticationInterceptor.preHandle(request, response, handler);

        assertTrue(result);
    }

    @ParameterizedTest
    @MethodSource("invalidIdentityTypes")
    void preHandle_whenIdentityTypeIsInvalid_returns403(String identityType) throws IOException {
        when(request.getHeader(X_REQUEST_ID_HEADER)).thenReturn(REQUEST_ID);
        when(request.getHeader(ERIC_IDENTITY_TYPE_HEADER)).thenReturn(identityType);
        when(request.getHeader(ERIC_IDENTITY_HEADER)).thenReturn(VALID_API_KEY);
        stubResponseWriter();

        boolean result = authenticationInterceptor.preHandle(request, response, handler);

        assertFalse(result);
        assertErrorResponse(HttpServletResponse.SC_FORBIDDEN,
                expectedBody(FORBIDDEN_STATUS, FORBIDDEN_ERROR, INVALID_IDENTITY_TYPE_MESSAGE, REQUEST_ID));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = "   ")
    void preHandle_whenApiKeyIsMissingOrBlank_returns401(String apiKey) throws IOException {
        when(request.getHeader(X_REQUEST_ID_HEADER)).thenReturn(REQUEST_ID);
        when(request.getHeader(ERIC_IDENTITY_TYPE_HEADER)).thenReturn(VALID_IDENTITY_TYPE);
        when(request.getHeader(ERIC_IDENTITY_HEADER)).thenReturn(apiKey);
        stubResponseWriter();

        boolean result = authenticationInterceptor.preHandle(request, response, handler);

        assertFalse(result);
        assertErrorResponse(HttpServletResponse.SC_UNAUTHORIZED,
                expectedBody(UNAUTHORIZED_STATUS, UNAUTHORIZED_ERROR, INVALID_API_KEY_MESSAGE, REQUEST_ID));
    }

    @ParameterizedTest
    @MethodSource("invalidPermissions")
    void preHandle_whenPermissionsIsInvalid_returns403(String permissions) throws IOException {
        when(request.getHeader(X_REQUEST_ID_HEADER)).thenReturn(REQUEST_ID);
        when(request.getHeader(ERIC_IDENTITY_TYPE_HEADER)).thenReturn(VALID_IDENTITY_TYPE);
        when(request.getHeader(ERIC_IDENTITY_HEADER)).thenReturn(VALID_API_KEY);
        when(request.getHeader(ERIC_PERMISSIONS_HEADER)).thenReturn(permissions);
        stubResponseWriter();

        boolean result = authenticationInterceptor.preHandle(request, response, handler);

        assertFalse(result);
        assertErrorResponse(HttpServletResponse.SC_FORBIDDEN,
                expectedBody(FORBIDDEN_STATUS, FORBIDDEN_ERROR, MISSING_PERMISSION_MESSAGE, REQUEST_ID));
    }

    @ParameterizedTest
    @MethodSource("validPermissions")
    void preHandle_whenPermissionsIsValid_allowsRequest(String permissions) {
        when(request.getHeader(X_REQUEST_ID_HEADER)).thenReturn(REQUEST_ID);
        when(request.getHeader(ERIC_IDENTITY_TYPE_HEADER)).thenReturn(VALID_IDENTITY_TYPE);
        when(request.getHeader(ERIC_IDENTITY_HEADER)).thenReturn(VALID_API_KEY);
        when(request.getHeader(ERIC_PERMISSIONS_HEADER)).thenReturn(permissions);
        when(request.getHeader(ERIC_PARTNER_ORGANISATION_HEADER)).thenReturn(VALID_PARTNER_ORG);

        boolean result = authenticationInterceptor.preHandle(request, response, handler);

        assertTrue(result);
    }

    @ParameterizedTest
    @MethodSource("missingPartnerOrganisation")
    void preHandle_whenPartnerOrganisationIsInvalid_returns403(String partnerOrg) throws IOException {
        when(request.getHeader(X_REQUEST_ID_HEADER)).thenReturn(REQUEST_ID);
        when(request.getHeader(ERIC_IDENTITY_TYPE_HEADER)).thenReturn(VALID_IDENTITY_TYPE);
        when(request.getHeader(ERIC_IDENTITY_HEADER)).thenReturn(VALID_API_KEY);
        when(request.getHeader(ERIC_PERMISSIONS_HEADER)).thenReturn(VALID_PERMISSION);
        when(request.getHeader(ERIC_PARTNER_ORGANISATION_HEADER)).thenReturn(partnerOrg);
        stubResponseWriter();

        boolean result = authenticationInterceptor.preHandle(request, response, handler);

        assertFalse(result);
        assertErrorResponse(HttpServletResponse.SC_FORBIDDEN,
                expectedBody(FORBIDDEN_STATUS, FORBIDDEN_ERROR, MISSING_PARTNER_ORG_MESSAGE, REQUEST_ID));
    }

    @Test
    void preHandle_whenRequestIdIsMissing_writesNullRequestId() throws IOException {
        when(request.getHeader(X_REQUEST_ID_HEADER)).thenReturn(null);
        when(request.getHeader(ERIC_IDENTITY_TYPE_HEADER)).thenReturn(VALID_IDENTITY_TYPE);
        when(request.getHeader(ERIC_IDENTITY_HEADER)).thenReturn(null);
        stubResponseWriter();

        boolean result = authenticationInterceptor.preHandle(request, response, handler);

        assertFalse(result);
        assertErrorResponse(HttpServletResponse.SC_UNAUTHORIZED,
                expectedBody(UNAUTHORIZED_STATUS, UNAUTHORIZED_ERROR, INVALID_API_KEY_MESSAGE, null));
    }

    @ParameterizedTest
    @ValueSource(strings = {"HMRC", "companies-house", "any-valid-partner"})
    void preHandle_whenPartnerOrganisationIsValid_allowsRequest(String partnerOrg) {
        when(request.getHeader(X_REQUEST_ID_HEADER)).thenReturn(REQUEST_ID);
        when(request.getHeader(ERIC_IDENTITY_TYPE_HEADER)).thenReturn(VALID_IDENTITY_TYPE);
        when(request.getHeader(ERIC_IDENTITY_HEADER)).thenReturn(VALID_API_KEY);
        when(request.getHeader(ERIC_PERMISSIONS_HEADER)).thenReturn(VALID_PERMISSION);
        when(request.getHeader(ERIC_PARTNER_ORGANISATION_HEADER)).thenReturn(partnerOrg);

        boolean result = authenticationInterceptor.preHandle(request, response, handler);

        assertTrue(result);
    }

    @Test
    void preHandle_whenIdentityTypeIsInvalidAndWriterThrowsIOException_returnsFalse() throws IOException {
        when(request.getHeader(X_REQUEST_ID_HEADER)).thenReturn(REQUEST_ID);
        when(request.getHeader(ERIC_IDENTITY_TYPE_HEADER)).thenReturn("invalid-type");
        doThrow(new IOException("stream closed")).when(response).getWriter();

        boolean result = authenticationInterceptor.preHandle(request, response, handler);

        assertFalse(result);
    }

    @Test
    void preHandle_whenApiKeyMissingAndWriterThrowsIOException_returnsFalse() throws IOException {
        when(request.getHeader(X_REQUEST_ID_HEADER)).thenReturn(REQUEST_ID);
        when(request.getHeader(ERIC_IDENTITY_TYPE_HEADER)).thenReturn(VALID_IDENTITY_TYPE);
        when(request.getHeader(ERIC_IDENTITY_HEADER)).thenReturn(null);
        doThrow(new IOException("stream closed")).when(response).getWriter();

        boolean result = authenticationInterceptor.preHandle(request, response, handler);

        assertFalse(result);
    }

    private void setupValidHeaders() {
        when(request.getHeader(X_REQUEST_ID_HEADER)).thenReturn(REQUEST_ID);
        when(request.getHeader(ERIC_IDENTITY_TYPE_HEADER)).thenReturn(VALID_IDENTITY_TYPE);
        when(request.getHeader(ERIC_IDENTITY_HEADER)).thenReturn(VALID_API_KEY);
        when(request.getHeader(ERIC_PERMISSIONS_HEADER)).thenReturn(VALID_PERMISSION);
        when(request.getHeader(ERIC_PARTNER_ORGANISATION_HEADER)).thenReturn(VALID_PARTNER_ORG);
    }

    private void stubResponseWriter() throws IOException {
        responseBody = new StringWriter();
        when(response.getWriter()).thenReturn(new PrintWriter(responseBody));
    }

    private void assertErrorResponse(int expectedStatusCode, Map<String, Object> expectedBody) {
        verify(response).setStatus(expectedStatusCode);
        verify(response).setContentType(JSON_CONTENT_TYPE);
        assertEquals(expectedBody, JsonMapper.shared().readValue(responseBody.toString(), JSON_OBJECT_TYPE));
    }

    private static Map<String, Object> expectedBody(String status, String error, String message, String requestId) {
        // HashMap allows the null requestId, so a missing key fails the comparison.
        Map<String, Object> body = new HashMap<>();
        body.put("status", status);
        body.put("error", error);
        body.put("message", message);
        body.put("requestId", requestId);
        return body;
    }

    static Stream<String> invalidIdentityTypes() {
        return Stream.of(null, "", "   ", "invalid", "oauth2", "stream-key");
    }

    static Stream<String> invalidPermissions() {
        return Stream.of(null, "", "   ", "other-permission", "strike-off-partner-objections-extra");
    }

    static Stream<String> validPermissions() {
        return Stream.of("strike-off-partner-objections", "other-permission strike-off-partner-objections", "strike-off-partner-objections other-permission", "first second strike-off-partner-objections third");
    }

    static Stream<String> missingPartnerOrganisation() {
        return Stream.of(null, "", "   ", "");
    }
}
