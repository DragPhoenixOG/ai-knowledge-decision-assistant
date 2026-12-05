package com.assistant.common;

import com.assistant.config.AppProperties;
import com.assistant.knowledgebase.EmbeddingException;
import com.assistant.llm.LlmException;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/**
 * Maps every exception to the shared {@link ApiError} JSON shape, {"error","message"}.
 *
 * <p>Known failures carry their own code and a user-safe message ({@link ApiException}).
 * Upstream failures (Bedrock, the database) are logged in full here and answered with a
 * generic message: AWS error text, request IDs, ARNs, SQL and stack traces never reach the
 * client. Spring Security's 401/403 use the same shape ({@code JsonSecurityErrorHandlers}).
 * See docs/error-handling.md for the full list of codes.
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    private final AppProperties props;

    public GlobalExceptionHandler(AppProperties props) {
        this.props = props;
    }

    /**
     * The error body an exception gets, logged the same way, for a response that can no longer
     * change its status: a stream that has already started (see {@code AskController#askStream}).
     */
    public ApiError errorBody(Exception e) {
        ResponseEntity<ApiError> response = switch (e) {
            case ApiException api -> handleApi(api);
            case LlmException llm -> handleLlm(llm);
            case EmbeddingException embedding -> handleEmbedding(embedding);
            case CannotCreateTransactionException database -> handleDatabaseUnavailable(database);
            case DataAccessResourceFailureException database -> handleDatabaseUnavailable(database);
            default -> handleUnexpected(e);
        };
        return response.getBody();
    }

    @ExceptionHandler(ApiException.class)
    ResponseEntity<ApiError> handleApi(ApiException e) {
        return ResponseEntity.status(e.getStatus()).body(new ApiError(e.getCode(), e.getMessage()));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<ApiError> handleValidation(MethodArgumentNotValidException e) {
        String message = e.getBindingResult().getFieldErrors().stream()
            .map(fe -> fe.getField() + ": " + fe.getDefaultMessage())
            .sorted()
            .collect(Collectors.joining("; "));
        return ResponseEntity.badRequest().body(new ApiError("VALIDATION_FAILED", message));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<ApiError> handleUnreadable(HttpMessageNotReadableException e) {
        return ResponseEntity.badRequest()
            .body(new ApiError("MALFORMED_REQUEST", "Request body is missing or is not valid JSON."));
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ResponseEntity<ApiError> handleTypeMismatch(MethodArgumentTypeMismatchException e) {
        return ResponseEntity.badRequest()
            .body(new ApiError("INVALID_PARAMETER", "Invalid value for '" + e.getName() + "'."));
    }

    /** Uploads above the transport cap; smaller oversized files are caught by the upload service. */
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    ResponseEntity<ApiError> handleMaxUpload(MaxUploadSizeExceededException e) {
        return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE).body(new ApiError("FILE_TOO_LARGE",
            "File exceeds the maximum upload size of " + props.knowledgeBase().maxFileSize().toMegabytes() + " MB."));
    }

    @ExceptionHandler(MissingServletRequestPartException.class)
    ResponseEntity<ApiError> handleMissingPart(MissingServletRequestPartException e) {
        return ResponseEntity.badRequest()
            .body(new ApiError("FILE_REQUIRED", "Attach the PDF as the multipart form field '" + e.getRequestPartName() + "'."));
    }

    @ExceptionHandler(MultipartException.class)
    ResponseEntity<ApiError> handleMultipart(MultipartException e) {
        return ResponseEntity.badRequest()
            .body(new ApiError("MALFORMED_REQUEST", "The upload must be a multipart/form-data request."));
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    ResponseEntity<ApiError> handleMediaType(HttpMediaTypeNotSupportedException e) {
        return ResponseEntity.status(HttpStatus.UNSUPPORTED_MEDIA_TYPE)
            .body(new ApiError("UNSUPPORTED_MEDIA_TYPE", "Content type " + e.getContentType() + " is not supported here."));
    }

    @ExceptionHandler(NoResourceFoundException.class)
    ResponseEntity<ApiError> handleNoResource(NoResourceFoundException e) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
            .body(new ApiError("NOT_FOUND", "No endpoint at this path."));
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    ResponseEntity<ApiError> handleMethod(HttpRequestMethodNotSupportedException e) {
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED)
            .body(new ApiError("METHOD_NOT_ALLOWED", "HTTP method " + e.getMethod() + " is not supported here."));
    }

    /** Bedrock embedding failure (outage, throttling, credentials). Details are logged, never returned. */
    @ExceptionHandler(EmbeddingException.class)
    ResponseEntity<ApiError> handleEmbedding(EmbeddingException e) {
        log.error("Embedding service failure", e);
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(new ApiError("AI_SERVICE_UNAVAILABLE",
            "The AI service is temporarily unavailable. Please try again shortly."));
    }

    /** Bedrock LLM failure after the SDK's retry. Details are logged, never returned. */
    @ExceptionHandler(LlmException.class)
    ResponseEntity<ApiError> handleLlm(LlmException e) {
        log.error("LLM service failure", e);
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(new ApiError("LLM_UNAVAILABLE",
            "The assistant is temporarily unavailable. Please try again in a moment."));
    }

    /**
     * The database can't be reached (e.g. Neon didn't resume within the connection timeout).
     * A temporary condition, so 503 rather than a generic 500.
     */
    @ExceptionHandler({CannotCreateTransactionException.class, DataAccessResourceFailureException.class})
    ResponseEntity<ApiError> handleDatabaseUnavailable(Exception e) {
        log.error("Database unavailable", e);
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(new ApiError("SERVICE_UNAVAILABLE",
            "The service is temporarily unavailable. Please try again in a moment."));
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<ApiError> handleUnexpected(Exception e) {
        log.error("Unhandled exception", e);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
            .body(new ApiError("INTERNAL_ERROR", "Something went wrong on our side. Please try again."));
    }
}
