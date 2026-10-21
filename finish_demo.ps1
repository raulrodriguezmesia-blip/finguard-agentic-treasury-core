#============================================================================
# FinGuard Agentic Treasury Core - Video Recording Script
# Propósito: Ejecutar los endpoints E2E principales para la demo del hackatón
# Autor: Raul Rodriguez Mesia
#============================================================================

# --- Configuración ---
$ProjectRoot = "D:\mcp-java-benchmark\finguard-agentic-core"
$BackendUrl = "http://localhost:8080"

Write-Host "=== FinGuard Agentic Treasury Core - Grabación de Video ===" -ForegroundColor Cyan
Write-Host "Asegúrese de que Docker Desktop esté ejecutándose y los contenedores estén arriba." -ForegroundColor Yellow
Write-Host ""

# --- 1. Verificar contenedores ---
Write-Host ">>> Paso 1: Verificar estado de los contenedores" -ForegroundColor Green
Write-Host "Ejecutando: docker compose ps`n" -ForegroundColor DarkYellow
docker compose ps

Write-Host ""
Write-Host ">>> Verifique que finguard-backend esté 'healthy' (no 'Restarting')." -ForegroundColor Yellow
Start-Sleep -Seconds 3

# --- 2. Health check ---
Write-Host ">>> Paso 2: Health endpoint" -ForegroundColor Green
Write-Host "Ejecutando: curl.exe http://localhost:8080/api/v1/treasury/health`n" -ForegroundColor DarkYellow
$healthResult = curl.exe http://localhost:8080/api/v1/treasury/health
Write-Host "Respuesta recibida: $($healthResult.Content.Substring(0, [Math]::Min(80, $healthResult.Content.Length)))..." -ForegroundColor White

Write-Host ""
Write-Host ">>> Paso 3: Evaluación de tesorería" -ForegroundColor Green
Write-Host "Ejecutando: curl.exe -X POST http://localhost:8080/api/v1/treasury/evaluate -H `X-Request-ID: video_demo_001`" -ForegroundColor DarkYellow
$evalResult = curl.exe -X POST http://localhost:8080/api/v1/treasury/evaluate -Header "X-Request-ID: video_demo_001"
Write-Host "Respuesta recibida: $($evalResult.Content.Substring(0, [Math]::Min(100, $evalResult.Content.Length)))..." -ForegroundColor White

Write-Host ""
Write-Host ">>> Paso 4: Tasas FX" -ForegroundColor Green
Write-Host "Ejecutando: curl.exe http://localhost:8080/api/v1/treasury/fx/rates`n" -ForegroundColor DarkYellow
$fxResult = curl.exe http://localhost:8080/api/v1/treasury/fx/rates
Write-Host "Respuesta recibida: $($fxResult.Content.Substring(0, [Math]::Min(80, $fxResult.Content.Length)))..." -ForegroundColor White

Write-Host ""
Write-Host "=== Todos los pasos completados ===" -ForegroundColor Green
Write-Host "Los resultados están listos para ser incluidos en el video de 2:30 minutos." -ForegroundColor Cyan
Write-Host "Recomendado: Editar los bloques de salida mostrados arriba para el video final." -ForegroundColor DarkYellow