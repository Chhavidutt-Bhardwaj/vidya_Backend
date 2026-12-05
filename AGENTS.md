# AGENTS.md — Vidya Backend

Instructions for AI coding agents working on the Vidya backend (Spring Boot). Read this file before starting any backend task.

**Last verified:** 2026-12-05, against the source code (not against the docs). Commit `064a34c` (some untracked payment-reporting files present at the time were not reviewed).
**Test suite:** not run during that check. Run it yourself before you trust it (see §19).

---

## 0. How to use this file

1. Read this file first. If you also touch the frontend, read `../vidya_frontend/vidya-school-frontend/AGENTS.md` too.
2. If this file answers your question, don't scan the whole project. Open only the files listed for your task in §23.
3. **Trust the code over the docs.** `docs/ARCHITECTURE.md`, `PROJECT_OVERVIEW.md`, `README.md` and `docs/audit/*` are partly out of date. For example, they list fewer migrations than exist, say the server runs on port 8080 (it is 8085), and say student and parent access is denied (it is partly built). Module guides that sit next to the code (e.g. `tenantdata/fee/FEES.md`) are more current, but still check them against the code.
4. If you change architecture, conventions or an important rule, update this file in the same task.

---

## 1. Project overview

Vidya is a multi-tenant SaaS School Management System. A **platform** (Vidya staff, partner "communities", field agents) onboards schools, sells them subscriptions and provisions a dedicated database for each school. Each **school** (tenant) then runs its own operations: academics, students, staff, attendance, timetable, calendar, examinations and assessment, fees, and parent engagement.

This repository contains:
- the **REST API** (`/api/v1/**`), used by the Next.js school frontend (`../vidya_frontend/vidya-school-frontend`);
- a **server-rendered Thymeleaf UI** for platform users (`/login`, `/app/**`).

## 2. Backend architecture

- A modular monolith: one Spring Boot app, packages split by domain.
- Two database layers:
  - **Master DB**: the platform, plus identity and access for every user.
  - **One tenant DB per school**: all school data. Requests are routed to the right DB by the tenant code.
- Two security filter chains:
  - **Stateless JWT** for `/api/**` (`security/config/SecurityConfig.java`).
  - **Session cookie + CSRF** for the Thymeleaf UI (`web/security/WebSecurityConfig.java`, `@Order(1)`, matched only on `/login`, `/logout`, `/app/**`, `/vendor/**`, `/assets/**`).
- Request flow for the API:
  1. `CorrelationIdFilter`
  2. `JwtAuthenticationFilter` (token + active session check)
  3. `TenantResolutionFilter` (`@Order(3)`): resolves the tenant and checks access
  4. Controller (`@PreAuthorize`: permission + data scope)
  5. Service (`@Transactional` with the correct transaction manager)
  6. Repository
- Paths in the rest of this file are relative to `src/main/java/com/vidya/` unless they start with `src/` or `docs/`.

## 3. Technology stack (from `pom.xml`)

| Item | Version / note |
|---|---|
| Java | 25 (`java.version`) |
| Spring Boot | 4.1.1 (parent). Starters: webmvc, security, data-jpa, jdbc, validation, thymeleaf, mail, actuator, session-data-redis, flyway, data-mongodb |
| Database | PostgreSQL. Flyway with `flyway-database-postgresql` |
| JWT | `io.jsonwebtoken` jjwt 0.12.6 |
| API docs | springdoc-openapi 3.1.0. Swagger at `/swagger-ui.html`, spec at `/v3/api-docs`; both disabled in the `prod` profile |
| Other | Lombok, thymeleaf-extras-springsecurity6, Redis (Spring Session + tenant registry cache) |
| Tests | spring-boot-starter-*-test, spring-restdocs-mockmvc, Testcontainers PostgreSQL 1.20.4 |
| MongoDB | The dependency is present, but Mongo auto-configuration is **excluded** in `VidyaApplication.java` and no code uses it. Do not start using it without approval. |

## 4. Directory structure

```
pom.xml, mvnw                 Maven wrapper build
process.sh                    Production server manager (systemd deploy/rollback/logs). Don't change it casually.
docs/                         ARCHITECTURE.md (partly stale), security/, audit/, onboarding/
src/main/java/com/vidya/
  VidyaApplication.java
  common/   api/ (ApiResponse, PagedApiResponse, ApiResponseCode), exception/ (GlobalExceptionHandler + exceptions),
            audit/AuditableEntity, correlation/ (CorrelationIdFilter, MdcKeys), util/ (CodeGenerator, SecurityUtils), config/OpenApiConfig
  config/   database/ (Master/TenantDataSourceConfig), flyway/, redis/, jackson/, datetime/
  security/ Login and JWT, sessions, dynamic roles/permissions, platform user management (master DB)
  tenant/   Tenant infrastructure: context, resolver filter, registry, datasource routing, DB provisioning
  master/   Platform domain (master DB): school, onboarding, workflow, subscription, payment, community, hub, support, analytics, audit, holiday, provisioning, tenant
  tenantdata/  School domain (tenant DB): one package per module (see §5)
  web/      Thymeleaf platform UI controllers, layout/navigation, web session security
src/main/resources/
  application.yml, application-dev.yml, application-prod.yml, messages.properties
  db/migration/master/  (V1–V40)    db/migration/tenant/  (V1–V31)
  templates/  (Thymeleaf: app/, auth/, error/, fragments/, samples/)   static/ (css, assets, vendor/bootstrap-5.3.8)
src/test/java/com/vidya/      Mirrors main packages, plus integration/, architecture/, database/, docs/
```

Usual module layout (example: `tenantdata/attendance/`): `controller/`, `dto/`, `entity/`, `enums/`, `mapper/`, `repository/`, `service/` (an interface plus `*ServiceImpl`). Bigger modules have sub-modules (`academic/config|setup|structure`, `student/enrollment`, `staff/setup`, `fee/online`, `assessment/*`).

## 5. Module responsibilities

| Package | Responsibility | DB |
|---|---|---|
| `security` | Login, refresh, logout (`AuthController`); JWT; `user_session`, login history; roles/permissions (`security/access`); platform user and access admin (`usermanagement`, `accessmanagement`); first super-admin bootstrap (`init`) | master |
| `tenant` | `TenantContext`, `TenantResolutionFilter`, `TenantRegistryService` (Redis-cached), `TenantRoutingDataSource`, tenant DB creation and migration | master + tenant |
| `master/school` | School core, branches, contacts, documents, relationship managers, campus dashboard (`FRONTEND_INTEGRATION.md` is here) | master |
| `master/onboarding`, `master/workflow` | School onboarding journey, orchestration, provisioning workflow | master |
| `master/subscription`, `master/payment` | Plans, features, tiers, school subscriptions; platform payments (Razorpay / Cashfree / manual), webhooks | master |
| `master/community`, `master/hub`, `master/support`, `master/analytics` | Partner network, regional hubs, school support queries, platform KPIs | master |
| `tenantdata/academic` | Academic years, classes, sections, structure, academic config, year setup and planning | tenant |
| `tenantdata/subject`, `tenantdata/assignment` | Subjects and curriculum; class/teacher/subject assignments | tenant |
| `tenantdata/student` | Students, admission, enrollment, guardians, parent/student login linking (`enrollment/`) | tenant |
| `tenantdata/staff` | Staff records, staff setup and org structure | tenant |
| `tenantdata/attendance` | Daily student attendance, bulk upsert | tenant |
| `tenantdata/timetable` | Timetables, bell schedules, rooms, substitutions | tenant |
| `tenantdata/calendar` | Academic calendar, holidays | tenant |
| `tenantdata/examination`, `tenantdata/assessment`, `tenantdata/reportcard` | Exam terms, schedules, marks, grading; assessment engine (schemes, formative, question bank, online exams, OMR, moderation, competencies, analytics, report cards) | tenant |
| `tenantdata/fee` | Fee ledgers, payments, concessions; `fee/online` = each school's own gateway, mandates, auto-debit | tenant |
| `tenantdata/engagement` | Homework, class activities, remarks, announcements, daily reports, notification inbox, `ParentPortalController`, schedulers | tenant |
| `tenantdata/operations`, `tenantdata/readiness`, `tenantdata/dashboard` | Operational config, year-readiness checks, school dashboard | tenant |
| `tenantdata/user` | `TenantUser` (school-side person, linked to master `platform_user` via `masterUserId`), account linking | tenant |
| `tenantdata/security` | `DataAccessService` (`@dataAccess` bean), `OwnRecordsResolver`: row-level access | tenant |
| `web` | Thymeleaf platform UI (see §22 for its status) | master |

Module guides that sit next to the code. Read the one for your module before working on it:
- `tenantdata/academic/ACADEMIC_SETUP.md`, `academic/config/ACADEMIC_CONFIGURATION.md`, `academic/structure/ACADEMIC_STRUCTURE.md`
- `tenantdata/student/enrollment/STUDENT_ENROLLMENT.md`, `tenantdata/staff/setup/STAFF_SETUP.md`
- `tenantdata/fee/FEES.md`, `fee/online/ONLINE_FEES.md`
- `tenantdata/assessment/ASSESSMENT_ENGINE.md`, `tenantdata/engagement/PARENT_ENGAGEMENT.md`
- `tenantdata/operations/OPERATIONAL_CONFIGURATION.md`, `tenantdata/dashboard/DASHBOARD.md`, `tenantdata/readiness/READINESS.md`
- `master/school/FRONTEND_INTEGRATION.md`

## 6. Database architecture

- **Master DB** (`vidya_master`) holds platform users and all access tables (`access_role`, `access_permission`, `user_role_assignment`, `user_permission_override`, `user_session`, `login_history`), schools, onboarding, subscriptions, payments, communities, hubs, the `tenant` registry and the audit log. Its JPA repositories are scanned in `com.vidya.master` and `com.vidya.security`.
- **Tenant DB** (one per school) holds all school operations data. Its repositories are scanned only in `com.vidya.tenantdata` (`config/database/TenantDataSourceConfig.java`).
- **Package location decides the database.** An entity or repository under `tenantdata` always uses the tenant DB. Never put a master entity under `tenantdata`, or the reverse.
- Hibernate `ddl-auto`: `validate` on master, `none` on tenant. Flyway owns the schema in both. `open-in-view: false`; JDBC time zone UTC.

## 7. Master and tenant relationship

- `master.tenant` maps `tenant_code` to `school_id`, status (ACTIVE / SUSPENDED / DEACTIVATED / ARCHIVED / provisioning states) and the DB location. Credentials are resolved by `tenant/datasource/EnvironmentCredentialResolver` from environment variables. They are never stored in, or accepted from, API calls.
- `TenantProvisioningService` creates the tenant database, runs the tenant migrations (`TenantMigrationService`) and seeds it. This runs through the onboarding workflow (`SchoolOnboardingWorkflowController`).
- **One login model for everyone.** Every person who signs in has a master `platform_user`. Staff, students and parents also have a tenant-side record (`TenantUser`, `Student`, guardian) linked to it. `security/access/account/SchoolAccountService` creates or links these accounts. Each master write runs in its own transaction, so the tenant side can undo its work if something fails. **No transaction spans both databases.**

## 8. Tenant resolution and isolation

Main file: `tenant/resolver/TenantResolutionFilter.java`.

- Paths that are exempt (master only, no tenant): `/api/v1/auth/`, `/onboarding`, `/subscription-plans`, `/school-subscriptions`, `/communities`, `/schools`, `/payments`, `/admin`, `/platform`, `/webhooks`, `/actuator`, Swagger, `/login`, `/logout`, `/vendor/`, `/assets/`.
- Tenant code comes from, in order:
  1. the `X-Tenant-ID` header (**an untrusted hint**),
  2. the JWT `tenantCode`,
  3. a lookup by the user's `schoolId`.
- The tenant must exist and be accessible. `TenantAuthorizationService.canAccessTenant(userId, tenantCode)` must then pass:

  | Account scope | Which tenants it can reach |
  |---|---|
  | PLATFORM_SUPER_ADMIN | All |
  | PLATFORM_ADMIN | Any tenant that is not deactivated or archived |
  | Other PLATFORM accounts | Any ACTIVE tenant |
  | SCHOOL and **SCHOOL_PORTAL** | Their own school only |
  | COMMUNITY | Only schools they onboarded |

- Refusals are written directly by the filter: 404 `TENANT_NOT_FOUND`, 403 `TENANT_SUSPENDED`, 403 `TENANT_ACCESS_DENIED`. Exceptions thrown inside filters never reach `GlobalExceptionHandler`.
- `TenantContext` (a ThreadLocal) is **always cleared in `finally`**. Any new filter, async task or scheduler that touches tenant data must set and clear `TenantContext` itself. See the existing schedulers in `tenantdata/engagement/scheduler`, `tenantdata/fee/online/service/OnlineFeeScheduler`, `tenantdata/assessment/online/AssessmentScheduler`.
- If a request reaches a tenant repository with no tenant context, it fails. Never fall back to some default tenant.

## 9. Authentication and JWT flow

Files: `security/controller/AuthController.java`, `security/service/AuthServiceImpl.java`, `security/jwt/*`, `security/session/*`.

- `POST /api/v1/auth/login` takes `{email, password}` and returns `ApiResponse<AuthResponse>`: `accessToken`, `refreshToken`, `tokenType`, `expiresIn`, `user: PlatformUserResponse`.
- Token lifetimes: access 1800 s, refresh 604800 s (`vidya.security.jwt.*`). HMAC secret comes from `JWT_SECRET`.
- `POST /refresh` with `{refreshToken}` rotates the refresh token. Reusing an old refresh token revokes **all** of the user's sessions.
- Other auth endpoints:
  - `POST /logout` (permitAll, optional body)
  - `POST /logout-all` (authenticated)
  - `GET /me` returns the current user, with access data
- Every token carries `sid`. `JwtAuthenticationFilter` checks on **every request** that the session is still ACTIVE, so logout and revocation take effect immediately.
- Access tokens embed an access snapshot (`perms`/`su`, `roles`, `scope`, `features`, `ds`, `av`) **for UI use only**. The server always re-resolves access from the DB (cache ≤ 60 s). Each authenticated response carries `X-Access-Version`; when it differs from `av`, clients should refresh.
- Login lockout: 5 failures lock the account for 15 minutes. At most 10 active sessions per user; the oldest is ended.
- The API login applies **no account-scope restriction**. Any ACTIVE account can log in, including STUDENT and PARENT.
- Full model: `docs/security/DYNAMIC_ACCESS_CONTROL.md` (current and reliable).

## 10. Roles, permissions and authorization

- There is **no `PlatformPermission` class**. Permissions are database rows (`access_permission`), granted through roles (`access_role`, `access_role_permission`, `user_role_assignment`) and per-user GRANT/DENY overrides. Seeds and new codes are added by master migrations (e.g. V36–V40).
- `security/entity/PlatformRole` is the **account type**, not a permission set. Each value has an `AccessScope`:

  | Scope | Account types |
  |---|---|
  | PLATFORM | PLATFORM_SUPER_ADMIN, PLATFORM_ADMIN, PLATFORM_STAFF |
  | COMMUNITY | COMMUNITY_ADMIN, COMMUNITY_ROLE_MANAGER, COMMUNITY_MANAGER, FIELD_AGENT |
  | SCHOOL | SCHOOL_OWNER, SCHOOL_ADMIN, SCHOOL_STAFF, TEACHER, PRINCIPAL, COORDINATOR, SUBJECT_TEACHER, ACCOUNTS |
  | SCHOOL_PORTAL | PARENT, STUDENT |

- `security/access/service/EffectiveAccessService` computes a user's effective access and caches it per instance (TTL `cache-ttl-seconds`). The steps:
  1. collect the user's roles;
  2. add their grants;
  3. apply GRANT overrides, then DENY overrides;
  4. for school-bound accounts, drop PLATFORM permissions and drop permissions whose `feature_code` the school's subscription doesn't include.
- Authorization happens in **three layers**, in `@PreAuthorize` on the controller (tenant modules) or on the service (newer master modules, see below):
  1. **Permission:** `hasAuthority('ATTENDANCE_READ')`.
  2. **Tenant/school:** done by the filter, or `@tenantAuthorizationService.canAccessSchool(authentication, #id)` for master school routes. That check **denies SCHOOL_PORTAL users**.
  3. **Data scope:** `@dataAccess.canAccessStudent|canAccessSection|hasFullScope|canQueryStudents(...)` from `tenantdata/security/DataAccessService.java`. `DataDomain` covers STUDENT, ATTENDANCE, MARKS, TIMETABLE, STAFF, FEE, CHAT, USER. `<DOMAIN>_SCOPE_ALL` lifts a user from OWN to ALL. School users default to OWN.
- Never authorize by comparing role names in new code. Use permissions. `hasRole` is reserved for global system roles.
- **Service-level rules (master modules):** school, onboarding, payment, analytics, user/access management and community details put `@PreAuthorize` on the **service** methods, using SpEL constants from a `*Access` class (`SchoolAccess`, `OnboardingAccess`, `PaymentAccess`, `CommunityAccess`, ...). Some modules (payment, analytics, access management) also reuse the same constants on controllers; school and community details rely on the service rules alone. Each rule is one permission plus a scope: `PlatformAccountRule.PLATFORM_ACCOUNT` for platform-scoped permissions or platform-only data, or a target check on the first argument (`#p0`), e.g. `canAccessSchool` or `isCommunityMember`. A `*AccessRulesTest` guards each class; keep it in step. Internal methods meant only for server-side callers have no rule and must never be mapped to HTTP.
- **Sensitive data (community details):** PAN, Aadhaar and bank account numbers are always masked (`SensitiveDataMasking`, last four visible) and never logged or put into exception messages. No catalogue permission grants full values or PAN/Aadhaar changes, so the service refuses those for everyone. Bank details are platform-only. Community login history is recorded only by the server.
- Guard rails: no self-escalation (you can only grant what you hold); school custom roles can't use system role codes.

## 11. API conventions

- Base path `/api/v1/<resource>`, plural kebab-case nouns (`/academic-years`, `/bell-schedules`). Ids are UUIDs.
- Controllers use `@RestController`, `@RequestMapping`, `@RequiredArgsConstructor`, `@Tag`/`@Operation` (OpenAPI) and `@PreAuthorize` on each endpoint. They return `ResponseEntity<ApiResponse<T>>` or `ResponseEntity<PagedApiResponse<T>>`. New endpoints **must** have `@PreAuthorize`. Some older master controllers lack it (§22); don't copy them.
- Creates return 201 via `ResponseEntity.status(HttpStatus.CREATED)`.
- Responses are always wrapped. Use `ApiResponse.success(code, message, data)`, with a semantic `code` such as `ATTENDANCE_MARKED` (constants in `common/api/ApiResponseCode` or local string literals; both exist). Never return entities or raw objects.
- Pagination: accept Spring `Pageable` (`?page=0&size=20&sort=field,asc`, 0-based) and return `PagedApiResponse.of(code, message, page)`. The `page` metadata has `number, size, totalElements, totalPages, first, last`.
- Controllers stay thin: validate, authorize, delegate to the service, wrap the result. No business logic, no repository calls.
- Dates: `LocalDate` as `yyyy-MM-dd`; `Instant` as ISO-8601 UTC. Enums travel as UPPER_CASE strings.
- CORS (`SecurityConfig.corsConfigurationSource`):
  - Origins come from `vidya.security.cors.allowed-origins`: dev lists localhost 3000/5173/5174/8080/8085; prod is `*` (as origin pattern) with credentials allowed.
  - Allowed headers: `Authorization, Content-Type, X-Tenant-ID, X-Correlation-ID, Accept`. Exposed: `X-Correlation-ID, X-Access-Version`.
  - If the frontend needs a new header, add it here.
- Public endpoints are listed in `SecurityConfig.permitAll`. Everything else requires authentication.

## 12. DTO conventions

- DTOs live in each module's `dto/` package, named `*Request` / `*Response`. The codebase is split roughly half and half between Java `record`s and Lombok classes (`@Getter @Setter @Builder @NoArgsConstructor @AllArgsConstructor`). **Follow the style already used in the module you are editing.**
- Validate with Jakarta annotations on request DTOs and `@Valid` in controllers.
- Mapping is hand-written: `final` classes with `static` methods in `mapper/` (no MapStruct). Some services map inline.
- Before you change a response DTO, check the frontend's types for it (`vidya-school-frontend/src/types`, and `features/*` once they exist). Response DTOs are a contract.

## 13. Exceptions and validation

- Throw domain exceptions from `common/exception`:
  - `ResourceNotFoundException` (404), `DuplicateResourceException` (409)
  - `BusinessException(code, message)`, `InvalidStateTransitionException`
  - `UnauthorizedException` (401)
  - `TenantNotFoundException`, `TenantAccessDeniedException`, `TenantSuspendedException`, `TenantProvisioningException`
  - `PaymentException`
- `GlobalExceptionHandler` turns them into `ApiResponse.error(...)` with the correlation id. Spring Security 401/403 errors go through `CustomAuthenticationEntryPoint` / `CustomAccessDeniedHandler`. Optimistic-lock conflicts also map to an error response.
- Bulk operations validate everything **before** writing anything (fail-fast, all-or-nothing).
- Error messages must never contain SQL, stack traces, tenant DB details or secrets.

## 14. Repositories and queries

- Use Spring Data `JpaRepository<Entity, UUID>` with JPQL `@Query`.
- **Soft delete:** most tenant entities have `deletedAt`. Queries must filter `deletedAt IS NULL` (see `StudentAttendanceRepository`). Unique indexes are partial: `WHERE deleted_at IS NULL`.
- **Layering rule, enforced by a test** (`src/test/java/com/vidya/architecture/DataAccessLayeringTest.java`): `EntityManager` / `JdbcTemplate` may only be used in `..repository..` packages, plus `config/` and `tenant/provisioning/`. The legacy list in that test may only shrink. **Never add to it.**
- Entities:
  - UUID primary keys (`GenerationType.UUID`).
  - `@Version` for optimistic locking.
  - Immutable human-readable business codes from `common/util/CodeGenerator` (e.g. `ATT-…`, `STU-…`).
  - Master entities usually extend `common/audit/AuditableEntity`, which uses JPA auditing. Tenant entities manage their own audit columns (`@PrePersist`/`@PreUpdate`). Follow the pattern of the entity you are next to.
- Avoid N+1 queries; use fetch joins or projections for lists. Some tests count SQL statements (e.g. `TimetableStatementCountPostgresIntegrationTest`).

## 15. Database migrations (Flyway)

- Two folders, numbered independently:
  - `src/main/resources/db/migration/master/` (latest: V40)
  - `src/main/resources/db/migration/tenant/` (latest: V31)
- Flyway auto-configuration is off. Master migrates at startup (`config/flyway/MasterFlywayConfig`: `validateOnMigrate`, no `outOfOrder`, no baseline). Tenant migrations run per tenant in `tenant/provisioning/TenantMigrationService`.
- Rules:
  - **Never edit an applied migration.** Always add a new `V<next>__snake_case_description.sql` in the correct folder.
  - Check the highest existing version first.
  - Any new permission code needs a **master** migration that inserts it into `access_permission` and grants it to the right roles. Follow V36–V40.
  - Schema changes need matching entity changes; master runs Hibernate `validate`.
  - Flyway `clean` is disabled. Never enable it.
- **Known gap:** tenant migrations run **only when a tenant is provisioned**. Existing tenant DBs are not migrated on deploy (`docs/audit/MISSING_FEATURES.md` G-3). Any task that adds a tenant migration must say how existing schools get it.

## 16. Transactions

- There are two transaction managers, and you must always name one:
  - `@Transactional(transactionManager = "masterTransactionManager")` for master services.
  - `@Transactional(transactionManager = "tenantTransactionManager")` for tenant services.
  - Use `readOnly = true` for reads.
- The master manager is `@Primary`, so a bare `@Transactional` on tenant code silently uses the **wrong** DB. Don't write bare `@Transactional`.
- Put transactions on service methods (usually at class level with method-level read-only overrides), not on controllers.
- Writes that touch both DBs: each side commits separately, with compensation (see `SchoolAccountService`, `ParentLinkService`). Use `REQUIRES_NEW` on master only where existing code does (e.g. audit and login history).

## 17. Caching

- **Tenant registry:** Redis via `RedisConfig`, TTL `vidya.redis.ttl.tenant-registry-seconds` (600 s), in `TenantRegistryServiceImpl`.
- **Tenant DataSources:** in memory (`TenantDataSourceManager`, a ConcurrentHashMap bounded by `cache.max-size`; it logs a warning when full and does not evict). Call `evict(tenantCode)` when a tenant's DB or status changes.
- **Effective access:** a per-instance in-memory cache in `EffectiveAccessService` (TTL 60 s), evicted after commit by the admin APIs. `POST /api/v1/admin/access/cache/evict` evicts it manually.
- **Spring Session** in Redis is used **only by the Thymeleaf UI**.
- There is no `@Cacheable` / `@EnableCaching`. Don't add a cache layer without approval.

## 18. Logging

- Use Lombok `@Slf4j` (or SLF4J `LoggerFactory`).
- MDC: `CorrelationIdFilter` sets `correlationId`, echoed in the `X-Correlation-ID` header. The tenant filter sets `tenantId` / `schoolId`. Keys are in `common/correlation/MdcKeys`. Log patterns already include `[correlationId] [tenantId]`.
- Levels: `com.vidya` at DEBUG in dev, INFO in prod. Prod writes rolling files to `logs/`.
- **Never log** passwords, tokens/JWTs, secrets, full request bodies containing personal data, or unnecessary student data. Log ids, not personal details.
- Security-relevant denials go through `SecurityAuditService`.

## 19. Testing

- 221 test files under `src/test/java/com/vidya/`, mirroring the main packages. There is no `src/test/resources`.
- Kinds of tests:
  - **Unit tests** (most): JUnit 5 + Mockito (`@ExtendWith(MockitoExtension.class)`).
  - **Web slice tests:** `@WebMvcTest` + MockMvc for controller and security behaviour (~58 files use MockMvc).
  - **`@SpringBootTest`:** a few.
  - **PostgreSQL integration tests:** `src/test/java/com/vidya/integration/*PostgresIntegrationTest`, built on `AbstractTenantPostgresIntegrationTest`. That base runs real tenant migrations in a Testcontainers `postgres:16-alpine`, so **Docker is required**.
  - **Architecture rule test:** `architecture/DataAccessLayeringTest`.
  - **Migration test:** `database/DatabaseConstraintAndMigrationTest`.
- When you add an endpoint, add service tests and a controller/security test covering both the permission and the data-scope checks. When you add a tenant migration or complex query, add or extend a Postgres integration test.

## 20. Build and run

```bash
./mvnw clean test                        # full suite (Docker needed for the Testcontainers tests)
./mvnw test -Dtest=StudentAttendanceServiceTest
./mvnw -DskipTests package               # build the jar
SPRING_PROFILES_ACTIVE=dev ./mvnw spring-boot:run   # http://localhost:8085, Swagger at /swagger-ui.html
```

- Needs JDK 25, PostgreSQL 16+ and Redis.
- **Dev seed (dev profile only):**
  - `application-dev.yml` adds `classpath:db/seed/dev` to `vidya.flyway.master.locations`. `R__dev_school_logins_and_tenants.sql` there seeds Delhi Heritage's SCHOOL_ADMIN and PRINCIPAL logins (passwords in the file header) and its tenant row (`dhps0001`). Keep it idempotent, and never put seed data with known passwords in `db/migration/master`, which runs in prod.
  - `tenant/provisioning/DevTenantAutoProvisioner` (`@Profile("dev")`, `vidya.dev.tenant-auto-provision.enabled`) creates and activates a tenant DB for every ACTIVE school at startup.
  - Tenant DB credential refs fall back to `vidya.tenant.dev-credentials.<REF>` (dev yml only); real env vars win.
  - `scripts/dev/reset-local-db.sh` drops and recreates the local DBs (localhost only).
- **The default profile is `prod`** (`spring.profiles.active: ${SPRING_PROFILES_ACTIVE:prod}`). Always set `dev` locally.
- Production deploys use `process.sh` (systemd, env file `/etc/vidya/vidya.env`).

## 21. Environment configuration

- All secrets come from environment variables. Never commit values:
  - `MASTER_DB_PASS`, `PROVISION_DB_ADMIN_PASS`, `REDIS_PASSWORD`, `JWT_SECRET`
  - `RAZORPAY_*`, `CASHFREE_*`, `VIDYA_FEES_GATEWAY_SECRET_KEY`
  - `VIDYA_BOOTSTRAP_SUPER_ADMIN_PASSWORD`, `CALENDARIFIC_API_KEY`
  - per-tenant DB credentials, read by `EnvironmentCredentialResolver`
- Other common variables:
  - `SERVER_PORT` (8085), `SPRING_PROFILES_ACTIVE`
  - `MASTER_DB_URL` / `MASTER_DB_USER`, `TENANT_DB_HOST` / `TENANT_DB_PORT`, `REDIS_HOST` / `REDIS_PORT`
  - `JWT_EXPIRY_SECONDS`, `VIDYA_JWT_EMBED_ACCESS`, `VIDYA_ACCESS_CACHE_TTL_SECONDS`, `VIDYA_MAX_SESSIONS_PER_USER`
  - scheduler toggles `VIDYA_*_SCHEDULER`, `VIDYA_PUBLIC_API_URL`
- Some of these names in `README.md` don't match the YAML; trust the YAML.
- `application-prod.yml` hard-codes `localhost` DB/Redis URLs and `cors.allowed-origins: "*"`. Treat this as a known configuration gap, and don't copy the pattern.
- The default super-admin bootstrap is off. See `docs/security/DEFAULT_CREDENTIALS_RUNBOOK.md`.

## 22. Known limitations and incomplete functionality

Each item was checked in code on the "Last verified" date.

- **Student/parent (SCHOOL_PORTAL) access is partial**, not "denied" as `docs/ARCHITECTURE.md` says:
  - What works:
    - They can log in through the normal API login.
    - They pass `canAccessTenant` for their own school.
    - Parent and student accounts are created by `ParentLinkService` / `StudentEnrollmentSetupService`.
    - Master V37 grants them read permissions (HOMEWORK, CLASS_ACTIVITY, ANNOUNCEMENT, DAILY_REPORT, NOTIFICATION_INBOX; plus STUDENT_REMARK for parents).
  - Dedicated endpoints exist only for parents: `/api/v1/parent/*` (`ParentPortalController`) and the shared `/api/v1/notifications` inbox. There is **no student-specific controller**.
  - `canAccessSchool` denies portal users, so the master `/api/v1/schools/**` routes are closed to them.
  - A full portal (fees, attendance and marks views for parents/students) is not built as dedicated APIs. Check each endpoint's `@PreAuthorize` and data scope before relying on it.
- **Authorization gap in some master controllers:** `master/community/controller/CommunityController`, `CommunityRoleController`, `master/hub/controller/HubController` and `master/support/controller/SchoolSupportQueryController` have no `@PreAuthorize`. Their services have no permission checks either, so they are open to any signed-in user. (`CommunityDetailController` is protected by `CommunityAccess` rules on `CommunityDetailService`. Its community-scoped rules rely on `community_member` rows, which the still-open `CommunityController` member endpoints can change.) A few `SubscriptionPlanController` GETs are also unannotated (they may be meant as a public catalog). Fixing this needs an approved task.
- **Tenant migrations** are not applied to existing tenants (§15).
- **Thymeleaf UI** (`web/`, `templates/app/`) is the **platform** workspace: schools, onboarding, users, access, plans, subscriptions, payments. Its school-scope nav items (students, staff, attendance, exams, fees) have no page (`href = null` in `web/layout/WebNavigation.java`); school-user screens belong to the Next.js app. `templates/samples/` and `*-sample.html` are static mock-ups.
- **Dashboard:** some widgets report `NOT_BUILT` (`tenantdata/dashboard/DASHBOARD.md` §5).
- **Engagement:** homework is not filtered by elective subjects (`PARENT_ENGAGEMENT.md` §7).
- `TenantDataSourceManager` has no eviction when full. Effective-access and DataSource caches are per instance.
- `docs/audit/*` lists more gaps (`MISSING_FEATURES.md`, `TECHNICAL_DEBT.md`). Some entries may already be fixed; check the code before acting on them.

## 23. Where to look first

| Task | Files |
|---|---|
| New tenant REST endpoint | an existing module, e.g. `tenantdata/attendance/{controller,service,repository,dto,mapper}`; `tenantdata/security/DataAccessService.java`; `common/api/*` |
| New master endpoint | `master/school/controller/SchoolController.java`, `security/service/TenantAuthorizationService.java` |
| Login / tokens / sessions | `security/controller/AuthController.java`, `security/service/AuthServiceImpl.java`, `security/jwt/*`, `security/session/*`, `security/dto/PlatformUserResponse.java` |
| Permissions / roles | `docs/security/DYNAMIC_ACCESS_CONTROL.md`, `security/access/service/EffectiveAccessService.java`, `security/access/{DataDomain,DataScope,CriticalPermissions}.java`, master migrations V29–V40 |
| Tenant routing / isolation | `tenant/resolver/TenantResolutionFilter.java`, `tenant/context/TenantContext.java`, `tenant/datasource/*`, `security/service/TenantAuthorizationServiceImpl.java` |
| DB config / transactions | `config/database/MasterDataSourceConfig.java`, `config/database/TenantDataSourceConfig.java` |
| Migrations | `src/main/resources/db/migration/{master,tenant}/`, `config/flyway/*`, `tenant/provisioning/TenantMigrationService.java` |
| Errors | `common/exception/GlobalExceptionHandler.java`, `security/config/Custom*.java` |
| CORS / public paths | `security/config/SecurityConfig.java` |
| Parent / student accounts | `security/access/account/SchoolAccountService.java`, `tenantdata/student/enrollment/service/ParentLinkService.java`, `tenantdata/engagement/controller/ParentPortalController.java` |
| Thymeleaf UI (only with approval) | `web/security/WebSecurityConfig.java`, `web/layout/*`, `src/main/resources/templates/{app,fragments}/`, `src/main/resources/static/assets/` |

## 24. Mandatory rules before changing backend code

1. Read this file and the module guide (§5) for the area you touch. Read parent `AGENTS.md` files if any exist.
2. Don't rescan the whole project when this file answers the question. Open the specific source files you will change and their neighbours.
3. Never assume an endpoint, DTO field, entity column, permission code, role or migration exists. Verify it in code or SQL first, and never invent one.
4. Follow existing patterns: name the transaction manager, put `@PreAuthorize` with a permission (and a data-scope check for student-linked data) on every endpoint, use the envelope, filter soft deletes, keep repository-only data access.
5. Keep master and tenant code in their own packages. Never write a transaction that spans both DBs.
6. Add schema changes only as new Flyway migrations. Never edit applied ones. New permissions need a master migration.
7. Reuse existing services, mappers, exceptions and `CodeGenerator`. No new frameworks, caches or libraries without approval.
8. **Don't modify the Thymeleaf UI** (`web/`, `templates/`, `static/`, `WebSecurityConfig`) unless the task explicitly authorizes it.
9. Don't change response DTOs, endpoint paths or CORS headers without checking the frontend's usage, and update both sides when approved.
10. No unrelated changes, refactors or formatting sweeps. Stay within the approved task. Never overwrite, stash or revert uncommitted changes you didn't make; this repo often has other people's work in progress.
11. Never commit secrets, real credentials, `.env` files or tenant DB credentials, and never put them in logs.
12. Run the relevant tests (`./mvnw test -Dtest=...`, and the full suite when shared code changes). Report failures honestly.
13. Update this file when an architectural decision, structure, convention or important rule changes.
14. Don't commit or push unless the user asks.
