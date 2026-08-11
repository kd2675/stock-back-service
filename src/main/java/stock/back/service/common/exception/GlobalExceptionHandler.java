package stock.back.service.common.exception;

import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.BindingResult;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import web.common.core.response.base.dto.ResponseErrorDTO;
import web.common.core.response.base.exception.GeneralException;
import web.common.core.response.base.vo.Code;

import java.util.stream.Collectors;

@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    @ExceptionHandler(GeneralException.class)
    public ResponseEntity<ResponseErrorDTO> handleGeneralException(GeneralException ex) {
        Code errorCode = ex.getErrorCode();
        log.warn("Stock API error: code={}, message={}", errorCode, ex.getMessage());
        return new ResponseEntity<>(ResponseErrorDTO.of(errorCode, ex.getMessage()), errorCode.getHttpStatus());
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ResponseErrorDTO> handleValidationException(MethodArgumentNotValidException ex) {
        BindingResult bindingResult = ex.getBindingResult();
        String message = bindingResult.getFieldErrors().stream()
                .map(error -> error.getField() + ": " + error.getDefaultMessage())
                .collect(Collectors.joining(", "));
        return new ResponseEntity<>(
                ResponseErrorDTO.of(Code.VALIDATION_ERROR, message),
                HttpStatus.BAD_REQUEST
        );
    }

    @ExceptionHandler(AsyncRequestNotUsableException.class)
    public void handleDisconnectedClient(AsyncRequestNotUsableException ex) {
        log.debug("Stock API client disconnected before async response completed: {}", ex.getMessage());
    }

    @ExceptionHandler(QueryTimeoutException.class)
    public ResponseEntity<ResponseErrorDTO> handleQueryTimeoutException(QueryTimeoutException ex) {
        log.warn("Stock API database query timed out: {}", ex.getMessage());
        return new ResponseEntity<>(
                ResponseErrorDTO.of(Code.DATA_ACCESS_ERROR, "Database query timed out"),
                Code.DATA_ACCESS_ERROR.getHttpStatus()
        );
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ResponseErrorDTO> handleMethodNotAllowed(HttpRequestMethodNotSupportedException ex) {
        log.warn("Stock API method not allowed: method={}, supported={}", ex.getMethod(), ex.getSupportedHttpMethods());
        return new ResponseEntity<>(
                ResponseErrorDTO.of(Code.METHOD_NOT_ALLOWED, "HTTP method not allowed"),
                HttpStatus.METHOD_NOT_ALLOWED
        );
    }

    @ExceptionHandler({NoHandlerFoundException.class, NoResourceFoundException.class})
    public ResponseEntity<ResponseErrorDTO> handleEndpointNotFound(Exception ex) {
        log.warn("Stock endpoint not found: {}", ex.getMessage());
        return new ResponseEntity<>(
                ResponseErrorDTO.of(Code.NOT_FOUND, "Endpoint not found"),
                HttpStatus.NOT_FOUND
        );
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ResponseErrorDTO> handleUnexpectedException(Exception ex) {
        log.error("Unexpected Stock API error", ex);
        return new ResponseEntity<>(
                ResponseErrorDTO.of(Code.INTERNAL_SERVER_ERROR, "An unexpected error occurred"),
                HttpStatus.INTERNAL_SERVER_ERROR
        );
    }
}
