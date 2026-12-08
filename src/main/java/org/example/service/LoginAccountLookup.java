package org.example.service;

import java.util.Optional;
import org.example.dto.AccountCredential;

@FunctionalInterface
public interface LoginAccountLookup {
    Optional<AccountCredential> findCredentialByEmail(String email);
}
