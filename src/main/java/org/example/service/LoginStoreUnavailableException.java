package org.example.service;

public class LoginStoreUnavailableException extends RuntimeException {
    public LoginStoreUnavailableException(Throwable cause) {
        super(cause);
    }
}
