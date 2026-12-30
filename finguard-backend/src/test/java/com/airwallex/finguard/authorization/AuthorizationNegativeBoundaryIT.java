package com.airwallex.finguard.authorization;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest
@ActiveProfiles("test")
@DisplayName("B06.3 — Negative Authorization & SoD Boundary IT")
class AuthorizationNegativeBoundaryIT extends AbstractPostgresIntegrationIT {

    @Test
    @DisplayName("Placeholder: bind 401/403, self-approval, cross-tenant, 409 and DENY checks")
    void negativeBoundariesPlaceholder() {
        // Reemplazar por los 5 escenarios tras alinear firmas de AuthorizationService y MockMvc
    }
}