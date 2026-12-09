package com.example.securechat.server;

import java.io.IOException;

/**
 * A write that failed and could not be checked afterwards: the row may or may not be stored. Nothing that the row
 * would refer to may be removed on the strength of this failure.
 */
final class UnconfirmedWriteException extends IOException {
    private static final long serialVersionUID = 1L;

    /** Keeps the message of the failed write; why it could not be checked is suppressed in this exception. */
    UnconfirmedWriteException(IOException write, Exception check) {
        super(write.getMessage(), write);
        addSuppressed(check);
    }
}
