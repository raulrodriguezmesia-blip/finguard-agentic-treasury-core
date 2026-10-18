package com.airwallex.finguard.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Servicio de control de idempotencia para el sistema FinGuard.
 * 
 * Garantiza que cada solicitud (identificada por request_id) se procese
 * exactamente una vez, evitando transacciones duplicadas en la capa bancaria.
 * 
 * Implementación en memoria para el MVP del hackatón.
 * En producción, usaría Redis o una tabla de base de datos dedicada.
 */
@Service
public class IdempotencyService {

    private static final Logger log = LoggerFactory.getLogger(IdempotencyService.class);

    // Almacena los request_ids procesados con su timestamp
    private final Map<String, IdempotencyRecord> processedRequests = new ConcurrentHashMap<>();

    // TTL de 24 horas para registros de idempotencia
    private static final long IDEMPOTENCY_TTL_HOURS = 24;

    /**
     * Verifica si un request_id ya fue procesado previamente.
     */
    public synchronized boolean isDuplicate(String requestId) {
        if (requestId == null || requestId.trim().isEmpty()) {
            return false;
        }

        cleanExpiredRecords();

        IdempotencyRecord record = processedRequests.get(requestId);
        if (record != null) {
            log.debug("RequestId duplicado detectado: {}", requestId);
            return true;
        }
        return false;
    }

    /**
     * Registra un request_id como procesado.
     */
    public synchronized void registerRequest(String requestId) {
        if (requestId == null || requestId.trim().isEmpty()) {
            return;
        }

        processedRequests.put(requestId, new IdempotencyRecord(
            requestId,
            Instant.now(),
            Instant.now().plusSeconds(IDEMPOTENCY_TTL_HOURS * 3600)
        ));

        log.debug("RequestId registrado: {}", requestId);
    }

    /**
     * Elimina registros expirados para evitar crecimiento ilimitado del mapa.
     */
    private synchronized void cleanExpiredRecords() {
        Instant now = Instant.now();
        processedRequests.entrySet().removeIf(entry ->
            entry.getValue().expiresAt().isBefore(now)
        );
    }

    /**
     * Obtiene el número de request_ids registrados actualmente.
     */
    public int getRegisteredCount() {
        cleanExpiredRecords();
        return processedRequests.size();
    }

    /**
     * Limpia todos los registros (útil para testing).
     */
    public void clearAll() {
        processedRequests.clear();
    }

    // Record interno para tracking de idempotencia
    private record IdempotencyRecord(
        String requestId,
        Instant processedAt,
        Instant expiresAt
    ) {}
}
