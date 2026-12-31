<p align="center">
  <img src="frontend/public/kanban-logo.png" alt="KanbanProject Logo" width="200"/>
</p>

<h1 align="center">KanbanProject</h1>

<p align="center">
  <img src="https://img.shields.io/github/v/release/dominiksmolinski3/KanbanProject" alt="Latest release"/>
  <img src="https://img.shields.io/badge/license-MIT-green" alt="License MIT"/>
  <img src="https://img.shields.io/badge/java-25-orange" alt="Java 25"/>
  <img src="https://img.shields.io/badge/react-19-61DAFB" alt="React 19"/>
  <img src="https://img.shields.io/github/actions/workflow/status/dominiksmolinski3/KanbanProject/kanban-ci.yml?branch=main" alt="Build Status"/>
  <a href="https://www.bestpractices.dev/projects/16051"><img src="https://www.bestpractices.dev/projects/16051/badge" alt="OpenSSF Best Practices"/></a>
</p>

<p align="center">
  A Kanban board for small teams: columns, swimlanes, WIP limits, drag and drop, live updates for
  everyone looking at the same board, and an end-to-end encrypted messenger beside it.
</p>

## Contents

- [What it does](#what-it-does)
- [Screenshots](#screenshots)
- [Tech stack](#tech-stack)
- [Prerequisites](#prerequisites)
- [Running it](#running-it)
  - [With Docker](#with-docker)
  - [Running Locally](#running-locally)
- [Using the board](#using-the-board)
- [Project layout](#project-layout)
- [Deployment and infrastructure](#deployment-and-infrastructure)
- [Testing](#testing)
- [Contributing](#contributing)
- [Authors](#authors)
- [License](#license)

## What it does

We built KanbanProject to manage our own work the Kanban way. You lay out your workflow as columns,
split it into swimlanes, and move cards across as work progresses. It has:

- a drag-and-drop board with columns and rows (swimlanes), which also works from the keyboard
- cards with subtasks, assignees, labels, deadlines, comments and file attachments
- WIP limits on columns, rows and people
- several boards per account, shared by invitation, with members who can edit and viewers who can
  only look
- live sync, so a change on one screen shows up on every other screen watching the board
- search over a board's cards by text, label, assignee, status and deadline
- flow metrics built from every card's move history: cumulative flow, cycle time and throughput
- an activity feed of who moved, assigned, completed or commented on what
- an end-to-end encrypted messenger: direct messages, groups and one channel per board, with
  threads, mentions, files, disappearing messages and a search that runs in your browser. The
  server never sees what a message or a file says, and browser and Android push notifications only
  say that a message arrived
- an Android app built from the same code
- nine languages, and a light, dark or system theme

## Screenshots

<p align="center">
  <img src="docs/screenshots/board.png" alt="The board: five columns across three swimlanes, cards with labels, deadlines, subtask progress and assignees, and a WIP limit bar over In Progress" width="100%"/>
</p>

<p align="center">
  <img src="docs/screenshots/task-panel.png" alt="A card opened in the side panel, showing assignees, labels, deadline, description, subtasks and attachments" width="100%"/>
</p>

<table>
  <tr>
    <td width="50%"><img src="docs/screenshots/flow-metrics.png" alt="The flow screen: cumulative flow diagram, cycle-time scatter with median and 85th percentile, and daily throughput"/></td>
    <td width="50%"><img src="docs/screenshots/activity-feed.png" alt="The activity feed, newest first, grouped by day"/></td>
  </tr>
  <tr>
    <td align="center">Flow metrics</td>
    <td align="center">Activity feed</td>
  </tr>
</table>

<p align="center">
  <img src="docs/screenshots/board-dark.png" alt="The same board in dark mode" width="100%"/>
</p>

## Tech stack

- **Backend**: Spring Boot 4.2 on Java 25
- **Frontend**: React 19, TypeScript, Vite 8 and TanStack Query; Capacitor for Android
- **Messaging**: MLS (`ts-mls`) in a Web Worker; Web Push and Firebase Cloud Messaging for
  notifications
- **Data**: PostgreSQL, with Redis for rate limiting and RabbitMQ relaying live updates
- **Files**: Azure Blob Storage (Azurite locally)
- **Infrastructure**: Docker, Terraform on Azure Container Apps, Ansible, Prometheus and Grafana
- **Testing**: JUnit, Mockito and JaCoCo on the backend; Jest, ESLint and Cypress on the frontend;
  k6 for load tests

## Prerequisites

- A JDK 25 or newer. The code targets Java 25, which is also what CI and the Docker build use
  [Temurin 25](https://adoptium.net/).
- Node.js 26, as specified in the root [`.node-version`](.node-version) and used by CI and Docker.
  Run `java -version` and `node --version` to check the tools your shell will use.
- `unzip` on Linux and macOS for the Maven wrapper to verify its pinned ZIP distribution.
- [npm](https://www.npmjs.com/) or [Yarn](https://yarnpkg.com/)
- To run the backend outside Docker: [PostgreSQL](https://www.postgresql.org/),
  [Redis 7](https://redis.io/) and [RabbitMQ 4](https://www.rabbitmq.com/) with the STOMP plugin
  (see [Running Locally](#running-locally))
- To use containers: [Docker](https://www.docker.com/) and
  [Docker Compose](https://docs.docker.com/compose/)

Clone the repo first:

```bash
git clone https://github.com/dominiksmolinski3/KanbanProject.git
cd KanbanProject
```

## Running it

### With Docker

This is the easiest way, since Compose brings up everything the app depends on.

1. From the repository root, create your environment file and fill it in:

```bash
cp .env.example .env
```

2. Start the stack:

```bash
docker-compose up -d
```

3. Open [http://localhost:8080](http://localhost:8080).

   That port is the `web` service: nginx serving the built frontend and proxying `/api`, `/ws` and
   `/v3/api-docs` to the `app` container, the same layout as the real deployment. The API also
   listens on `127.0.0.1:8081` if you want to talk to it directly. `/actuator` isn't proxied, so
   asking `:8080` for it gives a 404 on purpose.

   A few extras:

   - `docker compose --profile replicas up -d` adds a second API replica on `127.0.0.1:8082`, with
     the same image and settings, sharing the same Postgres, Redis and RabbitMQ. That's how the
     deployment runs more than one replica, and `cypress/replicas/cross-replica-sync.cy.js` needs it.
   - [Azurite](https://learn.microsoft.com/azure/storage/common/storage-use-azurite), the Blob
     Storage emulator, comes up too, so attachments work without an Azure subscription. It publishes
     no port; only the app talks to it. To use real storage, set `AZURE_STORAGE_CONNECTION_STRING`
     in `.env`. With no storage at all, the app still starts and refuses uploads with a 503.
   - A plain `redis` service holds the login and signup rate limits, so they stay correct across
     replicas. There's nothing to configure.
   - `docker compose --profile monitoring up -d` adds Prometheus (`127.0.0.1:9090`) and Grafana
     (`127.0.0.1:3000`, anonymous read-only) with the same dashboards we deploy, plus exporters for
     Postgres, Redis and the edge. The API pushes metrics to Prometheus over OTLP, as it does in
     Azure.

4. To stop it:

```bash
docker-compose down
```

   Postgres 18 keeps its data under `/var/lib/postgresql/18/`, so a `postgres_data` volume from the
   Postgres 17 stack is not read and the stack starts empty. To keep that data, dump it before you
   update (`docker compose exec -T postgres pg_dump -U "$SPRING_DATASOURCE_USERNAME" -Fc
   "$SPRING_DATASOURCE_DB" > kanban.dump`), then restore it into the new stack (`docker compose
   exec -T postgres pg_restore -U "$SPRING_DATASOURCE_USERNAME" -d "$SPRING_DATASOURCE_DB"
   --no-owner < kanban.dump`) or reseed.

### Running Locally

#### Backend

1. From the repository root:

```bash
cd backend
```

2. Set up the database and secrets.

   `application.properties` reads every secret from the environment and also loads an optional
   `.env` from the working directory, so **don't put credentials in `application.properties`**.
   Copy the template and fill that in instead:

```bash
cp .env.example .env
```

   | Variable | What it is |
   | --- | --- |
   | `SPRING_DATASOURCE_URL` | JDBC URL, e.g. `jdbc:postgresql://localhost:5432/kanban` |
   | `SPRING_DATASOURCE_USERNAME` | PostgreSQL user |
   | `SPRING_DATASOURCE_PASSWORD` | PostgreSQL password |
   | `JWT_SECRET_KEY` | JWT signing key; generate one with `openssl rand -base64 32` |
   | `ACS_EMAIL_CONNECTION_STRING` | Azure Communication Services connection string (portal -> your resource -> Keys). Leave empty to turn mail off |
   | `ACS_EMAIL_SENDER_ADDRESS` | The sender address on the linked domain, e.g. `DoNotReply@<guid>.azurecomm.net` |
   | `SECURITY_RATE_LIMIT_REDIS_HOST` / `_PORT` | Redis for the rate limiters. Defaults to `localhost:6379` |
   | `STOMP_RELAY_HOST` / `_PORT` | RabbitMQ's STOMP listener. Defaults to `localhost:61613` |
   | `STOMP_RELAY_USERNAME` / `_PASSWORD` | Broker login. The default `guest`/`guest` only works from the broker's own host, so a broker in Docker needs a real user |
   | `MESSAGING_PIN_KEY` | Optional. The secret behind the messaging PIN, any long random string (`openssl rand -base64 32`). Empty leaves the PIN off, and the messenger then offers only the recovery key. Changing it invalidates every PIN |
| `MESSAGING_LOG_KEY` | Optional. The secret that signs the messenger's key log heads, any long random string (`openssl rand -base64 32`). Empty leaves the log unsigned, and browsers then skip the head checks. Changing it publishes a new log key; old heads still verify against the key they were signed with |
   | `VAPID_PUBLIC_KEY` / `_PRIVATE_KEY` / `VAPID_SUBJECT`, `FCM_CREDENTIALS` | Optional. Web Push keys and the Firebase service-account key for notifications. Empty turns that kind off |

   `.env` is gitignored. Docker Compose uses a separate `.env` in the repository root (see
   [With Docker](#with-docker)).

3. Start Redis and RabbitMQ. The API needs both: Redis holds the rate limits and RabbitMQ relays live
   board updates and chat. Without Redis the limits stop applying. Without RabbitMQ the API still
   starts, but updates and chat messages never reach other screens, and nothing on the page tells
   you why. Two containers are the quickest way:

```bash
docker run -d --name kanban-redis -p 6379:6379 redis:7-alpine
docker run -d --name kanban-rabbitmq -p 61613:61613 \
  -e RABBITMQ_DEFAULT_USER=kanban -e RABBITMQ_DEFAULT_PASS=kanban \
  rabbitmq:4-alpine sh -c "rabbitmq-plugins enable --offline rabbitmq_stomp && exec docker-entrypoint.sh rabbitmq-server"
```

   Then set `STOMP_RELAY_USERNAME=kanban` and `STOMP_RELAY_PASSWORD=kanban` in `.env`. If something
   already uses port 6379, publish Redis on another port and set `SECURITY_RATE_LIMIT_REDIS_PORT`.

4. Build and run:

```bash
./mvnw clean package
./mvnw spring-boot:run
```

The backend starts on [http://localhost:8080](http://localhost:8080). On Windows, use `mvnw.cmd`
instead of `./mvnw`.

#### Frontend

1. From the repository root:

```bash
cd frontend
```

2. Install dependencies:

```bash
npm ci
```

3. Start the dev server:

```bash
npm run dev
```

The frontend runs on [http://localhost:5173](http://localhost:5173) and proxies API calls to the
backend on `:8080`.

#### Android app

The same React app is wrapped for Android with [Capacitor](https://capacitorjs.com). The app
carries its own copy of the web build and talks to a deployed API, so there is no local server in
it.

1. Put the address of the API in `frontend/.env.mobile.local` (git ignores it):

```
VITE_API_ORIGIN=https://your-deployment.example
```

2. Build the web app for the device and copy it into the Android project:

```bash
npm run cap:sync
```

3. Open the project in Android Studio and run it, which needs the Android SDK:

```bash
npm run cap:open
```

The API only answers browsers whose origin it knows, and the app's origin is `https://localhost`.
Add it to `SECURITY_CORS_ALLOWED_ORIGINS` on the deployment you point the app at.

For notifications, put your Firebase project's `google-services.json` in `frontend/android/app/`
(git ignores it too) and give the deployment the matching `FCM_CREDENTIALS`. Without the file the
app builds and runs, just without notifications.

## Using the board

1. Create columns for your workflow stages, e.g. "To Do", "In Progress", "Done".
2. Add rows to group work by type or project.
3. Add a task with the "Add Task" button.
4. Drag tasks between columns as they move along.
5. Click a task to see its details, add subtasks, comments and files, or assign people.
6. Set WIP limits on columns so no stage gets overloaded.
7. Invite people to the board from its member list, as members or as viewers.
8. Open the message dock to talk in the board's channel, or go to **Messages** for direct messages
   and groups. The first time, the browser creates your keys and asks for a PIN or a recovery key,
   which is how another browser of yours gets them back. A second browser can also be linked by a
   code from one that is already set up.

## Project layout

- `backend/`: the Spring Boot application
  - `src/main/java`: source, one package per feature
  - `src/main/resources`: configuration and Flyway migrations
  - `src/test`: tests
- `frontend/`: the React application ([frontend/README.md](frontend/README.md) covers the board UI
  and its design tokens)
  - `src/components`: React components
  - `src/context`: the auth, board and messaging state, and every board mutation
  - `src/board`: the board's view model and hooks (WIP state, card metadata, swimlane collapse)
  - `src/crypto`: the messenger's encryption, run in a Web Worker
  - `src/services`: API calls, one module per feature, and the live socket
  - `src/styles`: CSS
  - `android/`: the Capacitor project for the Android app
- `terraform/`: the Azure infrastructure ([terraform/README.md](terraform/README.md))
- `images/`: thin wrappers around the third-party images Terraform runs (RabbitMQ, Postgres, curl)
- `observability/`: Prometheus and Grafana configuration and dashboards
- `ansible/`: the monitoring VM's configuration ([ansible/README.md](ansible/README.md))
- `loadtest/`: k6 scenarios
- `interop/`: the messenger's MLS code checked against OpenMLS ([interop/openmls/README.md](interop/openmls/README.md))
- `.github/workflows/`: CI/CD
- `docs/`: architecture notes and diagrams ([docs/architecture.md](docs/architecture.md) explains
  why things are built the way they are)

## Deployment and infrastructure

### How a request flows

<p align="center">
  <img src="docs/architecture/application-architecture.svg" alt="Application architecture: the browser or Android app through nginx and the Spring Boot API to Postgres, Redis, RabbitMQ, Blob Storage, the email API and the push services, with the API pushing metrics to Prometheus and Grafana reading them" width="100%"/>
</p>

Browsers only ever talk to **nginx**, the app's single public address. It serves the built frontend
and proxies `/api`, `/ws` and `/v3/api-docs` to the **Spring Boot API** over an internal TLS
connection. Only the API talks to the shared services: Postgres, Azure Managed Redis, the RabbitMQ
STOMP broker, Blob Storage, the ACS Email API and the push services (Web Push and FCM). The
messenger encrypts in the browser, so what the API stores and relays for it is ciphertext. Because all shared state lives in those services,
both nginx and the API can run several replicas. Every API replica pushes its metrics over OTLP to
**Prometheus**, and **Grafana** reads them from there.

### Azure

<p align="center">
  <img src="docs/architecture/azure-infrastructure.svg" alt="Azure network topology: a VNet with six subnets holding the Container Apps environment (web, api, broker, grafana and the backup, restore-drill, migration and role jobs), Postgres, the Key Vault, Blob Storage and Redis private endpoints and the monitoring VM, plus a backup region holding the database dumps, the Prometheus snapshots and a replicated copy of the attachments" width="100%"/>
</p>

Every push to `main` builds three images, scans each with Trivy and publishes them to the GitHub
Container Registry:

- [backend/Dockerfile](backend/Dockerfile): the Spring Boot jar
- [frontend/Dockerfile](frontend/Dockerfile): nginx with the Vite bundle
- [observability/grafana/Dockerfile](observability/grafana/Dockerfile): Grafana with our dashboards

```bash
docker pull ghcr.io/dominiksmolinski3/kanbanproject-app:latest
docker pull ghcr.io/dominiksmolinski3/kanbanproject-web:latest
docker pull ghcr.io/dominiksmolinski3/kanbanproject-grafana:latest
```

Images are tagged with the commit SHA, and `:latest` only moves once the scan passes. **All three
always share a tag.** One shared tag keeps the frontend and the API from drifting apart.

In Azure, four Container Apps run in one environment:

- **`kanban-web`**: nginx and the only public entry point
- **`kanban-api`**: the Spring Boot app, internal only, up to 5 replicas
- **`kanban-broker`**: RabbitMQ with STOMP, a single replica that every API replica connects to
- **`kanban-grafana`**: behind an Entra sign-in, scaled to zero when nobody's using it

Each runs as its own managed identity. PostgreSQL Flexible Server sits in a delegated subnet with no
public access and Entra-only logins. Redis, Key Vault and the storage account are closed to the
internet and reached over private endpoints, without account keys. Container Apps jobs create the
database roles, run the Flyway migrations, and take a nightly `pg_dump` that a nightly restore drill
checks. The dumps and a replicated copy
of the attachments live in a second region (Sweden Central). Prometheus runs on a small VM with no
public IP and no SSH. It only accepts 443 from the Container Apps subnet, is configured by Ansible
through Run Command, and sends a nightly snapshot to the backup region.

All of it is Terraform in [terraform/](terraform/).
[terraform/README.md](terraform/README.md) covers the RBAC you need, the network layout, and the
reasoning behind most of the settings.

Right now nothing is deployed: we took the dev environment down to save Azure credits. The
Terraform state is kept, so it can be rebuilt with one apply.

### Monitoring

Grafana comes with dashboards for the API, the JVM and its connection pool, the app's own counters
(mail outbox, rate-limit refusals, edit conflicts), the shared infrastructure, the edge and the
monitoring VM, plus an Azure Monitor dashboard for the managed services. These screenshots come from
the local `monitoring` profile, with two API replicas under a k6 smoke run.

<p align="center">
  <img src="docs/screenshots/grafana-api-service.png" alt="Grafana API service dashboard: replicas reporting, request rate, 5xx ratio and p95 latency, with request rate by replica and responses by status" width="100%"/>
</p>

<p align="center">
  <img src="docs/screenshots/grafana-jvm-pool.png" alt="Grafana JVM and pool dashboard: connections in use against pool size, threads waiting for a connection, acquire time, heap, GC pause time, CPU and live threads per replica" width="100%"/>
</p>

<p align="center">
  <img src="docs/screenshots/grafana-infrastructure.png" alt="Grafana infrastructure dashboard: Postgres, Redis and RabbitMQ up, Postgres connections and transactions, Redis memory and commands, RabbitMQ connections and messages" width="100%"/>
</p>

### Workflows

Everything lives in [.github/workflows/](.github/workflows/):

| Workflow | What it does |
| --- | --- |
| `kanban-ci.yml` | Backend tests against Postgres and Redis, frontend build, lint, type check and Jest, Cypress against a two-replica Compose stack, and a Trivy scan of every image on every PR |
| `android-ci.yml` | Builds the debug APK when the Android project, its config or the frontend dependencies change |
| `kanban-cd.yml` | Builds, scans, pushes and promotes the images |
| `release-images.yml` | On a `vX.Y.Z` tag, gives the images of that commit the version |
| `base-images.yml` | Rebuilds the wrappers under `images/` every day and opens one PR that moves Terraform's pins when a rebuild fixes something |
| `deployed-contract.yml` | Checks every day that the deployed site still matches `main` |
| `codeql.yml` | CodeQL on the Java, JavaScript/TypeScript, Python and GitHub Actions code |
| `migration-order.yml` | Keeps Flyway migration numbers in order across branches |
| `terraform-ci.yml` | `fmt`, `validate`, TFLint, and Checkov over the Terraform, Dockerfiles and workflows |
| `terraform-drift.yml` | Plans dev from `main` every night |
| `observability-ci.yml` | Prometheus config and rule tests, dashboard lint, ansible-lint and Molecule |
| `monitoring-drift.yml` | A nightly check-mode run of the monitoring VM's configuration |
| `monitoring-converge.yml` | Applies the monitoring VM's configuration when `ansible/` or `observability/` changes |
| `hadolint.yml` | Lints every Dockerfile |
| `sweep-alarm.yml` | The shared alarm every scheduled workflow reports through |
| `pr-conventions.yml` | Checks a pull request's title, commit subjects, kind label and assignee |
| `pr-changes.yml` | The shared diff check other workflows call to skip work a pull request doesn't touch |
| `workflow-lint.yml` | actionlint, ShellCheck and zizmor |
| `gradle-wrapper.yml` | Validates the Android project's committed Gradle wrapper |
| `scorecard.yml` | OpenSSF Scorecard |
| `dependency-submission.yml` | Submits the Maven and Gradle dependency graphs to GitHub |
| `stale-exceptions.yml` | Weekly: opens a pull request removing Trivy ignores, npm overrides and Maven pins that no longer catch anything |
| `npm-lockfile-refresh.yml` | Weekly: moves the npm lockfile's transitive dependencies to the newest releases the declared ranges allow, through an auto-merged pull request |
| `dhi-pins-refresh.yml` | Daily: moves the monitoring VM's pinned DHI packages to the newest revision of the same upstream version, through an auto-merged pull request |
| `rerun-on-rate-limit.yml` | Reruns a failed run's jobs once when a registry or API refused them with a 429 |
| `dependency-review.yml`, `dependabot-auto-merge.yml`, `dependency-scan.yml`, `external-scan.yml`, `dast.yml` | Dependency and attack-surface scanning |

`deployed-contract.yml`, `terraform-drift.yml`, `monitoring-drift.yml`, `monitoring-converge.yml` and
`external-scan.yml` are disabled while nothing is deployed.

## Testing

We use JUnit, Mockito, Jest, ESLint and Cypress, and JaCoCo for coverage. CI runs everything on every
pull request and every push to `main`.

### Backend

From the repository root:

```bash
cd backend
./mvnw test              # on Windows: mvnw.cmd test
```

For a coverage report:

```bash
./mvnw clean test jacoco:report
```

It ends up in `backend/target/site/jacoco/index.html`. CI runs `./mvnw verify`, which also enforces
a coverage floor for each package.

A few tests run against a real Postgres: they migrate a throwaway schema and drop it afterwards.
They read `TEST_DATABASE_URL`, `TEST_DATABASE_USERNAME` and `TEST_DATABASE_PASSWORD`, falling back
to the `SPRING_DATASOURCE_*` values in `backend/.env`. To run them without touching your own
database:

```bash
docker run -d --name kanban-verify-postgres -p 15433:5432 -e POSTGRES_DB=kanban_ci \
  -e POSTGRES_USER=kanban_ci -e POSTGRES_PASSWORD=kanban_ci postgres:18
TEST_DATABASE_URL=jdbc:postgresql://localhost:15433/kanban_ci TEST_DATABASE_USERNAME=kanban_ci \
  TEST_DATABASE_PASSWORD=kanban_ci ./mvnw verify
```

### Frontend

From the repository root:

```bash
cd frontend
npm test                  # Jest unit tests
npm run test:coverage     # Jest with a coverage report
npm run lint              # ESLint
npm run typecheck         # TypeScript, no emit
npm run cypress:open      # Cypress, interactive
npm run cypress:run       # Cypress, headless in Chromium (no Chromium? append: -- --browser chrome)
npm run cypress:run:replicas   # the specs that need two API replicas (see below)
```

The Jest coverage report goes to `frontend/coverage`. Cypress drives the app over HTTP, so start the
backend (`:8080`) and the Vite dev server (`:5173`) first.

`cypress/replicas/` holds specs that need more than a plain stack, so it sits outside the default spec
pattern and `npm run cypress:run` doesn't pick it up. `cross-replica-sync.cy.js` checks that a board
event published by one API replica reaches a browser connected to the other. With only one replica
that test would prove nothing, so bring the stack up with
`docker compose --profile replicas up -d` first. The spec writes to the second replica's own port
(`127.0.0.1:8082`) while the browser goes through nginx to the first.

### Load testing

[k6](https://grafana.com/docs/k6/latest/) scenarios live in `loadtest/` and run against the Compose
stack. Run these from the repository root after `npm ci` in `frontend/` (the seed script uses its
`pg` package):

```bash
docker compose -f docker-compose.yml -f loadtest/docker-compose.loadtest.yml --profile replicas --profile monitoring up -d --build
set -a && . ./.env && set +a      # the seed reads the Postgres credentials from SPRING_DATASOURCE_*
node loadtest/seed.mjs            # 20 verified accounts on one board with 300 cards
docker compose --profile loadtest run --rm --no-deps k6                        # 60 s smoke
docker compose --profile loadtest run --rm --no-deps -e LOAD_PROFILE=load k6   # 9 min at 4x the smoke rate
```

`LOAD_PROFILE` can be `smoke`, `load`, `stress` or `spike`, and `LOAD_RATE_SCALE`, `LOAD_DURATION` and
`LOAD_P95_MS` tune it. A run fails on any 5xx, on more than 1% unexpected responses, on a raced
route that never once succeeds, or when p95 goes over the profile's limit. Watch it on the **Load
test** dashboard in Grafana
(`http://localhost:3000`). The override turns mail and captcha off and spreads traffic over both API
replicas. Access tokens last 15 minutes, so seed again before each run.

## Contributing

We're happy to take pull requests. A few things make them easier to merge:

1. Fork the repo and branch off the latest `main` (`feat/<what>`, `fix/<what>`, `docs/<what>`, ...).
   Please don't branch off another open PR; stacked PRs get no CI.
2. Write commit messages as [Conventional Commits](https://gist.github.com/qoomon/5dfcdf8eec66a051ecd85625518cfd13),
   e.g. `feat(board): add swimlane filter`.
3. Add tests for new functionality and for every bug you fix, in the same pull request, and run the tests
   for whatever you touched (`./mvnw verify`, `npm test`, `npm run lint`). The backend's coverage gate fails
   a package that drops below its floor.
4. Open the pull request against `main`.

[CONTRIBUTING.md](CONTRIBUTING.md) lists the conventions and the easy-to-miss traps, and
[docs/architecture.md](docs/architecture.md) explains the reasons behind them.

## Authors

- **Daniel Rudziński**: [GitHub](https://github.com/danielrudzinski)
- **Dominik Smoliński**: [GitHub](https://github.com/dominiksmolinski3)

## License

MIT. See [LICENSE](LICENSE).
