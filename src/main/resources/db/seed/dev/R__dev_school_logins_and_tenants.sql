-- ============================================================
-- DEV ONLY: school logins + tenant rows for local development.
--
-- Loaded only by the `dev` profile (application-dev.yml adds
-- classpath:db/seed/dev to vidya.flyway.master.locations). It is NOT in
-- db/migration/master, so staging/production never run it.
--
-- Repeatable migration (R__): Flyway runs it after all versioned migrations on a
-- fresh vidya_master, and again whenever this file changes. Every statement is
-- idempotent, so re-runs never duplicate or overwrite existing rows.
--
-- The tenant DATABASE itself is created at startup by DevTenantAutoProvisioner
-- (CREATE DATABASE cannot run inside a Flyway migration).
--
-- Dev passwords (BCrypt hashes below; never reuse these anywhere real):
--   admin@delhiheritage.edu.in      SchoolAdmin@123   SCHOOL_ADMIN
--   principal@delhiheritage.edu.in  Principal@123     PRINCIPAL
-- ============================================================

-- 1. School logins for Delhi Heritage Public School (seeded by V18).
INSERT INTO platform_user (user_code, email, password_hash, first_name, last_name, status, platform_role, school_id)
SELECT v.user_code, v.email, v.password_hash, v.first_name, v.last_name, 'ACTIVE', v.platform_role, s.id
FROM (VALUES
        ('USR-DHPSADM1', 'admin@delhiheritage.edu.in',
         '$2a$10$ACvSfCIDax1.o7CE2W8/TuGnBmO50F4ijCuTYu0kLlhwEGc0idbxq', 'School', 'Administrator', 'SCHOOL_ADMIN'),
        ('USR-DHPSPRN1', 'principal@delhiheritage.edu.in',
         '$2a$10$kwf/7zckBbxZPNR73li37.Z.mtTqerF6h.Wp7d354FhdtCNbL9jEe', 'School', 'Principal', 'PRINCIPAL')
     ) AS v(user_code, email, password_hash, first_name, last_name, platform_role)
JOIN school s ON s.id = 'f0000000-0000-0000-0000-000000000001'
ON CONFLICT DO NOTHING;

-- 2. Tenant row with a FIXED code, so the tenant database name stays the same
--    (vidya_tenant_dhps0001) every time vidya_master is recreated. Credentials are
--    reference keys, resolved from env vars / dev config — never stored here.
INSERT INTO tenant (tenant_code, school_id, status, database_identifier, database_host, database_port,
                    database_name, database_username_ref, database_password_ref)
SELECT 'dhps0001', s.id, 'CREATED', 'vidya_tenant_dhps0001', 'localhost', 5432,
       'vidya_tenant_dhps0001', 'TENANT_DB_USER', 'TENANT_DB_PASS'
FROM school s
WHERE s.id = 'f0000000-0000-0000-0000-000000000001'
ON CONFLICT DO NOTHING;

UPDATE school s
SET tenant_id = t.id
FROM tenant t
WHERE t.school_id = s.id
  AND s.id = 'f0000000-0000-0000-0000-000000000001'
  AND s.tenant_id IS NULL;
