# 🎬 Video Restoration - Super 8 avec FSR 3 + ESRGAN

Restauration vidéo Super 8 capturées par smartphone, avec **upscaling neural 4x** (RealESRGAN) et **post-processing FSR 3**, optimisé pour **Intel + RX6500XT (ROCm)**.

---

## 📋 Prérequis

### Hardware
- **CPU**: Intel x86 (4+ cores)
- **GPU**: AMD RX6500XT (4GB VRAM min)
- **RAM**: 8GB min (16GB recommandé)
- **Disque**: 50GB+ libre (input + output + cache)

### Software
- Docker 24.0+
- Docker Compose 2.20+
- ROCm 6.1+ drivers (optionnel, runtime seul en conteneur)

### Vérifier ROCm/GPU
```bash
# Hôte Linux
rocm-smi

# Ou dans container
docker run --rm --device=/dev/kfd --device=/dev/dri rocm/rocm:6.1.2-devel-ubuntu22.04 rocm-smi
```

---

## 🚀 Installation rapide

### 1️⃣ Cloner / Initialiser
```bash
git clone <repo> video-restoration
cd video-restoration

# Créer structure répertoires
mkdir -p data/{input,output,cache,postgres,redis} \
         logs/{tomcat,worker} \
         models

# Télécharger modèles (optionnel, auto-download sinon)
# À faire une fois = ~370MB
docker run --rm -v $(pwd)/models:/models python:3.11 << 'EOF'
pip install realesrgan
python3 << 'PYEOF'
from realesrgan import RealESRGANer
model = RealESRGANer(4, 'RealESRGAN_x4plus', model_path=None)
print("✅ Models downloaded")
PYEOF
EOF
```

### 2️⃣ Build & Lancer
```bash
# Build image (5-10 min)
make build

# Lancer services
make up

# Vérifier santé
make health
```

**Output esperado:**
```
📡 Tomcat REST API    : http://localhost:8080/health  ✅ UP
🎬 Worker Python      : http://localhost:8888/health  ✅ UP
🗄️ PostgreSQL         : ✅ UP
🔴 Redis              : ✅ UP
```

### 3️⃣ Premier upload test
```bash
# Créer vidéo test (10 secondes)
ffmpeg -f lavfi -i testsrc=size=640x480:duration=10 \
       -f lavfi -i sine=f=1000:d=10 \
       test_video.mp4

# Upload
curl -X POST \
  -F "file=@test_video.mp4" \
  -F "enableFsr3=true" \
  http://localhost:8080/api/restore/upload

# Copier jobId de réponse
# Récupérer status
curl http://localhost:8080/api/restore/status/{jobId}

# Télécharger une fois COMPLETED
curl -o restored_video.mp4 \
  http://localhost:8080/api/restore/download/{jobId}
```

---

## 📡 API REST

### Endpoints

#### **POST** `/api/restore/upload`
Upload film + enqueuer restauration

**Params:**
```
file (required)      : vidéo source (MP4/MOV/AVI/MKV)
enableFsr3 (opt)     : boolean, default true
scheduleNightly (opt): boolean, default false (batch 23:00)
```

**Response:**
```json
{
  "jobId": "550e8400-e29b-41d4-a716-446655440000",
  "status": "success",
  "message": "Fichier uploadé et enqueué",
  "data": {
    "estimatedDuration": "2h 30m",
    "scheduledFor": "immédiat"
  }
}
```

---

#### **GET** `/api/restore/status/{jobId}`
Récupérer statut et progrès

**Response:**
```json
{
  "jobId": "550e8400-e29b-41d4-a716-446655440000",
  "status": "PROCESSING",
  "progress": 45,
  "processedFrames": 450,
  "totalFrames": 1000,
  "estimatedTimeRemaining": 1800,
  "errorMessage": null,
  "createdAt": "2026-05-23T10:15:30Z",
  "startedAt": "2026-05-23T10:20:00Z",
  "completedAt": null
}
```

**Statuts possibles:**
- `QUEUED` : En attente
- `PROCESSING` : Traitement en cours
- `COMPLETED` : Terminé avec succès
- `FAILED` : Erreur
- `CANCELLED` : Annulé

---

#### **GET** `/api/restore/download/{jobId}`
Télécharger vidéo restaurée (streaming)

**Statut HTTP:**
- `200` : Fichier en cours
- `409` : Job non terminé
- `404` : Job ou fichier non trouvé

---

#### **GET** `/api/restore/jobs`
Lister jobs

**Query params:**
```
status (opt): QUEUED|PROCESSING|COMPLETED|FAILED
limit (opt) : default 10
```

**Response:**
```json
[
  {
    "jobId": "550e8400...",
    "status": "COMPLETED",
    "progress": 100,
    "createdAt": "2026-05-23T10:15:30Z"
  }
]
```

---

#### **DELETE** `/api/restore/cancel/{jobId}`
Annuler job (si pas complété)

---

#### **GET** `/health`
Health check global

**Response:**
```json
{
  "status": "ok",
  "timestamp": 1716447330000,
  "services": {
    "worker": "up",
    "database": "up",
    "queue": "up"
  }
}
```

---

## 🔧 Configuration

### Fichier `application.yml` (principaux paramètres)

```yaml
app:
  upload:
    directory: /mnt/data/input
    max-size-mb: 2048          # Max 2GB

  output:
    directory: /mnt/data/output

  worker:
    url: http://localhost:8888
    timeout-seconds: 3600      # 1h max par job
    max-concurrent-jobs: 2     # Adapter à VRAM GPU

  fsr3:
    enabled: true
    sharpness: 1.15           # 1.0 = sans sharpening
    contrast-boost: 1.08      # 1.0 = sans boost

  batch:
    enabled: true
    start-hour: 23            # Batch 23:00 → 06:00
    schedule-cron: "0 23 * * *"

  cleanup:
    enabled: true
    retention-days: 30        # Supprimer vieux jobs
    schedule-cron: "0 2 * * 0"  # Dimanche 02:00
```

### Variables d'environnement (docker-compose)

```bash
# GPU
CUDA_VISIBLE_DEVICES=0      # Index GPU (0 = première carte)

# Database
POSTGRES_PASSWORD=...
SPRING_DATASOURCE_PASSWORD=...

# Memory
JAVA_OPTS="-Xmx3g ..."      # Adapter à RAM disponible

# Logs
LOGGING_LEVEL_FR_RESTORATION=DEBUG
```

---

## 📊 Performance & Tuning

### Estimation temps (RX6500XT, FP16)

| Résolution | Durée source | ETA upscaling | Avec FSR3 |
|-----------|--------------|---------------|-----------|
| 640×480   | 10 min       | 15-20 min     | +2 min    |
| 1280×720  | 30 min       | 50-60 min     | +5 min    |
| 1920×1080 | 60 min       | 100-120 min   | +10 min   |

### Optimisations ROCm/HIP

#### 1️⃣ Tile size (réduire pour VRAM limité)
```python
# workers/worker.py
tile_size=400  # Réduire à 300-350 si OOM
```

#### 2️⃣ Batch size (concurrent jobs)
```yaml
# application.yml
max-concurrent-jobs: 1  # Moins de VRAM utilisée
```

#### 3️⃣ Precision (FP16 vs FP32)
```python
# workers/worker.py
half=True  # FP16 = 2x plus rapide, meilleur VRAM
```

#### 4️⃣ VRAM monitoring
```bash
# Hôte (tous les 2s)
watch -n 2 'rocm-smi | grep -E "GPU|Memory"'

# Ou depuis container
docker stats --no-stream video-restoration-tomcat
```

---

## 🐛 Troubleshooting

### GPU non détecté
```bash
# Vérifier GPU hôte
rocm-smi

# Vérifier permissions /dev/kfd, /dev/dri
ls -la /dev/kfd /dev/dri/renderD*

# Vérifier Docker GPU runtime
docker run --rm --device=/dev/kfd rocm/rocm:6.1.2-devel rocm-smi
```

### OOM (Out of Memory)
```bash
# Réduire tile size
sed -i 's/tile=400/tile=300/g' workers/worker.py

# Réduire concurrent jobs
app.max-concurrent-jobs: 1

# Réduire JAVA_OPTS
JAVA_OPTS="-Xmx2g ..."

# Redémarrer
make rebuild
```

### Worker non accessible
```bash
# Vérifier logs worker
make logs-worker

# Test direct
curl http://localhost:8888/health

# Redémarrer
docker-compose restart tomcat
```

### DB connection refused
```bash
# Attendre DB ready (~10s)
sleep 10

# Vérifier PostgreSQL
docker-compose exec postgres pg_isready -U restoration

# Vérifier password
grep POSTGRES_PASSWORD docker-compose.yml
```

### FileNotFoundError (input_path)
```bash
# Vérifier volume montage
docker-compose exec tomcat ls -la /mnt/data/input/

# Vérifier permissions
docker-compose exec tomcat ls -la /mnt/data/
```

---

## 📈 Monitoring

### Prometheus (optionnel)

Ajouter à `docker-compose.yml`:
```yaml
prometheus:
  image: prom/prometheus:latest
  ports:
    - "9090:9090"
  volumes:
    - ./prometheus.yml:/etc/prometheus/prometheus.yml
  command:
    - '--config.file=/etc/prometheus/prometheus.yml'
```

Scraper endpoints:
- http://localhost:8080/actuator/prometheus (Tomcat)
- http://localhost:8888/metrics (FastAPI optionnel)

### Graphana Dashboard

Importer dashboard ID: `11074` (Spring Boot)

---

## 🧹 Maintenance

### Backup DB
```bash
make db-backup
# Crée backups/restoration_YYYYMMDD_HHMMSS.sql
```

### Nettoyer vieux jobs
```bash
make cleanup
# Supprime jobs > 30 jours + fichiers sources > 7 jours
```

### Stats DB
```bash
make db-shell

SELECT
  DATE(created_at) as date,
  COUNT(*) as total,
  SUM(CASE WHEN status='COMPLETED' THEN 1 END) as completed,
  ROUND(AVG(original_size) / 1024 / 1024, 1) as avg_size_mb
FROM restore_jobs
GROUP BY DATE(created_at)
ORDER BY date DESC;
```

---

## 🔒 Sécurité

### Pour production

1. **HTTPS** : Ajouter reverse proxy (Nginx/Caddy)
   ```yaml
   # docker-compose.yml
   nginx:
     image: nginx:alpine
     ports:
       - "443:443"
     volumes:
       - ./nginx.conf:/etc/nginx/nginx.conf:ro
       - /etc/letsencrypt:/etc/letsencrypt:ro
   ```

2. **Authentification** : Spring Security
   ```java
   @Configuration
   @EnableWebSecurity
   public class SecurityConfig { ... }
   ```

3. **Network isolation** : Firewall
   ```bash
   ufw allow from 192.168.x.x to any port 8080
   ```

4. **Secrets** : AWS Secrets Manager / Vault
   ```yaml
   SPRING_DATASOURCE_PASSWORD: ${/spring/restoration/db-password}
   ```

---

## 📞 Support & Debug

### Logs agrégés
```bash
# Tous logs (tail -f)
make logs-all

# Filtrer par service
docker-compose logs -f tomcat | grep ERROR
docker-compose logs -f postgres | grep FATAL
```

### Profiling GPU
```bash
# Enregistrer GPU metrics
rocm-smi --json > gpu_stats.json
rocm-smi --showproductname --showtemp --showmeminfo
```

### Benchmark local
```bash
# Upscaler 1 frame isolé
cd workers
python3 << 'EOF'
from worker import RealESRGANModel
import cv2
import time

model = RealESRGANModel()
frame = cv2.imread('test_frame.jpg')

start = time.time()
result = model.upscale_frame(frame)
elapsed = time.time() - start

print(f"1 frame: {elapsed:.2f}s")
print(f"Estimated for 1000 frames: {elapsed * 1000 / 60:.1f} min")
EOF
```

---

## 📚 Architecture

```
┌─────────────────────────────────────────┐
│  Client (Navigateur / App)              │
└──────────────────┬──────────────────────┘
                   │ HTTPS/REST
┌──────────────────▼──────────────────────┐
│  Tomcat 10 (Spring Boot 3.2)            │  Port 8080
│  ├─ Upload handler                      │
│  ├─ Job orchestration                   │
│  └─ REST API                            │
└──────────────────┬──────────────────────┘
         ┌─────────┼─────────┐
         │         │         │
    ┌────▼─────┐   │    ┌────▼────┐
    │PostgreSQL│   │    │  Redis   │
    │(Job DB)  │   │    │  (Queue) │
    └──────────┘   │    └──────────┘
                   │
         ┌─────────▼──────────┐
         │  FastAPI Worker    │  Port 8888
         │  (Python)          │
         │  ├─ RealESRGAN x4  │
         │  ├─ FSR3 post-proc │
         │  └─ GPU (ROCm/HIP) │
         └────────────────────┘
```

---

## 📄 Licence & Crédits

- **RealESRGAN**: https://github.com/xinntao/Real-ESRGAN
- **BasicSR**: https://github.com/XPixelGroup/BasicSR
- **Spring Boot**: https://spring.io/projects/spring-boot
- **PyTorch (ROCm)**: https://pytorch.org/

---

## 🤝 Contributions

Issues / PRs bienvenues!

---

**Made with ❤️ for Super 8 restoration**