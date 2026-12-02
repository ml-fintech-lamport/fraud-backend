package com.fraud.platform.api_gateway.security;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jwt.SignedJWT;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import reactor.core.publisher.Mono;

import java.text.ParseException;
import java.util.Map;

/** Choisit la clé selon le "kid" du jeton et n'accepte que RS256. */
public class KidAwareReactiveJwtDecoder implements ReactiveJwtDecoder {

    private final Map<String, ReactiveJwtDecoder> decodersByKid;

    public KidAwareReactiveJwtDecoder(Map<String, ReactiveJwtDecoder> decodersByKid) {
        this.decodersByKid = Map.copyOf(decodersByKid);
    }

    @Override
    public Mono<Jwt> decode(String token) {
        SignedJWT parsed;
        try {
            parsed = SignedJWT.parse(token);   // un jeton "alg: none" ou illisible échoue ici
        } catch (ParseException e) {
            return Mono.error(new BadJwtException("Invalid token"));
        }
        if (!JWSAlgorithm.RS256.equals(parsed.getHeader().getAlgorithm())) {
            return Mono.error(new BadJwtException("Unsupported algorithm"));
        }
        String kid = parsed.getHeader().getKeyID();
        ReactiveJwtDecoder decoder = (kid == null) ? null : decodersByKid.get(kid);
        if (decoder == null) {
            return Mono.error(new BadJwtException("Unknown key id"));
        }
        return decoder.decode(token);
    }
}