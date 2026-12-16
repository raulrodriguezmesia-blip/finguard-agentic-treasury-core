package com.airwallex.finguard.authorization;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

import java.security.KeyPair;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Base64;

/**
 * Configuración de criptografía para el servicio de autorización.
 * 
 * Producción: lee clave privada Ed25519 desde PEM/PKCS#8 (env: finguard.crypto.ed25519.private-key).
 * Test: genera par efímero y expone la clave pública para verificación.
 * 
 * El bean de producción valida que private-key y key-id estén presentes;
 * si faltan, lanza IllegalStateException con el nombre de la propiedad.
 */
@Configuration
public class AuthorizationCryptoConfig {

    @Bean
    @Profile("!test")
    public ProofCryptoService productionProofCryptoService(
            @Value("${finguard.crypto.ed25519.private-key:}") String privateKeyPem,
            @Value("${finguard.crypto.ed25519.key-id:}") String keyId) throws Exception {
        if (privateKeyPem == null || privateKeyPem.trim().isEmpty()) {
            throw new IllegalStateException(
                "Falta propiedad requerida: finguard.crypto.ed25519.private-key. " +
                "Configúrela en entorno/secrets de producción (PEM/PKCS#8)."
            );
        }
        if (keyId == null || keyId.trim().isEmpty()) {
            throw new IllegalStateException(
                "Falta propiedad requerida: finguard.crypto.ed25519.key-id. " +
                "Defina un identificador de clave para firmas Ed25519."
            );
        }
        String cleaned = privateKeyPem
            .replace("-----BEGIN PRIVATE KEY-----", "")
            .replace("-----END PRIVATE KEY-----", "")
            .replaceAll("\\s", "");
        byte[] decoded = Base64.getDecoder().decode(cleaned);
        PKCS8EncodedKeySpec spec = new PKCS8EncodedKeySpec(decoded);
        java.security.KeyFactory kf = java.security.KeyFactory.getInstance("Ed25519");
        PrivateKey privateKey = kf.generatePrivate(spec);
        return new ProofCryptoService(privateKey, keyId);
    }

    @Bean
    @Profile("test")
    public KeyPair testKeyPair() throws Exception {
        return ProofCryptoService.generateEphemeralKeyPair();
    }

    @Bean
    @Profile("test")
    public ProofCryptoService testProofCryptoService(
            @Value("${finguard.crypto.ed25519.key-id:finguard-ed25519-key-1}") String keyId,
            KeyPair testKeyPair) throws Exception {
        return new ProofCryptoService(testKeyPair.getPrivate(), keyId);
    }

    @Bean
    @Profile("test")
    public PublicKey testPublicKey(KeyPair testKeyPair) {
        return testKeyPair.getPublic();
    }
}
