-- ============================================
-- Schéma PostgreSQL - Restauration Vidéo
-- ============================================

-- Enum pour statut job
CREATE TYPE job_status AS ENUM (
    'QUEUED',
    'PROCESSING',
    'COMPLETED',
    'FAILED',
    'CANCELLED'
);

-- Table principale : jobs
CREATE TABLE restore_jobs (
    id VARCHAR(36) PRIMARY KEY,
    
    -- Métadonnées fichier
    original_filename VARCHAR(255) NOT NULL,
    original_size BIGINT NOT NULL,
    input_path TEXT NOT NULL,
    output_path TEXT,
    output_filename VARCHAR(255),
    
    -- Statut
    status job_status DEFAULT 'QUEUED' NOT NULL,
    progress INT DEFAULT 0 CHECK (progress >= 0 AND progress <= 100),
    
    -- Vidéo
    duration_seconds INT,
    width INT,
    height INT,
    fps DECIMAL(6, 2),
    total_frames INT,
    processed_frames INT DEFAULT 0,
    
    -- Traitement
    enable_fsr3 BOOLEAN DEFAULT TRUE,
    scheduled_for_nightly BOOLEAN DEFAULT FALSE,
    
    -- Timestamps
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP NOT NULL,
    scheduled_at TIMESTAMP,
    started_at TIMESTAMP,
    completed_at TIMESTAMP,
    estimated_completion TIMESTAMP,
    
    -- Erreurs
    error_message TEXT,
    
    -- Requester
    requester_ip VARCHAR(45),
    requester_user_agent TEXT,
    
    INDEX idx_status (status),
    INDEX idx_created_at (created_at DESC),
    INDEX idx_scheduled_at (scheduled_at)
);

-- Historique événements job (audit)
CREATE TABLE job_events (
    id SERIAL PRIMARY KEY,
    job_id VARCHAR(36) NOT NULL REFERENCES restore_jobs(id) ON DELETE CASCADE,
    event_type VARCHAR(50) NOT NULL,  -- CREATED, QUEUED, STARTED, PROGRESS, COMPLETED, ERROR
    event_data JSONB,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP NOT NULL,
    
    INDEX idx_job_id (job_id),
    INDEX idx_created_at (created_at DESC)
);

-- Configuration système
CREATE TABLE config (
    key VARCHAR(100) PRIMARY KEY,
    value TEXT,
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
);

-- Inserts configuration par défaut
INSERT INTO config (key, value) VALUES
    ('max_concurrent_jobs', '2'),
    ('max_upload_size_mb', '2048'),
    ('gpu_device', '0'),
    ('fsr3_enabled', 'true'),
    ('cleanup_retention_days', '30'),
    ('worker_timeout_seconds', '3600')
ON CONFLICT (key) DO NOTHING;

-- Stats agrégées (pour dashboard)
CREATE MATERIALIZED VIEW job_stats AS
SELECT
    DATE(created_at) as date,
    COUNT(*) as total_jobs,
    SUM(CASE WHEN status = 'COMPLETED' THEN 1 ELSE 0 END) as completed_jobs,
    SUM(CASE WHEN status = 'FAILED' THEN 1 ELSE 0 END) as failed_jobs,
    SUM(original_size) as total_input_bytes,
    AVG(EXTRACT(EPOCH FROM (completed_at - started_at))) as avg_duration_seconds
FROM restore_jobs
WHERE created_at >= CURRENT_DATE - INTERVAL '90 days'
GROUP BY DATE(created_at)
ORDER BY date DESC;

-- Index pour performances
CREATE INDEX idx_restore_jobs_status ON restore_jobs(status);
CREATE INDEX idx_restore_jobs_created ON restore_jobs(created_at DESC);
CREATE INDEX idx_restore_jobs_scheduled ON restore_jobs(scheduled_at) 
    WHERE scheduled_for_nightly = TRUE;
CREATE INDEX idx_job_events_job_id ON job_events(job_id);
CREATE INDEX idx_job_events_type ON job_events(event_type);

-- Trigger : mise à jour completed_at
CREATE OR REPLACE FUNCTION update_completed_at()
RETURNS TRIGGER AS $$
BEGIN
    IF NEW.status IN ('COMPLETED', 'FAILED', 'CANCELLED') THEN
        NEW.completed_at = CURRENT_TIMESTAMP;
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER job_completion_trigger
BEFORE UPDATE ON restore_jobs
FOR EACH ROW
EXECUTE FUNCTION update_completed_at();

-- Trigger : log événements
CREATE OR REPLACE FUNCTION log_job_event()
RETURNS TRIGGER AS $$
BEGIN
    INSERT INTO job_events (job_id, event_type, event_data)
    VALUES (
        NEW.id,
        'STATUS_CHANGE',
        jsonb_build_object(
            'old_status', OLD.status,
            'new_status', NEW.status,
            'progress', NEW.progress
        )
    );
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER job_event_trigger
AFTER UPDATE ON restore_jobs
FOR EACH ROW
WHEN (OLD.status IS DISTINCT FROM NEW.status)
EXECUTE FUNCTION log_job_event();

-- Vue pour jobs en attente
CREATE VIEW pending_jobs AS
SELECT *
FROM restore_jobs
WHERE status IN ('QUEUED', 'PROCESSING')
ORDER BY created_at ASC;

-- Vue pour jobs terminés (7 derniers jours)
CREATE VIEW recent_completed_jobs AS
SELECT *
FROM restore_jobs
WHERE status = 'COMPLETED'
  AND completed_at >= CURRENT_TIMESTAMP - INTERVAL '7 days'
ORDER BY completed_at DESC;

GRANT ALL PRIVILEGES ON ALL TABLES IN SCHEMA public TO restoration;
GRANT ALL PRIVILEGES ON ALL SEQUENCES IN SCHEMA public TO restoration;