package fr.restoration.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.data.redis.core.RedisTemplate;

import fr.restoration.model.RestoreJob;
import fr.restoration.model.JobStatus;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.TimeUnit;

/**
 * Service orchestration jobs vidéo
 * - Créer jobs
 * - Enqueuer → worker Python
 * - Tracker progrès (Redis pubsub)
 * - Cleanup auto
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class VideoRestorationService {

    @Value("${app.upload.directory:/mnt/data/input}")
    private String uploadDir;

    @Value("${app.output.directory:/mnt/data/output}")
    private String outputDir;

    @Value("${app.worker.url:http://localhost:8888}")
    private String workerUrl;

    @Value("${app.worker.max-concurrent-jobs:2}")
    private int maxConcurrentJobs;

    private final RedisTemplate<String, Object> redisTemplate;

    // Mock repository (remplacer par vrai repo JPA)
    private final Map<String, RestoreJob> jobsStore = new HashMap<>();

    /**
     * Créer job depuis upload
     */
    public RestoreJob createJobFromUpload(
            MultipartFile file,
            boolean enableFsr3,
            boolean scheduleNightly) throws Exception {

        String jobId = UUID.randomUUID().toString();
        
        // Sauvegarder fichier
        String fileName = System.currentTimeMillis() + "_" + file.getOriginalFilename();
        Path inputPath = Paths.get(uploadDir, fileName);
        Files.createDirectories(inputPath.getParent());
        Files.write(inputPath, file.getBytes());

        log.info("📥 Fichier sauvegardé: {} ({})", inputPath, file.getSize());

        // Créer job
        RestoreJob job = RestoreJob.builder()
            .id(jobId)
            .originalFilename(file.getOriginalFilename())
            .originalSize(file.getSize())
            .inputPath(inputPath.toString())
            .status(scheduleNightly ? JobStatus.QUEUED : JobStatus.QUEUED)
            .progress(0)
            .enableFsr3(enableFsr3)
            .scheduledForNightly(scheduleNightly)
            .createdAt(LocalDateTime.now())
            .processedFrames(0)
            .build();

        jobsStore.put(jobId, job);

        // Enqueuer
        enqueueJob(jobId);

        return job;
    }

    /**
     * Enqueuer job vers worker Python
     */
    public void enqueueJob(String jobId) {
        try {
            RestoreJob job = jobsStore.get(jobId);
            if (job == null) {
                log.error("❌ Job {} non trouvé", jobId);
                return;
            }

            // Vérifier queue size
            long queueSize = redisTemplate.opsForList()
                .size("job_queue");

            if (queueSize >= maxConcurrentJobs) {
                log.info("⏳ Queue pleine ({}), job {} en attente", queueSize, jobId);
                redisTemplate.opsForList().rightPush("job_queue", jobId);
                return;
            }

            // Envoyer au worker
            job.setStatus(JobStatus.PROCESSING);
            job.setStartedAt(LocalDateTime.now());

            // POST /process au worker
            sendToWorker(job);

            log.info("✅ Job {} envoyé au worker", jobId);

        } catch (Exception e) {
            log.error("❌ Erreur enqueuement {}", jobId, e);
            RestoreJob job = jobsStore.get(jobId);
            if (job != null) {
                job.setStatus(JobStatus.FAILED);
                job.setErrorMessage(e.getMessage());
            }
        }
    }

    /**
     * Envoyer requête POST au worker Python
     */
    private void sendToWorker(RestoreJob job) {
        // Implémentation simplifié (voir Spring RestTemplate en production)
        String url = workerUrl + "/process";
        
        // Construction JSON
        String json = String.format(
            """
            {
              "job_id": "%s",
              "input_path": "%s",
              "output_path": "%s",
              "enable_fsr3": %b
            }
            """,
            job.getId(),
            job.getInputPath(),
            Paths.get(outputDir, job.getId() + "_restored.mp4"),
            job.getEnableFsr3()
        );

        log.debug("📤 Requête worker: {}", json);

        // TODO: Utiliser RestTemplate ou OkHttp pour POST
        // À faire pour POC: curl ou simple HTTP call
    }

    /**
     * Récupérer job par ID
     */
    public RestoreJob getJobById(String jobId) {
        return jobsStore.get(jobId);
    }

    /**
     * Lister jobs avec filtrage
     */
    public List<RestoreJob> listJobs(String statusFilter, int limit) {
        return jobsStore.values().stream()
            .filter(job -> statusFilter == null || job.getStatus().name().equals(statusFilter))
            .limit(limit)
            .sorted((a, b) -> b.getCreatedAt().compareTo(a.getCreatedAt()))
            .toList();
    }

    /**
     * Annuler job
     */
    public void cancelJob(String jobId) {
        RestoreJob job = jobsStore.get(jobId);
        if (job != null && job.getStatus() != JobStatus.COMPLETED) {
            job.setStatus(JobStatus.CANCELLED);
            log.info("✅ Job {} annulé", jobId);
        }
    }

    /**
     * Mettre à jour progrès job (appelé par worker via Redis pubsub)
     */
    @Async
    public void updateJobProgress(String jobId, int progress, int processedFrames, 
                                  int totalFrames, int estimatedTimeRemaining) {
        RestoreJob job = jobsStore.get(jobId);
        if (job == null) return;

        job.setProgress(progress);
        job.setProcessedFrames(processedFrames);
        job.setTotalFrames(totalFrames);

        if (estimatedTimeRemaining > 0) {
            job.setEstimatedCompletion(
                LocalDateTime.now().plusSeconds(estimatedTimeRemaining)
            );
        }

        log.debug("[{}] Progress: {}%", jobId, progress);
    }

    /**
     * Marquer job comme complété
     */
    public void completeJob(String jobId, String outputPath) {
        RestoreJob job = jobsStore.get(jobId);
        if (job == null) return;

        job.setStatus(JobStatus.COMPLETED);
        job.setProgress(100);
        job.setCompletedAt(LocalDateTime.now());
        job.setOutputPath(outputPath);
        job.setOutputFilename(
            new File(outputPath).getName()
        );

        log.info("✅ Job {} complété", jobId);
    }

    /**
     * Marquer job comme échoué
     */
    public void failJob(String jobId, String errorMessage) {
        RestoreJob job = jobsStore.get(jobId);
        if (job == null) return;

        job.setStatus(JobStatus.FAILED);
        job.setErrorMessage(errorMessage);
        job.setCompletedAt(LocalDateTime.now());

        log.error("❌ Job {} échoué: {}", jobId, errorMessage);
    }

    /**
     * Vérifier santé services
     */
    public boolean isWorkerHealthy() {
        try {
            // Ping worker
            // TODO: Implémenter avec RestTemplate
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public boolean isDatabaseHealthy() {
        // TODO: Implémenter avec repository
        return !jobsStore.isEmpty();
    }

    public boolean isQueueHealthy() {
        try {
            redisTemplate.opsForValue().get("queue_health");
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}