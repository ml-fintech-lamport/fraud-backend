package com.fraud.platform.api_gateway.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.stream.Stream;

@Component
public class PublicKeyStore {

    private final Map<String, RSAPublicKey> keys;

    public PublicKeyStore(@Value("${auth.jwt.public-keys-dir}") Path directory)
            throws IOException, GeneralSecurityException {
        Map<String, RSAPublicKey> loaded = new HashMap<>();
        try (Stream<Path> files = Files.list(directory)) {
            for (Path file : files.filter(f -> f.getFileName().toString().endsWith(".pem")).toList()) {
                String kid = file.getFileName().toString().replaceFirst("\\.pem$", "");
                loaded.put(kid, parse(Files.readString(file)));
            }
        }
        if (loaded.isEmpty()) {
            // échec au démarrage : sans clé, la Gateway ne doit pas démarrer ouverte
            throw new IllegalStateException("Aucune clé publique (*.pem) trouvée dans " + directory);
        }
        this.keys = Map.copyOf(loaded);
    }

    public Map<String, RSAPublicKey> keys() {
        return keys;
    }

    private static RSAPublicKey parse(String pem) throws GeneralSecurityException {
        String base64 = pem
                .replace("-----BEGIN PUBLIC KEY-----", "")
                .replace("-----END PUBLIC KEY-----", "")
                .replaceAll("\\s", "");
        byte[] der = Base64.getDecoder().decode(base64);
        return (RSAPublicKey) KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(der));
    }
}