# ============================================================================
# EROS + MCP Agent - Python / FastAPI / MCP Server Dockerfile
# ============================================================================

FROM python:3.12-slim

WORKDIR /app

# Install system dependencies
RUN apt-get update && apt-get install -y --no-install-recommends \
    curl \
    && rm -rf /var/lib/apt/lists/*

# Copy and install Python dependencies
COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt

# Copy application code
COPY server.py ./

# Create non-root user
RUN useradd -m -s /bin/bash mcpagent
USER mcpagent

EXPOSE 8000

# Health check
HEALTHCHECK --interval=15s --timeout=10s --retries=5 \
    CMD curl -f http://localhost:8000/health || exit 1

ENTRYPOINT ["python", "server.py"]