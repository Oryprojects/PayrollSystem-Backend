-- V55: Help & Support ticketing. Not modeled on approval_history (V46) — that
-- ledger is shaped for one-shot APPROVE/REJECT/RESET decisions, not a multi-message
-- thread. No enforced FK on employee_id, consistent with the rest of this schema
-- (nothing FKs to employees(id) — see EmployeeService.permanentDeleteEmployee).

CREATE TABLE IF NOT EXISTS support_tickets (
    id             BIGSERIAL     PRIMARY KEY,
    employee_id    VARCHAR(50)   NOT NULL,
    subject        VARCHAR(255)  NOT NULL,
    category       VARCHAR(30)   NOT NULL DEFAULT 'GENERAL',
    status         VARCHAR(20)   NOT NULL DEFAULT 'OPEN',
    priority       VARCHAR(10)   NOT NULL DEFAULT 'NORMAL',
    assigned_to    VARCHAR(150),
    created_at     TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at     TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    created_by     VARCHAR(150),
    updated_by     VARCHAR(150),
    version        INTEGER       NOT NULL DEFAULT 0,
    deleted_at     TIMESTAMP,
    CONSTRAINT chk_support_ticket_status CHECK (status IN ('OPEN','IN_PROGRESS','RESOLVED','CLOSED')),
    CONSTRAINT chk_support_ticket_category CHECK (category IN ('ATTENDANCE','PAYROLL','PROFILE','TECHNICAL','GENERAL')),
    CONSTRAINT chk_support_ticket_priority CHECK (priority IN ('LOW','NORMAL','HIGH'))
);

CREATE INDEX IF NOT EXISTS idx_support_tickets_employee ON support_tickets (employee_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_support_tickets_status ON support_tickets (status, created_at DESC);

CREATE TABLE IF NOT EXISTS support_ticket_messages (
    id             BIGSERIAL     PRIMARY KEY,
    ticket_id      BIGINT        NOT NULL REFERENCES support_tickets(id),
    sender_type    VARCHAR(10)   NOT NULL,
    sender_name    VARCHAR(150)  NOT NULL,
    message        TEXT          NOT NULL,
    created_at     TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at     TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    created_by     VARCHAR(150),
    updated_by     VARCHAR(150),
    version        INTEGER       NOT NULL DEFAULT 0,
    deleted_at     TIMESTAMP,
    CONSTRAINT chk_support_ticket_message_sender CHECK (sender_type IN ('EMPLOYEE','STAFF'))
);

CREATE INDEX IF NOT EXISTS idx_support_ticket_messages_ticket ON support_ticket_messages (ticket_id, created_at ASC);
