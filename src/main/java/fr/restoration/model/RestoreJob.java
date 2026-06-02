package fr.restoration.model;

import lombok.*;
import jakarta.persistence.*;
import java.time.LocalDateTime;

/**
 * Enum statut job
 */
public enum JobStatus {
    QUEUED, PROCESSING, COMPLETED, FAILED, CANCELLED
}

/**
 * Entité RestoreJob - Persister en PostgreSQL
 */
@Entity
@Table(name = "restore_jobs")
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class RestoreJob {

    @Id
    @Column(length = 36)
    private String id;

    // Fichier
    @Column(nullable = false)
    private String originalFilename;

    @Column(nullable = false)
    private Long originalSize;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String inputPath;

    @Column(columnDefinition = "TEXT")
    private String outputPath;

    @Column(length = 255)
    private String outputFilename;

    // Statut
    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private JobStatus status;

    @Column(nullable = false)
    private Integer progress;

    // Métadonnées vidéo
    private Integer durationSeconds;
    private Integer width;
    private Integer height;
    private Double fps;
    private Integer totalFrames;
    private Integer processedFrames;

    // Options
    private Boolean enableFsr3;
    private Boolean scheduledForNightly;

    // Timestamps
    @Column(nullable = false)
    private LocalDateTime createdAt;

    private LocalDateTime scheduledAt;
    private LocalDateTime startedAt;
    private LocalDateTime completedAt;
    private LocalDateTime estimatedCompletion;

    // Erreur
    @Column(columnDefinition = "TEXT")
    private String errorMessage;

    // Requester
    @Column(length = 45)
    private String requesterIp;

    @Column(columnDefinition = "TEXT")
    private String requesterUserAgent;

    // ============== Methods ==============

    public Integer getEstimatedTimeRemaining() {
        if (estimatedCompletion == null) return null;
        long remaining = estimatedCompletion.atZone(java.time.ZoneId.systemDefault())
            .toInstant()
            .getEpochSecond() - System.currentTimeMillis() / 1000;
        return Math.max(0, (int) remaining);
    }

    public boolean isCompleted() {
        return status == JobStatus.COMPLETED;
    }

    public boolean isFailed() {
        return status == JobStatus.FAILED;
    }

    public boolean isProcessing() {
        return status == JobStatus.PROCESSING;
    }
}