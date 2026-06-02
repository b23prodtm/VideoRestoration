package fr.restoration.controller;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import fr.restoration.model.RestoreJob;
import fr.restoration.model.JobStatus;
import fr.restoration.service.VideoRestorationService;
import fr.restoration.dto.*;

import java.io.File;
import java.io.FileInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.*;

/**
 * API REST pour restauration vidéo Super 8
 * 
 * Endpoints:
 * - POST   /api/restore/upload          : Uploader film + enqueuer
 * - GET    /api/restore/status/{jobId}  : Récupérer statut
 * - GET    /api/restore/download/{jobId}: Télécharger vidéo restaurée
 * - GET    /api/restore/jobs            : Lister jobs
 * - DELETE /api/restore/cancel/{jobId}  : Annuler job
 */
@RestController
@RequestMapping("/api/restore")
@RequiredArgsConstructor
@Slf4j
public class VideoRestoreController {

    private final VideoRestorationService restorationService;

    /**
     * POST /api/restore/upload
     * 
     * Uploader film Super 8 + enqueuer restauration
     * 
     * Form params:
     *   - file (required)     : vidéo source (MP4, MOV, AVI)
     *   - enableFsr3 (opt)    : activer post-processing FSR3 (default: true)
     *   - scheduleNightly     : programmer pour batch nocturne (default: false)
     */
    @PostMapping("/upload")
    public ResponseEntity<UploadResponse> uploadVideo(
            @RequestParam MultipartFile file,
            @RequestParam(defaultValue = "true") boolean enableFsr3,
            @RequestParam(defaultValue = "false") boolean scheduleNightly) {
        
        try {
            log.info("📥 Upload détecté : {} ({} bytes)", 
                file.getOriginalFilename(), file.getSize());
            
            // Validation format vidéo
            if (!isValidVideoFormat(file)) {
                log.warn("❌ Format vidéo invalide : {}", file.getContentType());
                return ResponseEntity.badRequest().body(
                    new UploadResponse(null, "error", 
                        "Format vidéo non supporté. Acceptés: MP4, MOV, AVI, MKV")
                );
            }
            
            // Validation taille (limite: 2GB)
            if (file.getSize() > 2L * 1024 * 1024 * 1024) {
                log.warn("❌ Fichier trop volumineux : {} MB", file.getSize() / (1024 * 1024));
                return ResponseEntity.badRequest().body(
                    new UploadResponse(null, "error", 
                        "Fichier > 2 GB non supporté")
                );
            }
            
            // Créer job
            RestoreJob job = restorationService.createJobFromUpload(
                file,
                enableFsr3,
                scheduleNightly
            );
            
            log.info("✅ Job créé : {} (status: {})", job.getId(), job.getStatus());
            
            return ResponseEntity.accepted().body(
                new UploadResponse(
                    job.getId(),
                    "success",
                    "Fichier uploadé et enqueué pour restauration",
                    Map.of(
                        "estimatedDuration", 
                        estimateProcessingTime(file.getSize()),
                        "scheduledFor",
                        scheduleNightly ? "23:00 (batch nocturne)" : "immédiat"
                    )
                )
            );
            
        } catch (Exception e) {
            log.error("❌ Erreur upload", e);
            return ResponseEntity.internalServerError().body(
                new UploadResponse(null, "error", 
                    "Erreur serveur : " + e.getMessage())
            );
        }
    }

    /**
     * GET /api/restore/status/{jobId}
     * 
     * Récupérer statut et progrès d'un job
     */
    @GetMapping("/status/{jobId}")
    public ResponseEntity<?> getStatus(@PathVariable String jobId) {
        try {
            RestoreJob job = restorationService.getJobById(jobId);
            
            if (job == null) {
                return ResponseEntity.notFound().build();
            }
            
            JobStatusResponse response = new JobStatusResponse(
                job.getId(),
                job.getStatus().name(),
                job.getProgress(),
                job.getProcessedFrames(),
                job.getTotalFrames(),
                job.getEstimatedTimeRemaining(),
                job.getErrorMessage(),
                job.getCreatedAt(),
                job.getStartedAt(),
                job.getCompletedAt()
            );
            
            return ResponseEntity.ok(response);
            
        } catch (Exception e) {
            log.error("❌ Erreur statut {}", jobId, e);
            return ResponseEntity.internalServerError().build();
        }
    }

    /**
     * GET /api/restore/download/{jobId}
     * 
     * Télécharger vidéo restaurée (streaming)
     */
    @GetMapping("/download/{jobId}")
    public ResponseEntity<StreamingResponseBody> downloadRestored(
            @PathVariable String jobId) {
        
        try {
            RestoreJob job = restorationService.getJobById(jobId);
            
            if (job == null) {
                return ResponseEntity.notFound().build();
            }
            
            if (job.getStatus() != JobStatus.COMPLETED) {
                log.warn("❌ Job {} pas complété (status: {})", 
                    jobId, job.getStatus());
                return ResponseEntity.status(409).build();  // Conflict
            }
            
            File outputFile = new File(job.getOutputPath());
            if (!outputFile.exists()) {
                log.error("❌ Fichier sortie inexistant : {}", job.getOutputPath());
                return ResponseEntity.notFound().build();
            }
            
            log.info("📥 Téléchargement {} ({} bytes)", jobId, outputFile.length());
            
            StreamingResponseBody body = output -> {
                try (FileInputStream fis = new FileInputStream(outputFile)) {
                    byte[] buffer = new byte[4096];
                    int bytesRead;
                    while ((bytesRead = fis.read(buffer)) != -1) {
                        output.write(buffer, 0, bytesRead);
                    }
                } catch (Exception e) {
                    log.error("❌ Erreur streaming {}", jobId, e);
                    throw e;
                }
            };
            
            return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, 
                    "attachment; filename=\"" + job.getOutputFilename() + "\"")
                .header(HttpHeaders.CONTENT_TYPE, MediaType.VIDEO_MP4_VALUE)
                .header(HttpHeaders.CONTENT_LENGTH, String.valueOf(outputFile.length()))
                .body(body);
            
        } catch (Exception e) {
            log.error("❌ Erreur download {}", jobId, e);
            return ResponseEntity.internalServerError().build();
        }
    }

    /**
     * GET /api/restore/jobs
     * 
     * Lister jobs avec filtrage par statut
     */
    @GetMapping("/jobs")
    public ResponseEntity<List<JobStatusResponse>> listJobs(
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "10") int limit) {
        
        try {
            List<RestoreJob> jobs = restorationService.listJobs(status, limit);
            
            List<JobStatusResponse> responses = jobs.stream()
                .map(job -> new JobStatusResponse(
                    job.getId(),
                    job.getStatus().name(),
                    job.getProgress(),
                    job.getProcessedFrames(),
                    job.getTotalFrames(),
                    job.getEstimatedTimeRemaining(),
                    job.getErrorMessage(),
                    job.getCreatedAt(),
                    job.getStartedAt(),
                    job.getCompletedAt()
                ))
                .toList();
            
            return ResponseEntity.ok(responses);
            
        } catch (Exception e) {
            log.error("❌ Erreur listage jobs", e);
            return ResponseEntity.internalServerError().build();
        }
    }

    /**
     * DELETE /api/restore/cancel/{jobId}
     * 
     * Annuler job (si pas complété)
     */
    @DeleteMapping("/cancel/{jobId}")
    public ResponseEntity<?> cancelJob(@PathVariable String jobId) {
        try {
            RestoreJob job = restorationService.getJobById(jobId);
            
            if (job == null) {
                return ResponseEntity.notFound().build();
            }
            
            if (job.getStatus() == JobStatus.COMPLETED || 
                job.getStatus() == JobStatus.FAILED) {
                return ResponseEntity.badRequest().body(
                    Map.of("error", "Job non cancellable (status: " + job.getStatus() + ")")
                );
            }
            
            restorationService.cancelJob(jobId);
            
            log.info("✅ Job {} annulé", jobId);
            
            return ResponseEntity.ok(
                Map.of("jobId", jobId, "status", "CANCELLED")
            );
            
        } catch (Exception e) {
            log.error("❌ Erreur annulation {}", jobId, e);
            return ResponseEntity.internalServerError().build();
        }
    }

    /**
     * GET /health
     * 
     * Health check applicatif
     */
    @GetMapping("/health")
    public ResponseEntity<?> health() {
        try {
            return ResponseEntity.ok(Map.of(
                "status", "ok",
                "timestamp", System.currentTimeMillis(),
                "services", Map.of(
                    "worker", restorationService.isWorkerHealthy() ? "up" : "down",
                    "database", restorationService.isDatabaseHealthy() ? "up" : "down",
                    "queue", restorationService.isQueueHealthy() ? "up" : "down"
                )
            ));
        } catch (Exception e) {
            log.error("❌ Health check failed", e);
            return ResponseEntity.internalServerError().body(
                Map.of("status", "error", "error", e.getMessage())
            );
        }
    }

    // ============== Helpers ==============

    private boolean isValidVideoFormat(MultipartFile file) {
        String contentType = file.getContentType();
        String filename = file.getOriginalFilename();
        
        if (contentType == null || filename == null) {
            return false;
        }
        
        String[] validExtensions = {".mp4", ".mov", ".avi", ".mkv", ".m4v"};
        String lowerFilename = filename.toLowerCase();
        
        boolean hasValidExtension = Arrays.stream(validExtensions)
            .anyMatch(lowerFilename::endsWith);
        
        boolean hasValidContentType = 
            contentType.startsWith("video/") ||
            contentType.equals("application/octet-stream");
        
        return hasValidExtension && hasValidContentType;
    }

    private String estimateProcessingTime(long fileSize) {
        // Estimation : ~5-10 min par GB (dépend GPU)
        long sizeGB = fileSize / (1024 * 1024 * 1024);
        long estimateMinutes = sizeGB * 7;  // moyenne 7 min/GB
        
        if (estimateMinutes < 1) return "< 1 minute";
        if (estimateMinutes < 60) return estimateMinutes + " minutes";
        
        long hours = estimateMinutes / 60;
        long minutes = estimateMinutes % 60;
        return hours + "h " + minutes + "m";
    }
}