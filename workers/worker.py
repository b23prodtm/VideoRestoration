#!/usr/bin/env python3
"""
Worker Python : Restauration vidéo Super 8
- Upscaling + défloutage : RealESRGAN x4
- Post-traitement FSR 3  : amélioration contraste/détails
- Optimisé ROCm/HIP pour RX6500XT
"""

import asyncio
import logging
import os
import sys
from pathlib import Path
from typing import Optional
import json
import time

import cv2
import torch
import numpy as np
from fastapi import FastAPI, HTTPException, BackgroundTasks
from fastapi.responses import JSONResponse
from pydantic import BaseModel
import uvicorn

from realesrgan import RealESRGANer
from basicsr.archs.rrdbnet_arch import RRDBNet

# ============================================
# Configuration logging
# ============================================
logging.basicConfig(
    level=logging.INFO,
    format='[%(asctime)s] %(name)s - %(levelname)s - %(message)s'
)
logger = logging.getLogger(__name__)

# ============================================
# Configuration GPU / HIP
# ============================================
DEVICE = torch.device('cuda:0' if torch.cuda.is_available() else 'cpu')
if torch.cuda.is_available():
    logger.info(f"🎬 GPU détecté : {torch.cuda.get_device_name(0)}")
    logger.info(f"📊 VRAM : {torch.cuda.get_device_properties(0).total_memory / 1e9:.1f} GB")
else:
    logger.warning("⚠️  GPU non disponible, mode CPU (lent)")

# ============================================
# Modèles
# ============================================
class RealESRGANModel:
    def __init__(self, scale=4, tile_size=400, half_precision=True):
        self.scale = scale
        self.tile_size = tile_size
        self.half_precision = half_precision
        
        logger.info(f"📥 Chargement RealESRGAN x{scale}...")
        
        self.model = RealESRGANer(
            scale=scale,
            model_name='RealESRGAN_x4plus',
            model_path=None,  # Auto-download
            tile=tile_size,
            tile_pad=10,
            pre_pad=0,
            half=half_precision,
            device=DEVICE
        )
        logger.info("✅ RealESRGAN chargé")
    
    def upscale_frame(self, frame: np.ndarray) -> np.ndarray:
        """
        Upscaler + défloutage frame
        Input:  (H, W, 3) BGR
        Output: (H*4, W*4, 3) BGR
        """
        try:
            enhanced, _ = self.model.enhance(frame, outscale=self.scale)
            return enhanced
        except Exception as e:
            logger.error(f"❌ Erreur upscaling : {e}")
            raise

# FSR 3 Sharpening (post-processing haut-niveau)
class FSR3PostProcessor:
    """
    Post-processing FSR 3 : améliorer contraste et détails
    Simule l'amélioration de contraste utilisée dans FSR 3
    """
    
    def __init__(self, sharpness=1.2, contrast_boost=1.1):
        self.sharpness = sharpness
        self.contrast_boost = contrast_boost
        logger.info(f"⚙️  FSR3 post-processor init (sharpness={sharpness})")
    
    def process(self, frame: np.ndarray) -> np.ndarray:
        """Appliquer post-processing FSR 3-style"""
        try:
            # 1. Convertir en float pour traitement
            img_float = frame.astype(np.float32) / 255.0
            
            # 2. Boost de contraste (similaire au tone-mapping FSR)
            mean = np.mean(img_float)
            img_float = (img_float - mean) * self.contrast_boost + mean
            img_float = np.clip(img_float, 0, 1)
            
            # 3. Sharpening (kernel Laplacien doux)
            if self.sharpness > 1.0:
                # Convertir chaque canal
                sharpened = img_float.copy()
                
                for c in range(3):  # RGB
                    channel = img_float[:, :, c]
                    
                    # Kernel Laplacien
                    kernel = np.array([
                        [0, -1, 0],
                        [-1, 5, -1],
                        [0, -1, 0]
                    ], dtype=np.float32) / 5.0
                    
                    # Appliquer convolution (doux pour éviter artefacts)
                    sharpened_ch = cv2.filter2D(channel, -1, kernel)
                    alpha = (self.sharpness - 1.0) * 0.5  # Limiter intensité
                    sharpened[:, :, c] = cv2.addWeighted(
                        channel, 1 - alpha,
                        sharpened_ch, alpha,
                        0
                    )
                
                img_float = sharpened
            
            # 4. Reconvertir en uint8
            result = (np.clip(img_float, 0, 1) * 255).astype(np.uint8)
            return result
            
        except Exception as e:
            logger.error(f"❌ Erreur FSR3 post-processing : {e}")
            return frame

# ============================================
# Initialisation globale
# ============================================
esrgan_model = None
fsr3_processor = None

def init_models():
    global esrgan_model, fsr3_processor
    
    esrgan_model = RealESRGANModel(
        scale=4,
        tile_size=400,  # Adapter à VRAM disponible
        half_precision=True  # FP16 pour RX6500XT
    )
    
    fsr3_processor = FSR3PostProcessor(
        sharpness=1.15,      # Sharpening doux
        contrast_boost=1.08  # Boost contraste subtil
    )

# ============================================
# FastAPI App
# ============================================
app = FastAPI(
    title="Video Restoration Worker",
    version="1.0",
    description="GPU worker pour restauration Super 8"
)

class ProcessRequest(BaseModel):
    job_id: str
    input_path: str
    output_path: str
    enable_fsr3: bool = True

class StatusResponse(BaseModel):
    jobId: str
    status: str  # QUEUED, PROCESSING, COMPLETED, FAILED
    progress: int  # 0-100
    processedFrames: int = 0
    totalFrames: int = 0
    estimatedTimeRemaining: Optional[int] = None  # seconds
    errorMessage: Optional[str] = None

# État des jobs
jobs_state = {}

@app.on_event("startup")
async def startup():
    logger.info("🚀 Worker startup...")
    init_models()
    logger.info("✅ Tous modèles chargés")

@app.get("/health")
async def health():
    """Health check"""
    return {
        "status": "ok",
        "device": str(DEVICE),
        "gpu": torch.cuda.is_available(),
        "timestamp": time.time()
    }

@app.post("/process")
async def process_video(request: ProcessRequest, background_tasks: BackgroundTasks):
    """Enqueuer un job de restauration vidéo"""
    
    job_id = request.job_id
    
    if job_id in jobs_state:
        raise HTTPException(status_code=409, detail=f"Job {job_id} déjà en cours")
    
    # Vérifier fichier source
    if not Path(request.input_path).exists():
        raise HTTPException(status_code=400, detail="Fichier source introuvable")
    
    # Initialiser état
    jobs_state[job_id] = {
        'status': 'QUEUED',
        'progress': 0,
        'processed_frames': 0,
        'total_frames': 0,
        'start_time': time.time(),
        'error': None
    }
    
    logger.info(f"📋 Job {job_id} enqueué")
    
    # Lancer traitement asynchrone
    background_tasks.add_task(
        process_video_task,
        job_id=job_id,
        input_path=request.input_path,
        output_path=request.output_path,
        enable_fsr3=request.enable_fsr3
    )
    
    return {"jobId": job_id, "status": "QUEUED"}

async def process_video_task(
    job_id: str,
    input_path: str,
    output_path: str,
    enable_fsr3: bool = True
):
    """Worker task : traiter vidéo complet"""
    
    try:
        logger.info(f"🎬 Début restauration {job_id}")
        jobs_state[job_id]['status'] = 'PROCESSING'
        
        # Ouvrir vidéo source
        cap = cv2.VideoCapture(input_path)
        if not cap.isOpened():
            raise RuntimeError(f"Impossible d'ouvrir {input_path}")
        
        # Métadonnées
        fps = cap.get(cv2.CAP_PROP_FPS)
        width = int(cap.get(cv2.CAP_PROP_FRAME_WIDTH))
        height = int(cap.get(cv2.CAP_PROP_FRAME_HEIGHT))
        total_frames = int(cap.get(cv2.CAP_PROP_FRAME_COUNT))
        
        logger.info(f"📊 Source : {width}x{height} @ {fps:.1f} fps, {total_frames} frames")
        jobs_state[job_id]['total_frames'] = total_frames
        
        # Créer répertoire output
        Path(output_path).parent.mkdir(parents=True, exist_ok=True)
        
        # Codec H.264 (NVIDIA NVENC si dispo, sinon libx264)
        # Pour RX6500XT : utiliser VAAPI si disponible, sinon CPU
        fourcc = cv2.VideoWriter_fourcc(*'mp4v')
        output_width = width * 4
        output_height = height * 4
        
        out = cv2.VideoWriter(
            output_path,
            fourcc,
            fps,
            (output_width, output_height)
        )
        
        if not out.isOpened():
            raise RuntimeError(f"Impossible de créer vidéo sortie {output_path}")
        
        logger.info(f"📹 Sortie : {output_width}x{output_height} @ {fps:.1f} fps")
        
        # Traitement frames
        frame_idx = 0
        start_time = time.time()
        
        while True:
            ret, frame = cap.read()
            if not ret:
                break
            
            # 1️⃣ Upscaling + défloutage ESRGAN
            logger.debug(f"[{job_id}] Upscaling frame {frame_idx}/{total_frames}")
            restored = esrgan_model.upscale_frame(frame)
            
            # 2️⃣ FSR 3 post-processing (optionnel)
            if enable_fsr3:
                logger.debug(f"[{job_id}] FSR3 post-processing frame {frame_idx}")
                restored = fsr3_processor.process(restored)
            
            # 3️⃣ Écrire frame
            out.write(restored)
            
            frame_idx += 1
            
            # Mettre à jour état
            progress = int((frame_idx / total_frames) * 100)
            elapsed = time.time() - start_time
            fps_actual = frame_idx / elapsed if elapsed > 0 else 0
            remaining_frames = total_frames - frame_idx
            eta_seconds = int(remaining_frames / fps_actual) if fps_actual > 0 else 0
            
            jobs_state[job_id]['progress'] = progress
            jobs_state[job_id]['processed_frames'] = frame_idx
            jobs_state[job_id]['eta'] = eta_seconds
            
            if frame_idx % 10 == 0:
                logger.info(
                    f"[{job_id}] Progress: {progress}% "
                    f"({frame_idx}/{total_frames}) | "
                    f"Speed: {fps_actual:.2f} fps | "
                    f"ETA: {eta_seconds // 60}m {eta_seconds % 60}s"
                )
        
        cap.release()
        out.release()
        
        logger.info(f"✅ {job_id} restauration terminée : {output_path}")
        jobs_state[job_id]['status'] = 'COMPLETED'
        jobs_state[job_id]['progress'] = 100
        
    except Exception as e:
        logger.error(f"❌ {job_id} erreur : {e}", exc_info=True)
        jobs_state[job_id]['status'] = 'FAILED'
        jobs_state[job_id]['error'] = str(e)

@app.get("/status/{job_id}")
async def get_status(job_id: str) -> StatusResponse:
    """Récupérer statut d'un job"""
    
    if job_id not in jobs_state:
        raise HTTPException(status_code=404, detail=f"Job {job_id} non trouvé")
    
    state = jobs_state[job_id]
    
    return StatusResponse(
        jobId=job_id,
        status=state['status'],
        progress=state.get('progress', 0),
        processedFrames=state.get('processed_frames', 0),
        totalFrames=state.get('total_frames', 0),
        estimatedTimeRemaining=state.get('eta'),
        errorMessage=state.get('error')
    )

@app.get("/models/info")
async def models_info():
    """Informations sur les modèles chargés"""
    return {
        "models": [
            {
                "name": "RealESRGAN_x4plus",
                "purpose": "Upscaling 4x + défloutage neural",
                "device": str(DEVICE),
                "precision": "FP16" if esrgan_model.half_precision else "FP32"
            },
            {
                "name": "FSR3 Post-Processor",
                "purpose": "Amélioration contraste + sharpening",
                "sharpness": fsr3_processor.sharpness,
                "contrast_boost": fsr3_processor.contrast_boost
            }
        ]
    }

if __name__ == "__main__":
    uvicorn.run(
        app,
        host="0.0.0.0",
        port=8888,
        log_level="info"
    )
