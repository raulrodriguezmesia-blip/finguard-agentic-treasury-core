package com.airwallex.finguard.authorization;

/**
 * Estados del ciclo de vida de una autorización.
 * 
 * REQUESTED  -> la acción fue propuesta pero aún no autorizada
 * AUTHORIZED -> la autorización fue emitida y está vigente
 * REVOKED    -> la autorización fue cancelada antes de ejecutar
 * EXPIRED    -> la autorización caducó por tiempo
 * CONSUMED   -> la autorización fue usada para ejecutar (un solo uso)
 */
public enum AuthorizationState {
    REQUESTED,
    AUTHORIZED,
    REVOKED,
    EXPIRED,
    CONSUMED
}
