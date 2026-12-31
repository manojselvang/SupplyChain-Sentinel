# SupplyChain Sentinel
### Software Supply Chain Risk & Release Assurance Platform

[![Java 21](https://img.shields.io/badge/Java-21-ED8B00?logo=openjdk&logoColor=white)](https://adoptium.net/)
[![Spring Boot 4.2](https://img.shields.io/badge/Spring%20Boot-4.2-6DB33F?logo=springboot&logoColor=white)](https://spring.io/projects/spring-boot)
[![React 19](https://img.shields.io/badge/React-19-61DAFB?logo=react&logoColor=black)](https://react.dev/)
[![PostgreSQL 17](https://img.shields.io/badge/PostgreSQL-17-336791?logo=postgresql&logoColor=white)](https://www.postgresql.org/)
[![GitHub Actions](https://img.shields.io/badge/GitHub%20Actions-CI-2088FF?logo=githubactions&logoColor=white)](https://docs.github.com/en/actions)
[![Amazon EKS](https://img.shields.io/badge/Amazon-EKS-FF9900?logo=amazonaws&logoColor=white)](https://aws.amazon.com/eks/)
[![Terraform](https://img.shields.io/badge/Terraform-Provisioned-7B42BC?logo=terraform&logoColor=white)](https://www.terraform.io/)
[![Cosign](https://img.shields.io/badge/Cosign-Image%20Signing-2F4F4F)](https://docs.sigstore.dev/cosign/)

---

SupplyChain Sentinel is a software supply-chain security and release assurance platform that I built to bring several parts of the CI/CD security process into one place.

A pipeline can produce vulnerability reports, an SBOM and an artifact signature, but those results are much more useful when they can be tied back to the same application, pipeline run and artifact. This project brings that evidence together and uses it to support a release decision.

The question behind the project is straightforward:

**Do we have the evidence we need to let this release proceed?**

## Live Deployment

| Resource | Link |
|---|---|
| Live application | https://d1gfp627ogszt8.cloudfront.net |
| Source code | https://github.com/manojselvang/SupplyChain-Sentinel |
| Infrastructure code | https://github.com/manojselvang/SupplyChain-Sentinel-Terraform |

The application is deployed on AWS. The React frontend is served from a private Amazon S3 bucket through CloudFront. The Spring Boot backend runs on Amazon EKS and uses Amazon RDS PostgreSQL.

I also validated the deployed application rather than stopping at a successful build. The API health endpoint returned `status: UP` through CloudFront, the backend Deployment completed its rollout, and both EKS worker nodes were reporting `Ready` during the final checks.
---

I started this project because security checks often run at different points in a delivery pipeline, and their results are not always connected. A Trivy report, an SBOM and a successful signature verification can each be useful on their own. The harder part is establishing that they all belong to the same application build and artifact.

SupplyChain Sentinel is my attempt to close that gap by collecting the evidence, associating it with a pipeline run and immutable artifact digest, and making the release decision traceable.

---

## Project Overview

### The Problem

Organizations integrate multiple security scanners into CI/CD pipelines, but the evidence is fragmented:

- Vulnerability reports live in Trivy or OWASP Dependency-Check
- SBOM documents are generated but never tracked across builds
- Artifact signatures are verified in CI but the result is never recorded centrally
- Release approvals happen in chat or spreadsheets with no audit trail
- There is no single source of truth linking a specific pipeline run to its security posture

### What SupplyChain Sentinel Provides

| Capability | What it does |
|---|---|
| Application Inventory | Register applications with criticality, ownership, hosting environment |
| Pipeline Tracking | Ingest build metadata through the integration API; GitHub Actions is the validated end-to-end workflow |
| Security Findings | Normalize Trivy and SARIF results, deduplicate across scans |
| SBOM Management | Store Syft-generated CycloneDX 1.7 documents and component inventory |
| Artifact Integrity | Record CI-reported Cosign verification results with digest association |
| Release Assurance | Deterministic PASS/WARN/BLOCK with approval workflow and audit trail |
| Executive Dashboard | Real-time metrics derived entirely from PostgreSQL |
| Audit Logs | ADMIN-only global audit history with pagination and CSV export |

### Who Uses It

- **Security Engineers** — triage findings, review scan coverage, manage SBOM inventory
- **Release Managers** — approve or reject releases based on risk evidence
- **Developers** — view pipeline history, findings, and release status for their applications
- **Auditors** — read-only access to findings, assessments, and audit history
- **CI/CD Pipelines** — submit evidence via the integration API using a pre-shared key

---

## Key Features

### Application Management
- Register applications with name, key, business unit, owner, and criticality
- Track hosting environment (AWS, Azure, GCP, On-Premises, Hybrid)
- Flag internet-facing applications for risk-score weighting
- Manage lifecycle status (Planning, Active, Deprecated, Retired)
- Data classification labelling (Public, Internal, Confidential, Restricted)

### CI/CD Integration
- Jenkins and GitHub Actions pipeline metadata ingestion
- Idempotent ingestion — repeated submissions update records, never create duplicates
- Artifact SHA-256 digest tracking through the full build cycle
- Pipeline status lifecycle: QUEUED → RUNNING → SUCCESS/FAILED/CANCELLED
- Support for both providers through a single ingestion endpoint

### Security Findings
- **Trivy JSON** ingestion (container, filesystem, repository scans)
- **SARIF 2.1.0** ingestion (CodeQL, Semgrep, ESLint, and others)
- Finding normalization — consistent severity levels across all scanners
- Deterministic fingerprinting — same vulnerability in the same application produces one record
- Triage lifecycle: OPEN → ACKNOWLEDGED → IN_PROGRESS → REMEDIATED → ACCEPTED
- Historical scan-to-finding traceability (which scans detected which findings)
- Findings preserved across repeated scans; triage status never overwritten by re-scans

### SBOM Management
- CycloneDX JSON 1.7 (primary) and 1.6 (compatibility) support
- Designed for **Syft**-generated SBOMs
- Document SHA-256 calculated server-side (caller-provided hash never trusted)
- Normalized component inventory with name, version, PURL, CPE, licenses, hashes
- Component search by name or PURL
- Historical SBOM storage — all versions retained per pipeline run
- SBOM associated with application, pipeline run, and artifact digest

### Artifact Integrity
- Records **CI-reported Cosign verification evidence**
- KEY mode (trusted public key) and KEYLESS mode (OIDC issuer + signer identity)
- Immutable artifact references required (must contain `@sha256:`)
- Verification status: VERIFIED, FAILED, MISSING_SIGNATURE, ERROR
- Full history retained — each verification attempt is a separate record

> **Important:** The backend stores verification results reported by your CI pipeline. It does not independently perform cryptographic signature verification. Verification happens in your CI environment using the `cosign verify` command; the result is then submitted to SupplyChain Sentinel.

### Release Assurance
- Deterministic scoring policy: **SCS-RELEASE-POLICY-V1** (no AI, no LLMs)
- PASS / WARN / BLOCK decisions with full explanation
- Mandatory hard-block conditions (missing SBOM, failed Cosign, active CRITICAL vulns, etc.)
- Approval workflow with separation of duties (requester cannot approve own release)
- CI release gate evaluation integrated into the validated GitHub Actions workflow
- Immutable assessment records — reassessments create new records
- Audit events recorded for key platform actions, including release approvals and CI gate evaluations

### Audit Logs
- Global audit event viewer restricted to ADMIN users
- Records actor, role, action, entity, event details and timestamp
- Paginated audit history with refresh and CSV export of the currently loaded page
- Frontend navigation and backend API protected by role-based authorization

---

## Architecture

```mermaid
flowchart TD
    Dev[Developer / Security Engineer] -->|Commits code| VCS[GitHub / GitLab]
    VCS --> CI[CI/CD Pipeline\nJenkins / GitHub Actions]

    CI --> Trivy[Trivy\nVulnerability Scan]
    CI --> Syft[Syft\nCycloneDX SBOM]
    CI --> Cosign[Cosign\nArtifact Signing]
    CI --> SARIF[SARIF Tools\nCodeQL / Semgrep]

    Trivy -->|POST /integrations/security-scans| API
    Syft -->|POST /integrations/sboms| API
    Cosign -->|POST /integrations/artifact-verifications| API
    SARIF -->|POST /integrations/security-scans| API
    CI -->|POST /integrations/pipeline-runs| API
    CI -->|POST /integrations/release-gates/evaluate| API
    CI -->|Finalize pipeline run with artifact digest| API

    subgraph Backend [Spring Boot Backend]
        API[Ingestion API\nX-CI-INGESTION-KEY] --> Engine[Release Risk Engine\nSCS-RELEASE-POLICY-V1]
        Engine --> DB[(PostgreSQL 17\nFlyway Migrations V1-V14)]
    end

    Dashboard[React Dashboard\nTailwind + ECharts] -->|JWT Bearer| API
    RM[Release Manager] -->|Approve / Reject| Dashboard
```

### Deployed AWS Architecture

```text
                         Users
                           |
                           v
                  Amazon CloudFront
                           |
                           v
                 Private Amazon S3
                  (React frontend)

                           |
                      API requests
                           |
                           v
                    Application ALB
                           |
                           v
                    Amazon EKS
                  (Spring Boot API)
                           |
                           v
                  Amazon RDS PostgreSQL

       AWS Secrets Manager
                 |
                 v
       Secrets Store CSI Driver
                 |
                 v
          EKS backend pods

       Terraform
          |
          v
   AWS infrastructure

       GitHub Actions
          |
          v
   Build, test, scan, publish
          |
          v
       GHCR image
          |
          v
   Cosign keyless signing
   and signature verification
```

The CI workflow and the runtime deployment are related, but they are not the same process. GitHub Actions builds, tests, scans, publishes and signs the backend image, then submits the resulting evidence to the platform. The currently deployed EKS workload is updated separately using an immutable image digest.

---

## Technology Stack

### Frontend

| Technology | Version | Purpose |
|---|---|---|
| React | 19.3.1 | UI component library |
| Vite | 6.4.5 | Build tool and dev server |
| TypeScript | 5.7 | Static typing |
| Tailwind CSS | 3.4 | Utility-first styling |
| Apache ECharts | 5.5 | Dashboard charts and visualizations |
| React Router | 7 | Client-side routing |
| Axios | 1.21.0 | HTTP client with token refresh interceptor |

### Backend

| Technology | Version | Purpose |
|---|---|---|
| Java | 21 | Runtime |
| Spring Boot | 4.2.1 | Application framework |
| Spring Security | Managed by Spring Boot | Authentication, RBAC, stateless JWT |
| Spring Data JPA | Managed by Spring Boot | ORM and repository layer |
| Hibernate | Managed by Spring Boot | JPA implementation |
| JJWT | Maven-managed dependency | JWT access and refresh token management |
| Flyway | Maven-managed dependency | Append-only schema migrations |
| springdoc-openapi | Maven-managed dependency | Swagger UI and OpenAPI specification |

### Database
| Technology | Purpose |
|---|---|
| PostgreSQL 17 | Primary data store with JSONB, TIMESTAMPTZ, UUID |

### Security Tools (CI integration)
| Tool | Purpose |
|---|---|
| Trivy | Container and filesystem vulnerability scanning |
| Syft | CycloneDX SBOM generation |
| Cosign | Artifact signing and verification |
| SARIF-compatible tools | CodeQL, Semgrep, ESLint — static analysis |
| Gitleaks | Secret scanning in GitHub Actions |

### Containerization
| Technology | Purpose |
|---|---|
| Docker | Backend and frontend containerization |
| Docker Compose | Local full-stack orchestration |
| Nginx | Frontend static file server and API proxy |

### Deployed Infrastructure
| Technology | Purpose |
|---|---|
| Amazon EKS | Backend Kubernetes deployment |
| Amazon RDS | Managed PostgreSQL |
| Amazon S3 + CloudFront | Frontend static hosting with OAC |
| AWS Secrets Manager | Runtime secret injection |
| Terraform | Infrastructure provisioning |
| GitHub Actions | Backend build and tests, Trivy filesystem/image scans, evidence submission, GHCR publishing, Cosign signing/verification, pipeline finalization, and release-gate evaluation |

---

## Eight-Phase Project Roadmap

| Phase | Description | Status |
|---|---|---|
| 1 | Project Foundation — Spring Boot + React + PostgreSQL + Docker Compose | ✅ Complete |
| 2 | Authentication, JWT and RBAC — five roles, refresh-token rotation, BCrypt | ✅ Complete |
| 3 | Application Inventory — Full CRUD, search, filtering, pagination | ✅ Complete |
| 4 | Executive Dashboard — Database-derived KPIs and ECharts visualizations | ✅ Complete |
| 5 | CI/CD Integration — Jenkins + GitHub Actions pipeline ingestion | ✅ Complete |
| 6 | Security Findings — Trivy/SARIF ingestion, deduplication, scan traceability | ✅ Complete |
| 7 | SBOM and Artifact Integrity — Syft/CycloneDX SBOM, Cosign evidence | ✅ Complete |
| 8 | Release Assurance — Risk scoring, release gates, approvals, audit trail, and global Audit Logs | ✅ Complete |

---

## The Engineering Work Behind the Project

This project grew in stages. I did not start with a finished platform and connect a few tools to it. I built the application foundation first, then added the security and release-governance pieces and worked through the integration issues between them.

The work covered several areas:

- **Application design and development:** built the React frontend and Spring Boot backend, defined the application modules and data model, and connected the UI to the backend APIs.
- **Authentication and access control:** implemented JWT-based authentication, refresh-token handling, five application roles and backend method-level authorization.
- **Security evidence ingestion:** added integration endpoints for pipeline metadata, Trivy findings, SARIF reports, SBOM documents and artifact-verification results.
- **Data integrity and traceability:** worked through idempotent ingestion, finding fingerprints, scan-to-finding relationships, artifact digests and versioned database migrations.
- **Release governance:** implemented a deterministic risk policy, hard-block conditions, approval workflow, separation of duties and audit events.
- **Cloud deployment:** provisioned the AWS environment with Terraform and deployed the frontend and backend using S3, CloudFront, EKS, RDS and runtime secret injection.
- **CI/CD integration:** built and validated a GitHub Actions workflow that tests, scans, packages, publishes and signs the backend image, submits evidence and evaluates the release gate.

A fair amount of the work was in the details between those components: getting the data model to support traceability, making repeated CI submissions safe, aligning the pipeline's artifact digest with the evidence stored by the application, and troubleshooting deployment and configuration issues. Those integration points are a large part of what this project was intended to demonstrate.

### Implementation decisions and trade-offs

A few decisions were deliberate:

- **A modular monolith instead of microservices:** the application has distinct functional areas, but keeping them in one Spring Boot deployment made the project easier to build, test and operate without introducing service-to-service complexity that the use case did not require.
- **Deterministic release scoring:** the release decision uses an explicit, versioned policy. I chose predictable rules that can be explained and audited rather than introducing an AI-generated risk score.
- **Evidence tied to immutable digests:** the pipeline run and artifact digest are used to associate scan, SBOM and signature-verification evidence. This avoids treating evidence from a different build as proof for the artifact being assessed.
- **CI performs cryptographic verification:** Cosign verification happens in the pipeline. The application records the reported result and its associated artifact evidence; it does not claim to independently verify the signature.
- **A separate deployment step:** the CI workflow publishes and signs the image and evaluates release evidence. Deployment to EKS is a separate operational step, rather than an automatic GitOps rollout.

The result is not a claim that every possible enterprise control has been implemented. It is a working project with a deliberately defined scope, tested application behaviour, a validated security pipeline and a live AWS deployment.

---

## Screenshots

The following screenshots demonstrate the platform's application workflows,
CI/CD security controls, release governance, and AWS deployment.

### CI/CD and Software Supply Chain Security

**Successful GitHub Actions pipeline**

![GitHub Actions successful CI pipeline](Project%20Screenshots/01-github-actions-success.png)

**GitHub Pull Request validation**

![GitHub Pull Request checks](Project%20Screenshots/02-github-pull-request-checks.png)

**Trivy vulnerability gate blocking a critical vulnerability**

![Trivy security gate](Project%20Screenshots/03-trivy-security-gate.png)

**Syft SBOM generation and ingestion — 5,109 components**

![Syft SBOM ingestion](Project%20Screenshots/04-syft-sbom-ingestion.png)

**Cosign keyless image signing and verification**

![Cosign keyless verification](Project%20Screenshots/05-cosign-keyless-verification.png)

### Release Governance and Auditability

**Release risk assessment and pending approval**

![Release pending approval](Project%20Screenshots/06-release-pending-approval.png)

**Release gate passing after security evidence evaluation**

![Release gate pass](Project%20Screenshots/07-release-gate-pass.png)

**Global audit history showing CI gate evaluations and release approvals**

![Audit logs](Project%20Screenshots/08-audit-logs.png)

### AWS Deployment

**Amazon EKS worker nodes and backend pod health**

![EKS deployment healthy](Project%20Screenshots/09-eks-deployment-healthy.png)

**Live API health check through Amazon CloudFront**

![CloudFront API health](Project%20Screenshots/10-cloudfront-api-health.png)

These screenshots are illustrative evidence snapshots. Pipeline logs,
test results, cryptographic verification output, and live endpoint checks
provide the underlying operational evidence.

---

## Quick Start

### Prerequisites

- [Docker Desktop](https://www.docker.com/products/docker-desktop/) (includes Docker Compose)
- Git

### Method 1 — Docker Compose (Recommended)

```bash
# 1. Clone the repository
git clone https://github.com/manojselvang/SupplyChain-Sentinel.git
cd SupplyChain-Sentinel

# 2. Configure environment variables
cp .env.example .env
```

Open `.env` and set the following — the defaults work locally but **must** be changed for any shared environment:

```
DB_PASSWORD=your-strong-database-password
```

The Compose file also reads these from the environment or `.env` (see [Environment Variables](#environment-variables)):

```
JWT_SECRET       — minimum 32 characters, required
INITIAL_ADMIN_USERNAME  — admin username on first startup
INITIAL_ADMIN_PASSWORD  — admin password on first startup
INITIAL_ADMIN_EMAIL     — admin email on first startup
```

```bash
# 3. Validate the Compose configuration
docker compose config -q

# 4. Build and start all services
docker compose up --build -d

# 5. Check service status
docker compose ps

# 6. Follow logs
docker compose logs -f

# 7. Access the application
```

| Service | URL |
|---|---|
| Frontend | http://localhost:3000 |
| Backend API | http://localhost:8080 |
| Swagger UI | http://localhost:8080/swagger-ui.html |
| Health check | http://localhost:8080/actuator/health |
| PostgreSQL | localhost:5432 |

```bash
# 8. Verify backend health
curl http://localhost:8080/actuator/health
curl http://localhost:8080/api/v1/ping

# 9. Stop all services (data is preserved in named volumes)
docker compose down
```

> ⚠️ **Do not run `docker compose down -v`** in a development environment unless you intend to delete all application data. The `-v` flag removes named Docker volumes including the PostgreSQL data volume (`pgdata`).

See the [Docker Compose reference](https://docs.docker.com/reference/cli/docker/compose/) for all options.

---

### Method 2 — Local Development (without Docker)

See **[docs/local-setup.md](docs/local-setup.md)** for the complete guide.

Quick overview:

```bash
# Backend (from /backend)
cp .env.example .env       # edit with your database credentials and JWT secret
set -a && source .env && set +a   # Git Bash: load .env into environment
./mvnw clean package       # compile and package
./run.sh                   # loads .env and starts the JAR

# Frontend (separate terminal, from /frontend)
npm ci
npm run dev                # starts Vite dev server at http://localhost:5173
```

---

## Environment Variables

### Root `.env` (Docker Compose)

| Variable | Default in Compose | Description |
|---|---|---|
| `DB_NAME` | `supplychain_sentinel` | PostgreSQL database name |
| `DB_USERNAME` | `scsentinel` | PostgreSQL username |
| `DB_PASSWORD` | `scsentinel` | PostgreSQL password — **change this** |

### Backend `.env` (local development)

| Variable | Required | Description |
|---|---|---|
| `SPRING_PROFILES_ACTIVE` | No | `dev` (default), `docker`, `prod` |
| `DB_HOST` | Yes | PostgreSQL host (`localhost` for local) |
| `DB_PORT` | Yes | PostgreSQL port (default `5432`) |
| `DB_NAME` | Yes | Database name |
| `DB_USERNAME` | Yes | Database username |
| `DB_PASSWORD` | Yes | Database password |
| `JWT_SECRET` | **Yes** | HMAC-SHA256 key — minimum 32 bytes |
| `JWT_ISSUER` | No | JWT issuer claim (default `supplychain-sentinel`) |
| `JWT_ACCESS_TOKEN_TTL_MINUTES` | No | Access token lifetime (default `15`) |
| `JWT_REFRESH_TOKEN_TTL_DAYS` | No | Refresh token lifetime (default `7`) |
| `APP_COOKIE_SECURE` | No | Set `true` for HTTPS deployments |
| `APP_MAX_LOGIN_ATTEMPTS` | No | Brute-force threshold (default `5`) |
| `APP_CORS_ALLOWED_ORIGINS` | No | Comma-separated frontend origins |
| `CI_INGESTION_API_KEY` | **Yes** | Integration key — minimum 32 bytes |
| `INITIAL_ADMIN_USERNAME` | No | Admin username on first startup |
| `INITIAL_ADMIN_PASSWORD` | No | Admin password on first startup |
| `INITIAL_ADMIN_EMAIL` | No | Admin email on first startup |

### Frontend `.env` (local development)

| Variable | Default | Description |
|---|---|---|
| `VITE_API_BASE_URL` | `/api/v1` | Backend API base URL (Vite proxies in dev) |

---

## Initial Administrator Setup

On the first startup, if `INITIAL_ADMIN_USERNAME`, `INITIAL_ADMIN_PASSWORD`, and `INITIAL_ADMIN_EMAIL` are all set, the backend automatically provisions an administrator account. This only runs once — if a user with that username already exists, it is skipped.

**For Docker Compose:** Set these in `.env` before running `docker compose up`.

**For local development:** Set them in `backend/.env` or export them before starting the backend.

After first login, change the admin password through the Administration section in the UI. Do not leave default credentials in place in any shared or internet-accessible environment.

The admin provisioning runner is skipped in the `test` Spring profile to allow test isolation.

---

## Application Usage Workflow

This is the intended workflow from application registration through release review:

1. **Log in** using the provisioned admin account at http://localhost:3000.
2. **Register an application** — Applications → Register Application. Set criticality, owners, hosting environment.
3. **Review the dashboard** — the Overview page shows real-time metrics from the database.
4. **Configure CI/CD** — add the `CI_INGESTION_API_KEY` as a secret in Jenkins or GitHub Actions.
5. **Submit CI evidence** — the validated GitHub Actions workflow builds and tests the backend, runs Trivy scans, publishes the immutable GHCR image, generates and submits the Syft SBOM, submits Trivy scan and Cosign verification evidence, finalizes the pipeline run, and evaluates the release gate.
6. **Review findings** — Security Findings page shows normalized, deduplicated vulnerabilities from Trivy/SARIF.
7. **Inspect the SBOM** — SBOM Management shows component inventory with version, PURL and license data.
8. **Check artifact integrity** — Artifact Integrity page shows the CI-reported Cosign verification result.
9. **Create a release assessment** — Release Management → New Assessment. The risk engine evaluates all evidence.
10. **Review the PASS/WARN/BLOCK decision** — the assessment detail shows risk score, score breakdown, hard-block reasons, and evidence snapshot.
11. **Approve or reject** — Release Managers and Admins can approve PASS/WARN assessments. BLOCK assessments require new evidence and a new assessment.
12. **Inspect audit history** — administrators can use the global Audit Logs page to review paginated events, inspect event details, and export the currently loaded page as CSV. Relevant audit events are also associated with release activity.

---

## RBAC

SupplyChain Sentinel defines five application roles:

- `ADMIN`
- `SECURITY_ENGINEER`
- `DEVELOPER`
- `RELEASE_MANAGER`
- `AUDITOR`

Authentication is stateless and JWT-based. Spring Security maps database roles to `ROLE_` authorities, and method-level authorization is enforced with `@PreAuthorize`. All endpoints require authentication by default unless explicitly permitted in the HTTP security configuration.

### Verified endpoint permissions

| Operation | Authorized roles |
|---|---|
| Create applications | `ADMIN`, `SECURITY_ENGINEER` |
| Update applications | `ADMIN`, `SECURITY_ENGINEER` |
| Delete applications | `ADMIN` |
| Update finding triage status | `ADMIN`, `SECURITY_ENGINEER` |
| Approve or reject release assessments | `ADMIN`, `RELEASE_MANAGER` |
| User management | `ADMIN` |
| View global audit logs | `ADMIN` |

The frontend also hides role-restricted navigation and actions, but the backend remains the enforcement boundary. The table above lists permissions verified in backend controller annotations; it is not intended to imply that unlisted operations are unrestricted.

The release workflow supports separation of duties so that a requester cannot approve their own assessment.

---

## Release Risk Scoring

**Policy: `SCS-RELEASE-POLICY-V1`**

All scoring is deterministic integer arithmetic. No AI or machine learning is used.

### Score Formula

```
Risk Score = min(
    criticality_points
  + internet_exposure_points
  + vulnerability_points,
  100
)
```

### Application Criticality

| Criticality | Points |
|---|---:|
| CRITICAL | 20 |
| HIGH | 15 |
| MEDIUM | 10 |
| LOW | 5 |

Internet-facing adds **+10 points**.

### Vulnerability Points (OPEN and ACKNOWLEDGED findings only)

| Severity | Points per finding |
|---|---:|
| CRITICAL | 30 |
| HIGH | 15 |
| MEDIUM | 5 |
| LOW | 1 |
| INFO / UNKNOWN | 0 |

REMEDIATED findings contribute 0. ACCEPTED findings are reported separately in the evidence snapshot and do not contribute to the score.

### Decision Thresholds

| Score | Decision |
|---|---|
| 0 – 24 | **PASS** |
| 25 – 49 | **WARN** |
| 50 – 100 | **BLOCK** |

### Hard-Block Conditions

These return **BLOCK** regardless of the numerical score:

1. Pipeline execution status is not `SUCCESS`
2. Artifact SHA-256 digest is missing from the pipeline run
3. No SBOM document exists for the exact application + pipeline run + digest
4. No successful Cosign verification record exists for the exact artifact digest
5. No security scan exists for the corresponding pipeline run
6. At least one CRITICAL vulnerability finding is OPEN or ACKNOWLEDGED

---

## Testing

### Backend

```bash
cd backend
./mvnw clean test
```

The test suite runs against a dedicated PostgreSQL database (`supplychain_sentinel_test`). Each test class uses `@Transactional` for automatic rollback.

The latest verified backend test run completed with **305 tests passed, 0 failures, 0 errors, and 0 skipped**. Coverage includes authentication, RBAC, application inventory, pipeline ingestion, security findings, SBOM management, artifact verification, release assurance, and audit-log access.

The GitHub Actions workflow was also run successfully end to end. The validated run completed backend tests, Trivy filesystem and image scans, GHCR image publishing, Syft SBOM generation and submission, Cosign keyless signing and verification, evidence submission, pipeline finalization and release-gate evaluation. A separate run in which Trivy detected a critical vulnerability was blocked before the publishing stage. This is useful evidence that the security gate can stop a build, not just report findings.


### Frontend

```bash
cd frontend
npm run build
```

The build runs TypeScript type-checking followed by Vite production bundling.

---

## CI/CD Integration Documentation

| Guide | Description |
|---|---|
| [Jenkins](docs/integrations/jenkins.md) | Example Jenkins integration for pipeline ingestion, Trivy, Syft, Cosign, and release gates |
| [GitHub Actions](docs/integrations/github-actions.md) | Example workflow for integrating CI evidence with the platform |
| [Trivy](docs/integrations/trivy.md) | Generating and submitting Trivy JSON vulnerability reports |
| [SARIF](docs/integrations/sarif.md) | Submitting SARIF reports from CodeQL, Semgrep, and other tools |
| [Syft](docs/integrations/syft.md) | Generating CycloneDX SBOMs and submitting them |
| [Cosign](docs/integrations/cosign.md) | Artifact signing, verification, and submitting CI-reported evidence |

---

## API Documentation

| Resource | URL (local) |
|---|---|
| Swagger UI | http://localhost:8080/swagger-ui.html |
| OpenAPI JSON | http://localhost:8080/api-docs |

### Endpoint Categories

| Category | Base path | Auth |
|---|---|---|
| Authentication | `/api/v1/auth` | Public (login, refresh) / JWT |
| User Management | `/api/v1/users` | JWT |
| Application Inventory | `/api/v1/applications` | JWT |
| CI/CD Pipelines | `/api/v1/pipeline-runs` | JWT |
| Security Findings | `/api/v1/security-findings` | JWT |
| SBOM Documents | `/api/v1/sboms` | JWT |
| Artifact Verifications | `/api/v1/artifact-verifications` | JWT |
| Release Assessments | `/api/v1/release-assessments` | JWT |
| Dashboard | `/api/v1/dashboard` | JWT |
| Audit Logs | `/api/v1/audit-logs` | ADMIN JWT |
| Ingestion (pipeline) | `/api/v1/integrations/pipeline-runs` | `X-CI-INGESTION-KEY` |
| Ingestion (scan) | `/api/v1/integrations/security-scans` | `X-CI-INGESTION-KEY` |
| Ingestion (SBOM) | `/api/v1/integrations/sboms` | `X-CI-INGESTION-KEY` |
| Ingestion (verification) | `/api/v1/integrations/artifact-verifications` | `X-CI-INGESTION-KEY` |
| Release gate (CI) | `/api/v1/integrations/release-gates/evaluate` | `X-CI-INGESTION-KEY` |
| Health | `/api/v1/ping`, `/actuator/health` | Public |

**JWT Authentication:** Pass an access token as `Authorization: Bearer <token>`. Tokens expire after 15 minutes (configurable). The frontend uses an in-memory token store and automatically refreshes via the HttpOnly refresh-token cookie.

**Integration API Key:** CI systems pass the key in `X-CI-INGESTION-KEY`. Keys must be at least 32 bytes. A missing or too-short server-side key returns HTTP 503; an incorrect client key returns 401.

---

## Scope and Known Limitations

The project is functional and deployed, but it is important to be clear about what it does and does not do. The following are current boundaries, not capabilities that should be assumed to exist.

1. **Artifact verification trust boundary** — The backend stores
   verification evidence reported by CI. It does not independently
   execute Cosign cryptographic verification.

2. **CI integration scope** — The validated GitHub Actions workflow
   submits pipeline metadata, Trivy scan evidence, a Syft SBOM, and
   Cosign verification evidence, then finalizes the pipeline run
   and evaluates the release gate. Other CI providers and scanner
   combinations require their own integration configuration.

3. **Deployment automation** — The application is deployed on AWS EKS.
   The current deployment process uses an immutable GHCR image digest.
   Fully automated GitOps-based deployment is not implemented.

4. **Frontend bundle size** — Charting dependencies contribute to
   the production bundle. Code splitting remains a possible
   optimization.

---

## Reproducing the Validation

The commands below cover the main local checks. The integration workflow also depends on the configured PostgreSQL test database and the required CI secrets.

```bash
# Backend tests
cd backend
./mvnw clean test

# Frontend production build (from the repository root)
cd ../frontend
npm ci
npm run build

# Validate the local Compose configuration (from the repository root)
cd ..
docker compose config -q
```

For the deployed CI workflow, see [the GitHub Actions integration guide](docs/integrations/github-actions.md). Do not commit `.env` files, database credentials, JWT secrets, CI ingestion keys or other runtime secrets. Configure those through the appropriate local environment or CI secret store.

---

## Database Schema

Managed by Flyway. Migrations are versioned and applied sequentially; applied migrations should not be modified.

| Migration | Description |
|---|---|
| V1 | Initial database schema — users and roles |
| V2 | Authentication schema — refresh tokens and login tracking |
| V3 | Application inventory |
| V4 | Pipeline run tracking |
| V4.1 | Pipeline run foreign-key constraint update |
| V5 | Security findings and scan records |
| V6 | Security scan-to-finding relationships |
| V7 | SBOM documents, components, and artifact verification |
| V8 | Release assessments, approvals, and audit events |
| V9 | Deployment tracking |
| V10 | Security scan execution status |
| V11 | Pipeline run uniqueness scoped to application |
| V12 | Security scan idempotency |
| V13 | Artifact verification idempotency |
| V14 | Release gate idempotency |

The deployed PostgreSQL database has successfully applied migrations through **V14**.

---

## Project Structure

```
SupplyChain-Sentinel/
├── docker-compose.yml          # Full-stack orchestration
├── .env.example                # Root env vars for Docker Compose
├── .gitignore
├── README.md
├── backend/
│   ├── pom.xml
│   ├── Dockerfile              # Multi-stage: Maven build → JRE 21 runtime
│   ├── mvnw / mvnw.cmd         # Maven wrapper — no global Maven needed
│   ├── run.sh                  # Local dev: loads .env and starts JAR
│   ├── .env.example
│   └── src/
│       ├── main/
│       │   ├── java/com/supplychainsentinel/
│       │   │   ├── config/         # CORS, OpenAPI, admin provisioning
│       │   │   ├── controller/     # 11 REST controllers
│       │   │   ├── dto/            # Request/response records
│       │   │   ├── entity/         # 14 JPA entities
│       │   │   ├── exception/      # Global exception handler
│       │   │   ├── mapper/         # Entity → DTO mappers
│       │   │   ├── repository/     # Spring Data JPA repositories
│       │   │   ├── security/       # JWT, filters, UserDetailsService
│       │   │   └── service/        # Business logic (risk engine, ingestion)
│       │   └── resources/
│       │       ├── application.yml
│       │       ├── application-dev.yml
│       │       ├── application-docker.yml
│       │       ├── application-prod.yml
│       │       └── db/migration/   # V1–V14 Flyway scripts
│       └── test/
│           └── java/
├── frontend/
│   ├── package.json            # React 19, Vite 6, ECharts, Axios
│   ├── Dockerfile              # Multi-stage: Node build → Nginx serve
│   ├── nginx.conf              # SPA fallback + /api proxy
│   ├── .env.example
│   └── src/
│       ├── api/                # Typed Axios wrappers per module
│       ├── components/         # Shared UI (Modal, Pagination, etc.)
│       ├── context/            # AuthContext with in-memory token store
│       ├── layouts/            # MainLayout with sidebar
│       ├── pages/              # 14 page components
│       ├── routes/             # ProtectedRoute
│       └── types/              # Shared TypeScript interfaces
└── docs/
    ├── local-setup.md          # Detailed local development guide
    ├── api-documentation.md    # API endpoint reference
    └── integrations/
        ├── jenkins.md
        ├── github-actions.md
        ├── trivy.md
        ├── sarif.md
        ├── syft.md
        └── cosign.md
```

---

## What This Project Demonstrates

I built SupplyChain Sentinel to put several DevSecOps practices into one working project. The implementation involved more than writing the application: it also required integrating security tools, designing how their evidence is stored, provisioning the infrastructure, deploying the services and checking that the pieces work together.

- **Backend engineering** — Java 21, Spring Boot 4.2.1, Spring Security,
  JWT authentication, JPA, Flyway, and modular-monolith architecture.
- **Security engineering** — RBAC, separation of duties, API key
  authentication, audit logging, and release-risk evaluation.
- **Software supply-chain security** — CycloneDX SBOM ingestion,
  component inventory, artifact digest tracking, and Cosign evidence.
- **CI/CD security** — GitHub Actions, Trivy scanning, GHCR image
  publishing, Gitleaks secret scanning, and Cosign keyless signing.
- **Frontend engineering** — React 19, TypeScript, Vite, Tailwind CSS,
  ECharts, and role-based interfaces.
- **Cloud infrastructure** — Terraform-provisioned AWS infrastructure,
  Amazon EKS, RDS PostgreSQL, private S3, CloudFront, and Secrets Manager.
- **Kubernetes operations** — Immutable image deployment, health probes,
  readiness checks, and runtime secret injection.

---

*Built hands-on as an end-to-end DevSecOps project, from the application and security integrations through infrastructure provisioning, CI/CD and AWS deployment.*
