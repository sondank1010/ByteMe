package org.example.platform.security;

import java.nio.charset.StandardCharsets;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.example.service.PasswordHasher;

public final class BCryptPasswordHasher implements PasswordHasher {
    private final BCryptPasswordEncoder encoder;

    public BCryptPasswordHasher(int cost) {
        if (cost < 10 || cost > 16) {
            throw new IllegalArgumentException("auth.bcrypt.cost phải nằm trong khoảng 10–16");
        }
        this.encoder = new BCryptPasswordEncoder(cost);
    }

    @Override public String hash(String rawPassword) {
        requireLength(rawPassword);
        return encoder.encode(rawPassword);
    }
    @Override public boolean matches(String rawPassword, String storedHash) {
        requireLength(rawPassword);
        return encoder.matches(rawPassword, storedHash);
    }
    private static void requireLength(String password) {
        if (password == null || password.getBytes(StandardCharsets.UTF_8).length > 72)
            throw new IllegalArgumentException("Password không được quá 72 byte UTF-8");
    }
}
