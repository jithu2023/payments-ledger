package dev.jithu.ledger.domain;

import org.springframework.http.HttpStatus;

/** A business error with the HTTP status and a stable error code the API returns. */
public class LedgerException extends RuntimeException {

    private final HttpStatus status;
    private final String code;

    public LedgerException(HttpStatus status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public HttpStatus status() {
        return status;
    }

    public String code() {
        return code;
    }

    public static LedgerException notFound(String what) {
        return new LedgerException(HttpStatus.NOT_FOUND, "not-found", what + " not found");
    }

    public static LedgerException badRequest(String code, String message) {
        return new LedgerException(HttpStatus.BAD_REQUEST, code, message);
    }

    public static LedgerException unprocessable(String code, String message) {
        return new LedgerException(HttpStatus.UNPROCESSABLE_ENTITY, code, message);
    }
}
