package com.algotrade.common.exception;

/** An email could not be sent, or could not be queued for sending. */
public class EmailSendException extends RuntimeException {

    public EmailSendException(String message) {
        super(message);
    }

    public EmailSendException(String message, Throwable cause) {
        super(message, cause);
    }
}
