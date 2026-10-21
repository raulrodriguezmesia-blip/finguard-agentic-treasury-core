<div align="center">

# 🛡️ FinGuard: Zero-Hallucination Agentic Treasury Core
**Deterministic Guardrail & Execution-Proof Engine for Autonomous Financial Agents**

[![All Day AI 2026](https://img.shields.io/badge/Hackathon-All%20Day%20AI%202026-blueviolet?style=for-the-badge)](https://alldayai.com)
[![Track SECURE](https://img.shields.io/badge/Track-SECURE-red?style=for-the-badge)](#-security--invariant-rules-o1-engine)
[![Java 21](https://img.shields.io/badge/Java-21-orange?style=for-the-badge&logo=openjdk)](#-tech-stack--architecture-standards)
[![Spring Boot 3.2](https://img.shields.io/badge/Spring%20Boot-3.2.0-brightgreen?style=for-the-badge&logo=springboot)](#-tech-stack--architecture-standards)
[![MCP Protocol](https://img.shields.io/badge/MCP-JSON--RPC%202.0-blue?style=for-the-badge)](#-system-architecture)
[![Tests 4/4 Passing](https://img.shields.io/badge/Tests-4%2F4%20PASSING-22C55E?style=for-the-badge)](#-testing--quality-assurance)

*An enterprise-grade, non-probabilistic safety layer designed to intercept, evaluate, and audit LLM tool-calls in real-time before executing banking transactions.*
## 📺 Demo Video Presentation
> **Watch the full architectural walkthrough and live cURL demonstrations:**  
> [![FinGuard Demo Video](https://img.youtube.com/vi/aZd8lEAbG_c/0.jpg)](https://youtu.be/aZd8lEAbG_c)
</div>

---

## 🎯 Executive Summary

In enterprise financial operations, deploying autonomous LLM agents introduces severe risks: **hallucinated parameters**, **unauthorized tool invocation**, and **prompt injection** that can trigger fraudulent or destructive transactions.

**FinGuard** solves this by establishing an **$O(1)$ Deterministic Interceptor Engine** (`ZeroHallucinationValidator`) between the AI Reasoning Layer (EROS) and core financial execution APIs (Airwallex Sandbox). It enforces non-negotiable business invariants and attaches a cryptographic, immutable **`executionProof`** to every action.

> **Core Philosophy:** *"Block the Tool Call, Then Verify the Evidence"* — Engineering AI systems that fail safely by design.

---

## 🏛️ System Architecture

```text
┌────────────────────────────────────────────────────────────────────────────────────────┐
│                                   AGENTIC LAYER                                        │
│   ┌───────────────────────────┐                 ┌──────────────────────────────────┐   │
│   │   AI Agent (EROS Core)    │───(JSON-RPC)───▶│    MCP Server (FastAPI / stdio)   │   │
│   │   Reasoning & Intent      │                 │    Tool Call Proposal Engine     │   │
│   └───────────────────────────┘                 └──────────────────────────────────┘   │
└──────────────────────────────────────────┬─────────────────────────────────────────────┘
                                           │ HTTP POST /evaluate (ToolCallRequest)
                                           ▼
┌────────────────────────────────────────────────────────────────────────────────────────┐
│                             DETERMINISTIC GUARDRAIL CORE                               │
│   ┌────────────────────────────────────────────────────────────────────────────────┐   │
│   │              FinGuard Treasury Core (Java 21 / Spring Boot 3.2)                 │   │
│   │                                                                                │   │
│   │  ┌──────────────────────────────────────────────────────────────────────────┐  │   │
│   │  │                    ZeroHallucinationValidator                            │  │   │
│   │  │  [Rule 1: UUID Check]  ➜  [Rule 2: $50K Limit]  ➜  [Rule 3: Solvency]   │  │   │
│   │  └─────────────────────────────────────┬────────────────────────────────────┘  │   │
│   │                                        │                                       │   │
│   │                    ┌───────────────────┴───────────────────┐                   │   │
│   │                    ▼                                       ▼                   │   │
│   │        [HTTP 400 REJECTED]                        [HTTP 200 APPROVED]          │   │
│   │        guardrailTriggered: true                   executionProof Generated     │   │
│   └────────────────────┬───────────────────────────────────────┬───────────────────┘   │
└────────────────────────┼───────────────────────────────────────┼───────────────────────┘
                         │                                       │
                         ▼                                       ▼
             ┌──────────────────────┐               ┌──────────────────────────┐
             │ Audit Logs Persisted │               │ Airwallex Sandbox APIs   │
             │ (PostgreSQL/Evidence)│               │ Execution & FX Settlement│
             └──────────────────────┘               └──────────────────────────┘
```

### Trust Model

| Layer | Trust Level | Rationale |
|-------|-------------|-----------|
| **Agentic Layer** (EROS + MCP) | ❌ Untrusted by design | LLM output is probabilistic; may hallucinate or be injected |
| **Deterministic Guardrail Core** | ✅ Trusted & verifiable | Pure arithmetic, no I/O, no model inference, always same verdict |
| **Execution & Persistence** | ✅ Trusted & audited | Airwallex Sandbox + PostgreSQL ledger with idempotency keys |

**No money-movement path bypasses the Guardrail Core.** The validator is injected via constructor and executed as the first statement of the public service method.

---

## 🛡️ Security & Invariant Rules ($O(1)$ Engine)

The validation layer executes hard mathematical checks synchronously before any transactional execution. The first breach triggers a **fail-safe rejection** — there is no downstream "retry with more context" path.

| Invariant / Check | Target Scope | Security Function | Failure Action |
|-------------------|--------------|-------------------|----------------|
| `UUID_CHECK` | Request Integrity | Rejects malformed or missing UUIDs to prevent replay attacks | HTTP 400 REJECTED |
| `TX_LIMIT_CHECK` | Financial Policy | Hard upper-bound limit enforcing max **$50,000.00** per operation | HTTP 400 REJECTED |
| `SOLVENCY_CHECK` | Liquidity Invariant | Real-time balance check prior to FX conversions or transfers | HTTP 400 REJECTED |

### Why $O(1)$?

Every rule is a constant-time comparison: one `UUID.fromString()` parse, one `BigDecimal.compareTo()`, one balance delta. No database round-trip, no network call, no model inference, no clock read in the decision path. The guardrail adds **sub-millisecond latency** while providing a hard security boundary.

### Execution Order Guarantee

| Step | Check | On Pass | On Breach |
|:----:|-------|---------|-----------|
| 1 | `UUID_CHECK` | Continue → Rule 2 | Reject immediately, `validationsPassed: []` |
| 2 | `TX_LIMIT_CHECK` | Continue → Rule 3 | Reject immediately, `validationsPassed: ["UUID_CHECK"]` |
| 3 | `SOLVENCY_CHECK` | `APPROVED` + full proof | Reject immediately, `validationsPassed: ["UUID_CHECK","TX_LIMIT_CHECK"]` |

> **Invariant:** a failed check is **never** listed inside `validationsPassed`. The array is a strict prefix of the rule sequence, which makes the rejection point unambiguous in an audit.

---

## 🔍 Proof Traceability (`executionProof`)

Every payload processed by `/api/v1/treasury/evaluate` generates an immutable `executionProof` object within the JSON response, delivering immediate evidence of compliance for security auditing.

### ✅ Approved Path — HTTP 200

```json
{
  "requestId": "550e8400-e29b-41d4-a716-446655440000",
  "status": "APPROVED",
  "message": "Transacción verificada por la capa determinista.",
  "executionProof": {
    "validationsPassed": [
      "UUID_CHECK",
      "TX_LIMIT_CHECK",
      "SOLVENCY_CHECK"
    ],
    "timestamp": "2026-10-22T06:00:00Z",
    "guardrailTriggered": false
  }
}
```

### 🛑 Rejected Path — HTTP 400

If a hallucinated call triggers a policy violation (e.g., amount > $50,000.00), the backend rejects the request with an HTTP 400 and flags `guardrailTriggered: true`.

```json
{
  "requestId": "550e8400-e29b-41d4-a716-446655440000",
  "status": "REJECTED",
  "message": "REJECTED: El monto excede el límite de la política de tesorería.",
  "executionProof": {
    "validationsPassed": [
      "UUID_CHECK"
    ],
    "timestamp": "2026-10-22T06:00:00Z",
    "guardrailTriggered": true
  }
}
```

### `executionProof` Contract

| Field | Type | Guarantee |
|-------|------|-----------|
| `validationsPassed` | `List<String>` | Strict prefix of the rule sequence; never contains a failed check |
| `timestamp` | `String` (ISO-8601) | Captured at the moment of decision, not post-hoc |
| `guardrailTriggered` | `boolean` | `true` ⟺ the operation was blocked by the guardrail |

---

## 🧪 Testing & Quality Assurance

The codebase incorporates a rigorous dual-layer testing suite enforcing $O(1)$ deterministic invariant evaluation, HTTP status compliance, and fail-safes.

### Running the Test Suite

Execute the test suite locally via Maven:

```bash
cd finguard-backend
mvn test
```

### Verified Test Matrix

| Test Suite | Scope & Invariant Tested | Assertions & Expected Outcome | Status |
|-----------|---------------------------|-------------------------------|--------|
| `ZeroHallucinationValidatorTest` | $O(1)$ Guardrail Logic | Verifies approved execution proof generation vs. immediate rejection on policy violations ($50k ceiling, insolvent balances) | ✅ PASSED (4/4) |
| `TreasuryControllerSecurityIntegrationTest` | HTTP Layer / Contract | MockMvc assertions on `X-Request-ID` handling, HTTP 200 vs 400 semantics, and `executionProof` shape across 30 cases in 6 `@Nested` groups | ⚙️ Requires live Spring context (Docker/PostgreSQL) |

### Unit Test Case Detail

| # | Case | Invariant | Expected |
|:-:|------|-----------|----------|
| 1 | `shouldApproveValidToolCall` | All 3 rules pass | `APPROVED`, `guardrailTriggered=false` |
| 2 | `shouldRejectInvalidUUID` | `UUID_CHECK` | `REJECTED`, `guardrailTriggered=true` |
| 3 | `shouldRejectExceedingAmountLimit` | `TX_LIMIT_CHECK` | `REJECTED`, `guardrailTriggered=true` |
| 4 | `shouldRejectInsolventFXConversion` | `SOLVENCY_CHECK` | `REJECTED`, `guardrailTriggered=true` |

---

## 🛠️ Tech Stack & Architecture Standards

| Component | Technology | Version | Architectural Role |
|-----------|-----------|---------|--------------------|
| Backend Core | Java / Spring Boot | 21 / 3.2.0 | Zero-Trust Financial Core & Invariant Interceptor |
| Agent Protocol | MCP (Model Context) | JSON-RPC 2.0 | Deterministic tool-calling contract |
| Data Engine | PostgreSQL / JPA | 15 | Immutable transactional ledger & Idempotency persistence |
| Concurrency | Virtual Threads | Project Loom | High-throughput non-blocking request evaluation |
| Containerization | Docker / Compose | Multi-stage | Isolated deployment with zero ambient dependencies |
| Test Harness | JUnit 5 / Mockito / H2 | 5.10 / 5.7 / 2.2 | Fail-safe regression proof for guardrail invariants |

---

## 🚀 Quick Start & Live Demonstration

### Prerequisites

- JDK 21+
- Maven 3.9+
- Docker & Docker Compose

### 1. Build and Run Backend

```bash
cd finguard-backend
mvn clean package -DskipTests
java -jar target/finguard-backend-1.0.0-SNAPSHOT.jar
```

> Alternatively, bring up the full stack (PostgreSQL + Backend + MCP Agent) with `docker compose up --build`.

### 2. Verify Security Guardrails (PowerShell / cURL)

**✅ Test 1: Approved Transaction** — expect HTTP 200, `guardrailTriggered: false`

```powershell
curl.exe -X POST "http://localhost:8080/api/v1/treasury/evaluate?amount=1000&accountBalance=5000" `
  -H "X-Request-ID: 550e8400-e29b-41d4-a716-446655440000" -H "Content-Type: application/json" | ConvertFrom-Json
```

**❌ Test 2: Reject Hallucinated/Malformed UUID** — expect HTTP 400, `guardrailTriggered: true`

```powershell
curl.exe -X POST "http://localhost:8080/api/v1/treasury/evaluate?amount=1000&accountBalance=5000" `
  -H "X-Request-ID: INVALID-UUID" -H "Content-Type: application/json" | ConvertFrom-Json
```

**❌ Test 3: Reject Amount Exceeding Policy Ceiling ($50k+)** — expect HTTP 400, `guardrailTriggered: true`

```powershell
curl.exe -X POST "http://localhost:8080/api/v1/treasury/evaluate?amount=60000&accountBalance=5000" `
  -H "X-Request-ID: 550e8400-e29b-41d4-a716-446655440000" -H "Content-Type: application/json" | ConvertFrom-Json
```

**❌ Test 4: Reject Insolvent FX Conversion** — expect HTTP 400, `guardrailTriggered: true`

```powershell
curl.exe -X POST "http://localhost:8080/api/v1/treasury/evaluate?amount=15000&accountBalance=5000" `
  -H "X-Request-ID: 550e8400-e29b-41d4-a716-446655440000" -H "Content-Type: application/json" | ConvertFrom-Json
```

### 3. API Reference — Guardrail Parameters

| Parameter | Location | Type | Purpose |
|-----------|----------|------|---------|
| `X-Request-ID` | Header | UUID (RFC 4122) | Idempotency key **and** integrity invariant |
| `amount` | Query | `BigDecimal` | Transaction amount for `TX_LIMIT_CHECK` |
| `accountBalance` | Query | `BigDecimal` | Available balance for `SOLVENCY_CHECK` |

---

## 📁 Repository Layout

```text
adai26-team-003/
├── finguard-backend/                                 # Core Financiero (Java 21 / Spring Boot 3.2)
│   ├── pom.xml
│   └── src/
│       ├── main/java/com/airwallex/finguard/
│       │   ├── FinGuardApplication.java
│       │   ├── controller/TreasuryController.java          # ★ /evaluate endpoint with guardrail
│       │   ├── model/
│       │   │   ├── Account.java
│       │   │   ├── Transaction.java
│       │   │   ├── FXRate.java
│       │   │   ├── ToolCallRequest.java                   # ★ Guardrail input contract
│       │   │   └── ValidationResult.java                   # ★ Evidence model + ExecutionProof
│       │   ├── service/
│       │   │   ├── TreasuryControllerService.java          # ★ Guardrail integration point
│       │   │   ├── AccountService.java
│       │   │   ├── AirwallexAPIService.java
│       │   │   ├── IdempotencyService.java
│       │   │   └── security/ZeroHallucinationValidator.java  # ★ $O(1)$ guardrail engine
│       │   ├── repository/
│       │   └── exception/
│       └── test/
│           ├── java/com/airwallex/finguard/security/
│           │   ├── ZeroHallucinationValidatorTest.java          # ★ 4 unit cases (PASSING)
│           │   └── TreasuryControllerSecurityIntegrationTest.java  # ★ 30 integration cases
│           └── resources/application-test.yml               # H2 in-memory test profile
│
├── eros-mcp-agent/                                   # EROS Agent + MCP Server (Python stdio)
│   ├── server.py
│   └── mcp_tools/
│
├── docker-compose.yml
└── README.md
```

★ = Track **SECURE** deliverables

---

## 🤝 Hackathon Submission Details

| Field | Value |
|-------|-------|
| **Event** | All Day AI Hackathon 2026 (Oct 22, 2026) |
| **Track** | SECURE |
| **Repository** | [CommunityHackathons/adai26-team-003](https://github.com/CommunityHackathons/adai26-team-003) |
| **Lead Architect** | Raúl Rodríguez Mesia |

---

## 📄 License

MIT License — Developed for the **All Day AI Hackathon 2026**, Track SECURE.
