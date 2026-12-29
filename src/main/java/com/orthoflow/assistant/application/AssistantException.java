package com.orthoflow.assistant.application;

import lombok.Getter;
import org.springframework.http.HttpStatus;

/**
 * A request the assistant does not take, or could not finish. The code is what the screen
 * translates; the message is for logs and other API callers.
 */
@Getter
public class AssistantException extends RuntimeException {

    public enum Code {
        NOT_SET_UP(HttpStatus.SERVICE_UNAVAILABLE),
        OFF(HttpStatus.FORBIDDEN),
        NOT_ALLOWED(HttpStatus.FORBIDDEN),
        BUDGET_REACHED(HttpStatus.PAYMENT_REQUIRED),
        BUSY(HttpStatus.CONFLICT),
        BAD_REQUEST(HttpStatus.BAD_REQUEST),
        PROPOSAL_EXPIRED(HttpStatus.CONFLICT),
        UNKNOWN_FILE(HttpStatus.NOT_FOUND),
        NOT_WAITING(HttpStatus.NOT_FOUND),
        STOPPED(HttpStatus.CONFLICT),
        MODEL_FAILED(HttpStatus.BAD_GATEWAY),
        FAILED(HttpStatus.INTERNAL_SERVER_ERROR);

        private final HttpStatus status;

        Code(HttpStatus status) {
            this.status = status;
        }
    }

    private final Code code;

    public AssistantException(Code code, String message) {
        this(code, message, null);
    }

    public AssistantException(Code code, String message, Throwable cause) {
        super(message, cause);
        this.code = code;
    }

    public HttpStatus status() {
        return code.status;
    }
}
