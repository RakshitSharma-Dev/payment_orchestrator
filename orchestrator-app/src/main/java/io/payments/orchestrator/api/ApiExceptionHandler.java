package io.payments.orchestrator.api;

import io.payments.orchestrator.service.ForbiddenException;
import io.payments.orchestrator.service.IdempotencyConflictException;
import io.payments.orchestrator.service.IllegalTransitionException;
import io.payments.orchestrator.service.PaymentNotFoundException;
import io.payments.orchestrator.service.RefundRejectedException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

@RestControllerAdvice
public class ApiExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    @ExceptionHandler(PaymentNotFoundException.class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    public ApiError notFound(PaymentNotFoundException e) {
        return new ApiError("not_found", e.getMessage());
    }

    @ExceptionHandler(IdempotencyConflictException.class)
    @ResponseStatus(HttpStatus.UNPROCESSABLE_ENTITY)
    public ApiError idempotencyConflict(IdempotencyConflictException e) {
        return new ApiError("idempotency_conflict", e.getMessage());
    }

    @ExceptionHandler(IllegalTransitionException.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    public ApiError illegalTransition(IllegalTransitionException e) {
        return new ApiError("illegal_transition", e.getMessage());
    }

    @ExceptionHandler(ForbiddenException.class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    public ApiError forbidden(ForbiddenException e) {
        return new ApiError("forbidden", e.getMessage());
    }

    @ExceptionHandler(RefundRejectedException.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    public ApiError refundRejected(RefundRejectedException e) {
        return new ApiError("refund_rejected", e.getMessage());
    }

    @ExceptionHandler(NoResourceFoundException.class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    public ApiError noResource(NoResourceFoundException e) {
        return new ApiError("not_found", "No such endpoint");
    }

    @ExceptionHandler({
            IllegalArgumentException.class,
            MissingRequestHeaderException.class,
            HttpMessageNotReadableException.class,
            MethodArgumentTypeMismatchException.class})
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public ApiError badRequest(Exception e) {
        return new ApiError("bad_request", e.getMessage());
    }

    @ExceptionHandler(Exception.class)
    @ResponseStatus(HttpStatus.INTERNAL_SERVER_ERROR)
    public ApiError unexpected(Exception e) {
        log.error("Unexpected error", e);
        return new ApiError("internal_error", "Unexpected error");
    }
}
