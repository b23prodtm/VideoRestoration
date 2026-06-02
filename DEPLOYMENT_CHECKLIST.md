# 🎯 Checklist Déploiement - Video Restoration

## 📦 Fichiers générés

```
video-restoration/
├── Dockerfile                          # Multi-stage (ROCm + Spring + Python)
├── entrypoint.sh                       # Orchestration Tomcat + Worker
├── pom.xml                             # Maven dependencies
├── docker-compose.yml                  # Services (Tomcat, PG, Redis, Worker)
├── Makefile                            # Commands (build, up, logs, etc)
├── init-db.sql                         # Schéma PostgreSQL
├── README.md                           # Documentation complète
│
├── src/
│   └── main/
│       ├── java/fr/restoration/
│       │   ├── VideoRestorationApplication.java  (Main)
│       │   ├── controller/
│       │   │   └── VideoRestoreController.java   (API REST)
│       │   ├── service/
│       │   │   └── VideoRestorationService.java  (Orchestration)
│       │   ├── model/
│       │   │   ├── RestoreJob.java
│       │   │   └── JobStatus.java
│       │   └── dto/
│       │       ├── UploadResponse.java
│       │       └── JobStatusResponse.java
│       └── resources/
│           └── application.yml         # Config Spring
│
├── workers/
│   ├── worker.py                       # FastAPI + RealESRGAN + FSR3
│   └── requirements.txt                # Python deps
│
├── config/
│   └── restoration.conf                # Config système (optionnel)
│
├── data/
│   ├── input/                          # Vidéos sources (volume)
│   ├── output/                         # Vidéos restaurées (volume)
│   ├── cache/                          # Modèles + temp (volume)
│   ├── postgres/                       # DB persistence (volume)
│   └── redis/                          # Cache persistence (volume)
│
├── logs/
│   ├── tomcat/                         # Logs Spring Boot
│   └── worker/                         # Logs FastAPI
│
└── models/                             # RealESRGAN weights (optionnel)
    └── RealESRGAN_x4plus.pth
```

---

## ✅ Pre-Installation Checklist

### Hardware
- [ ] Intel x86 CPU 4+ cores
- [ ] AMD RX6500XT GPU (4GB+ VRAM)
- [ ] RAM 8GB+ (16GB recommandé)
- [ ] SSD 50GB+ disponible

### Software
- [ ] Linux (Ubuntu 22.04 LTS recommandé)
- [ ] Docker 24.0+
  ```bash
  docker --version  # >= 24.0
  ```
- [ ] Docker Compose 2.20+
  ```bash
  docker-compose --version  # >= 2.20
  ```
- [ ] ROCm 6.1+ (optionnel si container runtime seul)
  ```bash
  rocm-smi  # Vérifier GPU
  ```
- [ ] Git
  ```bash
  git --version
  ```

### Permissions
- [ ] Utilisateur dans groupe Docker
  ```bash
  sudo usermod -aG docker $USER
  newgrp docker
  ```
- [ ] Accès /dev/kfd et /dev/dri
  ```bash
  ls -la /dev/kfd /dev/dri/render*
  ```

---

## 🚀 Installation Step-by-Step

### Phase 1 : Préparation (5 min)

```bash
# 1. Créer répertoire projet
mkdir -p ~/projects/video-restoration
cd ~/projects/video-restoration

# 2. Initialiser structure
mkdir -p data/{input,output,cache,postgres,redis} \
         logs/{tomcat,worker} \
         models \
         src/main/java/fr/restoration/{controller,service,model,dto} \
         src/main/resources \
         workers \
         config

# 3. Copier fichiers (depuis Claude artifacts ci-dessus)
# Dockerfile, pom.xml, docker-compose.yml, etc.
```

### Phase 2 : Build (10-15 min)

```bash
# 1. Build image Docker
make build

# Status expected:
# ✅ Base stage (ROCm + Python)    : ~2 min
# ✅ Tomcat builder stage          : ~5 min
# ✅ Final stage                   : ~5 min
# ✅ Modèles RealESRGAN pré-chargés: ~3 min

# Total: ~15 min
```

### Phase 3 : Lancement (5 min)

```bash
# 1. Démarrer services
make up

# Attendre logs:
# ✅ postgres_1    | database system is ready to accept connections
# ✅ redis_1       | Ready to accept connections
# ✅ tomcat_1      | Tomcat started in XXX milliseconds
# ✅ worker_1      | Uvicorn running on http://0.0.0.0:8888

# 2. Vérifier santé
make health

# Expected:
# 📡 Tomcat REST API    : http://localhost:8080/health  ✅ UP
# 🎬 Worker Python      : http://localhost:8888/health  ✅ UP
# 🗄️ PostgreSQL         : ✅ UP
# 🔴 Redis              : ✅ UP
```

### Phase 4 : Test (5 min)

```bash
# 1. Créer vidéo test
ffmpeg -f lavfi -i testsrc=size=640x480:duration=10 \
       -f lavfi -i sine=f=1000:d=10 \
       test_video.mp4

# 2. Upload
JOB_ID=$(curl -s -X POST \
  -F "file=@test_video.mp4" \
  http://localhost:8080/api/restore/upload | jq -r .jobId)

echo "Job ID: $JOB_ID"

# 3. Vérifier statut (toutes les 30s)
watch -n 30 "curl -s http://localhost:8080/api/restore/status/$JOB_ID | jq ."

# Expected progression:
# 0% → 25% → 50% → 75% → 100% (COMPLETED)

# 4. Télécharger
curl -o restored_test_video.mp4 \
  http://localhost:8080/api/restore/download/$JOB_ID

# Vérifier fichier
ffprobe -v error -show_format -show_streams restored_test_video.mp4
```

---

## 🔧 Configuration Post-Installation

### 1. Ajuster GPU memory (si OOM)

```yaml
# application.yml
app:
  worker:
    max-concurrent-jobs: 1  # Réduire à 1
```

```python
# workers/worker.py
tile_size=300  # Réduire de 400 à 300
```

Rebuild:
```bash
make rebuild
```

### 2. Configurer batch nocturne

```yaml
# application.yml
app:
  batch:
    enabled: true
    start-hour: 23
    schedule-cron: "0 23 * * *"  # 23:00 chaque jour
```

### 3. Configurer nettoyage auto

```yaml
app:
  cleanup:
    enabled: true
    retention-days: 30  # Garder 30j
    schedule-cron: "0 2 * * 0"  # Dimanche 02:00
```

---

## 📊 Performance Attendu (RX6500XT, FP16)

### Benchmarks

| Resolution | Durée source | Speed | ETA |
|-----------|--------------|-------|-----|
| 640×480   | 1 min        | ~25 fps | 1-2 min |
| 1280×720  | 1 min        | ~12 fps | 3-4 min |
| 1920×1080 | 1 min        | ~6 fps  | 8-10 min |

### Monitoring en temps réel

```bash
# Terminal 1: Vérifier GPU
watch -n 2 'rocm-smi | grep -E "GPU|Memory"'

# Terminal 2: Logs worker
make logs-worker

# Terminal 3: Logs Tomcat
make logs

# Terminal 4: Statut job
watch -n 5 "curl -s http://localhost:8080/api/restore/status/$JOB_ID | jq '.progress, .estimatedTimeRemaining'"
```

---

## 🐛 Troubleshooting Rapide

### ❌ "GPU not detected"
```bash
# Vérifier GPU hôte
rocm-smi

# Vérifier permissions
ls -la /dev/kfd /dev/dri/render*

# Vérifier container
docker run --rm --device=/dev/kfd rocm/rocm:6.1.2-devel rocm-smi
```

**Solution:**
```bash
sudo usermod -aG render,video $USER
sudo usermod -aG render,video $(id -u docker)
```

### ❌ "Out of memory (OOM)"
```bash
# Logs erreur
make logs-worker | grep -i "out of memory\|OOM\|cuda"
```

**Solutions:**
1. Réduire tile_size (400 → 300)
2. Réduire concurrent jobs (2 → 1)
3. Réduire JAVA heap (-Xmx3g → -Xmx2g)
4. Réduire frame resolution source

### ❌ "PostgreSQL connection refused"
```bash
# Vérifier DB
docker-compose exec postgres pg_isready -U restoration

# Logs
docker-compose logs postgres
```

**Solution:**
```bash
# Attendre DB (~15s)
sleep 15
make health
```

### ❌ "Worker not reachable"
```bash
# Test direct
curl http://localhost:8888/health

# Logs
docker-compose logs tomcat | tail -50
docker-compose logs -f tomcat
```

**Solution:**
```bash
docker-compose restart tomcat
```

### ❌ "File not found: /mnt/data/input/..."
```bash
# Vérifier volumes
docker-compose exec tomcat ls -la /mnt/data/

# Vérifier permissions
ls -la ./data/
```

**Solution:**
```bash
chmod -R 755 ./data/
```

---

## 📈 Scaling & Production

### Pour 10+ films simultanés

1. **Ajouter GPU secondaire** (si disponible)
   ```bash
   CUDA_VISIBLE_DEVICES=0,1
   max-concurrent-jobs: 4
   ```

2. **Load balancer** (Nginx reverse proxy)
   ```nginx
   upstream api {
     server tomcat:8080;
     server tomcat2:8080;
   }
   ```

3. **Autoscaling** (Kubernetes / Docker Swarm)
   ```yaml
   deploy:
     replicas: 3
   ```

---

## 🔒 Security Checklist (Production)

- [ ] HTTPS/TLS (Nginx + Let's Encrypt)
- [ ] Authentication (Spring Security / OAuth2)
- [ ] Network isolation (Firewall rules)
- [ ] Secrets management (Vault / AWS Secrets Manager)
- [ ] Rate limiting (Spring Cloud)
- [ ] File upload validation (Antivirus scan)
- [ ] SQL injection prevention (Prepared statements)
- [ ] CORS configuration (trusted domains only)
- [ ] Backup strategy (Daily DB backups)
- [ ] Monitoring alerts (Prometheus + AlertManager)

---

## 📞 Support & Next Steps

### Logs complets
```bash
# Tous services
make logs-all > diagnostics.log

# Envoyer pour debug
```

### Benchmarking personnalisé
```bash
# Profiler votre GPU
cd workers
python3 << 'EOF'
import torch
import time

# Test allocation VRAM
for size in [100, 200, 400, 500]:
    try:
        t = torch.ones(size, 500, 500, 3).cuda()
        print(f"✅ {size}x500x500 OK")
    except:
        print(f"❌ {size}x500x500 OOM")
EOF
```

---

## ✨ Customisations courantes

### Changer upscaling (2x au lieu de 4x)
```python
# workers/worker.py
scale=2  # Au lieu de 4
output_width = width * 2  # Au lieu de * 4
```

### Désactiver FSR3 post-processing
```yaml
# application.yml
app:
  fsr3:
    enabled: false
```

### Changer codec output (HEVC au lieu de H.264)
```python
# workers/worker.py
fourcc = cv2.VideoWriter_fourcc(*'hev1')
```

---

## 📚 Documentation

- Dockerfile: `Dockerfile` (65 lignes)
- API REST: `README.md` section "API REST"
- Config: `application.yml` (comments)
- DB schema: `init-db.sql` (schema complet)
- Worker: `workers/worker.py` (inline comments)

---

**Setup complet: ~30-45 min (first time)**
**Subsequent deployments: ~5 min**

Bon déploiement ! 🚀