package com.airwallex.finguard.authorization;

/**
 * Veredictos de verificación en tiempo de ejecución.
 * 
 * ALLOW    -> la autorización sigue vigente, la acción puede ejecutarse
 * DENY     -> la autorización no es válida (revocada, expirada, hash no coincide, etc.)
 * ESCALATE -> incertidumbre; requiere revisión humana
 */
public enum AuthorizationDecision {
    ALLOW,
    DENY,
    ESCALATE
}
