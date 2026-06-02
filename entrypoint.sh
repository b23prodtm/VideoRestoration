#!/bin/bash

set -e

# 🎯 Configuration
export JAVA_OPTS="-Xmx3g -XX:+UseG1GC -XX:MaxGCPauseMillis=200 -Djava.awt.headless=true"
export LOG_DIR="/var/log/restoration"
export PYTHONUNBUFFERED=1

# 📝 Logging
mkdir -p "$LOG_DIR"
LOG_FILE="$LOG_DIR/service.log"

log() {
    echo "[$(date +'%Y-%m-%d %H:%M:%S')] $*" | tee -a "$LOG_FILE"
}

# 🛑 Trap pour arrêt gracieux
cleanup() {
    log "🛑 Arrêt gracieux détecté..."
    
    # Tuer worker Python
    if [ -n "$WORKER_PID" ]; then
        log "Arrêt worker Python (PID: $WORKER_PID)..."
        kill -TERM "$WORKER_PID" 2>/dev/null || true
        wait "$WORKER_PID" 2>/dev/null || true
    fi
    
    # Tuer Tomcat
    if [ -n "$TOMCAT_PID" ]; then
        log "Arrêt Tomcat (PID: $TOMCAT_PID)..."
        kill -TERM "$TOMCAT_PID" 2>/dev/null || true
        wait "$TOMCAT_PID" 2>/dev/null || true
    fi
    
    log "✅ Services arrêtés proprement"
    exit 0
}

trap cleanup TERM INT

# 🔍 Vérifier ROCm
log "🔍 Vérification ROCm..."
rocm-smi 2>/dev/null | head -5 || log "⚠️  ROCm SDK non détecté (OK pour runtime-only)"

# 🔍 Vérifier GPU
log "🔍 Détection GPU..."
python3 << 'EOF'
import torch
print(f"PyTorch version: {torch.__version__}")
print(f"CUDA available: {torch.cuda.is_available()}")
print(f"HIP available: {hasattr(torch, 'hip')}")
if hasattr(torch, 'cuda'):
    try:
        print(f"Device: {torch.cuda.get_device_name(0)}")
        print(f"VRAM: {torch.cuda.get_device_properties(0).total_memory / 1e9:.1f} GB")
    except:
        print("GPU PyTorch non disponible (CPU mode)")
EOF

log "✅ Vérifications complétées"

# 🚀 Lancer worker Python en background
log "🚀 Démarrage worker Python (FastAPI)..."
cd /app/workers
python3 -m uvicorn worker:app \
    --host 0.0.0.0 \
    --port 8888 \
    --log-level info \
    >> "$LOG_DIR/worker.log" 2>&1 &
WORKER_PID=$!
log "✅ Worker Python (PID: $WORKER_PID)"

# Attendre que worker soit prêt (healthcheck)
log "⏳ Attente disponibilité worker..."
for i in {1..30}; do
    if curl -s http://localhost:8888/health >/dev/null 2>&1; then
        log "✅ Worker prêt"
        break
    fi
    if [ $i -eq 30 ]; then
        log "❌ Worker non accessible après 30s"
        exit 1
    fi
    sleep 1
done

# 🚀 Lancer Tomcat (Spring Boot embedded)
log "🚀 Démarrage Tomcat/Spring Boot..."
java $JAVA_OPTS -jar /app/app.jar \
    --server.port=8080 \
    >> "$LOG_DIR/tomcat.log" 2>&1 &
TOMCAT_PID=$!
log "✅ Tomcat/Spring Boot (PID: $TOMCAT_PID)"

# Attendre que Tomcat soit prêt
log "⏳ Attente disponibilité Tomcat..."
for i in {1..60}; do
    if curl -s http://localhost:8080/health >/dev/null 2>&1; then
        log "✅ Tomcat prêt"
        break
    fi
    if [ $i -eq 60 ]; then
        log "❌ Tomcat non accessible après 60s"
        exit 1
    fi
    sleep 1
done

log "🎉 Tous services prêts!"
log "   📡 API REST    : http://localhost:8080"
log "   🎬 Worker GPU  : http://localhost:8888"
log "   📊 Logs        : $LOG_DIR"

# Garder les processus vivants
wait $TOMCAT_PID $WORKER_PID
