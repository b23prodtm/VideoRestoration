package fr.restoration.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.LocalDateTime;
import java.util.Map;

/**
 * DTO pour réponse upload
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@JsonInclude(JsonInclude.Include.NON_NULL)
public class UploadResponse {
    private String jobId;
    private String status;  // success, error
    private String message;
    private Map<String, String> data;
}

/**
 * DTO pour statut job
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@JsonInclude(JsonInclude.Include.NON_NULL)
public class JobStatusResponse {
    private String jobId;
    private String status;  // QUEUED, PROCESSING, COMPLETED, FAILED
    private Integer progress;  // 0-100
    private Integer processedFrames;
    private Integer totalFrames;
    private Integer estimatedTimeRemaining;  // seconds
    private String errorMessage;
    private LocalDateTime createdAt;
    private LocalDateTime startedAt;
    private LocalDateTime completedAt;
}

/**
 * DTO pour liste jobs
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class JobListItem {
    private String jobId;
    private String status;
    private Integer progress;
    private String filename;
    private LocalDateTime createdAt;
    private LocalDateTime completedAt;
}