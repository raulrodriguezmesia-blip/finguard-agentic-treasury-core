package com.airwallex.finguard.authorization;

/**
 * Contexto del llamante (provisional hasta que exista identidad real).
 * 
 * Implementación de desarrollo con valores configurables.
 * En producción, debe sustituirse por identidad real (OAuth2/mTLS).
 * 
 * Guardia de arranque: si el perfil es prod y está activa la implementación
 * de desarrollo, la aplicación NO debe arrancar.
 */
public interface CallerContext {
    String getAgentId();
    String getTenant();
}
