package ma.antifraud.transaction.web;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jwt.SignedJWT;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;

/** Service-local adapter to the delivered auth contract; no shared-module ownership transfer. */
@Configuration
public class JwtConfiguration {
    @Bean
    JwtDecoder jwtDecoder(@Value("${auth.jwt.public-keys-dir:}") String directory,
            @Value("${auth.jwt.issuer:fraud-auth}") String issuer,
            @Value("${auth.jwt.audience:fraud-platform}") String audience) throws Exception {
        Map<String, JwtDecoder> decoders = new HashMap<>();
        // Empty configuration permits health/startup but rejects every business token.
        if (!directory.isBlank()) {
            try (var paths = Files.list(Path.of(directory))) {
                for (Path path : paths.filter(p -> p.getFileName().toString().endsWith(".pem")).toList()) {
                    String pem = Files.readString(path).replace("-----BEGIN PUBLIC KEY-----", "")
                        .replace("-----END PUBLIC KEY-----", "").replaceAll("\\s", "");
                    var key = (RSAPublicKey) KeyFactory.getInstance("RSA").generatePublic(
                        new X509EncodedKeySpec(Base64.getDecoder().decode(pem)));
                    if (key.getModulus().bitLength() < 2048) throw new IllegalArgumentException("RSA key too small");
                    var decoder = NimbusJwtDecoder.withPublicKey(key).signatureAlgorithm(SignatureAlgorithm.RS256).build();
                    decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                        JwtValidators.createDefaultWithIssuer(issuer),
                        new JwtClaimValidator<List<String>>("aud", value -> value != null && value.contains(audience)),
                        new JwtClaimValidator<Object>("exp", value -> value != null),
                        new JwtClaimValidator<String>("sub", value -> value != null && !value.isBlank()),
                        new JwtClaimValidator<String>("role", value -> value != null && List.of("SYSTEM", "SERVICE", "ANALYST", "ADMIN").contains(value))));
                    String name = path.getFileName().toString();
                    decoders.put(name.substring(0, name.length() - 4), decoder);
                }
            }
            if (decoders.isEmpty()) throw new IllegalArgumentException("No JWT public keys configured");
        }
        return token -> {
            try {
                var header = SignedJWT.parse(token).getHeader();
                var decoder = header.getKeyID() == null ? null : decoders.get(header.getKeyID());
                if (!JWSAlgorithm.RS256.equals(header.getAlgorithm()) || decoder == null) {
                    throw new BadJwtException("Unsupported signing key or algorithm");
                }
                return decoder.decode(token);
            } catch (java.text.ParseException ex) { throw new BadJwtException("Invalid token"); }
        };
    }

    @Bean
    JwtAuthenticationConverter jwtAuthenticationConverter() {
        var roles = new JwtGrantedAuthoritiesConverter();
        roles.setAuthoritiesClaimName("role");
        roles.setAuthorityPrefix("ROLE_");
        var converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(roles);
        return converter;
    }
}
