package com.ofps.model;

import jakarta.persistence.*;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.AllArgsConstructor;

import java.time.LocalDateTime;

/**
 * Stores HRMS integration configuration (API key, base URL, etc.)
 * Only one active config record at a time (singleton via id=1).
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Entity
@Table(name = "hrms_config")
public class HrmsConfig {

    @Id
    private Long id = 1L; // Singleton config

    @Column(name = "api_base_url", length = 500)
    private String apiBaseUrl;

    @Column(name = "api_key", length = 500)
    private String apiKey;

    /**
     * 'ACTIVE' | 'DEGRADED' | 'UNCONFIGURED'
     */
    @Column(name = "connection_status", length = 20)
    private String connectionStatus = "UNCONFIGURED";

    @Column(name = "last_sync_at")
    private LocalDateTime lastSyncAt;

    @Column(name = "last_synced_count")
    private Integer lastSyncedCount = 0;

    @Column(name = "sync_enabled")
    private boolean syncEnabled = false;

    @Column(name = "last_error_message", length = 1000)
    private String lastErrorMessage;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    @PrePersist
    @PreUpdate
    protected void onUpdate() {
        updatedAt = LocalDateTime.now();
    }
}
