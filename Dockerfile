# ============================================
# Stage 1 : Base ROCm + dépendances système
# ============================================
FROM rocm/rocm:6.1.2-devel-ubuntu22.04 AS base

RUN apt-get update && apt-get install -y \
    # Java 17 LTS (Tomcat/Spring)
    openjdk-17-jdk-headless \
    # Python 3.11 + pip
    python3.11 python3.11-dev python3-pip \
    # Vidéo + encodage
    ffmpeg libffmpeg-ocaml-dev \
    # Image processing
    libopencv-dev python3-opencv \
    # Build tools
    build-essential git curl wget \
    # Divers
    ca-certificates libssl-dev \
    && rm -rf /var/lib/apt/lists/*

# Vérifier ROCm GPU
RUN rocm-smi || echo "ROCm runtime sera chargé au runtime"

# ============================================
# Stage 2 : Application Tomcat (Spring Boot)
# ============================================
FROM base AS tomcat-builder

WORKDIR /build

# Copier pom.xml et télécharger dépendances Maven
COPY pom.xml .
RUN apt-get update && apt-get install -y maven && rm -rf /var/lib/apt/lists*
RUN mvn dependency:resolve -DskipTests

# Copier code source
COPY src/ src/
RUN mvn clean package -DskipTests -q

# ============================================
# Stage 3 : Final (Tomcat + Workers Python)
# ============================================
FROM base AS final

# 🔧 Configuration ROCm
ENV LD_LIBRARY_PATH=/opt/rocm/lib:/opt/rocm/lib64:$LD_LIBRARY_PATH
ENV PATH=/opt/rocm/bin:$PATH
ENV HSA_OVERRIDE_GFX_VERSION=10.3.0  # RX6500XT = RDNA 2

# 📦 PyTorch + ROCm (HIP backend)
RUN pip3 install --no-cache-dir -U pip setuptools wheel
RUN pip3 install --no-cache-dir torch torchvision torchaudio \
    --index-url https://download.pytorch.org/whl/rocm5.7

# 🎬 Restauration vidéo + défloutage
RUN pip3 install --no-cache-dir \
    realesrgan \
    basicsr \
    opencv-python \
    opencv-contrib-python \
    # FastAPI worker
    fastapi uvicorn python-multipart aiofiles \
    pydantic pydantic-settings \
    # Utilitaires
    pillow numpy scipy scikit-image \
    psutil \
    # PostgreSQL + Redis
    psycopg2-binary redis aioredis \
    # Logging
    python-json-logger

# 📂 Répertoires applicatifs
RUN mkdir -p /app/workers /app/models /mnt/data/{input,output,cache} && \
    mkdir -p /var/log/restoration

# 🐱 Copier workers Python
COPY workers/ /app/workers/
COPY config/ /etc/restoration/

# 🏗️ Copier et installer app Tomcat (depuis stage builder)
COPY --from=tomcat-builder /build/target/video-restoration-1.0.jar /app/app.jar

# 📥 Télécharger modèles RealESRGAN (~370 MB)
WORKDIR /app/models
RUN python3 << 'EOF'
import torch
from basicsr.archs.rrdbnet_arch import RRDBNet
from realesrgan import RealESRGANer

# Pré-charger modèle x4 (défloutage + upscaling intégré)
model = RealESRGANer(
    scale=4,
    model_name='RealESRGAN_x4plus',
    model_path=None,  # Auto-download
    tile=400,
    tile_pad=10,
    pre_pad=0,
    half=True
)
print("✅ Modèles RealESRGAN pré-chargés")
EOF

# 🔐 User non-root
RUN useradd -m -s /bin/bash restoration && \
    chown -R restoration:restoration /app /mnt/data /var/log/restoration

USER restoration

# 🏥 Health check
HEALTHCHECK --interval=30s --timeout=10s --start-period=40s --retries=3 \
    CMD curl -f http://localhost:8080/health || exit 1

# 🚀 Ports
EXPOSE 8080 8888

# 📝 Logs + working dir
WORKDIR /app
VOLUME ["/mnt/data/input", "/mnt/data/output", "/mnt/data/cache"]

# 🎯 Entrypoint : lancer Tomcat + worker Python
ENTRYPOINT ["/app/entrypoint.sh"]