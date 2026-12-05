package com.fraud.platform.auth_service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.util.Base64;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** A fresh signing identity for the test JVM, independent of developer credentials. */
public abstract class TestSigningKeys {
    private static final Path DIRECTORY;
    protected static final Path PUBLIC_KEY;
    static {
        try {
            DIRECTORY = Files.createTempDirectory("antifraud-auth-tests-");
            DIRECTORY.toFile().deleteOnExit();
            var gen = KeyPairGenerator.getInstance("RSA");
            gen.initialize(2048);
            var pair = gen.generateKeyPair();
            Path privateKey = DIRECTORY.resolve("private.pem");
            PUBLIC_KEY = DIRECTORY.resolve("public.pem");
            Files.writeString(privateKey, pem("PRIVATE", pair.getPrivate().getEncoded()));
            Files.writeString(PUBLIC_KEY, pem("PUBLIC", pair.getPublic().getEncoded()));
            privateKey.toFile().deleteOnExit();
            PUBLIC_KEY.toFile().deleteOnExit();
        } catch (Exception ex) { throw new ExceptionInInitializerError(ex); }
    }
    private static String pem(String kind, byte[] key) {
        return "-----BEGIN " + kind + " KEY-----\n" + Base64.getEncoder().encodeToString(key)
             + "\n-----END " + kind + " KEY-----\n";
    }
    @DynamicPropertySource
    static void keys(DynamicPropertyRegistry registry) {
        registry.add("auth.jwt.private-key-path", () -> DIRECTORY.resolve("private.pem").toString());
        registry.add("auth.jwt.public-key-path", () -> PUBLIC_KEY.toString());
    }
}
