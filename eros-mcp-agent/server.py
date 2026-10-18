#!/usr/bin/env python3
"""
EROS + MCP Server for FinGuard Agentic Treasury Core.
Deterministic JSON-RPC 2.0 stdio-compliant MCP server for treasury operations.

Design Principles
-----------------
1. Strict JSON Schema per tool: every argument is typed, bounded, and
   `additionalProperties: false` — no ambiguity for LLM agents.
2. Unified response envelope (single-line JSON, deterministic key order):
   {
     "tool": "<tool_name>",
     "status": "SUCCESS" | "INVALID_INPUT" | "INTERNAL_ERROR",
     "execution_time_ms": 123.456,
     "data": { ... } | null,
     "error_details": { "code": "...", "message": "...", "field": "..." } | null
   }
3. Deterministic error contract:
   - SUCCESS:        the tool completed; `data` carries the payload.
   - INVALID_INPUT:  an argument failed schema/sanitization. No side effects.
   - INTERNAL_ERROR: unexpected failure (environment, I/O, transport).
4. All FinGuard backend calls go through HTTP to the Java Spring Boot service.
5. Idempotency: every tool call generates a request_id for idempotent execution.

Author: Kilo Engineering Agent
"""

from __future__ import annotations

import asyncio
import json
import logging
import os
import re
import time
import uuid
from dataclasses import dataclass, field
from typing import Any, Awaitable, Callable, Dict, List, Optional, Set

import httpx
from mcp.server import Server
from mcp.server.stdio import stdio_server
from mcp.types import TextContent, Tool

# ---------------------------------------------------------------------------
# Configuration (env-var driven)
# ---------------------------------------------------------------------------

DEFAULT_FINGUARD_URL = os.environ.get("FINGUARD_BACKEND_URL", "http://finguard-backend:8080")
DEFAULT_REQUEST_TIMEOUT_S = 30


@dataclass(frozen=True)
class ToolContext:
    """Immutable runtime configuration shared by all tool handlers."""
    finguard_backend_url: str
    request_timeout_seconds: int = DEFAULT_REQUEST_TIMEOUT_S
    max_output_chars: int = 100_000


def build_context() -> ToolContext:
    """Materializes ToolContext from the environment."""
    return ToolContext(
        finguard_backend_url=os.environ.get("FINGUARD_BACKEND_URL", DEFAULT_FINGUARD_URL),
        request_timeout_seconds=int(
            os.environ.get("MCP_TIMEOUT_SECONDS", str(DEFAULT_REQUEST_TIMEOUT_S))
        ),
    )


CONTEXT: ToolContext = build_context()

logging.basicConfig(
    level=os.environ.get("MCP_LOG_LEVEL", "INFO").upper(),
    format="%(asctime)s %(levelname)s %(name)s :: %(message)s",
)
logger = logging.getLogger("eros-mcp-agent")

server = Server("eros-mcp-agent")

# ---------------------------------------------------------------------------
# Deterministic response envelope + error model
# ---------------------------------------------------------------------------

STATUS_SUCCESS = "SUCCESS"
STATUS_INVALID_INPUT = "INVALID_INPUT"
STATUS_INTERNAL_ERROR = "INTERNAL_ERROR"


class ToolError(Exception):
    """Expected, deterministic failure -> maps to INVALID_INPUT."""

    def __init__(self, code: str, message: str, field_name: Optional[str] = None) -> None:
        super().__init__(message)
        self.code = code
        self.message = message
        self.field_name = field_name


@dataclass(frozen=True)
class _ProcOutput:
    status_code: int
    body: str


def _envelope(
    tool: str,
    status: str,
    started_ns: int,
    data: Optional[Dict[str, Any]] = None,
    error: Optional[ToolError] = None,
    error_details: Optional[Dict[str, Any]] = None,
) -> Dict[str, Any]:
    """Builds the unified JSON response (deterministic key order)."""
    if error_details is None and error is not None:
        error_details = {"code": error.code, "message": error.message}
        if error.field_name is not None:
            error_details["field"] = error.field_name
    return {
        "tool": tool,
        "status": status,
        "execution_time_ms": round(
            (time.perf_counter_ns() - started_ns) / 1_000_000.0, 3
        ),
        "data": data,
        "error_details": error_details,
    }


def _to_content(envelope: Dict[str, Any]) -> List[TextContent]:
    """Wraps the envelope into MCP content items."""
    text = json.dumps(envelope, ensure_ascii=False, separators=(",", ":"))
    return [TextContent(type="text", text=text)]


def _tail(text: str, limit: int) -> str:
    """Bounds output size deterministically."""
    if len(text) <= limit:
        return text
    return "[truncated]" + text[-limit:]


# ---------------------------------------------------------------------------
# HTTP client for FinGuard backend communication
# ---------------------------------------------------------------------------

class FinGuardClient:
    """HTTP client for communicating with the FinGuard Java backend."""

    def __init__(self, base_url: str, timeout: int):
        self.base_url = base_url.rstrip("/")
        self.timeout = timeout
        self._client: Optional[httpx.AsyncClient] = None

    async def _get_client(self) -> httpx.AsyncClient:
        if self._client is None or self._client.is_closed:
            self._client = httpx.AsyncClient(
                base_url=self.base_url,
                timeout=httpx.Timeout(self.timeout),
            )
        return self._client

    async def get(self, path: str, params: Optional[Dict[str, Any]] = None) -> Dict[str, Any]:
        client = await self._get_client()
        response = await client.get(path, params=params)
        response.raise_for_status()
        return response.json()

    async def post(self, path: str, json_body: Optional[Dict[str, Any]] = None,
                   headers: Optional[Dict[str, str]] = None) -> Dict[str, Any]:
        client = await self._get_client()
        response = await client.post(path, json=json_body, headers=headers)
        response.raise_for_status()
        return response.json()

    async def close(self):
        if self._client and not self._client.is_closed:
            await self._client.aclose()


FIN_GUARD_CLIENT: Optional[FinGuardClient] = None


async def get_finguard_client() -> FinGuardClient:
    global FIN_GUARD_CLIENT
    if FIN_GUARD_CLIENT is None:
        FIN_GUARD_CLIENT = FinGuardClient(
            CONTEXT.finguard_backend_url,
            CONTEXT.request_timeout_seconds,
        )
    return FIN_GUARD_CLIENT


# ---------------------------------------------------------------------------
# Input validation + sanitization
# ---------------------------------------------------------------------------

_SAFE_ACCOUNT_ID_RE = re.compile(r"^[A-Za-z0-9_\-]{1,100}$")
_SAFE_CURRENCY_RE = re.compile(r"^[A-Z]{3}$")
_SAFE_AMOUNT_RE = re.compile(r"^\d+(\.\d{1,2})?$")


def _reject_unknown_args(args: Dict[str, Any], allowed: Set[str]) -> None:
    unknown = sorted(set(args) - allowed)
    if unknown:
        raise ToolError(
            "UNEXPECTED_ARGUMENT",
            f"Unexpected argument(s) {unknown}; allowed: {sorted(allowed) or 'none'}",
            unknown[0] if unknown else None,
        )


def _validate_required_string(value: Any, field_name: str, max_length: int) -> str:
    if value is None:
        raise ToolError("MISSING_REQUIRED_ARGUMENT", f"Missing required argument '{field_name}'", field_name)
    return _validate_optional_string(value, field_name, max_length, allow_empty=False)


def _validate_optional_string(value: Any, field_name: str, max_length: int,
                              allow_empty: bool = True) -> str:
    if value is None:
        return ""
    if not isinstance(value, str):
        raise ToolError("TYPE_MISMATCH", f"Argument '{field_name}' must be a string", field_name)
    if not allow_empty and not value:
        raise ToolError("EMPTY_ARGUMENT", f"Argument '{field_name}' must be a non-empty string", field_name)
    if len(value) > max_length:
        raise ToolError("ARGUMENT_TOO_LONG", f"Argument '{field_name}' exceeds {max_length} characters", field_name)
    return value


def _validate_account_id(value: Any) -> str:
    raw = _validate_required_string(value, "account_id", 100)
    if not _SAFE_ACCOUNT_ID_RE.match(raw):
        raise ToolError("INVALID_PATTERN", "account_id must be alphanumeric with underscores or hyphens", "account_id")
    return raw


def _validate_currency(value: Any) -> str:
    raw = _validate_required_string(value, "currency", 3)
    if not _SAFE_CURRENCY_RE.match(raw):
        raise ToolError("INVALID_PATTERN", "currency must be a 3-letter ISO 4217 code (e.g. USD, EUR)", "currency")
    return raw


def _validate_amount(value: Any) -> str:
    raw = _validate_required_string(value, "amount", 50)
    if not _SAFE_AMOUNT_RE.match(raw):
        raise ToolError("INVALID_PATTERN", "amount must be a positive number with up to 2 decimal places", "amount")
    return raw


# ---------------------------------------------------------------------------
# Tool definitions (strict JSON Schema, additionalProperties=false)
# ---------------------------------------------------------------------------

def _tool(name: str, description: str, schema: Dict[str, Any]) -> Tool:
    return Tool(name=name, description=description, inputSchema=schema)


TOOL_DEFINITIONS: List[Tool] = [
    _tool(
        "get_treasury_health",
        "Returns the health status of the FinGuard treasury backend service. Takes no arguments.",
        {"type": "object", "properties": {}, "additionalProperties": False},
    ),
    _tool(
        "get_all_accounts",
        "Retrieves all treasury accounts from FinGuard backend. Takes no arguments.",
        {"type": "object", "properties": {}, "additionalProperties": False},
    ),
    _tool(
        "get_account_balance",
        "Retrieves balance and liquidity position for a specific treasury account.",
        {
            "type": "object",
            "properties": {
                "account_id": {
                    "type": "string",
                    "description": "Treasury account ID (e.g. ACC_USD_001)",
                    "minLength": 1,
                    "maxLength": 100,
                },
            },
            "required": ["account_id"],
            "additionalProperties": False,
        },
    ),
    _tool(
        "create_account",
        "Creates a new treasury account with initial balance.",
        {
            "type": "object",
            "properties": {
                "account_id": {
                    "type": "string",
                    "description": "Unique account ID",
                    "minLength": 1,
                    "maxLength": 100,
                },
                "currency": {
                    "type": "string",
                    "description": "3-letter ISO 4217 currency code (e.g. USD, EUR)",
                    "minLength": 3,
                    "maxLength": 3,
                },
                "initial_balance": {
                    "type": "string",
                    "description": "Initial balance as decimal string (e.g. 10000.00)",
                    "minLength": 1,
                    "maxLength": 50,
                },
                "currency_name": {
                    "type": "string",
                    "description": "Full currency name",
                    "minLength": 1,
                    "maxLength": 100,
                },
            },
            "required": ["account_id", "currency", "initial_balance", "currency_name"],
            "additionalProperties": False,
        },
    ),
    _tool(
        "evaluate_treasury",
        "Runs the Adaptive Treasury Controller decision engine: evaluates all accounts "
        "and executes funding, FX conversion, deferral, or escalation actions.",
        {
            "type": "object",
            "properties": {
                "request_id": {
                    "type": "string",
                    "description": "Optional idempotency key for this evaluation request",
                    "minLength": 1,
                    "maxLength": 100,
                },
            },
            "additionalProperties": False,
        },
    ),
    _tool(
        "convert_fx",
        "Executes a foreign exchange conversion via Airwallex Sandbox API through FinGuard.",
        {
            "type": "object",
            "properties": {
                "source_account_id": {
                    "type": "string",
                    "description": "Source treasury account ID",
                    "minLength": 1,
                    "maxLength": 100,
                },
                "target_currency": {
                    "type": "string",
                    "description": "Target 3-letter ISO 4217 currency code",
                    "minLength": 3,
                    "maxLength": 3,
                },
                "amount": {
                    "type": "string",
                    "description": "Amount to convert as decimal string",
                    "minLength": 1,
                    "maxLength": 50,
                },
            },
            "required": ["source_account_id", "target_currency", "amount"],
            "additionalProperties": False,
        },
    ),
    _tool(
        "get_fx_rates",
        "Retrieves available FX rates from Airwallex Sandbox via FinGuard. Takes no arguments.",
        {"type": "object", "properties": {}, "additionalProperties": False},
    ),
]


HUMAN_TOOLS: Dict[str, Tool] = {t.name: t for t in TOOL_DEFINITIONS}
HANDLERS: Dict[str, Callable[[Dict[str, Any], ToolContext], Awaitable[Dict[str, Any]]]] = {
    t.name: None for t in TOOL_DEFINITIONS
}

# ---------------------------------------------------------------------------
# Tool handlers
# ---------------------------------------------------------------------------

async def handle_get_treasury_health(args: Dict[str, Any], ctx: ToolContext) -> Dict[str, Any]:
    _reject_unknown_args(args, set())
    client = await get_finguard_client()
    data = await client.get("/api/v1/treasury/health")
    return data


async def handle_get_all_accounts(args: Dict[str, Any], ctx: ToolContext) -> Dict[str, Any]:
    _reject_unknown_args(args, set())
    client = await get_finguard_client()
    data = await client.get("/api/v1/treasury/accounts")
    return {"accounts": data if isinstance(data, list) else []}


async def handle_get_account_balance(args: Dict[str, Any], ctx: ToolContext) -> Dict[str, Any]:
    _reject_unknown_args(args, {"account_id"})
    account_id = _validate_account_id(args.get("account_id"))
    client = await get_finguard_client()
    data = await client.get(f"/api/v1/treasury/accounts/{account_id}/balance")
    return data


async def handle_create_account(args: Dict[str, Any], ctx: ToolContext) -> Dict[str, Any]:
    _reject_unknown_args(args, {"account_id", "currency", "initial_balance", "currency_name"})
    account_id = _validate_account_id(args.get("account_id"))
    currency = _validate_currency(args.get("currency"))
    initial_balance_str = _validate_amount(args.get("initial_balance"))
    currency_name = _validate_required_string(args.get("currency_name"), "currency_name", 100)

    client = await get_finguard_client()
    data = await client.post(
        "/api/v1/treasury/accounts",
        json_body={
            "accountId": account_id,
            "currency": currency,
            "initialBalance": initial_balance_str,
            "currencyName": currency_name,
        },
    )
    return data


async def handle_evaluate_treasury(args: Dict[str, Any], ctx: ToolContext) -> Dict[str, Any]:
    _reject_unknown_args(args, {"request_id"})
    request_id = _validate_optional_string(args.get("request_id"), "request_id", 100)
    if not request_id:
        request_id = f"eros_eval_{uuid.uuid4()}"

    headers = {"X-Request-ID": request_id}
    client = await get_finguard_client()
    data = await client.post("/api/v1/treasury/evaluate", json_body={}, headers=headers)
    return data


async def handle_convert_fx(args: Dict[str, Any], ctx: ToolContext) -> Dict[str, Any]:
    _reject_unknown_args(args, {"source_account_id", "target_currency", "amount"})
    source_account_id = _validate_account_id(args.get("source_account_id"))
    target_currency = _validate_currency(args.get("target_currency"))
    amount_str = _validate_amount(args.get("amount"))

    headers = {"X-Request-ID": f"fx_{uuid.uuid4()}"}
    client = await get_finguard_client()
    data = await client.post(
        "/api/v1/treasury/fx/convert",
        json_body={
            "sourceAccountId": source_account_id,
            "targetCurrency": target_currency,
            "amount": amount_str,
        },
        headers=headers,
    )
    return data


async def handle_get_fx_rates(args: Dict[str, Any], ctx: ToolContext) -> Dict[str, Any]:
    _reject_unknown_args(args, set())
    client = await get_finguard_client()
    data = await client.get("/api/v1/treasury/fx/rates")
    return data


# Fill dispatch table
HANDLERS["get_treasury_health"] = handle_get_treasury_health
HANDLERS["get_all_accounts"] = handle_get_all_accounts
HANDLERS["get_account_balance"] = handle_get_account_balance
HANDLERS["create_account"] = handle_create_account
HANDLERS["evaluate_treasury"] = handle_evaluate_treasury
HANDLERS["convert_fx"] = handle_convert_fx
HANDLERS["get_fx_rates"] = handle_get_fx_rates

# ---------------------------------------------------------------------------
# MCP plumbing
# ---------------------------------------------------------------------------

@server.list_tools()
async def list_tools() -> List[Tool]:
    """Lists every deterministic tool this server exposes."""
    return TOOL_DEFINITIONS


@server.call_tool()
async def call_tool(name: str, arguments: Dict[str, Any]) -> List[TextContent]:
    """Single deterministic dispatch point for every tool invocation."""
    started_ns = time.perf_counter_ns()
    handler = HANDLERS.get(name)

    logger.info("tool=%s args=%s", name, json.dumps(arguments or {}, ensure_ascii=False, default=str))

    if handler is None:
        envelope = _envelope(
            name,
            STATUS_INTERNAL_ERROR,
            started_ns,
            error_details={"code": "UNKNOWN_TOOL", "message": f"Unknown tool '{name}'"},
        )
        logger.warning("unknown tool requested: %s", name)
    else:
        try:
            data = await handler(arguments or {}, CONTEXT)
        except ToolError as err:
            logger.warning("INVALID_INPUT tool=%s code=%s field=%s", name, err.code, err.field_name)
            envelope = _envelope(name, STATUS_INVALID_INPUT, started_ns, error=err)
        except Exception as exc:
            logger.exception("INTERNAL_ERROR tool=%s", name)
            envelope = _envelope(
                name,
                STATUS_INTERNAL_ERROR,
                started_ns,
                error_details={
                    "code": "UNEXPECTED_EXCEPTION",
                    "message": f"{type(exc).__name__}: {exc}",
                },
            )
        else:
            envelope = _envelope(name, STATUS_SUCCESS, started_ns, data=data)

    logger.info("tool=%s status=%s execution_time_ms=%.3f",
                name, envelope["status"], envelope["execution_time_ms"])
    return _to_content(envelope)


async def main() -> None:
    """Ejecuta el servidor MCP sobre transporte stdio (JSON-RPC 2.0)."""
    logger.info(
        "Starting EROS+MCP server (finguard_backend_url=%s)",
        CONTEXT.finguard_backend_url,
    )
    try:
        async with stdio_server() as (read_stream, write_stream):
            await server.run(
                read_stream,
                write_stream,
                server.create_initialization_options(),
            )
    finally:
        if FIN_GUARD_CLIENT:
            await FIN_GUARD_CLIENT.close()


if __name__ == "__main__":
    asyncio.run(main())