package uk.gov.companieshouse.strikeoffpartnerobjectionsapi.errorhandler;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.google.api.client.http.HttpHeaders;
import com.google.api.client.http.HttpResponseException;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.mock.http.MockHttpInputMessage;
import org.springframework.validation.BindingResult;
import org.springframework.validation.FieldError;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.core.JsonParser;
import tools.jackson.databind.DatabindException;
import tools.jackson.databind.exc.InvalidFormatException;
import uk.gov.companieshouse.api.error.ApiErrorResponseException;
import uk.gov.companieshouse.api.objections.model.ApiError;
import uk.gov.companieshouse.api.objections.model.CreateObjectionRequest;
import uk.gov.companieshouse.strikeoffpartnerobjectionsapi.exception.CompanyValidationException;
import uk.gov.companieshouse.strikeoffpartnerobjectionsapi.exception.EmailValidationException;
import uk.gov.companieshouse.strikeoffpartnerobjectionsapi.exception.ServiceException;

@Tag("unit-test")
class GlobalExceptionHandlerTest {

    private static final String GENERIC_PARSE_ERROR = "Cannot deserialize value";
    private static final String PARTNER_OBJECTION_REASON_FIELD = "partner_objection_reason";
    private static final String PARTNER_CASE_REFERENCE_FIELD = "partner_case_reference";

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    @Test
    void handleValidationExceptions_whenNoFieldErrors_returnsMissingRequired() {
        MethodArgumentNotValidException ex = mock(MethodArgumentNotValidException.class);
        BindingResult bindingResult = mock(BindingResult.class);
        when(ex.getBindingResult()).thenReturn(bindingResult);
        when(bindingResult.getFieldErrors()).thenReturn(List.of());

        ResponseEntity<ApiError> response = handler.handleValidationExceptions(ex);
        ApiError body = requireBody(response);

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertEquals("MISSING_REQUIRED_PARAMETER", body.getErrorCode());
        assertEquals("The request is missing fields that are required.", body.getMessage());
    }

     @Test
    void handleValidationExceptions_whenDistinctErrorsExist_mapsInPriorityOrder() {
        MethodArgumentNotValidException ex = mock(MethodArgumentNotValidException.class);
        BindingResult bindingResult = mock(BindingResult.class);
        when(ex.getBindingResult()).thenReturn(bindingResult);
        when(bindingResult.getFieldErrors()).thenReturn(List.of(
                fieldError("unknownField", "x", "SomeCode"),
                fieldError("partnerContactEmail", "not-an-email", "Email"),
                fieldError("partnerContactEmail", "a", "Email"),
                fieldError("partnerContactEmail", "a".repeat(260), "Size"),
                fieldError("partnerCaseReference", "abc", "Size"),
                fieldError("partnerObjectionReason", "bad", "Enum")));

        ResponseEntity<ApiError> response = handler.handleValidationExceptions(ex);
        ApiError body = requireBody(response);

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertEquals(
                "MISSING_REQUIRED_PARAMETER, EMAIL_INCORRECT_FORMAT, EMAIL_MAX_LENGTH, "
                        + "MAX_LENGTH_EXCEEDED, INVALID_REASON",
                body.getErrorCode());
    }

    @Test
    void handleUnreadableMessage_whenBodyIsMissing_returnsMissingRequired() {
        HttpMessageNotReadableException ex = new HttpMessageNotReadableException(
                "Required request body is missing", new MockHttpInputMessage(new byte[0]));

        ResponseEntity<ApiError> response = handler.handleUnreadableMessage(ex);
        ApiError body = requireBody(response);

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertEquals("MISSING_REQUIRED_PARAMETER", body.getErrorCode());
    }

    @ParameterizedTest
    @MethodSource("unreadableMessageMappedPathCases")
    void handleUnreadableMessage_whenMappedPathIsPresent_returnsExpectedErrorCode(Throwable cause, String expectedErrorCode) {
        HttpMessageNotReadableException ex = unreadable(GENERIC_PARSE_ERROR, cause);

        ResponseEntity<ApiError> response = handler.handleUnreadableMessage(ex);
        ApiError body = requireBody(response);

        assertEquals(expectedErrorCode, body.getErrorCode());
    }

    @ParameterizedTest
    @MethodSource("jacksonConverterFailureCases")
    void handleUnreadableMessage_whenJacksonConverterRejectsBody_resolvesErrorFromFieldPath(
            String requestJson, String expectedErrorCode) {
        HttpMessageNotReadableException conversionFailure = readCreateObjectionRequest(requestJson);
        HttpMessageNotReadableException ex = unreadable(GENERIC_PARSE_ERROR, conversionFailure.getCause());

        ResponseEntity<ApiError> response = handler.handleUnreadableMessage(ex);
        ApiError body = requireBody(response);

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertEquals(expectedErrorCode, body.getErrorCode());
    }


    @Test
    void handleUnreadableMessage_whenInvalidFormatHasNoPath_fallsBackToMessageText() {
        InvalidFormatException cause = InvalidFormatException.from(
                null,
                "Cannot deserialize partner_objection_reason",
                "bad",
                String.class);
        HttpMessageNotReadableException ex = unreadable("Cannot deserialize partner_objection_reason", cause);

        ResponseEntity<ApiError> response = handler.handleUnreadableMessage(ex);
        ApiError body = requireBody(response);

        assertEquals("INVALID_REASON", body.getErrorCode());
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = "completely unknown parse issue")
    void handleUnreadableMessage_whenCauseIsNullAndMessageIsUnrecognised_returnsMissingRequired(String message) {
        HttpMessageNotReadableException ex = new HttpMessageNotReadableException(
                message, new MockHttpInputMessage(new byte[0]));

        ResponseEntity<ApiError> response = handler.handleUnreadableMessage(ex);
        ApiError body = requireBody(response);

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertEquals("MISSING_REQUIRED_PARAMETER", body.getErrorCode());
    }

    @ParameterizedTest
    @MethodSource("unreadableMessageFallbackCases")
    void handleUnreadableMessage_whenUsingFallbackCases_usesExpectedErrorCode(String message, String expectedErrorCode) {
        HttpMessageNotReadableException ex = unreadable(message, new RuntimeException("root"));

        ResponseEntity<ApiError> response = handler.handleUnreadableMessage(ex);
        ApiError body = requireBody(response);

        assertEquals(expectedErrorCode, body.getErrorCode());
    }

    @Test
    void handleResponseStatusException_whenReasonIsBlank_usesFallbackMessage() {
        ResponseStatusException ex = new ResponseStatusException(HttpStatus.BAD_REQUEST, "   ");

        ResponseEntity<ApiError> response = handler.handleResponseStatusException(ex);
        ApiError body = requireBody(response);

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertEquals("bad_request", body.getErrorCode());
        assertEquals("Request failed", body.getMessage());
    }

    @Test
    void handleResponseStatusException_whenReasonIsPresent_usesProvidedMessage() {
        ResponseStatusException ex = new ResponseStatusException(HttpStatus.BAD_REQUEST, "Bad request from upstream");

        ResponseEntity<ApiError> response = handler.handleResponseStatusException(ex);
        ApiError body = requireBody(response);

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertEquals("bad_request", body.getErrorCode());
        assertEquals("Bad request from upstream", body.getMessage());
    }

    @Test
    void handleResponseStatusException_whenStatusCodeIsUnresolvable_usesDefaultErrorCode() {
        ResponseStatusException ex = new ResponseStatusException(HttpStatusCode.valueOf(777), null);

        ResponseEntity<ApiError> response = handler.handleResponseStatusException(ex);
        ApiError body = requireBody(response);

        assertEquals(777, response.getStatusCode().value());
        assertEquals("error", body.getErrorCode());
        assertEquals("Request failed", body.getMessage());
    }

    @Test
    void handleErrorResponseException_whenInvoked_returnsDefaultMessage() {
        ErrorResponseException ex = new ErrorResponseException(
                HttpStatus.TOO_MANY_REQUESTS,
                ProblemDetail.forStatus(HttpStatus.TOO_MANY_REQUESTS),
                null);

        ResponseEntity<ApiError> response = handler.handleErrorResponseException(ex);
        ApiError body = requireBody(response);

        assertEquals(HttpStatus.TOO_MANY_REQUESTS, response.getStatusCode());
        assertEquals("too_many_requests", body.getErrorCode());
        assertEquals("Request failed", body.getMessage());
    }

    @Test
    void handleSocketTimeoutException_whenInvoked_returnsGatewayTimeout() {
        ResponseEntity<ApiError> response = handler.handleSocketTimeoutException(new SocketTimeoutException("timeout"));
        ApiError body = requireBody(response);

        assertEquals(HttpStatus.GATEWAY_TIMEOUT, response.getStatusCode());
        assertEquals("gateway_timeout", body.getErrorCode());
        assertEquals("Gateway Timeout", body.getMessage());
    }

    @ParameterizedTest
    @MethodSource("otherHttpStatusResponses")
    void handleOtherRequiredExceptions_whenCustomReasonProvided_reasonOverridesDefaultMessage(HttpStatus status, String expectedErrorCode) {
        String customReason = "Custom reason for " + status.name();
        ResponseEntity<ApiError> response = handler.handleResponseStatusException(new ResponseStatusException(status, customReason));
        ApiError body = requireBody(response);

        assertEquals(status, response.getStatusCode());
        assertEquals(expectedErrorCode, body.getErrorCode());
        assertEquals(customReason, body.getMessage());
    }

    @ParameterizedTest
    @MethodSource("otherHttpStatusResponses")
    void handleOtherRequiredExceptions_whenNoReasonProvided_usesDefaultConstantMessage(HttpStatus status, String expectedErrorCode) {
        ResponseEntity<ApiError> response = handler.handleResponseStatusException(new ResponseStatusException(status));
        ApiError body = requireBody(response);

        assertEquals(status, response.getStatusCode());
        assertEquals(expectedErrorCode, body.getErrorCode());
        assertEquals(expectedErrorCode, body.getMessage());
    }

    @Test
    void handleIOException_whenInvoked_returnsServiceUnavailable() {
        ResponseEntity<ApiError> response = handler.handleIOException(new IOException("connection failed"));
        ApiError body = requireBody(response);

        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, response.getStatusCode());
        assertEquals("service_unavailable", body.getErrorCode());
        assertEquals("Service Unavailable", body.getMessage());
    }

    @Test
    void handleServiceException_whenValidUpstreamException_returnsUpstreamStatusAndComposedMessage() {
        ApiErrorResponseException upstream = apiErrorResponseException(404, "Not Found");
        ServiceException ex = new ServiceException("Error retrieving company profile", upstream);

        ResponseEntity<ApiError> response = handler.handleServiceException(ex);
        ApiError body = requireBody(response);

        assertEquals(HttpStatus.NOT_FOUND, response.getStatusCode());
        assertEquals("not_found", body.getErrorCode());
        assertEquals("Error retrieving company profile: Not Found", body.getMessage());
    }

    @Test
    void handleServiceException_whenUpstreamMessageAndServiceMessageAreBlank_usesDefaultMessage() {
        ApiErrorResponseException upstream = apiErrorResponseException(429, "   ");
        ServiceException ex = new ServiceException("   ", upstream);

        ResponseEntity<ApiError> response = handler.handleServiceException(ex);
        ApiError body = requireBody(response);

        assertEquals(HttpStatus.TOO_MANY_REQUESTS, response.getStatusCode());
        assertEquals("too_many_requests", body.getErrorCode());
        assertEquals("Request failed", body.getMessage());
    }

    @Test
    void handleServiceException_whenServiceMessageBlankAndUpstreamMessagePresent_usesUpstreamMessageOnly() {
        ApiErrorResponseException upstream = apiErrorResponseException(429, "Rate limit reached");
        ServiceException ex = new ServiceException(" ", upstream);

        ResponseEntity<ApiError> response = handler.handleServiceException(ex);
        ApiError body = requireBody(response);

        assertEquals(HttpStatus.TOO_MANY_REQUESTS, response.getStatusCode());
        assertEquals("too_many_requests", body.getErrorCode());
        assertEquals("Rate limit reached", body.getMessage());
    }

    @Test
    void handleServiceException_whenUpstreamMessageAndServiceMessageAreNull_usesDefaultMessage() {
        ApiErrorResponseException upstream = apiErrorResponseException(404, null);
        ServiceException ex = new ServiceException(null, upstream);

        ResponseEntity<ApiError> response = handler.handleServiceException(ex);
        ApiError body = requireBody(response);

        assertEquals(HttpStatus.NOT_FOUND, response.getStatusCode());
        assertEquals("not_found", body.getErrorCode());
        assertEquals("Request failed", body.getMessage());
    }

    @Test
    void handleServiceException_whenUpstreamStatusCannotBeResolved_returnsInternalServerError() {
        ApiErrorResponseException upstream = apiErrorResponseException(599, "upstream error");
        ServiceException ex = new ServiceException("service failure", upstream);

        ResponseEntity<ApiError> response = handler.handleServiceException(ex);
        ApiError body = requireBody(response);

        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, response.getStatusCode());
        assertEquals("internal_server_error", body.getErrorCode());
        assertEquals("Internal Server Error", body.getMessage());
    }

    @Test
    void handleServiceException_whenCauseIsNotApiErrorResponseException_returnsInternalServerError() {
        ServiceException ex = new ServiceException("service failure", new RuntimeException("boom"));

        ResponseEntity<ApiError> response = handler.handleServiceException(ex);
        ApiError body = requireBody(response);

        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, response.getStatusCode());
        assertEquals("internal_server_error", body.getErrorCode());
        assertEquals("Internal Server Error", body.getMessage());
    }

    @Test
    void handleUnexpectedException_whenInvoked_returnsInternalServerError() {
        ResponseEntity<ApiError> response = handler.handleUnexpectedException();
        ApiError body = requireBody(response);

        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, response.getStatusCode());
        assertEquals("internal_server_error", body.getErrorCode());
        assertEquals("Internal Server Error", body.getMessage());
    }

    @Test
    void handleHmrcCallbackFailedException_whenInvoked_returnsInternalServerErrorWithCallbackCode() {
        ResponseEntity<ApiError> response = handler.handleHmrcCallbackFailedException();
        ApiError body = requireBody(response);

        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, response.getStatusCode());
        assertEquals("hmrc_callback_failed", body.getErrorCode());
        assertEquals("Processing status was saved, but the HMRC callback failed.", body.getMessage());
    }

    @Test
    void handleCompanyValidationException_whenInvoked_returnsBadRequestWithErrorCode() {
        CompanyValidationException ex = new CompanyValidationException("Company check failed", "COMPANY_NUMBER_NOT_EXIST");

        ResponseEntity<ApiError> response = handler.handleCompanyValidationException(ex);
        ApiError body = requireBody(response);

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertEquals("COMPANY_NUMBER_NOT_EXIST", body.getErrorCode());
        assertEquals("There is no company registered with this number.", body.getMessage());
    }

    @ParameterizedTest
    @MethodSource("companyValidationErrorMessages")
    void handleCompanyValidationException_returnsExpectedMessageForEachErrorCode(
            String errorCode, String expectedMessage) {
        CompanyValidationException ex = new CompanyValidationException("validation failed", errorCode);

        ResponseEntity<ApiError> response = handler.handleCompanyValidationException(ex);
        ApiError body = requireBody(response);

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertEquals(errorCode, body.getErrorCode());
        assertEquals(expectedMessage, body.getMessage());
    }

    @Test
    void handleEmailValidationException_whenInvoked_returnsBadRequestWithErrorCode() {
        EmailValidationException ex = new EmailValidationException("Email check failed", "EMAIL_NOT_RECOGNISED");

        ResponseEntity<ApiError> response = handler.handleEmailValidationException(ex);
        ApiError body = requireBody(response);

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertEquals("EMAIL_NOT_RECOGNISED", body.getErrorCode());
        assertEquals("The email is not a recognised email address", body.getMessage());
    }

    @Test
    void handleValidationExceptions_whenSingleEmailFormatError_returnsSpecificMessage() {
        MethodArgumentNotValidException ex = mock(MethodArgumentNotValidException.class);
        BindingResult bindingResult = mock(BindingResult.class);
        when(ex.getBindingResult()).thenReturn(bindingResult);
        when(bindingResult.getFieldErrors()).thenReturn(List.of(
                fieldError("partnerContactEmail", "not-an-email", "Email")));

        ResponseEntity<ApiError> response = handler.handleValidationExceptions(ex);
        ApiError body = requireBody(response);

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertEquals("EMAIL_INCORRECT_FORMAT", body.getErrorCode());
        assertEquals("Invalid partner_contact_email. Must be a valid email format.", body.getMessage());
    }

    @Test
    void handleValidationExceptions_whenSingleEmailMaxLengthError_returnsSpecificMessage() {
        MethodArgumentNotValidException ex = mock(MethodArgumentNotValidException.class);
        BindingResult bindingResult = mock(BindingResult.class);
        when(ex.getBindingResult()).thenReturn(bindingResult);
        when(bindingResult.getFieldErrors()).thenReturn(List.of(
                fieldError("partnerContactEmail", "a".repeat(260), "Size")));

        ResponseEntity<ApiError> response = handler.handleValidationExceptions(ex);
        ApiError body = requireBody(response);

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertEquals("EMAIL_MAX_LENGTH", body.getErrorCode());
        assertEquals("Invalid partner_contact_email. Must not exceed 255 characters.", body.getMessage());
    }

    @Test
    void handleValidationExceptions_whenSingleInvalidReasonError_returnsSpecificMessage() {
        MethodArgumentNotValidException ex = mock(MethodArgumentNotValidException.class);
        BindingResult bindingResult = mock(BindingResult.class);
        when(ex.getBindingResult()).thenReturn(bindingResult);
        when(bindingResult.getFieldErrors()).thenReturn(List.of(
                fieldError("partnerObjectionReason", "bad-reason", "Enum")));

        ResponseEntity<ApiError> response = handler.handleValidationExceptions(ex);
        ApiError body = requireBody(response);

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertEquals("INVALID_REASON", body.getErrorCode());
        assertEquals("partner_objection_reason is not recognised.", body.getMessage());
    }

    @Test
    void handleValidationExceptions_whenPartnerCaseReferenceLengthExceeded_returnsFieldSpecificMessage() {
        MethodArgumentNotValidException ex = mock(MethodArgumentNotValidException.class);
        BindingResult bindingResult = mock(BindingResult.class);
        when(ex.getBindingResult()).thenReturn(bindingResult);
        when(bindingResult.getFieldErrors()).thenReturn(List.of(
                fieldError("partnerCaseReference", "a".repeat(300), "Size")));

        ResponseEntity<ApiError> response = handler.handleValidationExceptions(ex);
        ApiError body = requireBody(response);

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertEquals("MAX_LENGTH_EXCEEDED", body.getErrorCode());
        assertEquals("Case reference max length exceeded.", body.getMessage());
    }

    @Test
    void handleValidationExceptions_whenSubmissionCompanyNameLengthExceeded_returnsGenericMaxLengthMessage() {
        MethodArgumentNotValidException ex = mock(MethodArgumentNotValidException.class);
        BindingResult bindingResult = mock(BindingResult.class);
        when(ex.getBindingResult()).thenReturn(bindingResult);
        when(bindingResult.getFieldErrors()).thenReturn(List.of(
                fieldError("submissionCompanyName", "a".repeat(300), "Size")));

        ResponseEntity<ApiError> response = handler.handleValidationExceptions(ex);
        ApiError body = requireBody(response);

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertEquals("MAX_LENGTH_EXCEEDED", body.getErrorCode());
        assertEquals("Max length exceeded.", body.getMessage());
    }

    @Test
    void handleValidationExceptions_whenMultipleErrors_returnsMessageOfHighestPriorityCode() {
        MethodArgumentNotValidException ex = mock(MethodArgumentNotValidException.class);
        BindingResult bindingResult = mock(BindingResult.class);
        when(ex.getBindingResult()).thenReturn(bindingResult);
        when(bindingResult.getFieldErrors()).thenReturn(List.of(
                fieldError("partnerObjectionReason", "bad", "Enum"),
                fieldError("partnerContactEmail", "not-an-email", "Email")));

        ResponseEntity<ApiError> response = handler.handleValidationExceptions(ex);
        ApiError body = requireBody(response);

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertEquals("EMAIL_INCORRECT_FORMAT, INVALID_REASON", body.getErrorCode());
        assertEquals("Invalid partner_contact_email. Must be a valid email format.", body.getMessage());
    }

    @Test
    void handleUnreadableMessage_whenInvalidReason_returnsSpecificMessage() {
        HttpMessageNotReadableException ex = new HttpMessageNotReadableException(
                "Value for partner_objection_reason is invalid", new MockHttpInputMessage(new byte[0]));

        ResponseEntity<ApiError> response = handler.handleUnreadableMessage(ex);
        ApiError body = requireBody(response);

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertEquals("INVALID_REASON", body.getErrorCode());
        assertEquals("partner_objection_reason is not recognised.", body.getMessage());
    }


    @ParameterizedTest
    @MethodSource("validationEdgeCases")
    void handleValidationExceptions_whenFieldValidationEdgeCasesApplied_returnsExpectedErrorCode(
            FieldError fieldError,
            String expectedErrorCode) {
        MethodArgumentNotValidException ex = mock(MethodArgumentNotValidException.class);
        BindingResult bindingResult = mock(BindingResult.class);
        when(ex.getBindingResult()).thenReturn(bindingResult);
        when(bindingResult.getFieldErrors()).thenReturn(List.of(fieldError));

        ResponseEntity<ApiError> response = handler.handleValidationExceptions(ex);
        ApiError body = requireBody(response);

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertEquals(expectedErrorCode, body.getErrorCode());
    }

    private FieldError fieldError(String field, Object rejectedValue, String code) {
        return new FieldError("createObjectionRequest", field, rejectedValue, false, new String[]{code}, null, null);
    }

    private HttpMessageNotReadableException unreadable(String message, Throwable cause) {
        return new HttpMessageNotReadableException(message, cause, new MockHttpInputMessage(new byte[0]));
    }

    private static HttpMessageNotReadableException readCreateObjectionRequest(String requestJson) {
        JacksonJsonHttpMessageConverter converter = new JacksonJsonHttpMessageConverter();
        MockHttpInputMessage inputMessage = new MockHttpInputMessage(requestJson.getBytes(StandardCharsets.UTF_8));
        return assertThrows(HttpMessageNotReadableException.class,
                () -> converter.read(CreateObjectionRequest.class, inputMessage));
    }

    private static DatabindException databindExceptionAtProperty(String propertyName, Throwable cause) {
        DatabindException exception = DatabindException.from((JsonParser) null, "bad mapping", cause);
        exception.prependPath(new Object(), propertyName);
        return exception;
    }

    private static InvalidFormatException invalidFormatExceptionAtProperty(String propertyName) {
        InvalidFormatException exception = InvalidFormatException.from(null, "bad format", "bad", String.class);
        exception.prependPath(new Object(), propertyName);
        return exception;
    }


    private ApiErrorResponseException apiErrorResponseException(int statusCode, String statusMessage) {
        HttpResponseException.Builder builder = new HttpResponseException.Builder(
                statusCode,
                statusMessage,
                new HttpHeaders());
        return new ApiErrorResponseException(builder);
    }

    private static Stream<Arguments> unreadableMessageFallbackCases() {
        return Stream.of(
                Arguments.of("Value for partner_objection_reason is invalid", "INVALID_REASON"),
                Arguments.of("Value for partnerObjectionReason is invalid", "INVALID_REASON"),
                Arguments.of("completely unknown parse issue", "MISSING_REQUIRED_PARAMETER")
        );
    }

    private static Stream<Arguments> unreadableMessageMappedPathCases() {
        DatabindException indexedPath = DatabindException.from((JsonParser) null, "bad mapping");
        indexedPath.prependPath(new Object(), 0);

        return Stream.of(
                Arguments.of(databindExceptionAtProperty(PARTNER_OBJECTION_REASON_FIELD, null), "INVALID_REASON"),
                Arguments.of(databindExceptionAtProperty("partnerObjectionReason", null), "INVALID_REASON"),
                Arguments.of(invalidFormatExceptionAtProperty(PARTNER_OBJECTION_REASON_FIELD), "INVALID_REASON"),
                Arguments.of(databindExceptionAtProperty(PARTNER_OBJECTION_REASON_FIELD,
                        new IllegalArgumentException("Unexpected value 'bad'")), "INVALID_REASON"),
                Arguments.of(new IllegalStateException("wrapper",
                        databindExceptionAtProperty(PARTNER_OBJECTION_REASON_FIELD, null)), "INVALID_REASON"),
                Arguments.of(databindExceptionAtProperty(PARTNER_CASE_REFERENCE_FIELD, null), "MISSING_REQUIRED_PARAMETER"),
                Arguments.of(invalidFormatExceptionAtProperty(PARTNER_CASE_REFERENCE_FIELD), "MISSING_REQUIRED_PARAMETER"),
                Arguments.of(indexedPath, "MISSING_REQUIRED_PARAMETER")
        );
    }

    private static Stream<Arguments> jacksonConverterFailureCases() {
        return Stream.of(
                Arguments.of("{\"partner_objection_reason\":\"not-a-real-reason\"}", "INVALID_REASON"),
                Arguments.of("{\"partner_objection_reason\":{\"nested\":true}}", "INVALID_REASON"),
                Arguments.of("{\"partner_case_reference\":{\"nested\":true}}", "MISSING_REQUIRED_PARAMETER")
        );
    }

    private static Stream<Arguments> otherHttpStatusResponses() {
        return Stream.of(
                Arguments.of(HttpStatus.UNAUTHORIZED, "unauthorized"),
                Arguments.of(HttpStatus.FORBIDDEN, "forbidden"),
                Arguments.of(HttpStatus.NOT_FOUND, "not_found"),
                Arguments.of(HttpStatus.CONFLICT, "conflict"),
                Arguments.of(HttpStatus.BAD_GATEWAY, "bad_gateway")
        );
    }

    private static Stream<Arguments> validationEdgeCases() {
        return Stream.of(
                Arguments.of(
                        new FieldError("createObjectionRequest", "partnerContactEmail", null, false,
                                new String[]{"Size"}, null, null),
                        "MISSING_REQUIRED_PARAMETER"),
                Arguments.of(
                        new FieldError("createObjectionRequest", "partnerContactEmail", "abc", false,
                                new String[]{"Size"}, null, null),
                        "MISSING_REQUIRED_PARAMETER"),
                Arguments.of(
                        new FieldError("createObjectionRequest", "partnerCaseReference", "", false,
                                new String[]{"Size"}, null, null),
                        "MISSING_REQUIRED_PARAMETER"),
                Arguments.of(
                        new FieldError("createObjectionRequest", "partnerCaseReference", null, false,
                                new String[]{"Size"}, null, null),
                        "MISSING_REQUIRED_PARAMETER"),
                Arguments.of(
                        new FieldError("createObjectionRequest", "submissionCompanyName", "a".repeat(300), false,
                                new String[]{"Size"}, null, null),
                        "MAX_LENGTH_EXCEEDED"),
                Arguments.of(
                        new FieldError("createObjectionRequest", "submissionCompanyName", "", false,
                                new String[]{"Size"}, null, null),
                        "MISSING_REQUIRED_PARAMETER"),
                Arguments.of(
                        new FieldError("createObjectionRequest", "unknownField", null, false,
                                new String[]{"NotNull"}, null, null),
                        "MISSING_REQUIRED_PARAMETER")
        );
    }

    private static Stream<Arguments> companyValidationErrorMessages() {
        return Stream.of(
                Arguments.of("COMPANY_NUMBER_NOT_EXIST", "There is no company registered with this number."),
                Arguments.of("SUBMISSION_COMPANY_NAME_MISMATCH", "Company name does not match."),
                Arguments.of("INVALID_COMPANY_TYPE", "You cannot create an objection for this company type."),
                Arguments.of("INVALID_COMPANY_STATUS", "The company does not have an active proposal to strike off."),
                Arguments.of("NO_OBJECTIONS_FOR_PARTNER_ORGANISATION",
                        "There are no objections for this partner organisation."),
                Arguments.of("UNKNOWN_CODE", "Invalid Message")
        );
    }

    private ApiError requireBody(ResponseEntity<ApiError> response) {
        ApiError body = response.getBody();
        assertNotNull(body);
        return body;
    }
}
