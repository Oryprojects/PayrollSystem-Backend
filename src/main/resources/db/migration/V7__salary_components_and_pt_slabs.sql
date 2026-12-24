-- ══════════════════════════════════════════════════════════════════
-- V7__salary_components_and_pt_slabs.sql
-- Salary Components + AP Professional Tax Slabs
-- ══════════════════════════════════════════════════════════════════

-- ─────────────────────────────────────────
-- SALARY COMPONENTS
-- Stores all earnings/deduction components
-- with their calculation method and %
-- ─────────────────────────────────────────
CREATE TABLE IF NOT EXISTS salary_components (
    id                  BIGSERIAL PRIMARY KEY,
    code                VARCHAR(50)  NOT NULL UNIQUE,
    name                VARCHAR(100) NOT NULL,
    component_type      VARCHAR(20)  NOT NULL CHECK (component_type IN ('EARNING', 'DEDUCTION')),
    calc_method         VARCHAR(30)  NOT NULL CHECK (calc_method IN ('PERCENTAGE_OF_GROSS', 'FIXED', 'STATUTORY_SLAB')),
    percentage          NUMERIC(5,2),
    fixed_amount        NUMERIC(10,2),
    statutory_cap       NUMERIC(10,2),
    is_statutory        BOOLEAN      NOT NULL DEFAULT FALSE,
    is_taxable          BOOLEAN      NOT NULL DEFAULT TRUE,
    is_active           BOOLEAN      NOT NULL DEFAULT TRUE,
    display_order       INTEGER      NOT NULL DEFAULT 0,
    effective_from      DATE         NOT NULL DEFAULT CURRENT_DATE,
    created_at          TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at          TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- ─────────────────────────────────────────
-- SALARY COMPONENT HISTORY
-- Immutable audit trail — never delete rows
-- ─────────────────────────────────────────
CREATE TABLE IF NOT EXISTS salary_component_history (
    id              BIGSERIAL PRIMARY KEY,
    component_id    BIGINT       NOT NULL REFERENCES salary_components(id),
    changed_field   VARCHAR(100) NOT NULL,
    old_value       TEXT,
    new_value       TEXT,
    changed_by      VARCHAR(255) NOT NULL,
    changed_at      TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- ─────────────────────────────────────────
-- PT SLABS
-- AP Professional Tax slab configuration
-- ─────────────────────────────────────────
CREATE TABLE IF NOT EXISTS pt_slabs (
    id              BIGSERIAL PRIMARY KEY,
    min_salary      NUMERIC(10,2) NOT NULL,
    max_salary      NUMERIC(10,2),
    monthly_pt      NUMERIC(8,2)  NOT NULL,
    state_code      VARCHAR(5)    NOT NULL DEFAULT 'AP',
    financial_year  VARCHAR(10)   NOT NULL DEFAULT '2025-26',
    is_active       BOOLEAN       NOT NULL DEFAULT TRUE,
    created_at      TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- ─────────────────────────────────────────
-- INDEXES
-- ─────────────────────────────────────────
CREATE INDEX IF NOT EXISTS idx_salary_components_active
    ON salary_components(is_active, display_order);

CREATE INDEX IF NOT EXISTS idx_salary_components_effective
    ON salary_components(effective_from);

CREATE INDEX IF NOT EXISTS idx_pt_slabs_state_fy
    ON pt_slabs(state_code, financial_year, is_active);

CREATE INDEX IF NOT EXISTS idx_component_history_component
    ON salary_component_history(component_id, changed_at);

-- ─────────────────────────────────────────
-- SEED: OFPS Salary Components
-- Your confirmed structure:
-- Basic 40%, HRA 20%, Conv 11.25%,
-- Medical 6.25%, Special 22.5%,
-- PF capped ₹1800, PT via slab
-- ─────────────────────────────────────────
INSERT INTO salary_components
    (code, name, component_type, calc_method, percentage, statutory_cap, is_statutory, is_taxable, display_order, effective_from)
VALUES
    ('BASIC',     'Basic Salary',        'EARNING',   'PERCENTAGE_OF_GROSS', 40.00, NULL,    FALSE, TRUE,  1, '2025-04-01'),
    ('HRA',       'House Rent Allowance','EARNING',   'PERCENTAGE_OF_GROSS', 20.00, NULL,    FALSE, TRUE,  2, '2025-04-01'),
    ('CONV',      'Conveyance Allowance','EARNING',   'PERCENTAGE_OF_GROSS', 11.25, NULL,    FALSE, FALSE, 3, '2025-04-01'),
    ('MEDICAL',   'Medical Allowance',   'EARNING',   'PERCENTAGE_OF_GROSS',  6.25, NULL,    FALSE, FALSE, 4, '2025-04-01'),
    ('SPECIAL',   'Special Allowance',   'EARNING',   'PERCENTAGE_OF_GROSS', 22.50, NULL,    FALSE, TRUE,  5, '2025-04-01'),
    ('PF',        'Provident Fund',      'DEDUCTION', 'PERCENTAGE_OF_GROSS', 12.00, 1800.00, TRUE,  FALSE, 6, '2025-04-01'),
    ('PT',        'Professional Tax',    'DEDUCTION', 'STATUTORY_SLAB',       NULL, NULL,    TRUE,  FALSE, 7, '2025-04-01')
ON CONFLICT (code) DO NOTHING;

-- ─────────────────────────────────────────
-- SEED: AP PT Slabs (FY 2025-26)
-- ₹0–15000     → ₹0/month
-- ₹15001–20000 → ₹150/month
-- ₹20001+      → ₹200/month
-- ─────────────────────────────────────────
INSERT INTO pt_slabs
    (min_salary, max_salary, monthly_pt, state_code, financial_year)
VALUES
    (0.00,     15000.00, 0.00,   'AP', '2025-26'),
    (15001.00, 20000.00, 150.00, 'AP', '2025-26'),
    (20001.00, NULL,     200.00, 'AP', '2025-26')
ON CONFLICT DO NOTHING;
