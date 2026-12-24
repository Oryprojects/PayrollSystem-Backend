-- V40: Whitelist the 5 real Ory Folks employees (post-rename canonical emails)
--      and the demo employee account so they can register/login.
--      Uses INSERT ... ON CONFLICT DO NOTHING so it is safe to run repeatedly.

INSERT INTO allowed_emails (email, added_by, created_at)
VALUES
    ('c.siva@oryfolks.com',      'SYSTEM', NOW()),  -- EMP-2024-001 Siva Kumar Chundru
    ('r.rahul@oryfolks.com',     'SYSTEM', NOW()),  -- EMP-2024-002 Rahul Ravula
    ('c.raviteja@oryfolks.com',  'SYSTEM', NOW()),  -- EMP-2024-003 Raviteja Chinnipireddy
    ('c.thanusree@oryfolks.com', 'SYSTEM', NOW()),  -- EMP-2024-004 Thanusree Challagundla
    ('u.neelakant@oryfolks.com', 'SYSTEM', NOW()),  -- EMP-2024-005 Neelakant Chandrasekhar Ullagaddi
    ('p.thanusha@oryfolks.com',  'SYSTEM', NOW())   -- EMP-DEMO     Thanusha Pamuru
ON CONFLICT (email) DO NOTHING;
