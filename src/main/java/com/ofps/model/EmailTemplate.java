package com.ofps.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Data;

import java.time.LocalDateTime;

/** An e-mail an Admin may reword in Settings. A missing row means the built-in wording (EmailScenario, TerminationEmailTemplate). */
@Entity
@Table(name = "email_templates")
@Data
public class EmailTemplate {

    @Id
    @Column(name = "template_key", length = 60)
    private String key;

    @Column(nullable = false, length = 200)
    private String subject;

    @Column(nullable = false, length = 4000)
    private String body;

    @Column(name = "asset_handover", length = 1500)
    private String assetHandover;

    @Column(name = "fnf_timeline", length = 500)
    private String fnfTimeline;

    /** Only for the e-mails that can be switched off; null means as built in (AutomatedEmails). */
    @Column(name = "enabled")
    private Boolean enabled;

    @Column(name = "updated_by")
    private String updatedBy;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;
}
