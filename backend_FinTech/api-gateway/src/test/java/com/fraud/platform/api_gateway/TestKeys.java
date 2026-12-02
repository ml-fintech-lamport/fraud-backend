package com.fraud.platform.api_gateway;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.PlainJWT;
import com.nimbusds.jwt.SignedJWT;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.UUID;

final class TestKeys {

    static final String ISSUER = "fraud-auth";
    static final String AUDIENCE = "fraud-platform";

    private final KeyPair trusted = newKeyPair();
    private final KeyPair attacker = newKeyPair();
    private final Path directory;

    TestKeys() {
        try {
            directory = Files.createTempDirectory("gateway-keys");
            String pem = "-----BEGIN PUBLIC KEY-----\n"
                    + Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII))
                    .encodeToString(trusted.getPublic().getEncoded())
                    + "\n-----END PUBLIC KEY-----\n";
            Files.writeString(directory.resolve("k1.pem"), pem);   // la Gateway ne connaît que cette clé
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    Path directory() { return directory; }
    KeyPair trusted() { return trusted; }
    KeyPair attacker() { return attacker; }

    /** Un jeton parfaitement valide : bonne clé, bon kid, bon émetteur, bonne audience, 10 minutes. */
    String token(String subject, String role) {
        return sign(trusted, "k1", ISSUER, AUDIENCE, subject, role, Instant.now().plusSeconds(600));
    }

    String sign(KeyPair signer, String kid, String issuer, String audience,
                String subject, String role, Instant expires) {
        try {
            JWSHeader.Builder header = new JWSHeader.Builder(JWSAlgorithm.RS256);
            if (kid != null) {
                header.keyID(kid);
            }
            SignedJWT jwt = new SignedJWT(header.build(), claims(issuer, audience, subject, role, expires));
            jwt.sign(new RSASSASigner(signer.getPrivate()));
            return jwt.serialize();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Un jeton "alg: none" : aucune signature du tout. */
    String unsigned(String subject, String role) {
        return new PlainJWT(claims(ISSUER, AUDIENCE, subject, role, Instant.now().plusSeconds(600))).serialize();
    }

    private static JWTClaimsSet claims(String issuer, String audience, String subject, String role, Instant expires) {
        return new JWTClaimsSet.Builder()
                .issuer(issuer)
                .audience(audience)
                .subject(subject)
                .claim("role", role)
                .issueTime(new Date())
                .expirationTime(Date.from(expires))
                .jwtID(UUID.randomUUID().toString())
                .build();
    }

    private static KeyPair newKeyPair() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            return generator.generateKeyPair();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}