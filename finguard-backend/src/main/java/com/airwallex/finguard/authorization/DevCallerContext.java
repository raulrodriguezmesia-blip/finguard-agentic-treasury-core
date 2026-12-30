package com.airwallex.finguard.authorization;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * Implementación de desarrollo de CallerContext.
 * 
 * Activa solo con property finguard.dev.caller-context.enabled=true.
 * En perfil prod, el guardia de arranque impide que se use.
 */
@Component
@Profile("dev")
@ConditionalOnProperty(name = "finguard.dev.caller-context.enabled", havingValue = "true", matchIfMissing = true)
public class DevCallerContext implements CallerContext {

    @Value("${finguard.dev.caller-context.agent-id:dev-agent}")
    private String agentId;

    @Value("${finguard.dev.caller-context.tenant:dev-tenant}")
    private String tenant;

    @Override
    public String getAgentId() { return agentId; }

    @Override
    public String getTenant() { return tenant; }
}
