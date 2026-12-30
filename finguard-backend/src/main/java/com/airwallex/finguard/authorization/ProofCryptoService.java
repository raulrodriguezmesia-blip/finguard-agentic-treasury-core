package com.airwallex.finguard.authorization;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Objects;
import java.util.UUID;

/**
 * Servicio de criptografía para pruebas de autorización.
 * 
 * Proporciona:
 * - Canonización determinista del payload
 * - Cálculo de proofHash (SHA-256)
 * - Firma Ed25519
 * - Verificación de firma Ed25519
 * 
 * Un auditor externo solo necesita la clave pública correspondiente a keyId
 * para verificar la firma y la continuidad de la cadena.
 */
public class ProofCryptoService {

    public static final String GENESIS_HASH = "GENESIS";
    public static final String SIGNING_ALG = "Ed25519";

    private final PrivateKey privateKey;
    private final String keyId;

    public ProofCryptoService(PrivateKey privateKey, String keyId) {
        this.privateKey = Objects.requireNonNull(privateKey, "privateKey must not be null");
        this.keyId = Objects.requireNonNull(keyId, "keyId must not be null");
    }

    /**
     * Genera un par de claves Ed25519 efímero (útil para tests).
     */
    public static KeyPair generateEphemeralKeyPair() throws GeneralSecurityException {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("Ed25519");
        return kpg.generateKeyPair();
    }

    /**
     * Canoniza el payload de forma determinista.
     * Usa escape de campos para evitar colisiones si reason contiene '|' o '\n'.
     */
    public String canonicalize(UUID proofId, UUID authorizationId, String actionHash,
                              AuthorizationDecision decision, String reason,
                              String policyVersion, Instant evaluatedAt,
                              String previousProofHash) {
        return String.join("|",
            "v1",
            proofId.toString(),
            // Debe coincidir EXACTAMENTE con AuthorizationProofEntity.canonicalPayload(),
            // que serializa authorizationId NULL como "". Sin esta normalización el
            // auditor recalcula un hash distinto y la prueba deja de ser verificable.
            authorizationId != null ? authorizationId.toString() : "",
            actionHash.toLowerCase(),
            decision.name(),
            escapeField(reason),
            escapeField(policyVersion),
            evaluatedAt.toString(),
            previousProofHash
        );
    }

    /**
     * Calcula el proofHash (SHA-256 en hex minúsculas) sobre el payload canónico.
     */
    public String computeProofHash(String canonicalPayload) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hashBytes = digest.digest(canonicalPayload.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hashBytes);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }

    /**
     * Firma los bytes del proofHash con Ed25519.
     * Devuelve la firma en Base64.
     */
    public String signProofHashHex(String proofHashHex) {
        try {
            byte[] hashBytes = HexFormat.of().parseHex(proofHashHex);
            Signature signer = Signature.getInstance(SIGNING_ALG);
            signer.initSign(privateKey);
            signer.update(hashBytes);
            byte[] sigBytes = signer.sign();
            return Base64.getEncoder().encodeToString(sigBytes);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Failed to sign proof hash with Ed25519", e);
        }
    }

    /**
     * Verifica la firma Ed25519 sobre el proofHash.
     * Un auditor externo usa este método con la clave pública correspondiente a keyId.
     */
    public boolean verifySignature(String proofHashHex, String base64Signature, PublicKey publicKey) {
        try {
            byte[] hashBytes = HexFormat.of().parseHex(proofHashHex);
            byte[] sigBytes = Base64.getDecoder().decode(base64Signature);
            Signature verifier = Signature.getInstance(SIGNING_ALG);
            verifier.initVerify(publicKey);
            verifier.update(hashBytes);
            return verifier.verify(sigBytes);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            return false;
        }
    }

    /**
     * Canoniza, calcula proofHash y firma en un solo paso.
     * Devuelve un SignedProofMaterial listo para persistir.
     */
    public SignedProofMaterial sign(UUID proofId, UUID authorizationId, String actionHash,
                                   AuthorizationDecision decision, String reason,
                                   String policyVersion, Instant evaluatedAt,
                                   String previousProofHash) {
        String canonical = canonicalize(proofId, authorizationId, actionHash, decision,
                                       reason, policyVersion, evaluatedAt, previousProofHash);
        String proofHash = computeProofHash(canonical);
        String signature = signProofHashHex(proofHash);
        return new SignedProofMaterial(proofHash, signature, keyId, SIGNING_ALG);
    }

    private static String escapeField(String value) {
        return value
            .replace("\\", "\\\\")
            .replace("|", "\\|")
            .replace("\n", "\\n")
            .replace("\r", "\\r");
    }

    /**
     * Material firmado listo para persistir en AuthorizationProofEntity.
     */
    public record SignedProofMaterial(String proofHash, String signature,
                                     String keyId, String signingAlg) {}
}
