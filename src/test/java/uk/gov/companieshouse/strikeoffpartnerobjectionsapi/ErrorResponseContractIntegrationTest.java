package uk.gov.companieshouse.strikeoffpartnerobjectionsapi;

import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static uk.gov.companieshouse.strikeoffpartnerobjectionsapi.utils.StrikeoffPartnerObjectionsUtils.ERIC_PARTNER_ORGANISATION_HEADER;
import static uk.gov.companieshouse.strikeoffpartnerobjectionsapi.utils.StrikeoffPartnerObjectionsUtils.PARTNER_ORGANISATION;
import static uk.gov.companieshouse.strikeoffpartnerobjectionsapi.utils.StrikeoffPartnerObjectionsUtils.REQUIRED_ERIC_PERMISSION;

import java.util.stream.Stream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import uk.gov.companieshouse.api.InternalApiClient;
import uk.gov.companieshouse.strikeoffpartnerobjectionsapi.config.MongoDbIntegration;

/**
 * Verifies the error response bodies produced by the fully wired application, using the real
 * authentication interceptor, Jackson 3 message conversion and global exception handler.
 */
@Tag("integration-test")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
class ErrorResponseContractIntegrationTest extends MongoDbIntegration {

    private static final String CREATE_OBJECTION_URL = "/company/12345678/strike-off-partner-objections";
    private static final String X_REQUEST_ID_HEADER = "X-Request-Id";
    private static final String ERIC_IDENTITY_TYPE_HEADER = "ERIC-Identity-Type";
    private static final String ERIC_IDENTITY_HEADER = "ERIC-Identity";
    private static final String ERIC_PERMISSIONS_HEADER = "ERIC-Authorised-Application-Permissions";
    private static final String REQUEST_ID = "integration-request-id";
    private static final String API_KEY_IDENTITY_TYPE = "key";
    private static final String API_KEY = "integration-api-key";
    private static final String FORBIDDEN_BODY_TEMPLATE = """
            {"status":"FORBIDDEN","error":"Forbidden","message":"%s","requestId":"%s"}""";
    private static final String UNAUTHORIZED_BODY = """
            {"status":"UNAUTHORIZED","error":"Unauthorized","message":"Invalid API key","requestId":"%s"}"""
            .formatted(REQUEST_ID);
    private static final String UNAUTHORIZED_BODY_WITHOUT_REQUEST_ID = """
            {"status":"UNAUTHORIZED","error":"Unauthorized","message":"Invalid API key","requestId":null}""";
    private static final String VALID_REQUEST_BODY = """
            {
              "submission_company_name": "ACME LTD",
              "partner_case_reference": "CASE-123",
              "partner_objection_workstream": "individuals-and-small-business-compliance",
              "partner_contact_email": "case.owner@hmrc.gov.uk",
              "partner_objection_reason": "compliance-matters-outstanding"
            }""";
    private static final String REQUEST_BODY_TEMPLATE = """
            {
              "submission_company_name": "ACME LTD",
              "partner_case_reference": %s,
              "partner_objection_workstream": "individuals-and-small-business-compliance",
              "partner_contact_email": "case.owner@hmrc.gov.uk",
              "partner_objection_reason": %s
            }""";

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private InternalApiClient internalApiClient;

    @ParameterizedTest
    @MethodSource("authenticationFailures")
    void createObjection_whenAuthenticationFails_returnsUnchangedErrorBody(
            HttpHeaders headers, HttpStatus expectedStatus, String expectedBody) throws Exception {
        mockMvc.perform(createObjection(VALID_REQUEST_BODY).headers(headers))
                .andExpect(status().is(expectedStatus.value()))
                .andExpect(content().json(expectedBody, JsonCompareMode.STRICT));

        verifyNoInteractions(internalApiClient);
    }

    @Test
    void createObjection_whenRequestIdIsMissing_returnsNullRequestId() throws Exception {
        mockMvc.perform(post(CREATE_OBJECTION_URL)
                        .contentType(APPLICATION_JSON)
                        .header(ERIC_IDENTITY_TYPE_HEADER, API_KEY_IDENTITY_TYPE)
                        .content(VALID_REQUEST_BODY))
                .andExpect(status().isUnauthorized())
                .andExpect(content().json(UNAUTHORIZED_BODY_WITHOUT_REQUEST_ID, JsonCompareMode.STRICT));

        verifyNoInteractions(internalApiClient);
    }

    @ParameterizedTest
    @MethodSource("unreadableRequestBodies")
    void createObjection_whenBodyCannotBeRead_returnsFieldSpecificErrorCode(
            String requestBody, String expectedErrorCode, String expectedMessage) throws Exception {
        mockMvc.perform(createObjection(requestBody).headers(authenticatedHeaders()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error_code").value(expectedErrorCode))
                .andExpect(jsonPath("$.message").value(expectedMessage));

        verifyNoInteractions(internalApiClient);
    }

    private static MockHttpServletRequestBuilder createObjection(String requestBody) {
        return post(CREATE_OBJECTION_URL)
                .contentType(APPLICATION_JSON)
                .header(X_REQUEST_ID_HEADER, REQUEST_ID)
                .content(requestBody);
    }

    private static HttpHeaders authenticatedHeaders() {
        HttpHeaders headers = withPermission();
        headers.add(ERIC_PARTNER_ORGANISATION_HEADER, PARTNER_ORGANISATION);
        return headers;
    }

    private static HttpHeaders withPermission() {
        HttpHeaders headers = withApiKey();
        headers.add(ERIC_PERMISSIONS_HEADER, REQUIRED_ERIC_PERMISSION);
        return headers;
    }

    private static HttpHeaders withApiKey() {
        return withIdentity(API_KEY);
    }

    private static HttpHeaders withIdentity(String identity) {
        HttpHeaders headers = withIdentityType(API_KEY_IDENTITY_TYPE);
        headers.add(ERIC_IDENTITY_HEADER, identity);
        return headers;
    }

    private static HttpHeaders withIdentityType(String identityType) {
        HttpHeaders headers = new HttpHeaders();
        headers.add(ERIC_IDENTITY_TYPE_HEADER, identityType);
        return headers;
    }

    private static String forbiddenBody(String message) {
        return FORBIDDEN_BODY_TEMPLATE.formatted(message, REQUEST_ID);
    }

    private static Stream<Arguments> authenticationFailures() {
        return Stream.of(
                Arguments.of(new HttpHeaders(), HttpStatus.FORBIDDEN,
                        forbiddenBody("Missing or invalid ERIC-Identity-Type header")),
                Arguments.of(withIdentityType("oauth"), HttpStatus.FORBIDDEN,
                        forbiddenBody("Missing or invalid ERIC-Identity-Type header")),
                Arguments.of(withIdentityType(API_KEY_IDENTITY_TYPE), HttpStatus.UNAUTHORIZED, UNAUTHORIZED_BODY),
                Arguments.of(withIdentity(""), HttpStatus.UNAUTHORIZED, UNAUTHORIZED_BODY),
                Arguments.of(withApiKey(), HttpStatus.FORBIDDEN,
                        forbiddenBody("Missing required permission: " + REQUIRED_ERIC_PERMISSION)),
                Arguments.of(withPermission(), HttpStatus.FORBIDDEN,
                        forbiddenBody("Missing required header: " + ERIC_PARTNER_ORGANISATION_HEADER))
        );
    }

    private static Stream<Arguments> unreadableRequestBodies() {
        return Stream.of(
                Arguments.of(REQUEST_BODY_TEMPLATE.formatted("\"CASE-123\"", "\"not-a-real-reason\""),
                        "INVALID_REASON", "partner_objection_reason is not recognised."),
                Arguments.of(REQUEST_BODY_TEMPLATE.formatted("\"CASE-123\"", "{\"nested\": true}"),
                        "INVALID_REASON", "partner_objection_reason is not recognised."),
                Arguments.of(REQUEST_BODY_TEMPLATE.formatted("{\"nested\": true}", "\"compliance-matters-outstanding\""),
                        "MISSING_REQUIRED_PARAMETER", "The request is missing fields that are required.")
        );
    }
}
