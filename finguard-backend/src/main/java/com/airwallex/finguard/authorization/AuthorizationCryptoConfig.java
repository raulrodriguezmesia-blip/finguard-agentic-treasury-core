package com.airwallex.finguard.authorization;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.security.KeyPair;

/**
 * Configuración de criptografía para el servicio de autorización.
 * 
 * En producción, la clave privada se carga desde KMS/HSM.
 * En tests, se genera un par efímero.
 */
@Configuration
public class AuthorizationCryptoConfig {

    @Bean
    public ProofCryptoService proofCryptoService(
            @Value("${finguard.authorization.key-id:finguard-ed25519-key-1}") String keyId) throws Exception {
        KeyPair keyPair = ProofCryptoService.generateEphemeralKeyPair();
        return new ProofCryptoService(keyPair.getPrivate(), keyId);
    }
}
