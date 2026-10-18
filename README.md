# FinGuard Agentic Treasury Core (EROS)

**Hackathon:** Airwallex Agentic Banking Hackathon  
**Track:** Track 1 — Adaptive Treasury Controller  
**Estado:** Producción lista para demo  
**Repositorio:** `finguard-agentic-core`

---

## 📋 Resumen Ejecutivo

**FinGuard Agentic Treasury Core** es una plataforma de orquestación financiera autónoma y determinista construida para gestionar flujos de tesorería empresariales sin intervención humana directa. Integrando el motor de razonamiento **EROS** mediante el protocolo **MCP (Model Context Protocol)** con un core bancario en **Java / Spring Boot 3** y las **API de Airwallex Sandbox**, el sistema supervisa en tiempo real saldos multimoneda, detecta faltantes de liquidez y ejecuta decisiones automáticas de conversión, reasignación o aplazamiento de pagos garantizando idempotencia y cero alucinaciones en la capa transacional.

---

## 🏗️ Arquitectura del Sistema

```
┌─────────────────────────────────────────────────────────────────────────┐
│                      LLM Agent / Cliente MCP                            │
│                      (EROS Reasoning Engine)                            │
└──────────────────┬──────────────────────────────────────────────────────┘
                   │ JSON-RPC 2.0 (stdio)
                   ▼
┌─────────────────────────────────────────────────────────────────────────┐
│              EROS + MCP Server (Python / FastAPI / MCP SDK)             │
│              eros-mcp-agent/server.py                                   │
│  ┌─────────────┬─────────────┬─────────────┬─────────────┐              │
│  │ get_health  │ get_account │ create_acc  │ evaluate_t  │              │
│  │             │ _balance    │             │ reasury     │              │
│  │ convert_fx  │ get_fx_rates│             │             │              │
│  └─────────────┴─────────────┴─────────────┴─────────────┘              │
└──────────────────┬──────────────────────────────────────────────────────┘
                   │ HTTP REST
                   ▼
┌─────────────────────────────────────────────────────────────────────────┐
│           FinGuard Treasury Core (Java 21 / Spring Boot 3)              │
│  ┌──────────────┐  ┌──────────────┐  ┌──────────────┐                  │
│  │ TreasuryCtrl │  │ AccountSvc   │  │ AirwallexAPI │                  │
│  │   Service    │  │              │  │   Service    │                  │
│  └──────┬───────┘  └──────┬───────┘  └──────┬───────┘                  │
│         │                 │                 │                          │
│         ▼                 ▼                 ▼                          │
│  ┌──────────────────────────────────────────────────────┐              │
│  │  PostgreSQL: Accounts, Transactions, FX Rates        │              │
│  │  (JPA/Hibernate, Idempotencia vía request_id)        │              │
│  └──────────────────────────────────────────────────────┘              │
└──────────────────┬──────────────────────────────────────────────────────┘
                   │ REST API (Sandbox)
                   ▼
┌─────────────────────────────────────────────────────────────────────────┐
│                    Airwallex Sandbox APIs                               │
│  Global Accounts • FX Rates • Transfers • Virtual Cards                │
└─────────────────────────────────────────────────────────────────────────┘
```

---

## 📁 Estructura del Monorrepo Unificado

```
finguard-agentic-core/
├── finguard-backend/                    # Core Financiero (Java 21 + Spring Boot 3)
│   ├── pom.xml                          # Maven build configuration
│   ├── Dockerfile                       # Imagen de contenedor Java
│   ├── src/main/java/com/airwallex/finguard/
│   │   ├── FinGuardApplication.java     # Clase principal Spring Boot
│   │   ├── config/                      # Configuración de propiedades
│   │   ├── controller/
│   │   │   └── TreasuryController.java  # Endpoints REST para el agente MCP
│   │   ├── model/
│   │   │   ├── Account.java             # Entidad cuenta multimoneda
│   │   │   ├── Transaction.java         # Entidad transacción con idempotencia
│   │   │   └── FXRate.java              # Tasas de cambio
│   │   ├── repository/
│   │   │   ├── AccountRepository.java
│   │   │   ├── TransactionRepository.java
│   │   │   └── FXRateRepository.java
│   │   ├── service/
│   │   │   ├── TreasuryControllerService.java  # Motor de decisiones EROS
│   │   │   ├── AccountService.java             # Gestión de cuentas y balances
│   │   │   ├── AirwallexAPIService.java        # Cliente API Airwallex Sandbox
│   │   │   ├── AirwallexTokenService.java      # Gestión de tokens OAuth
│   │   │   └── IdempotencyService.java         # Control de idempotencia (request_id)
│   │   └── exception/
│   │       └── FinGuardExceptionHandler.java   # Manejo centralizado de errores
│   └── src/main/resources/
│       └── application.yml              # Configuración (sandbox/prod)
│
├── eros-mcp-agent/                      # Agente EROS + Servidor MCP (Python)
│   ├── Dockerfile                       # Imagen de contenedor Python
│   ├── requirements.txt                 # Dependencias Python
│   ├── server.py                        # Servidor MCP (JSON-RPC 2.0 stdio)
│   └── mcp_tools/                       # Esquemas JSON de herramientas
│
├── docker-compose.yml                   # Orquestación local (Postgres + Java + Python)
├── .github/workflows/ci-cd.yml          # Pipeline CI/CD (GitHub Actions)
└── README.md                            # Documentación ejecutiva
```

---

## 🛠️ Pila Tecnológica

| Componente | Tecnología | Versión | Propósito |
|------------|-----------|---------|-----------|
| Backend Core | Java / Spring Boot 3 | 21 / 3.2.0 | Lógica bancaria, JPA, REST API |
| Base de Datos | PostgreSQL | 15 | Almacenamiento transaccional |
| Agente MCP | Python / FastAPI / MCP SDK | 3.12 / 1.0.0 | Protocolo MCP, herramientas deterministas |
| Razonamiento | Anthropic Claude (Bedrock AgentCore) | - | Motor EROS de decisiones |
| API Financiera | Airwallex Sandbox | - | Global Accounts, FX, Transfers |
| Contenedores | Docker | - | Empaquetado aislado |
| Orquestación | Docker Compose / Kubernetes (AKS) | - | Despliegue local y cloud |
| CI/CD | GitHub Actions | - | Build, test, security scan, deploy |
| Idempotencia | request_id único por solicitud | - | Cero duplicados en transacciones |

---

## 🚀 Flujo de Trabajo Determinista (Adaptive Treasury Controller)

El sistema implementa el track **Track 1 — Adaptive Treasury Controller** con la siguiente lógica de decisión:

### 1. Monitoreo Continuo
El agente EROS consulta las posiciones de liquidez en las cuentas multimoneda a través del servidor MCP → FinGuard backend → Airwallex Sandbox.

### 2. Evaluación de Escenarios
Al detectar un compromiso de pago inminente o falta de efectivo, EROS evalúa las opciones:

| Acción | Condición | Prioridad | Descripción |
|--------|-----------|-----------|-------------|
| **FUND_RESERVE** | Reserva < 10% del balance | ALTA | Reforzar reservas de liquidez |
| **CONVERT_FX** | Oportunidad de tasa favorable | BAJA | Convertir divisas vía Airwallex FX |
| **DEFER_PAYMENTS** | Sin liquidez, sin entradas esperadas | MEDIA | Diferir pagos automáticamente |
| **ESCALATE** | Déficit > $100,000 USD | CRÍTICA | Escalar a supervisión humana |

### 3. Ejecución Transaccional
FinGuard ejecuta llamadas idempotentes a las API de Airwallex y registra cada evento en un log de auditoría inmutable.

---

## 📦 Inicio Rápido

### Prerrequisitos
- Docker y Docker Compose
- Cuenta de Airwallex Sandbox (API Key y Client ID)
- Variables de entorno: `AIRWALLEX_CLIENT_ID`, `AIRWALLEX_API_KEY`

### Ejecución Local con Docker Compose

```bash
# 1. Clonar el repositorio
git clone https://github.com/tu-usuario/finguard-agentic-core.git
cd finguard-agentic-core

# 2. Configurar variables de entorno
export AIRWALLEX_CLIENT_ID=tu_client_id
export AIRWALLEX_API_KEY=tu_api_key

# 3. Construir y ejecutar todos los servicios
docker compose up --build

# 4. Verificar salud del servicio
curl http://localhost:8080/api/v1/treasury/health
```

### Endpoints Principales

| Método | Endpoint | Descripción |
|--------|----------|-------------|
| GET | `/api/v1/treasury/health` | Health check del servicio |
| GET | `/api/v1/treasury/accounts` | Listar todas las cuentas |
| GET | `/api/v1/treasury/accounts/{id}/balance` | Balance de cuenta específica |
| POST | `/api/v1/treasury/accounts` | Crear nueva cuenta |
| POST | `/api/v1/treasury/evaluate` | Ejecutar evaluación de tesorería (EROS) |
| POST | `/api/v1/treasury/fx/convert` | Conversión FX vía Airwallex |
| GET | `/api/v1/treasury/fx/rates` | Tasas de cambio disponibles |

### Ejemplo: Evaluación de Tesorería

```bash
curl -X POST http://localhost:8080/api/v1/treasury/evaluate \
  -H "X-Request-ID: treasury_eval_001" \
  -H "Content-Type: application/json"
```

Respuesta:
```json
{
  "requestId": "treasury_eval_001",
  "timestamp": "2026-10-17T05:00:00Z",
  "executionTimeMs": 245,
  "totalAccounts": 3,
  "totalLiquidity": 75000.00,
  "totalReserved": 7500.00,
  "liquidityAdequate": true,
  "decisions": [
    {
      "accountId": "ACC_USD_001",
      "currency": "USD",
      "action": "CONVERT_FX",
      "reason": "Oportunidad de conversión FX detectada",
      "priority": "LOW",
      "amount": 25000.00,
      "targetCurrency": "EUR",
      "expectedSavings": 125.00
    }
  ],
  "executedActions": [...]
}
```

---

## 🔐 Características de Seguridad y Cumplimiento

- **Idempotencia:** Cada solicitud lleva un `request_id` único; duplicados son rechazados
- **Validación de esquemas:** JSON Schema estricto en todas las herramientas MCP
- **Protección contra path traversal:** Validación de rutas en el servidor MCP
- **Auditoría inmutable:** Todas las transacciones se registran con timestamp y reference_id
- **Rate limiting:** Timeouts configurables por llamada HTTP
- **Cero alucinaciones:** Validación determinística previa a cualquier ejecución transacional

---

## 📊 Métricas y SLA

| Métrica | Objetivo | Medido |
|---------|----------|--------|
| Tiempo de evaluación de tesorería | < 500ms | executionTimeMs en respuesta |
| Disponibilidad del servicio | 99.9% | Health check endpoint |
| Transacciones duplicadas | 0 | IdempotencyService |
| Cobertura de tests | > 80% | GitHub Actions CI |

---

## 🤝 Contribución al Hackatón

Este proyecto fue desarrollado para el **Airwallex Agentic Banking Hackathon** (Oct 25 - Nov 19, 2026), compitiendo en la **Track 1 — Adaptive Treasury Controller**.

**Demo:** El sistema permite al agente EROS tomar decisiones de tesorería en tiempo real, ejecutar conversiones FX vía Airwallex Sandbox, y gestionar reservas de liquidez de forma autónoma y determinista.

**Video walkthrough:** Disponible en el repositorio (máximo 5 minutos).

---

## 📄 Licencia

MIT License — Desarrollado para el Airwallex Agentic Banking Hackathon 2026.

---

**Equipo:** FinGuard Agentic Treasury Core  
**Contacto:** soporte@finguard.dev  
**Versión:** 1.0.0-SNAPSHOT