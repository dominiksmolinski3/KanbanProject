# Contributing

This file holds the working rules, the commands and the traps. The reasoning behind the design — why each
piece is the way it is and what breaks if it changes — lives in
[docs/architecture.md](docs/architecture.md). Read the section for a feature before changing it.
[terraform/README.md](terraform/README.md) is the authoritative document for infrastructure work.

## Workflow

- **Every task gets its own worktree and its own branch**, cut from a freshly fetched `origin/main`.
  Never work on `main` in the main checkout:

  ```bash
  git fetch origin
  git worktree add -b <type>/<slug> ../KanbanProject-worktrees/<slug> origin/main
  ```

  The branch type is the commit type (`feat/`, `fix/`, `docs/`, `ops/`, ...). Branch off `main`,
  never off another open PR's branch: a stacked PR gets no CI and merges into a stale base.
- **Every PR is labelled and assigned to its author.** Pick a kind label (`bug`, `enhancement`,
  `documentation`, `techdebt`) and the area labels that apply (`backend`, `frontend`, `terraform`,
  `docker`, `docker_compose`, `github_actions`, `dependencies`, ...); `gh label list` has the full
  set. Create it with `gh pr create --assignee @me --label <kind> --label <area> ...`.

## Git conventions

### Commit messages

Follow [qoomon's Conventional Commit Messages cheatsheet](https://gist.github.com/qoomon/5dfcdf8eec66a051ecd85625518cfd13). Every commit written here must match it.

```
<type>(<optional scope>)<optional !>: <description>

<optional body>

<optional footer>
```

Special cases:

- initial commit: `chore: init`
- merge commit: `Merge branch '<branch name>'` (the default git merge message)
- revert commit: `Revert "<reverted commit subject line>"` (the default git revert message)

**Types**

- `feat` — adds, adjusts, or removes a feature of the API or UI
- `fix` — fixes an API or UI bug of a preceding `feat` commit
- `refactor` — rewrites or restructures code without altering API or UI behavior
- `perf` — a `refactor` that specifically improves performance
- `style` — code style only (white-space, formatting, semicolons); no behavior change
- `test` — adds missing tests or corrects existing ones
- `docs` — documentation only
- `build` — build tooling, dependencies, project version
- `ops` — infrastructure (IaC), deployment scripts, CI/CD pipelines, backups, monitoring, recovery
- `chore` — everything else (init, `.gitignore`, ...)

In this repo that maps to: `terraform/**` and `.github/workflows/**` → `ops`; `backend/Dockerfile`/`frontend/Dockerfile`/`frontend/nginx/**`/`docker-compose.yml`/`pom.xml`/`package.json` → `build`; `README.md`/`CONTRIBUTING.md`/`docs/**` → `docs`.

**Scope** — optional, and project-defined (e.g. `api`, `board`, `auth`, `chat`, `i18n`, `terraform`, `ci`). Never use an issue identifier as a scope.

**Breaking changes** — mark with `!` before the colon (`feat(api)!: remove status endpoint`) and describe them in the footer starting with `BREAKING CHANGE: ` when the description alone isn't enough.

**Description** — mandatory; imperative present tense ("change", not "changed"/"changes"); do not capitalize the first letter; no trailing period.

**Body** — optional; imperative present tense; explains motivation and contrasts with previous behavior.

**Footer** — optional unless the commit is breaking; may reference issues (`Closes #123`), and any `BREAKING CHANGE:` note goes here.

Examples:

```
feat: add email notifications on new direct messages
fix(shopping-cart): prevent order an empty shopping cart
perf: decrease memory footprint for determine unique visitors by using HyperLogLog
build(release): bump version to 1.0.0
```

```
feat!: remove ticket list endpoint

refers to JIRA-1337

BREAKING CHANGE: ticket endpoints no longer supports list all entities.
```

### Versioning and releases

The version follows [Semantic Versioning](https://semver.org) and the cheatsheet's versioning rule,
read from the commits since the last tag:

- any breaking change (`!` or a `BREAKING CHANGE:` footer) → increment the **major** version;
- otherwise any `feat` or `fix` → increment the **minor** version;
- otherwise → increment the **patch** version.

A release is one `build(release): bump version to <X.Y.Z>` PR that sets the same version in
`backend/pom.xml`, `frontend/package.json` and `frontend/package-lock.json` (`npm version <X.Y.Z>
--no-git-tag-version` updates both). Never a `-SNAPSHOT` or a pre-release suffix on `main`. After it
merges:

- tag the merge commit with an annotated `v<X.Y.Z>` (`git tag -a v1.2.0 -m v1.2.0`);
- the tag push gives the three ghcr images that commit's version without the `v`
  (`kanbanproject-app:1.2.0`, and the same for `-web` and `-grafana`) through `release-images.yml`;
  it refuses a tag that is not `vX.Y.Z`, whose versions do not match, that is not on `main`, or whose
  images Kanban CD has not pushed yet (re-run it then); the three always carry the same tag;
- publish a GitHub release titled `v<X.Y.Z>`, with notes written for a reader new to the repo:
  what changed since the previous tag, grouped by feature, architecture and operations, with one
  bullet per capability and not per PR, a list of breaking changes when there are any, and the
  image tags.

The README's version badge reads the latest GitHub release and needs no edit.

## Code comments

**Comment only what is CRITICAL.** A comment is critical when it states a constraint that a
reasonable edit would break and that nothing else catches: an ordering that matters, a framework
trap, a value that looks wrong and is not. Keep it to one line that states the constraint.

Everything else stays out of the source:

- no Javadoc or JSDoc that restates a name, a signature or what the code plainly does;
- no history, such as what the code used to do, which bug led to it, finding ids, PR numbers or
  measurements. That belongs in the commit message, the PR, or
  [docs/architecture.md](docs/architecture.md);
- no section banners and no commented-out code.

If a guard test already enforces the constraint, the test is the documentation and the comment is
not needed. When in doubt, leave it out.

Two exceptions:

- **Tool directives are not comments in this sense and stay:** `eslint-disable`,
  `@jest-environment`, `checkov:skip`, `hadolint ignore`, `# syntax=` and shebangs.
- **Never edit a Flyway migration that is already on `main`, comments included.** Flyway
  checksums the whole file, so a changed comment fails validation on the next deploy.

## Commands

All backend commands run from `backend/`, all frontend commands from `frontend/`. On Windows use
`mvnw.cmd`; on Linux/macOS/CI use `./mvnw`. The README documents these same commands; keep the two in
sync when a script is renamed.

### Backend (Java 25 / Spring Boot 4.2 / Maven wrapper)

Bytecode targets Java 25, and CI, CodeQL and `backend/Dockerfile` all build and run on JDK 25.

```bash
./mvnw clean package                    # build the jar (target/KanbanProject2-3.0.0.jar)
./mvnw spring-boot:run                  # run on :8080
./mvnw test                             # unit tests
./mvnw clean test jacoco:report         # tests + coverage -> target/site/jacoco/index.html
./mvnw test -Dtest=PublicChainPathsTest                  # one test class
./mvnw test -Dtest=PublicChainPathsTest#stillGuardsTheApi  # one test method
./mvnw verify                           # runs the jacoco `check` gate — this is what CI runs
```

`verify` needs a Postgres (the tests under `database/` migrate a throwaway schema in it) as well as
Redis. Locally: `docker run -d --name kanban-verify-postgres -p 15433:5432 -e POSTGRES_DB=kanban_ci
-e POSTGRES_USER=kanban_ci -e POSTGRES_PASSWORD=kanban_ci postgres:18` and
`TEST_DATABASE_URL=jdbc:postgresql://localhost:15433/kanban_ci` with `TEST_DATABASE_USERNAME` and
`TEST_DATABASE_PASSWORD` set to `kanban_ci`. A test that has to see what the database answers (a
foreign key, a lock, a transaction boundary) belongs there, not in a mocked suite.

The JaCoCo gate sets a coverage floor for each package, and a new package starts at 0% and fails.
**The way past a floor is a test, never a lower number.** To raise one, measure first and set it a
shade under the measured value.

### Frontend (React 19 / Vite 8 / Jest / Cypress)

Use the Node.js major version in the root [`.node-version`](.node-version) when running frontend
commands locally. GitHub Actions reads the same file.

```bash
npm ci                       # install
npm run dev                  # dev server on :5173, proxies API paths to :8080
npm run build                # -> frontend/dist
npm run lint                 # ESLint (flat config in eslint.config.js)
npm run typecheck            # tsc --noEmit; CI runs it
npm test                     # Jest
npm run test:coverage        # Jest + coverage -> frontend/coverage
npx jest src/__tests__/components/Board.test.jsx     # one test file
npx jest -t "renders the board"                      # one test by name
npm run cypress:open         # Cypress interactive
npm run cypress:run          # Cypress headless (alias: npm run test:e2e)
npm run cypress:run:replicas # the specs that need the two-replica stack
```

Cypress needs the Vite dev server **and** the backend running. The headless scripts pin
`--browser chromium`; a machine without Chromium overrides it with
`npm run cypress:run -- --browser chrome`.

### Android app

```bash
npm run build:mobile   # vite build --mode mobile; needs VITE_API_ORIGIN in frontend/.env.mobile.local
npm run cap:sync       # build:mobile, then copy dist into frontend/android
npm run cap:open       # Android Studio
```

### Full stack via Docker

```bash
docker-compose up -d      # nginx on :8080, the API on 127.0.0.1:8081, postgres on :5432
docker-compose down

docker compose --profile replicas up -d    # the same, plus a second API replica on :8082
```

Needs a root `.env` (template: `.env.example`). Leave `AZURE_STORAGE_CONNECTION_STRING` empty to use
the stack's own Azurite. `/actuator` on `:8080` answers 404 by design; use `127.0.0.1:8081`.

### Load testing

k6 scenarios live in [loadtest/](loadtest/) and the README has the commands. Accounts come from
`loadtest/seed.mjs`, not from k6. `loadtest/docker-compose.loadtest.yml` is for local runs only and
must never be used in CI.

### MLS interoperability

Run `node interop/openmls/run.mjs` after changing the messenger's MLS suite, group extensions or
ts-mls version ([interop/openmls/README.md](interop/openmls/README.md)). CI does not run it.

## Traps

Each of these is a reasonable edit that breaks something. Where a guard test exists it is named, and
the test is the specification. The reasons are in [docs/architecture.md](docs/architecture.md).

**Backend**

- Never write `/api` into a controller mapping; `WebConfig` adds the prefix (`ApiPathPrefixTest`).
- Every handler takes `@AuthenticationPrincipal User currentUser` unless its path is in
  `PublicPaths` (`BoardScopedRoutesTest`, and `BoardScopedStompRoutesTest` for `@MessageMapping`).
- Every route under `/api/auth` is public, because the client sends that prefix without a token. A
  route that needs one lives elsewhere, as `/api/devices` does (`AuthRoutesArePublicTest`).
- Look objects up only through the caller-scoped finders (`TaskService.findTask(caller, id)` and
  siblings). Cross-tenant access answers **404, never 403**. Compare users and boards by id, never
  by instance.
- A service that writes board contents calls `BoardService.requireWritable`
  (`WriteAccessCoverageTest`) and saves through its `saveAndAnnounce` (`BoardEventCoverageTest`).
- Live-sync frames carry only `{type, boardId}`. STOMP destinations use a dot
  (`/topic/boards.{id}`), because RabbitMQ refuses a destination with a further `/`.
- A client may `SEND` only to `/app/**` and `SUBSCRIBE` only to the destinations
  `StompDestinationPolicy` lists. A new client destination goes into that list, with its own
  check (`StompDestinationsMatchTheClientTest`).
- A schema change is the entity **and** a new `V<n>__*.sql` (`FlywayMigrationsMatchEntitiesTest`),
  numbered above main's highest (`migration-order.yml`, `MigrationOrderTest`). Index every foreign
  key (`ForeignKeysAreIndexedTest`) that no unique constraint already leads with. Backfill before
  `NOT NULL`, as `V5` does.
- A new table with a `task_id` needs a synchronous `@EventListener` on `BoardTasksDeleting` beside
  a `deleteAllFor(Task)`, never a `@TransactionalEventListener`: nothing cascades.
- A feature that writes blobs needs a `BlobOwner` bean, or its orphans are never swept.
- A native query is not checked by `QueryStringsResolveTest`. A `FOR UPDATE SKIP LOCKED` claim must
  run in a `@Transactional` **public** method on a separate bean, or the lock protects nothing.
- A new environment variable has to agree across `application.properties` or a
  `@ConfigurationProperties` record, `docker-compose.yml` and the Terraform container-app module
  (`ConfigurationTest`).
- A new `ExceptionIdentifier` needs `errors.codes.<CODE>` in all nine locale bundles
  (`ErrorCodesAreTranslatedTest`). Service error messages are written in Polish.
- A paged read builds its page with `Paging.of(page, size, <its refusal identifier>)`: 25 by
  default, 100 at most, a 400 for anything else, never a silent clamp (`PagingTest`).
- Mappers are `@Component` classes implementing `Function<Entity, Dto>`; DTOs are records beside
  their feature; entities never leave the service layer.
- Column and row WIP limits are advisory and not enforced by the API; only per-user limits are.

**Frontend**

- Every user-facing string goes through `t()`, with the key in all nine bundles under
  `frontend/public/locales` (`i18n.test.js`). Never compose a sentence in JavaScript or Java; store
  a key and its values.
- Board state and every mutation belong in `KanbanContext`, not in components. The keyboard move
  path reuses the drag path's handlers and must not grow a second implementation.
- Every `fetch` path must exist on the server (`ClientRoutesExistTest`). The test reads
  `frontend/src/services` as text: pass the path as the first argument of `fetch` or of a request
  helper from `services/http.ts`, and a new helper there has to be named in the test.
- Source-reading guards (`i18n.test.js`, `pathSegments.test.js`) parse `.ts` and `.tsx` as well as
  `.js` and `.jsx`; a new guard that lists files by extension must do the same, or it passes on nothing.
- Source is TypeScript and passes `npm run typecheck`; only tests and test utilities are still
  `.js`/`.jsx` (`allowJs` on, `checkJs` off).
- A form that submits keeps its pending flag and error in `useAsyncAction`, not in its own
  `useState` pair; validation errors go through its `setError`.
- Never steer a component by `jest.spyOn(React, 'useState')`. A file that imports both `React` and
  `{ useState }` gets Babel's copy of the module, which the spy does not touch, so the mocks are
  consumed by whichever other file imports only `{ useState }`.
- A modal is `components/ui/Modal` (Radix Dialog), not a hand-built overlay: it traps focus, names
  itself and stops Escape from reaching a layer behind it. It closes on `pointerdown` outside, so a
  test that clicks the overlay sends `fireEvent.pointerDown`. (A popup from inside one is a
  `FloatingLayer`; lint refuses `createPortal` anywhere else, because Radix makes `body` inert.)
- A test that something did *not* happen must wait out whatever could have made it happen, and be
  run against a mutant once: React Hook Form's `handleSubmit` is async, events fired inside one
  `act` are batched so the handler sees stale state, and the label picker only appears after a 50 ms
  delay. Each of these made a "nothing happened" assertion pass on code that did the wrong thing.
- A new client route goes into `SpaRoutes.ALL` (`SpaRoutesMatchTheClientTest`).
- A new external `https://` host needs a CSP entry in `frontend/nginx/security-headers.conf`
  (`CspMatchesTheClientTest`). The test reads every file under `frontend/src`, tests included, so a
  fixture URL in a test is a host too: use `data:` or a relative path there.
  `SecurityHeaders` is the API's own policy, which allows nothing.
- Tabs in a form are `ui/FormTabs`. A press outside a menu or popover is `useOutsideClick`; lint
  refuses a document `mousedown`, `pointerdown` or `click` listener anywhere else.
- A server read that a screen shows is a `useQuery`, with the feature name first in its key and every
  input of the request in the key. Lint refuses to import the `queryClient` singleton outside
  `ProtectedLayout`: the provider is there to keep the sign-in screen under its bundle budget, and the
  cache empties through `onSessionCleared`. A test that renders such a screen wraps it in
  `QueryClientProvider` with `createQueryClient()` (`render` from `test-utils/rtl` does, and hands back
  the client); one that needs the board uses `KanbanProvider` from
  `test-utils/KanbanTestProvider`. Board data is only written through `useBoardData`'s setters.
- A server path stays `/api/...` in the client: the fetch wrapper adds `VITE_API_ORIGIN` for the
  Android app. A socket URL is built from `socketOrigin()`, never from `window.location.origin`.

**Edge and infrastructure**

- nginx: `proxy_pass` goes to the `upstream` group with no URI part, proxying locations are `^~`, every
  proxying location forwards `X-Request-Id`, and a location with its own `add_header` includes the
  security-headers snippet (`EdgeUpstreamTest`, `EdgeMissingFileTest`, `EdgeRateLimitTest`,
  `RequestIdMatchesTheEdgeTest`, `SecurityHeadersMatchTheEdgeTest`).
- Terraform and shell files are LF (`.gitattributes`). A CRLF copy of them shows fake plan drift.
- A job that pulls images runs `.github/actions/docker-hub-mirror` after checkout and before its
  first pull, and a Buildx builder takes its `buildkitd-config` output. Never log in to docker.io:
  the mirror then refuses every pull once the account's quota is spent. Only `dhi.io` gets a login
  (`DockerHubMirrorCoverageTest`), and a job that later runs npm logs out of it first.
- Every checkout sets `persist-credentials: false`, and a `${{ }}` never goes inside a `run:`
  script: pass it through `env:` or use the runner's `GITHUB_*` variable. zizmor in
  `workflow-lint.yml` fails the PR otherwise.
- The `main` ruleset requires checks by their exact job name. Renaming a required job, or a matrix
  job without its own `name:`, blocks every PR until the ruleset is changed to match.
- A new scheduled workflow calls `sweep-alarm.yml` and is listed in `SweepAlarmCoverageTest`. A
  sweep that did not do its work must fail, never skip.
- An image Terraform pins is a wrapper under `images/`, in `base-images.yml`'s matrix, hadolint and
  Dependabot (`BaseImagesCoverageTest`). Its pin moves through the PR that workflow opens, not by
  hand; the PR needs the `BASE_IMAGES_PR_TOKEN` secret to run CI and merges itself once the checks pass.
- An alert on a `kanban_*` metric must name a meter the code registers and the agent exports
  (`MetricAlertsMatchTheMetersTest`).
- `tf.sh apply` refuses a stale `app_image_tag`; `--allow-stale-image` is for a deliberate rollback
  or an image CD has not pushed yet.
