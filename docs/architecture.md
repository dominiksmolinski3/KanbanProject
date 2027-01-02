# Architecture

The design reasoning behind this repository: why each piece is the way it is, and what breaks if it
changes. [CONTRIBUTING.md](../CONTRIBUTING.md) holds the working rules and commands; this holds the why. Read the
section for a feature before changing it.

## Development and testing

Run backend commands from `backend/` and frontend commands from `frontend/`. On Windows use
`mvnw.cmd`. On Linux, macOS and CI use `./mvnw`. Git stores `backend/mvnw` as executable and
uses LF line endings in fresh checkouts. The Docker build normalizes line endings and sets the
executable bit for existing Windows checkouts and other build contexts.

### Backend (Java 25 / Spring Boot 4.2 / Maven wrapper)

The `pom.xml` pins `<java.version>25</java.version>`, and CI
(`kanban-ci.yml`), `codeql.yml` and `backend/Dockerfile` all build and run on **JDK 25**
(`eclipse-temurin:25`) — one toolchain across all three. CodeQL was the one that had drifted, on 23,
which is a third JDK nobody chose. The frontend build
image uses Node 26, matching the version that GitHub Actions reads from the root `.node-version`.

The JaCoCo `check` goal is bound to `verify`, so `package` and `test` skip it — **CI runs `verify`**,
which is the phase the check was bound to all along. It is a real ratchet ([pom.xml](../backend/pom.xml)):
every package carries its own LINE floor set just under where it measures, plus a bundle rule and a
`0.15` catch-all that only an unnamed package can land on, so a brand-new package starts at 0% and
fails the build. The way past a floor is a test, never a lower number — when raising one, measure
first (`./mvnw clean test jacoco:report`, then read `target/site/jacoco/index.html`) and set the
floor a shade under, leaving small packages more slack than large ones because at 20 lines a 0.95
floor is one line away from a tripwire. A package gets its own rule as soon as it has code, or it
sits on the catch-all where losing most of its tests still passes. Jest's `coverageThreshold` in
[jest.config.js](../frontend/jest.config.js) is the same ratchet for each `src` directory, and
moves the same way.

Test sources sit beside the code they cover, one package per feature, and every package has its
own suite. Most suites are unit tests over mocked collaborators, backed by
the database-free build guards listed under **Architecture**.

**A few tests run against a real Postgres, because a mock cannot answer for the database**
(`src/test/java/.../database`). `DatabaseTestConfiguration` builds a small Spring context by hand:

- a Hikari pool;
- Flyway migrating every migration into a schema of the run's own (`it_<random>`), dropped when
  the context closes;
- Hibernate at `ddl-auto=validate`;
- every repository, plus only the services a test imports.

Boot's test slices are not used, because in Boot 4 they live in modules this build does not
carry. Each test exists because the database answered something a mocked repository could not
see:

- **`MigrationsBuildTheMappedSchemaTest`:** the migrated schema is the one the entities map.
  `FlywayMigrationsMatchEntitiesTest` only compares names it parses out of the SQL.
- **`RefreshTokenRotationDatabaseTest`:** a refused reuse commits its withdrawal, which a mocked
  test passed while the refusal rolled the withdrawal back. Two simultaneous rotations of one token
  queue on the row lock instead of forking the chain.
- **`AccountDeletionDatabaseTest`:** an account that owns, shares and invites can be deleted under
  the real foreign keys. It answered 409 while every mocked test was green.

The connection comes from `TEST_DATABASE_URL`, `TEST_DATABASE_USERNAME` and
`TEST_DATABASE_PASSWORD`, then from `SPRING_DATASOURCE_*`, then from `backend/.env`, which CI's
backend job already writes for the Postgres container it starts. Without one, the tests fail and
say how to start one, the way the Redis tests do. The schema of its own is what makes it safe to
point them at a developer's working database.

### Frontend (React 19 / Vite 8 / Jest / Cypress)

Cypress `baseUrl` is `http://localhost:5173`, so the Vite dev server **and** the backend must both be running before E2E tests.

**The headless scripts name `--browser chromium`**, because Cypress 16 marks its bundled Electron
default deprecated and CI should not be running on the browser that goes away next. They name it
rather than leaving it to a default so CI and a person running `npm run cypress:run` get the same
engine, and a runner that has lost Chromium fails with "browser not found" rather than dropping back
to Electron without a word. A machine with Chrome and no Chromium overrides it with a second flag,
which Cypress reads last-wins: `npm run cypress:run -- --browser chrome`.

The README documents these same commands; keep the two in sync when a script is renamed.

**A spec builds the board it needs over the API, not through the UI.** `cy.openBoard({ columns, rows, tasks })`
empties the test user's board, creates exactly that layout, then opens `/board`; `cy.resetBoard()` in
`afterEach` leaves it empty for whichever spec the shard planner deals next. Clicking only belongs in
a test when the click is what it tests. The UI cannot delete the last row, so a test that deletes
one needs two.

### Full stack via Docker

The stack is the deployment's shape: a `web` service (nginx, the bundle, the proxy) in front of an
`app` service (the jar). A browser uses `:8080`; `127.0.0.1:8081` is the API container itself, for
poking the routes the edge deliberately does not proxy — `/actuator` on `:8080` answers 404 by
design. This is the only place an nginx misconfiguration gets caught before it reaches Azure, which
is what makes the CI `e2e` job worth materially more than it was.

**`--profile replicas` adds a second API replica** (`app2`, on `127.0.0.1:8082`) built from the
same image and handed the same environment through a YAML anchor — the two cannot drift, which is
the point of a second one. It is behind a profile so `docker compose up -d` is unchanged, and it
exists because one claim in this application is unfalsifiable at a single replica: that a board
event published by the replica handling an API call reaches a subscriber whose WebSocket is held by
a *different* one. At N=1 publisher and subscriber are the same JVM and the frame never leaves it,
so the `enableSimpleBroker` the STOMP relay replaced would pass `live-sync.cy.js` exactly as the
relay does. `cypress/replicas/cross-replica-sync.cy.js` is the spec that needs the profile; see
**Live board sync**. It is also the only local stack that has ever run the outbox claim, the
deadline sweep claim and the Redis escalation with a genuine competitor on the other side.

Requires a root `.env` (template: `.env.example`) supplying `SPRING_DATASOURCE_DB`, `SPRING_DATASOURCE_USERNAME`, `SPRING_DATASOURCE_PASSWORD`, `JWT_SECRET_KEY`, `ACS_EMAIL_CONNECTION_STRING`, `ACS_EMAIL_SENDER_ADDRESS`, `CAPTCHA_SECRET`, `CAPTCHA_ENABLED`, `VITE_RECAPTCHA_SITE_KEY`. The messaging values (`MESSAGING_ENABLED`, `MESSAGING_PIN_KEY`, `VAPID_*`, `FCM_CREDENTIALS`) may stay empty: without a PIN key the PIN is unavailable, and without the push keys nothing is queued for notifications (see **Encrypted messaging**). `AZURE_STORAGE_CONNECTION_STRING` is optional and meant to stay empty: blank points the app at the stack's own **azurite** service, so attachments work locally with no Azure subscription. A deployed account never uses it — Terraform passes `AZURE_STORAGE_BLOB_ENDPOINT` and `AZURE_STORAGE_IDENTITY_CLIENT_ID` from its own outputs, and with `shared_access_key_enabled = false` there is no key a connection string could even be built from.

### Load testing

k6 scenarios live in [loadtest/](../loadtest/); the README has the commands. Six things are not visible from the files:

- **Accounts come from `loadtest/seed.mjs`, not from k6.** Signup needs a verification code, and only
  Postgres has it, so the seed signs up straight against `127.0.0.1:8081` (one `198.18.x.y`
  `X-Forwarded-For` per account, or the per-address signup limit stops it at five) and writes
  `loadtest/.run/accounts.json`. k6 reads the tokens from there, and they last fifteen minutes.
- **Every request sends its account's address too.** The edge limits by the last
  `X-Forwarded-For` entry, so a k6 container with no header would be one address at 50/s and the
  run would measure the edge limiter.
- **The executors are `ramping-arrival-rate`.** A fixed VU count sends fewer requests as the app
  slows, which hides the slowdown (coordinated omission); a fixed arrival rate shows it as
  `dropped_iterations` instead.
- **`systemTags` leaves `url` out and every request carries a `name`.** Remote-written to
  Prometheus, a `url` label is one series per task id.
- **`loadtest/docker-compose.loadtest.yml` is for local runs only.** It turns mail and captcha off
  and gives both replicas an `api` alias so nginx spreads load across them. CI must not use it:
  `cross-replica-sync.cy.js` relies on nginx reaching `app` alone, and CI's `.env` already has mail
  and captcha off.
- **`messaging` posts opaque bytes.** The server never reads a message, so the seed gives each account
  a classic Ed25519 identity and one device, opens the board channel and a direct conversation per
  pair with one commit each, and k6 posts at the epoch the seed recorded. Nothing commits during a
  run, so a 409 there means the epoch moved under it.

A run fails on any 5xx (`server_errors`), on more than 1% responses outside 2xx and the 404/409 a
concurrent edit legitimately gets, or on p95 above the profile's limit. `contention` fires its writes
concurrently with `http.batch`: three reorders of the same columns or rows, or a column delete
against a move into it, because one request at a time almost never overlaps another.


## Two containers, one origin

There are two images and one public address. [frontend/Dockerfile](../frontend/Dockerfile) builds the
Vite bundle and copies it into the official `nginx` image, run as uid 101; [backend/Dockerfile](../backend/Dockerfile) builds
the Spring Boot jar. nginx serves the bundle from disk and reverse-proxies `/api`, `/ws` and
`/v3/api-docs` to the API container, so the **browser still sees exactly one origin** — which is the
whole point of proxying rather than publishing an `api.` host alongside. `api.ts` calling relative
paths like `/api/columns` just works, `apiInterceptor.ts` keeps matching on substrings, the one
socket opens on the page's own origin (`socketOrigin()`), and `connect-src 'self'` keeps covering
the WebSocket. **No JavaScript changed when the deployment split, and none should have to.**

The edge config is [frontend/nginx/default.conf.template](../frontend/nginx/default.conf.template),
rendered by the stock nginx entrypoint's `envsubst` at container start so the upstream is a
deployment fact (`API_UPSTREAM`) rather than something baked into the image. These things in it are
load-bearing, and each corresponds to something in this application that would otherwise break:

- **`proxy_pass` goes to an `upstream` group named after the API's own host.** nginx keeps
  connections open for a group only: a variable target opens a new one, with a new TLS handshake, for
  every request. The name matters because `$proxy_host` is the group's name, and `Host`, SNI and the
  certificate check below are all made of it. A group cannot take a URL, so
  [16-api-upstream.envsh](../frontend/nginx/16-api-upstream.envsh) splits `API_UPSTREAM` into its parts.
- **`keepalive_timeout 15s` in that group.** The API closes an idle connection after 60 s, which is
  also nginx's default for keeping one. A POST sent as the API hangs up is a 502 that nginx does not
  retry, so the edge has to let go first.
- **`resolve` on the group's `server`**, with the resolver read from the container's own
  `/etc/resolv.conf` (`NGINX_ENTRYPOINT_LOCAL_RESOLVERS=1`). Without it the address is looked up once,
  at start, and kept forever. The plan for this work wrote `168.63.129.16` down as the
  resolver; that is Azure's platform DNS and is right in a VM, and a Container App actually says
  `nameserver 127.0.0.11` — measured by `az containerapp exec` into `kanban-app-dev`. Docker's
  embedded DNS is the same address, so both environments happen to agree, which is exactly the
  coincidence that would have hidden a wrong constant until the first deploy.
- **No URI part on `proxy_pass`.** Without one, nginx passes the request path through
  unchanged; adding even a bare trailing slash makes it rewrite, and every `/api` route 404s.
- **`proxy_ssl_server_name on` and `proxy_ssl_verify on`, because both default to off.** In the
  deployment the upstream is `https://kanban-api-<env>.internal.<env-domain>`, and Container Apps
  routes an internal ingress **by SNI** - so without the first, nginx opens TLS to the ingress IP
  naming nobody, envoy cannot tell which app the connection is for, and it resets the handshake.
  That is a 502 on every API call with a perfectly healthy API container behind it, and it is what
  the first apply of the split produced. The second is the half that would have stayed invisible:
  without it the hop is encrypted and unauthenticated, which is the trade this deployment already
  refused when it chose `sslmode=verify-full` over `require` for Postgres. **Nothing local can
  catch either**, which is the point worth keeping: `docker-compose` sets
  `API_UPSTREAM=http://app:8080`, the scheme is the only difference between the stack every guard
  runs against and the stack that serves users, and over `http` all four directives are inert.
  `EdgeUpstreamTest` is the guard, and it is a text assertion over the template rather than a
  behavioural one because a behavioural test needs a real certificate and this suite has no network.
- **`Host` is `$proxy_host`, not `$host`, and the browser's host moves to `X-Forwarded-Host`.** The
  same shape as the SNI bug, one layer up, and it is what the split broke on second: with SNI sent,
  the handshake succeeded and every proxied call answered **404** — the *ingress's* own "Azure
  Container App - Unavailable" page, not Spring's. A Container Apps ingress routes by `Host`, and
  nginx was forwarding the browser's (`kanban-web-<env>…`) to the API app's ingress, which has no
  such app. Verified against the real origin: a valid SNI with a deliberately wrong `Host` returns
  that page byte for byte. Locally the upstream is a bare container that answers whatever arrives on
  its port, so neither rejection can happen — **the deployment's upstream is a router and the local
  one is not**, which is the general form of both bugs and the reason `EdgeUpstreamTest` exists.
- **`client_max_body_size 12m`.** nginx defaults to 1 MB and an attachment is capped at 10 MB, so
  without it every upload over 1 MB is a 413 generated at the edge — `TaskAttachmentService` never
  runs and nothing reaches the application log.
- **`proxy_buffering off` and `proxy_request_buffering off`.** The attachment design's central claim
  is that nothing on either path holds a file; buffering re-introduces exactly that at the edge, and
  silently defeats the `Range`/`206` resume the client was taught to send.
- **`$proxy_add_x_forwarded_for`, never `$remote_addr`.** The former appends to the header the
  ingress already set. The latter replaces it, collapsing two hops into one and breaking
  `ClientIpResolver` from the other direction.
- **`location /actuator { return 404; }`.** Not tidiness: `location /` ends in
  `try_files $uri /index.html`, so an unproxied path does not 404 — it answers the app shell with a
  **200**, which to anything checking a status code is indistinguishable from actuator published to
  the internet. Measured on the compose stack before that block existed, and the deployed-contract
  sweep now asserts the refusal. Container Apps probes the API container directly, so nothing needs
  it proxied.
- **A path that ends in an extension is a file, and a missing one is a `404`.** The same
  `try_files` fallback answered `/robots.txt`, `/sitemap.xml` and a missing locale bundle with the
  shell and a `200`, which the ZAP baseline reported as content and i18next reads as JSON that will
  not parse. `location ~ \.[A-Za-z0-9]+$` answers `try_files $uri =404` instead. **Every proxying
  location is `^~` because of it**: a regex location beats a plain prefix, so without that SockJS's
  `/ws/iframe.html` and any `/api` path ending in a dotted segment (a label named `v1.2`) would be
  404'd at the edge. `EdgeMissingFileTest` pins both, and fails when a client route in `SpaRoutes`
  would match the pattern.

Splitting the tier is also what makes the bundle cacheable at last: Spring Security sends `no-store`
on everything it serves, so the hashed assets had never once been cached. `/assets/` is `immutable`
now and `/index.html` is `no-cache`.

The edge is also the only place that compresses. It gzips the bundle and the JSON it proxies, so the
API needs no `server.compression`; `gzip_proxied any` keeps that true for a request that reached nginx
through the platform's ingress. `EdgeCompressionTest` pins the directives.

**The edge image runs `apk upgrade` on its own base, and that is not defensiveness.** The pinned
base, then `nginx-unprivileged:1.29-alpine`, was the newest tag Docker Hub published, and its package set
is far enough behind Alpine's security branch that Trivy found **35 fixable HIGH findings** in it —
twenty of them `curl`/`libcurl`, in an image whose only HTTP client is a busybox `wget`. That failed
the CD scan gate on the first run after the split and correctly blocked `:latest` on *both* images,
since `promote` moves both or neither. After the upgrade the same scan reports zero. It does mean a
build is no longer a pure function of the pinned digest — what varies is a set of distro package
versions that only ever moves forward, which is the right way round: a base nobody upgrades is
reproducibly vulnerable, and the daily CD sweep rebuilding the tip is what re-runs this. Switching
to `dhi.io/nginx` for consistency with the node stage was the alternative and is declined: it
carries no `/docker-entrypoint.d`, no `envsubst` and no `wget`, so it would mean hand-writing the
templating, the resolver discovery and the healthcheck.

**The base is the official `nginx` image, not `nginx-unprivileged`, because the latter ships nginx
releases late.** `nginx-unprivileged` is the official Dockerfile with a few `sed` edits, and it
followed each mainline release by 0 to 9 days. On 21 Nov 2026 it still had no 1.31.9, three days
after nginx.org fixed ten advisories in it, while the official image had shipped it. Switching
costs little, because the modules and the `/docker-entrypoint.d` scripts are the same.
`frontend/nginx/nginx.conf` replaces the stock one with `user` removed and the pid and temp paths
under `/tmp`, so uid 101 can start the master. The Dockerfile deletes the stock `conf.d/default.conf`,
which would otherwise listen on port 80, and hands `conf.d` (where the entrypoint renders the
template) and `/var/cache/nginx` to uid 101. Unlike `nginx-unprivileged`, it leaves the rest of
`/etc/nginx` owned by root, so a worker cannot rewrite its own configuration.

**One identifier per request joins the two log streams, which had nothing in common before.** A
502 recorded at the edge could not be matched to the API line for the same request — and that is
not a hypothetical class of bug here, it is the class the split has already produced twice (the SNI
reset and the wrong `Host`), both diagnosed by hand-building `curl` against the real origin because
the logs could not answer it. nginx mints the id from its own `$request_id`, forwards it on
`X-Request-Id` from every location that proxies, and logs it as `rid=` beside `upstream_status` —
the field that separates "the API answered 500" from "the API never answered".
`RequestIdFilter` reads it into the MDC and echoes it on the response, which the **edge
deliberately does not do**: `add_header` does not inherit into a location that sets one of its own,
so an edge-side echo would mean including the security-headers snippet in every proxying location
and overriding what Spring already sends there.

Four details carry it. An inbound id is **bounded on both sides of the hop** — same length, same
alphabet — because whatever arrives ends up in every log line for that request, and the API
container is reachable without going through nginx (`127.0.0.1:8081` locally, the platform's probes
in the deployment); honouring one at all is deliberate, since it is what lets a load test correlate
its own request with both halves. The filter runs at `HIGHEST_PRECEDENCE`, ahead of the security
chain's `-100`, because a request refused with a 401 is exactly the one somebody asks about. The
MDC entry is removed in a `finally`, since servlet threads are pooled and a leak stamps the next
request with the previous one's id — which reads as true. And the `map` and `log_format` sit at
**http** level rather than inside `server`, which the template can do because the stock entrypoint
renders it into `conf.d`; nginx refuses to start on either directive in a server block.

**Structured logging needed no `logback-spring.xml` and no encoder dependency.** Spring Boot writes
ECS JSON from `logging.structured.format.console` alone and turns every MDC entry into a field, so
`requestId` is queryable next to the edge's `rid=`. It defaults to **off**, because a unit test's
output and `spring-boot:run` are read by a person; `docker-compose` and the container app both set
it to `ecs`, so the two places a machine collects logs are configured alike and the local stack
still exercises the format. `RequestIdMatchesTheEdgeTest` holds all of it together, including that
*every* proxying location forwards the header — a fourth added later without it would be a route
whose application lines carry an id the edge never logged.

Two guards carry the parts no compiler can see. `SecurityHeadersMatchTheEdgeTest` reads
[frontend/nginx/security-headers.conf](../frontend/nginx/security-headers.conf), the only copy of the
page's policy, and checks the fixed headers it shares with Spring. It also pins two nginx traps: that every header is set `always` (otherwise a
404 or a 502 from the edge arrives unprotected), and that **every location adding a header of its own
includes the snippet**, because `add_header` does not inherit into a block that sets one — which
would serve the shell with no policy at all and nothing in the response to say so. The second guard
is `SpaRoutesMatchTheClientTest`, for the reason below.

Because Spring no longer serves files, `PublicPaths.STATIC_ASSETS` is gone with its fifteen
`permitAll` patterns, `WebConfig` registers no view controllers, and
`spring.web.resources.add-mappings=false` switches the resource handler off outright. That is a real
narrowing rather than tidying: `/*.json` sat uncomfortably next to a free-text label segment, and
this class carried a comment saying so. `PublicChainPathsTest` (formerly `PublicBundlePathsTest`)
asserts the absence from both sides, and `JwtAuthenticationFilterSkipTest` asserts that a path that
used to be the bundle now reads a token like any other — so putting any of it back is a deliberate
act rather than a merge artifact.

In local development the two run separately (`:5173` and `:8080`) and [vite.config.js](../frontend/vite.config.js) proxies `/api` (the whole REST surface) and `/ws` (the socket) to the backend. Because the backend applies the `/api` prefix centrally, a new endpoint needs no proxy change.

**Every REST route is served under `/api`.** [WebConfig](../backend/src/main/java/pl/myproject/kanbanproject2/config/websocket/WebConfig.java) applies the prefix in one place via `configurePathMatch`, so controllers declare their own mapping (`@RequestMapping("/tasks")`) and are served at `/api/tasks`. The predicate is `forAnnotation(RestController.class)` **and** `forBasePackage("pl.myproject.kanbanproject2")`, composed with `Predicate.and` — `HandlerTypePredicate`'s own builder treats its selectors as *alternatives*, so `.annotation(X).basePackage(Y)` means "X **or** Y" and would prefix every STOMP controller too. The package half is what keeps a library's controller where its own documentation says it is: springdoc's `OpenApiWebMvcResource` is a `@RestController`, and without it the published contract moves to `/api/v3/api-docs`. **Never write `/api` into a controller mapping** — it would be served at `/api/api/...`; `ApiPathPrefixTest` fails the build if you do. A plain `@Controller` carrying `@MessageMapping` is left alone by the predicate, so its STOMP destinations keep their own prefix.

The prefix exists to keep the API off the paths React Router owns. `App.tsx` serves `/board`, `/users`, `/sessions`, `/activity`, `/flow`, `/account`, `/messages` and `/link`; before the prefix, `/users` resolved to `UserController` and the page was unreachable on a refresh.

[SpaRoutes](../backend/src/main/java/pl/myproject/kanbanproject2/config/SpaRoutes.java) used to be load-bearing twice — `WebConfig` forwarded each route to `/index.html` and `SecurityConfiguration` permitted each one — and neither is true any more. nginx's `try_files` answers every client route with no list at all, which is why **the routes are deliberately not enumerated in the edge config**: a list in two places is the drift every guard here exists to catch. What survives is the claim, read by `deployed-contract.yml` (does the origin still answer each route with the shell?) and by `SpaRoutesMatchTheClientTest`, which parses `App.tsx`. That test is new with the split and is the reason to keep the class: while Spring served the shell, a route missing from the list was a deep link that 403'd and somebody noticed on the first try. Now it would be a contract sweep that silently checks one route fewer.

## The published contract

`springdoc-openapi` serves an OpenAPI 3 document for the whole of `/api` at **`/v3/api-docs`**, and
that is the only thing it serves: the dependency is `springdoc-openapi-starter-webmvc-api`, not
`-ui`, so no Swagger console is on the classpath to be exposed on a deployed origin — which is also
the first thing `dast.yml`'s ZAP scan would flag. Point Redoc or a local Swagger UI at the JSON.

Two decisions are load-bearing and neither is visible from the route:

- **The document is public**, in `PublicPaths.DOCS_ENDPOINTS`. A contract that needs a token is not
  published — a generator or somebody wiring up a client reads it before they have an account — and
  route names were never a control here, since every route checks its own caller and a board the
  caller cannot see answers 404 whether or not the path was guessable.
- **Which operations need a token is read from `PublicPaths`, not written down.** No controller
  carries a `@SecurityRequirement`; [OpenApiConfiguration](../backend/src/main/java/pl/myproject/kanbanproject2/config/OpenApiConfiguration.java)
  contributes an `OpenApiCustomizer` that marks every operation whose path is not public, off the
  same list `SecurityConfiguration` builds the chain from. The spec says what the chain does because
  both read one list — which matters most at `/api/auth/**`, whose eight routes are all public,
  while `/api/devices`, which once sat among them, is not. Shapes need no such help: they come from the DTO records, so a
  record change is a contract change.

**`ClientRoutesExistTest` is the guard the contract was wanted for.** It resolves every `fetch` URL
in `frontend/src/services/` — through the endpoint constants, the one-line path helpers and the
`onActiveBoard` wrapper — and fails the build when one names a path no `@RestController` maps.
Neither suite can see this on its own: Jest stubs `fetch`, so a frontend test asserts a request was
made to a string and never that anything serves it, and the backend suite asserts routes no client
necessarily calls. It is a **subset** assertion, not an equality — a served route nothing calls is
not a defect. `FileController` used to be the standing example (owned and unused for revisions);
it was removed with its entity and the `files` table rather than left as an illustration. The handful of calls whose
path the caller supplies (`reorder(endpoint, ...)`, which is one function for three routes) are
named in `CALLER_SUPPLIED_PATHS` with the routes they stand for, so a genuinely new way of building
a URL fails rather than joining an unasserted set.

## Backend layering

Packages are organised **by feature, not by layer**: `board/` (with `board/event/` and `board/invitation/`), `task/` (with `task/activity/`, `task/attachment/`, `task/comment/`, `task/flow/`, `task/history/` and `task/subtask/`), `user/` (with `user/auth/` and `user/avatar/`), `layout/column/`, `layout/row/` and `messaging/`, with cross-cutting code in `config/`, `exception/`, `mail/` and `storage/`. A feature package holds its own entity, controller, service, repository, mapper and DTOs together. There is no `controller/` package any more: `AuthenticationController` lives in `user/auth/`, and `FileController` is gone — see **Attachments**. `file/` is gone too: avatars moved to `BlobStore` the same way attachments already used it, which retired the controller, the `File` entity and the `files` table together, since nothing else read from it.

Within a feature the flow is controller → service → repository, with `mapper` classes converting entities to DTOs. Conventions worth matching:

- Mappers are `@Component` classes implementing `Function<Entity, EntityDTO>`; services call `mapper::apply`. Entities never leave the service layer, and controllers accept validated request DTOs rather than raw entities as request bodies (e.g. `TaskController.createTask`/`patchTask` take `CreateTaskRequest`/`PatchTaskRequest`, not a `Task`).
- DTOs are Java `record`s living beside the feature they describe (`task/TaskDto.java`, `layout/column/ColumnDto.java`) — there is no shared `dto/` package.
- Services throw `EntityNotFoundException`, catch it, and rethrow as `ResponseStatusException`; [GlobalExceptionHandler](../backend/src/main/java/pl/myproject/kanbanproject2/exception/GlobalExceptionHandler.java) maps validation failures to 400 bodies.
- Error messages in services are written in Polish; UI strings are translated separately through i18n.

## Tenancy: boards with members

`Board` is the unit of access. Every `BoardColumn`, `Row` and `Task` carries a non-null `board_id`, and
being on a board's member list is the only thing that grants access to anything on it. The
**owner** may rename, delete and change the membership. A **member** may do anything to the board's
contents. A **viewer** (`board_members.role`, `V21`) may see all of it and change none of
it.

**Read-only is enforced per mutation, and `WriteAccessCoverageTest` lists the mutations.** Every
write asks `BoardService.requireWritable`. A viewer can already see the board, so the refusal is
`403 VIEWER_READ_ONLY`, the one case the 404-not-403 rule reserves 403 for. The visibility check
the lookups already make is not a write check. That is how the first cut left `SubTaskService` and
`TaskAttachmentService` open: a viewer could tick subtasks and delete files, every existing test
passed, and the guard never noticed because it only reads the files it names. **A new service
that writes board contents belongs in its map.** The client reads `readOnly` from `KanbanContext`
on the board and in the task panel and hides what the server would refuse. That is a courtesy;
the server's check is the rule.

**Membership is offered and accepted, not assigned (`V14`).** `board_invitations` holds one row per
offer, and `POST /api/boards/{id}/invitations` is the only thing that creates one;
`POST /api/invitations/{id}/accept` is the only thing that puts anybody on a member list. That
replaced `POST /api/boards/{id}/members`, which added an account the moment an owner typed its
address **and answered with the board** — so an owner could diff the member list before and after
and learn whether an address had an account here, which is exactly the oracle every unauthenticated
route is written to avoid. Four things about the row are load-bearing:

- **It names an address, not a user id.** That is what lets an invitation be created for somebody
  who has not signed up: the row waits, and `GET /api/invitations` finds it the first time they log
  in. The alternative — creating an unverified account on their behalf — would let any account
  occupy an arbitrary address and lock its real owner out of signup. Addresses are stored lower-cased, so the partial unique index in `V14` is a plain
  one.
- **The response is the invitation and never the board**, and it is byte-identical whether or not
  the address has an account. The one place the two cases differ is the mailbox: `registered`
  picks between "sign in and accept" and "create an account with this address", and the language is
  the recipient's when there is an account to read one from and the *inviter's* when there is not.
- **Re-inviting an address that already has a pending invitation sends no second mail.** It answers
  the row that exists. A route that mails on every click is a way to have this application post
  somebody else's mailbox on request. That is not a complete bound on its own, because a new board
  per invitation is still one mail each.
- **An account may send twenty invitations a day, and an invitation lasts fourteen days.** The
  inviter chooses the board name, and the board name is in the mail, so an invitation is text a
  stranger wrote, sent from this domain to any address. `app.invitations.daily-limit` (default 20)
  counts the account's invitations created in the last 24 hours, across all its boards, and the
  next one answers `429 TOO_MANY_REQUESTS` before anything is mailed. Repeating a live invitation
  sends nothing, so it costs nothing. `app.invitations.expiry-days` (default 14) hides an older
  pending invitation from its owner and its invitee and makes it impossible to accept. Inviting the
  address again retires it as `EXPIRED`, flushed before the new row is inserted, because the
  partial unique index allows one `PENDING` row per board and address.
- **`BoardService.deleteBoard` clears the invitations by hand**, for the same reason it clears the
  history rows: nothing cascades to them, and an invitation whose board is gone renders as a board
  with no name on the invitee's own screen.

**One card and a whole column are deleted by the same code.** `deleteTask` and
`ColumnService.deleteColumn` both end in `TaskService.deleteTasks`, which clears what hangs off the
cards in one pass, so a card more costs its own feed entry and nothing else.
`ColumnDeletionDatabaseTest` holds it to that.

**The client does not delete a column with its cards unless it is the last one.** It calls
`DELETE /api/columns/{id}/into/{targetId}`, which moves the cards and deletes the column in one
transaction. It is a route of its own rather than a parameter on the plain delete, because a server
that predates it would ignore the parameter and delete the cards. For the same reason
`deleteColumnInto` treats a `404` as a failure, where `deleteColumn` takes it as already done. Both
columns are locked in id order, so two columns deleted into each other do not deadlock.
`DELETE /api/rows/{id}/into/{targetId}` does the same for a swimlane. A swimlane move leaves no
history and no feed entry, so there it is one `UPDATE`, and it raises the version of each card.

**A card is in a swimlane whenever its board has one.** The first swimlane created takes every card,
a card saved without one goes to the first by position, and a plain delete hands the cards to the
first one left. The client would show such a card in the first swimlane anyway, but a reorder there
would be refused, because the server compares what is stored.

**What hangs off a task is not on that by-hand list; its owner removes it (`BoardTasksDeleting`).**
`deleteBoard` publishes the event inside its own transaction just before the tasks go, and each
feature that keeps rows against a task listens with a plain synchronous `@EventListener` beside the
`deleteAllFor` that `TaskService.deleteTasks` already calls. It is an event because the call
would be a cycle: every feature service depends on `BoardService` for its access checks. The
by-hand list is how `task_attachments` got missed. Any board with a single file on a single card
answered its owner `500` on `fk_task_attachments_task`, reproduced on the compose stack before the
fix. **A new table with a `task_id` needs a listener, and it must not be a
`@TransactionalEventListener`**: after-commit is after the foreign key has already refused. Each
listener's own test asserts the annotation.

**Closing an account settles every board it touched first (`BoardService.forgetAccount`).** Every
account owns at least the board `defaultFor` provisions, and `boards.owner_id`,
`board_members.user_id`, `board_invitations.invited_by_id` and `task_activity.actor_id` all
reference `users` with no `ON DELETE`. So `DELETE /api/users/{id}` answered `409 DATA_CONFLICT`
for every account that had ever opened a board, and the people page only said it failed. Now:

- **A board nobody else uses is deleted** through `deleteBoard`, which takes its tasks, files,
  comments and invitations along.
- **A shared board passes to another member.** A member who can write comes before a viewer, and
  the oldest account comes first after that. `board_members` keeps no join date, so "longest
  there" cannot be read. A viewer who inherits a board becomes its owner and can write to it.
- **The account leaves every other board** and stops being named as an inviter or as the actor of
  past activity. Activity keeps the name it recorded, and comments and attachments were already
  `ON DELETE SET NULL`.

Tasks are unassigned before any of this, because a task `deleteBoard` removes cannot be saved
afterwards. The client signs out once the delete succeeds, and the confirmation says what
happens to the boards.

Anything that is not a pending invitation the caller may act on — a wrong id, another board's row
under an owner's path, somebody else's row under `/invitations`, one already answered — is one
`404 INVITATION_NOT_FOUND`. `400 ALREADY_BOARD_MEMBER` is the exception and discloses nothing:
only the owner can reach it, and they are looking at the member list on the same screen.

Three conventions follow from it, and all three are load-bearing:

- **Every controller method takes `@AuthenticationPrincipal User currentUser` and passes it to the
  service.** `BoardScopedRoutesTest` scans every `@RestController` and fails the build for any
  handler that takes no caller and is not on a path in `PublicPaths` — so a new route is either
  public on purpose or it checks who is asking.
- **Services never look an object up without the caller.** `TaskService.findTask(caller, id)`,
  `ColumnService.findColumn(caller, id)` and their siblings are the only lookups; each throws the
  feature's own `*_NOT_FOUND` when the object is on a board the caller cannot see.
- **Cross-tenant access answers 404, never 403.** A 403 would confirm the id is in use, which is
  enough to map somebody else's board by walking ids. 403 (`NOT_BOARD_OWNER`) is reserved for a
  caller who can already see the board and simply does not own it.

`BoardService` is the only place the checks live, and it depends on repositories only — the feature
services depend on it, never the other way round, so a check cannot be short-circuited by a service
that has already run one. `Board.isVisibleTo` compares **ids, not instances**: the caller comes from
the JWT filter and the members from the persistence context, and `User` inherits identity equality.
The same trap produced a real bug on this branch (`/api/users` listed the caller twice), which is why
`peersOf` and `everyone()` key on id.

Listings and creates take an optional `?boardId=`; leaving it out means "the caller's own board",
which is what lets the pre-boards client keep working. Routes that already name an object take the
board from the object. `BoardService.defaultFor` provisions a board (with the default columns from
`V3`) for any account that has none — including the first account to open one on a fresh install,
which **adopts** the ownerless board `V5` created for the seeded columns.

`GET /api/users` lists only accounts the caller shares a board with, not the whole `users` table.

## The board model

`Task` sits at the intersection of a `BoardColumn` (workflow stage, horizontal) and an optional `Row` (swimlane, vertical). Both `BoardColumn` and `Row` carry `position` and `wipLimit`; `Task` carries `position` within its cell. Tasks also support self-referencing parent/child links, a `SubTask` list, a `Set<String> labels` element collection, many-to-many `users`, a `deadline`/`expired` pair, and **attachments** — files that live in Azure Blob Storage with a `task_attachments` row naming them (see **Attachments**).

The column entity is `BoardColumn`, not `Column`, so that `jakarta.persistence.Column` imports like any other annotation; a class named `Column` shadowed it and forced every entity field to spell out `@jakarta.persistence.Column(...)`. JPQL names the entity, so queries say `FROM BoardColumn`; the table is still `columns`.

The board is carried on `Task` itself rather than read through its column, because the column is
nullable — a task can be taken off the board — and a task with no column would otherwise be a task
with no owner. `TaskService` refuses any move that would put a task in a column or swimlane on a
different board (`BOARD_MISMATCH`).

**WIP limits are enforced asymmetrically.** Column and row limits are advisory: the backend stores them, and [Board.tsx](../frontend/src/components/Board.tsx) only highlights over-limit cells. Per-user limits are the only ones with a server-side check, via `UserService.checkWipStatus`. Don't assume a column limit will be rejected by the API. A per-user limit counts the user's *open* assignments: a completed task is not work in progress, and counting it meant that someone whose last task was done could never be assigned another.

`TaskService.reorderTasks` requires every id to name a task in the **same cell** — the same column
*and* the same swimlane, comparing ids so that "no column" is a cell of its own rather than a
wildcard — because a position is an ordinal within one container. Column and row reorders require
one board. Either mistake, and a repeated id, is `400 INVALID_REORDER`.

**Search is the one route that is paginated, and the board listing deliberately is not.**
`GET /api/tasks/search` takes the same optional `?boardId=` every listing does, plus free text
(`q`, over title and description), repeatable `label` and `assignee` facets, `completed`, and a
`deadlineFrom`/`deadlineTo` window. Facets are **AND across kinds, OR within one** — two labels and
one assignee finds tasks carrying *either* label *and* having that person on them, which is how a
row of filter chips reads. Paging is `page`/`size`, default 25, **maximum 100, and asking for more
is a `400 INVALID_SEARCH` rather than a silent 100** — a caller handed fewer rows than it asked for
cannot tell that from a short last page, and will page past rows it never saw. That ceiling
sits where the unbounded thing actually is: a board
renders every card it has and is bounded by what a team will put on one, while a search returns
whatever the query selects and an empty query selects the whole board.

Three details in the query are load-bearing and none of them is visible from the route. It is
**two queries and a count**: `findMatchingIds` pages the ids in SQL, `findByIdIn` then fetches that
page with the association graph, and the service **puts the rows back into the id order** — a
second lookup makes no promise about ordering, and getting it wrong shuffles results between pages.
An **unused collection facet is switched off by a boolean parameter** and its list bound to a
placeholder, because a bare `IN` against an empty list is not a clause that is skipped, it is a
clause that matches nothing. And the free-text pattern is built with `ESCAPE '!'` and the wildcards
a person typed are escaped rather than honoured — without that, searching for `100%` matches every
task on the board, which reads as a search that has quietly stopped working. Ordering is by id
because it is total: any order with ties makes paging skip and repeat rows, silently, and only on
boards big enough to page.

On the client, `TaskSearch.tsx` sits in the board toolbar and **asks the server rather than
filtering the board already in memory** — one predicate, on the side that owns the data, instead of
a second copy in JavaScript that can drift from it. Requests are debounced to one per pause in
typing and guarded by a sequence number, because a slow answer to `de` landing after a fast answer
to `deploy` leaves the list showing results for a query nobody can see. Changing any filter resets
to page 0. Results are **a list, not a filtered board**: hiding cards would answer "which tasks
match" by destroying the layout that says where they are, so each result names its cell and
"show on board" scrolls to the real card and flashes it.

Task completion has a real server rule: `TaskService.canTaskBeCompleted` refuses to complete a task whose parent is still open, and un-completing a task cascades to dependents. Linking a done task under an open parent reopens it and its done dependents the same way, and records the reopening in the activity feed. Otherwise the link would leave a done task under an open one, which the rule exists to prevent.

**What happened on a board is a second table, not a query over the first (`V15`).** `task_activity`
records creation, moves, assignment, completion and deletion with an actor; `GET /api/activity`
serves it, newest first, paged. It does **not** replace `task_column_history`, and the reason is
worth knowing before merging them: that table is an *interval* series — one row per arrival, folded
by the task panel into time-per-column — and it has never recorded **who**. An activity feed with no
actor is not an activity feed, which is why this is a table rather than a join. Both records of a
move are written in the same three lines of `TaskService.moveToColumn`, which is the only thing
keeping them from drifting.

Four details carry it:

- **`task_id` is nullable and the title is a copy on the row.** The entry saying a task was deleted
  is the one entry that has to outlive its subject, so `TaskService.deleteTasks`
  detaches the older entries (`TaskActivityRecorder.detachFrom`) and writes the new one without a
  `task_id`, both before deleting — nothing cascades, deliberately, for the same reason attachment
  blobs are removed by a service call rather than a foreign key.
  `actor_id`/`actor_name` are the same pattern applied to accounts, and `task_column_history.column_name`
  was the precedent for both: an event log records what was true when it happened. `V17` gave
  `task_column_history.column_id` the same treatment from the other side: it was `not null` with no
  cascade, so deleting a column that had *ever* held a task — not just one holding a task right now —
  failed on that foreign key. `ColumnService.deleteColumn` now detaches those rows (`column_id` set
  to `null`) rather than deleting them, leaving the task and the rest of its history unaffected.
- **The recorder never throws.** A feed entry is a side effect of somebody else's operation, and a
  task with no board records nothing rather than failing the edit that produced it.
- **Nothing stored is a sentence.** The row holds a type name and a detail (the column, or the
  person); `ActivityFeed.tsx` turns it into wording through `t()`. A feed composed in Java would be
  a screen the other eight languages cannot translate.
- **It is paged, and the board listing still is not.** Same numbers and the same refusal as the
  search route — 25 default, 100 maximum, `400 INVALID_ACTIVITY_REQUEST` rather than a silent clamp.
  A board is bounded by what a team will put on one; a feed only grows.

`/activity` is a client route, so it is in `SpaRoutes.ALL` — see the SPA-routing note above.

**Flow metrics are read from `task_column_history`, not stored anywhere.**
`GET /api/flow` answers a board's cumulative flow diagram, the cycle times of the cards that
finished in a window, and daily throughput. It needs no new table and no new write path. The
interval series has been written on every move since the start and, until this, only the task
panel read it, one card at a time. `FlowMetricsService` does the fold, and five rules decide its
numbers:

- **A window, not paging.** The answer is an aggregate. It defaults to the last 30 days and refuses
  more than 180 with `400 INVALID_FLOW_REQUEST`, the same refusal the other bounded reads make.
- **"Done" is a column, and arriving at or past it counts.** A card that skips Done for Closed
  has still finished. The start works the same way. Positions are today's, because a history
  row points at a column and a column has only its current position. What a read uses is, in
  order: a column chosen in the request, the board's own definition, and the default (the
  last column, and arrival on the board, which makes that default a lead time).
- **The first finish is the finish.** A card bounced between Review and Done counts once, or
  one card would read as throughput.
- **What the history cannot say is not guessed.** A deleted card takes its history with it. A
  card taken off the board has an open last interval with no recorded end, so it is in no column
  from then on. A detached row (a deleted column, `V17`) is still an interval boundary but draws
  no band.
- **Days are the server's calendar days,** cut in the zone of the service's `Clock` (UTC in the
  container) from the instants the history stores. A move at 00:00 belongs to the new day.
  `doneAt` is an instant, so the scatter places a card at the moment it finished wherever the
  reader is. Percentiles are nearest-rank, so every reported
  number is one a card actually took.

`/flow` is a client route, so it is in `SpaRoutes.ALL` too. The screen draws the diagram, a
cycle-time scatter with median and 85th-percentile lines, and throughput bars, in hand-written SVG
with no chart dependency. The eight band colours are a validated categorical palette, and columns
past eight fold into one "earlier columns" band. Every chart has a table view, because three of
the light-mode colours sit below 3:1 against the chart surface.

**A board defines its own start and done (`V23`).** The default board ends `Done, Closed`,
so measuring to the last column opened the screen on "0 finished" for any team that stops at Done,
and a column picked on screen lived in one browser tab — two people on the same board could read
two definitions of done without knowing it. `boards.flow_start_column_id` and
`flow_done_column_id` hold one definition per board. `PUT /api/flow/definition` sets it, and only
the owner can (`403 NOT_BOARD_OWNER`), like the name: a member who disagrees can still look through
other columns, but cannot change everyone's answer. Four details carry it:

- **Only boards this code seeds get a definition up front** — In Progress to Done, in
  `BoardService.seedDefaultColumns`, where the code wrote the stages and knows which one it meant.
  Boards older than `V23` stay null rather than being backfilled from a column called "Done",
  which would be guessing what a team means by it.
- **The board's half gives way; an explicit contradiction does not.** A reorder can leave a stored
  start after a stored done, and a request may pick one end that no longer fits the stored other.
  The stored end drops to the default rather than refusing the screen. Two explicit choices that
  contradict each other are still `400 INVALID_FLOW_REQUEST`.
- **`ON DELETE SET NULL`, and cleared in Java as well.** Deleting the chosen column puts the board
  back on the default. `ColumnService.deleteColumn` and `BoardService.deleteBoard` clear the
  reference themselves before deleting, so a board already loaded in the transaction cannot flush
  the deleted id back over what the database just nulled.
- **The response says what the answer used and what the board says**
  (`startColumnId`/`doneColumnId` and `definedStartColumnId`/`definedDoneColumnId`). That is how
  the screen labels its default option "as the board defines it", and offers the owner a save only
  when the two differ.

The same branch fixed `TaskColumnHistoryMapper`. It dereferenced `history.getColumn()`, which
`V17` made nullable, so any task that had left a column that was later deleted answered `500` on
its whole history panel.

**A deadline is an instant (`V27`).** `task.deadline` is `timestamptz` and `Task.deadline` an
`Instant`. The API takes and returns ISO-8601 with an offset (`2026-12-01T16:00:00Z`) and refuses
a time without one. It used to be a wall-clock time with no zone: the browser read it as local
time, while the server compared it with `LocalDateTime.now()` in a container that runs in UTC. So
the card turned red at 17:00 in Warsaw, but the server flagged the task, and sent the overdue
mail, at 19:00 in summer. And a board shared across time zones had no single due moment at all.
`V27` read the old values as Europe/Warsaw, the app's home zone. The client converts a
`datetime-local` value to an instant on the way out and back to local time on the way in
(`board/deadlines.ts`), so each person sees the deadline in their own time. Accounts keep no time
zone, so the overdue mail prints it in Europe/Warsaw and names the zone (CET or CEST).

**Every moment the server writes is an instant too (`V29`).** `V27` fixed the one time people type.
The times the server stamps itself were still `LocalDateTime.now()` in `timestamp` columns: a
history move, an activity entry, a chat message, an invitation, a board's creation and the three
code expiries. The API sent them with no offset, and the browser read them as its own local time,
so a Warsaw reader saw every one of them one or two hours early. The task panel showed a comment
(already an `Instant`) at 14:05 and the move made in the same minute at 12:05. They are all
`Instant` over `timestamptz` now. `V29` reads the old values as UTC, because the container that
wrote them runs in UTC. That is not `V27`'s Europe/Warsaw, which was right only for a time a person
typed in Warsaw. Two guards keep it this way. `ServerTimesAreInstantsTest` refuses a
`LocalDateTime` field on any production class. `MigrationsBuildTheMappedSchemaTest` refuses a
zone-less `timestamp` column in the migrated schema, and it is the only check that can:
`ddl-auto=validate` accepts an `Instant` mapped onto a plain `timestamp` column.

A `@Scheduled(fixedRate = 1800000)` job in `TaskService` sweeps deadlines every 30 minutes to flag expired tasks, enabled by `@EnableScheduling` on the application class — the same scheduler `OutboxRelay` runs its minute-by-minute mail pass on.

**Scheduled jobs have a pool of their own**, declared in `SchedulingConfiguration`. Spring Boot backs
off from its own scheduler when any `TaskScheduler` bean exists, and `@EnableWebSocketMessageBroker`
brings one, so without the declaration every job runs on the broker's scheduler. That one has a
thread per processor — one, on a one-CPU replica — and also broadcasts the user registry the other
replicas route per-user frames by, so a mail or push provider that hangs until its timeout would
hold up both. `ScheduledJobsRunOnTheirOwnPoolTest` keeps the two apart.

**The sweep claims the rows it is about to change**, `FOR UPDATE SKIP LOCKED`, for the same reason
the outbox relay does. Two schedulers sweeping at once is not a benign duplicate: both write the
flag, both record the expiry, and both ask `DeadlineNotifier` to mail every assignee, so an overdue
task arrives twice in somebody's mailbox and nothing can recall it. Three things carry it:

- **The claim asks for the rows that change, not for every task with a deadline.**
  `claimTasksCrossingDeadline` selects the ids whose `expired` disagrees with `deadline < now`, and
  the sweep then loads those through `findByIdIn` — the same two-query shape the search uses, and
  the same entity graph. That is what makes locking affordable: the rows held are exactly the rows
  the next statement writes, which any update would have locked anyway. It also stops a half-hourly
  read of every deadline in the deployment to answer a question that is almost always "none".
- **The class-level `@Transactional` on `TaskService` is what holds the claim**, and that is the
  whole reason this needs no lock table, no advisory lock and no new dependency — row locks last as
  long as the transaction, and the sweep is one. Remove it and the lock releases at the end of its
  own statement: identical to read, and protecting nothing. `DeadlineSweepClaimTest` pins it, and
  pins the `SKIP LOCKED` clause with it, because a native query is invisible to
  `QueryStringsResolveTest` — that test compiles the hand-written HQL and skips native queries, so
  nothing but a database checks the string.
- **`COALESCE(expired, FALSE)`**, because the column is nullable and the entity's field is a
  primitive defaulting to `false`. The two have to agree on what a null means, or the sweep selects
  rows it then declines to change, every half hour, forever.

`SKIP LOCKED` rather than a plain `FOR UPDATE` because a second sweep should take the rows the
first is not holding rather than queue behind it for the length of a mail run — with nothing left to
take, it does nothing and returns, which is the correct amount of work for it to do.

## Attachments

A task carries files, and **the bytes are not in the database and never pass through the
application on the way out**. `task/attachment/` holds the feature; `storage/` holds the seam it
goes through — `BlobStore`, with `AzureBlobStore` and a `DisabledBlobStore`, exactly the shape
`EmailSender` has and for the same reason.

The `files` table this replaced was the counter-example rather than the model, and is gone now
(`V20`, see **Avatars**) — it stored an upload as a `@Lob` in Postgres, which put every attachment
into the database's storage, its backups, its point-in-time window and its restore time, for data
no query ever looked inside. At the 10 MB per file this allows and 32 GB of provisioned storage, a
team attaching a mock a day fills the server in a year. `V12` stores metadata only: an opaque
`blob_name`, the name a person typed, the type, the size, who uploaded it and when.

Four decisions carry the feature:

- **The storage account answers nobody but the application.** `public_network_access_enabled =
  false`, a `network_rules` default of `Deny`, and a private endpoint in `snet-storage` that the
  `privatelink.blob.core.windows.net` zone resolves to. That is the constraint the rest of the
  design follows from, and it was a deliberate reversal: the first cut handed the browser a
  five-minute SAS and let it fetch from Azure directly, which is cheaper and requires the account
  to answer every address a browser might arrive from. An account holding every file on every board
  should not be reachable from there, so the bytes came back onto the request path and the SAS
  machinery — delegation keys, signed response headers, the public-endpoint rewrite — was deleted
  rather than kept unused.
- **Nothing on either path holds a file.** Upload hands `MultipartFile.getInputStream()` straight to
  the store; download returns the store's own stream as an `InputStreamResource`, which Spring
  copies through a buffer and closes. Nothing calls `getBytes()`. On a 2 GiB container that is the
  difference between a buffer per transfer and 10 MB per concurrent one, and it is the only reason
  proxying the bytes is affordable at all. `Content-Length` comes from `size_bytes` on the row
  rather than from the stream, which is why that column is stored.
- **The concurrent-transfer limit is fleet-wide, not per JVM.** `TaskAttachmentService` bounds
  uploads and downloads with a `Semaphore`, and used to size it from `app.storage.max-concurrent-transfers`
  alone — correct at one API replica, but at `api_max_replicas` above 1 the true ceiling was that
  number times the replica count rather than the configured one. It is now divided by
  `app.storage.replica-count-hint` (`ATTACHMENT_REPLICA_COUNT_HINT`), floored at one permit;
  Terraform sets the hint to the `api_app` module's own `max_replicas`, so the two move together
  automatically. That undercounts capacity while the deployment is scaled below its ceiling, which
  is the safe direction to be wrong in.
- **`Content-Disposition: attachment`, never `inline`.** The bytes are now served from the app's own
  origin, so an HTML or SVG upload rendered instead of downloaded would be same-origin with the
  board and every token in it. Forcing the download is what makes it safe to echo back whatever
  type was uploaded. The name comes from Postgres — the blob is `tasks/<taskId>/<uuid>`, no
  extension, nothing a person typed, so the storage account never carries a chosen name.
- **A download can be resumed, and the resume goes all the way to Azure.** The route answers
  `Accept-Ranges: bytes` on every response, `206` with a `Content-Range` for a satisfiable `Range`,
  and `416` with `bytes */<total>` for one that names bytes the attachment does not have — the
  length being the whole point of that refusal, since it is the fact the caller was wrong about.
  Two decisions are load-bearing. The range is asked of `BlobStore.read(name, offset, length)`
  rather than served by skipping a full stream: a `ResourceRegion` over the whole blob answers the
  same `206` and still pulls every earlier byte across the private endpoint, so a resume at 90%
  would cost the same egress as starting over. And **the range is resolved in the service, not the
  controller**, because a suffix range (`bytes=-500`) cannot become an offset without the size, and
  the row holding it is the one the service has just read; the transfer permit is taken *after* that
  check, so a request that was never going to be served costs no slot. A `Range` that will not
  parse, and a request for several ranges at once, are both ignored in favour of the whole file —
  spec-legal, and the alternative to the second is a `multipart/byteranges` body nothing here asks
  for. The `416` is answered by a controller-local `@ExceptionHandler` because
  `GlobalExceptionHandler` has no per-exception header plumbing, which is the same trade the
  `Retry-After` on `ATTACHMENT_TRANSFER_BUSY` was declined for.
- **The client is the only thing that ever sends a `Range`, so it had to be taught to.** The
  download goes through `fetch` rather than an `<a href>` because the route is authenticated — which
  also means the browser's own resume machinery never applies, and a `fetch()` that dies at 90% is a
  rejected promise whose bytes are gone. So `downloadTaskAttachment` reads the body through
  `response.body.getReader()`, keeps what arrived, and re-asks with `Range: bytes=<received>-`, up
  to three times. A server that ignores the `Range` and answers `200` makes it drop what it held
  rather than prepend it; an HTTP error is fatal on the first answer, because the next one would say
  the same thing. Without this half the server's range support would be a header nobody sends.
- **There is no account key.** `shared_access_key_enabled = false`; the container app authenticates
  as its managed identity. There is no storage secret in Key Vault, in the container template, or in
  Terraform state. A connection string is accepted too, and is only ever local development against
  Azurite, whose key is a published constant.
- **A blob and a row are two systems, and the order chooses which failure is possible.** Upload
  writes the blob first and the row second, removing the blob if the row is not written;
  delete removes the row and the blob *after* the commit, on a background thread (`BlobRemoval`):
  Spring runs its after-commit callbacks before it gives the connection back, so removing the blob
  there held one for every file on a deleted board. **No transaction spans a transfer**: an
  upload checks access and quota in one short transaction, sends the bytes with none open, and
  records the row in a second one; a download reads the row and then opens the blob. A transaction
  around the transfer held a database connection for as long as storage took, so a stalled store
  emptied the pool for every other request (`BlobTransferTransactionDatabaseTest`). Both orders leave the same failure
  available — an orphaned blob, invisible and costing a fraction of a cent — and rule out the other
  one, a row whose bytes are gone, which is an attachment that fails every time somebody clicks it.
  `TaskService.deleteTasks` calls `TaskAttachmentService.deleteAllFor` rather than relying on a
  cascade, because a foreign-key cascade takes the rows and leaves every blob behind with nothing
  left that knows its name.
- **The orphans that ordering allows are swept, nightly.** `OrphanedBlobSweep` (03:45) lists the
  blobs under each `BlobOwner`'s prefix (`tasks/` for attachments, `avatars/` for avatars), asks
  the owner which names a row still holds, in batches of 500, and removes the rest. A blob younger
  than 24 hours is left alone whatever the rows say, because an upload writes its blob before its
  row commits. A prefix no `BlobOwner` claims is never touched, so **a new feature that writes
  blobs needs an owner bean** or its blobs are simply not swept. It is not
  claimed: two replicas deleting the same blob is wasted work, not a defect. It counts what it
  removes in `kanban.storage.orphans.removed`.

Scoping is the task's, entirely: an attachment has no board of its own, which is why the routes are
nested under `/api/tasks/{taskId}/attachments` and the service checks the task before it looks at
anything else. An attachment id from another board presented under a task the caller *does* own is a
404, or the task in the path would be decoration.

With no storage configured the bean is a `DisabledBlobStore`: the app starts, `StorageHealthIndicator`
reports `attachments` as `OUT_OF_SERVICE` on `/actuator/health`, and an upload is a
`503 ATTACHMENT_STORAGE_UNAVAILABLE`. That is the opposite of what `DisabledEmailSender` does, on
purpose — a dropped mail has nobody standing in front of it and there is nothing useful to say,
while an upload has somebody watching a progress bar. `docker-compose` runs an **Azurite** service so
the local stack has working attachments without an Azure subscription. It runs with
`--skipApiVersionCheck`, because the Azure SDK sends a newer storage API version than Azurite has
caught up with: azure-sdk-bom 1.3.9 sends `2026-10-06`, while Azurite 3.37.0 knows `2026-06-06`.
Azurite refuses an unknown version with a 400, so the container was never created and every local
upload was a 500. The API keeps running when that happens and only logs a warning, and no e2e spec
uploads a file, so CI stayed green.

**Nothing joins the two stores but a string.** `task_attachments.blob_name` is written by the
application; there is no foreign key, no shared transaction, and no network path between Postgres
and Blob Storage at all — Postgres is VNet-only and the blob service is a separate endpoint. Two
consequences are load-bearing. The write ordering above is the only thing keeping a row from
outliving its bytes. And the two recovery windows have to be the same length: `retention_days` on
the storage module comes from `postgres_backup_retention_days` rather than a number of its own,
because a database restored further back than blob soft-delete reaches comes up holding rows whose
blobs were already purged. `attachment_retention_days` unties them deliberately. The blobs also leave the region: object replication copies the container into a GRS account in the backup resource group, and the copy keeps a deleted file for that same window.

If attachment traffic ever outgrows one container, the way out is Front Door with a private origin —
`terraform/front-door-private-origin.md` has the design and the traps, and the first of them is that
there are cheaper things to try first. Reopening the account is not on that list.

Terraform provisions the account and the role assignment but **not the container** — the app creates
its own on first start, because creating one is a data-plane call and keeping Terraform off the data
plane is what lets the account refuse shared-key access. See `terraform/README.md`, *Attachment
storage*.

## Avatars

Avatars live in `BlobStore` too — the seam, the quota knobs and the private endpoint
were already built for task attachments, and an avatar was the other place a `@Lob` was still
carrying bytes Postgres never queried into. `user/avatar/` holds the feature: `AvatarService`
(`upload`, `find`, `open`, `delete`) and `UserAvatarController`, at the same route the account-owned
`/users/{id}/avatar` always used — the route did not move, only what backs it. The old `File`
entity, `FileRepository`, `FileService` and `FileController` (`/api/files`, declared in the
client's endpoint list and called by nothing — see `ClientRoutesExistTest`) went with it, and `V20`
drops the `files` table outright rather than leaving it as a second, now-orphaned upload path.

A user has at most one avatar, so this is four nullable columns directly on `users`
(`avatar_blob_name`, `avatar_content_type`, `avatar_size_bytes`, `avatar_uploaded_at`) rather than a
second table with a foreign key back — task attachments need that shape because a task holds many,
a user holds at most one. `V20` adds the columns, drops `avatar_id` and its FK, and drops `files`;
it does **not** attempt to backfill existing avatar bytes into a blob, because this repository has
one deployed environment (dev, disposable for schema purposes — see **CI/CD and infrastructure**)
and no running application to do that copy from inside a migration. An account with an avatar set
before this shipped needs a re-upload; the migration's own comment says so.

Three decisions depart from `TaskAttachmentService`'s shape, each for a stated reason rather than by
accident:

- **The upload is read into memory once, rather than streamed straight through.** An attachment
  streams because it can be ten megabytes with many in flight; an avatar is capped at one megabyte
  and the bytes are needed twice regardless — once to confirm the declared `Content-Type` is not a
  lie and once to hand to the store. `AvatarService` keeps the magic-byte sniff the avatar upload
  path already had before this move (PNG/JPEG/GIF/WebP signatures checked against the declared
  type, both attacker-controlled halves of the same check), on the same reasoning
  `TaskAttachmentService`'s doc states for why the declared type alone is not enough: a client can
  lie about `Content-Type`, so the bytes decide.
- **`Content-Disposition: inline`, never `attachment`.** A task attachment forces a download because
  it can be any file an uploader chose, including HTML or SVG, and rendering one on this origin
  would be same-origin with the board and every token in it. An avatar cannot be either: the
  allow-list and the magic-byte check both refuse anything outside PNG/JPEG/WebP/GIF before a byte
  reaches storage, so serving it inline is safe by construction rather than by trust in what the
  uploader claimed — which is what lets it render as an `<img>` on cards and headers at all.
  `X-Content-Type-Options: nosniff` stays on regardless.
- **Its own transfer-permit `Semaphore`, not a shared one.** Sized the same way — dividing
  `app.storage.max-concurrent-transfers` by `app.storage.replica-count-hint` — but kept separate so
  a burst of avatar uploads cannot starve a task attachment transfer or the other way round.

**A read waits for a transfer slot; an upload does not.** A board opens every assignee's avatar at
once, so a burst larger than the cap is a normal page load and not an overload, and a refused read
leaves that person as initials. Reads queue in order for up to five seconds before they answer
`ATTACHMENT_TRANSFER_BUSY`. An upload is one person's click, and it is still refused at once with a
message they can act on.

**The browser keeps an avatar but asks before using it again**: `Cache-Control: no-cache, private`,
with the blob's UUID as the `ETag`. A replacement always writes a new blob, so its name is the
version, and a match is a 304 answered from the row, with no storage read and no slot taken. The
visibility check runs before the version check, so somebody removed from the board gets a 404 rather
than leave to go on showing the picture. The client must not put `Cache-Control: no-cache` on the
request: Chromium reads it as "skip the cache" and never sends `If-None-Match`.

Reading goes through `UserService.requireVisibleUser` before `AvatarService.find` is ever called,
the same peer-visibility rule `GET /api/users` is built from — an avatar is readable by anyone who
shares a board with the account, not only by the account itself, since it renders on their cards too.
Upload and delete are self-only, checked the same way every other account-mutating route in
`UserController` is. `ATTACHMENT_STORAGE_UNAVAILABLE` and `ATTACHMENT_TRANSFER_BUSY` are reused
rather than duplicated under an avatar-specific name, since both describe the same failure either
way: no storage account configured, or the transfer cap is exhausted.

## Comments

A card has its own thread (`V22`), in `task/comment/`. Until then the only place to say
anything about a card was chat, and chat is the whole board's conversation. The feature is built
from parts the repo already had, and each part keeps its original rule:

- **Scoped through the task, like attachments.** `task_comments` has no `board_id`. The routes
  live under `/api/tasks/{taskId}/comments`, and the service checks the task before it looks at the
  comment. A comment id from another board, named under a task the caller can see, is
  `404 COMMENT_NOT_FOUND`; otherwise the task in the path would be decoration.
- **Paged like the feed and chat.** Newest first, 25 by default, 100 at most, and
  `400 INVALID_COMMENT_REQUEST` rather than a silent clamp. The body is 1 to 2 000 characters,
  chat's limit, enforced by `@Valid` on `TaskCommentRequest`.
- **Three rules for who may do what, and the server enforces them all.** A viewer reads the
  thread but may not write in it, because a viewer already may not write in chat, and a comment is
  the same act at a smaller scale. Only the author may edit a comment. The author or the board's
  owner may delete it, since an owner who cannot remove something posted on their board is not
  moderating it. Both refusals are `403 NOT_COMMENT_AUTHOR`, because the caller can already see the
  comment. Authorship compares ids, not instances (the `Board.isVisibleTo` trap).
  `WriteAccessCoverageTest` lists the three writes.
- **Nothing cascades.** `TaskService.deleteTasks` calls `TaskCommentService.deleteAllFor`.
  `deleteBoard` reaches the comments through the `BoardTasksDeleting` listener; see the tenancy
  section. `author_id` is `ON DELETE SET NULL`, so the thread outlives an account and the client
  shows "former member".
- **A comment announces `COMMENTS`, not `TASKS`.** Nothing on the board changed, so a board
  re-read would fetch every card for one sentence. `useLiveBoardSync` turns the frame into an
  `invalidateQueries` on the `['comments']` prefix, and the open task panel's query re-reads its
  own thread. The frame names the board, not the card, so every open
  thread on the board re-reads; that is one page of one card, and it keeps the payload to the
  `{type, boardId}` shape the live-sync section requires. A new comment also writes a `COMMENTED`
  activity entry with no detail. The words stay in the thread, and a copy in the feed would be
  one that an edit or a delete could not reach.

## Frontend state

Three React contexts, composed in [App.tsx](../frontend/src/App.tsx): `AuthProvider` wraps the router; `KanbanProvider` and `MessagesProvider` (through `MessagingLayer`) wrap the protected routes.

[KanbanContext.tsx](../frontend/src/context/KanbanContext.tsx) is the single source of board state (columns, rows, tasks, users) and owns every mutation plus all HTML5 drag-and-drop handlers. Its pattern throughout: call the API, optimistically update local state, fire a `react-toastify` notification keyed through `t()`, and often follow with `refreshTasks()`/`refreshBoard()` to resync. Reordering issues **one** call for the whole container — `reorderTasks`, `reorderColumns`,
`reorderRows`, each a `PATCH /api/{tasks,columns,rows}/positions` carrying `{ orderedIds }` and
applied in a single transaction. It used to be one `updateTaskPosition` per item, which stopped
being merely wasteful once the entities gained a `@Version`: a card somebody else moved makes one
of those calls a 409 and leaves the earlier ones applied, so a failed drag left the board half in
the old order. A 409 now surfaces as `ConcurrentModificationError` from `api.ts`, which the context
answers with the `notifications.changedBySomeoneElse` toast and a refresh rather than an error —
nothing was applied, so nothing is broken. New board behavior belongs here rather than in
components.

**A change redraws the cards it touches, not the board.** The context value is new on every render,
so a card that read it was drawn again on each drag and each edit. `Task` reads the context and hands
a memoised `TaskCard` only what that card shows, with its actions from
[cardActions.ts](../frontend/src/context/kanban/cardActions.ts), whose functions keep one identity
and call the latest render's. A component drawn per card must not call `useKanban` itself, and what
every card needs is worked out once in the context (`linkFocusTask`, the card being held).

**The service layer is TypeScript, and every request goes through one of a few helpers.**
[http.ts](../frontend/src/services/http.ts) holds `getJson`, `postJson`, `patchJson`, `putJson`,
`deleteJson`, `postVoid`, `patchVoid`, `deleteChecked` and `deleteQuietly`; each takes the path as its
first argument and sends exactly what the hand-written `fetch` it replaced sent, so the service tests
still assert on the raw `fetch` call. The suffix is how the answer is read: `Json` parses a body,
`Void` expects none, `deleteQuietly` accepts a 404 for a thing already gone and `deleteChecked`
does not. A call that must look at the status first (a 409, or a 400 with one particular code)
keeps its own `fetch` and finishes with `read` or `readUnless`. Anything that reads
`localStorage` before the request (`onActiveBoard`) is declared `async`, so a blocked store rejects
the returned promise as it always did instead of throwing into the caller. `queryString` leaves out
a `null` or `undefined` value; the hand-written code sent the text `null` or `undefined`, which the
server refused anyway. The wire types are in
[types/api.ts](../frontend/src/types/api.ts) and mirror the backend DTO records.

The helpers hide `fetch` from `ClientRoutesExistTest`, which reads the service sources as text, so
the test knows their names and treats the first argument of each as a path. `http.ts` is read like
any other service; the one call it skips is a `fetch(path` inside a helper, whose path is its
caller's. The test also fails when `http.ts` exports, or a service imports, a name it has not
classified, in any import or export form; without that, a new helper would make every call through
it invisible and the route check would pass on less than it covered.
`i18n.test.js` and `pathSegments.test.js` read sources through `@typescript-eslint/typescript-estree`
for the same reason: a parser that cannot read `.ts` would make them pass on nothing.

**Dialogs share one primitive.** [Modal.tsx](../frontend/src/components/ui/Modal.tsx) wraps Radix
`Dialog`, and `FormModal` and `ConfirmDialog` are thin callers of it. There used to be three
hand-built versions: `FormModal` had a document `keydown` listener and set `body.style.overflow`,
`ConfirmDialog` had a capture-phase Escape handler and no dialog role at all, and the task panel had
its own. What the primitive adds is a focus trap, a name (`aria-label`, or the heading for the
confirm dialog), `role="alertdialog"` for confirmations, and page-scroll locking that does not depend
on who set `overflow` last. Two choices are deliberate. The container takes focus on open, not the
first control, so a destructive "yes" is never focused by default. And Escape is stopped at the
dialog, because the header menu listens on `document` and would otherwise close with it, and so would
the task panel behind a confirmation.

**Every control has a name and a keyboard path, and axe checks it.** `axe-core` (no ESLint plugin:
`eslint-plugin-jsx-a11y` stops at ESLint 9) runs over the controls fixed by name in
`accessibility.test.jsx`, through `test-utils/axe.ts`, which leaves out the two rules jsdom cannot
judge: contrast and page landmarks. Run over every rendered state of the whole Jest suite once, it
found an inline name editor with no label, a status `select` labelled only by its fieldset, and a
colour input whose `<label>` was not tied to it. It also found the board switcher declared as a
`menu`, which a screen reader then announced with a list, a heading and a form inside it. The
switcher and the header and language popups are disclosures now: `aria-expanded` and
`aria-controls`, and no `aria-haspopup`. Column and row names had a second gap, which axe cannot
see. They could be renamed only by double-clicking a span, so each header now has a rename button.
Focus goes back to that button when the edit ends, but only when the edit would otherwise drop it
on `body`. A user who moves on to another control keeps the focus they chose.

A second pass runs in a real browser, because jsdom judges neither contrast nor landmarks nor the
headings of a whole page. `cypress/e2e/accessibility/pages.cy.js` loads every route, signed out and
signed in, in both themes, and the board with its add form open, and fails on any axe violation. The
page's CSP forbids the `eval` that injects axe, so the spec strips that header from the documents it
loads; `csp.cy.js` reads the server's own headers and does not see it. The first run found that no
signed-in page had a `<main>`, that the board had no `<h1>`, and that the flow cards and the bench
skipped a heading level. It found no contrast failure in either theme. `states.cy.js` scans what
opens on the board (the board switcher, the settings and language menus, the add forms, task search,
the message dock) and the board with a column, a row and a card on it, with the task panel open, in
both themes; `locales.cy.js` scans the sign-in page and the board in the other eight languages and
checks that `lang` follows. None of them found anything. The messenger's conversation view is not
scanned: it needs keys set up first.

The task panel is a `Modal` too, and the label picker and custom-label form are the reason it took a
second step. Radix sets `pointer-events: none` on `body` while a modal is open and treats anything
outside the dialog's own content as an outside click, so a layer portalled into `body` would be dead
and would close the panel when used. `Modal` therefore publishes its content element through
[FloatingContainer.tsx](../frontend/src/components/ui/FloatingContainer.tsx), and
[FloatingLayer.tsx](../frontend/src/components/labels/FloatingLayer.tsx) portals into it, falling back
to `body` outside a dialog. The layers are `position: fixed` and placed from the anchor's viewport
rectangle, with no scroll offset. `TaskDetailsLabels.test.jsx` is the guard: it fails if the layer
goes back to `body`.

**Server reads are moving to TanStack Query, one screen at a time.** The flow metrics screen was the
first: [useFlowMetrics.ts](../frontend/src/components/flow/useFlowMetrics.ts) used to carry a
load/failed pair, a revision counter and a latest-request ref to stop an older answer overwriting a
newer one, and a `useQuery` keyed on everything the request depends on does all three. Four choices
are not the library's defaults. `retry` is off, because a failed read is shown as a failure, not
retried behind the screen. `refetchOnWindowFocus` is off, so a screen does not change under the
reader. The previous answer is kept while the next loads (`keepPreviousData`), because the filters
are drawn from it and would otherwise empty for a moment; and an error clears the data, because the
old hook did and a screen should not show a failure over charts. **The cache is per session:**
[queryClient.ts](../frontend/src/services/queryClient.ts) registers with `onSessionCleared`, which
`clearSession` runs, so nothing read for one account is shown to the next. `session.ts` does not
import the client, and the provider sits in `ProtectedLayout` rather than `App`: the client is about
7 kB gzipped, and the sign-in screen's download is held to a budget it would otherwise break. Writes
stay where they are; a write that changes a read calls `invalidateQueries` (here with
`refetchType: 'none'`, then sets the state that changes the key, so one request goes out, not two).

**The board itself is in the query cache, behind the same API.** `useBoardData` reads columns, rows
and tasks as three queries keyed `['board', id, kind]` and still returns `columns`, `setTasks`,
`refreshTasks` and the rest, so `useTaskActions` and `useLayoutActions` did not change: a `setX` is
`setQueryData`, a refresh is `invalidateQueries`, and a live-sync frame is one of those after the
250 ms window. Two things that were state are not any more. The key carries the board, so switching
boards shows nothing of the old one while the new one loads, and going back is instant. And the
"a task with no row belongs to the first row" rule is applied on read, so a refresh keeps it; before,
only the first load did. What had to be rebuilt is the rule that **a read must not undo an edit made
while it was in flight**: the tasks `queryFn` counts local writes, and if one happened during the
read it returns the cache instead of the answer. Cancelling the query would not do: that is
asynchronous, and the edit is written synchronously. `KanbanStaleRefresh.test.jsx` is the guard.
The rows read may fail without failing the board (an empty lane list is a board), the columns and
tasks reads may not. Tests of anything under the board wrap it in `KanbanProvider` from
`test-utils/KanbanTestProvider`, which brings its own client, and `jest.setup.js` gives Query a
microtask scheduler because its default, `setTimeout(0)`, never fires under fake timers.

The task panel's reads are queries as well, keyed by kind and task (`['comments', id]`,
`['subtasks', id]`, `['attachments', id]`, `['history', id]`), and the window events that told them to
re-read are gone: a live-sync frame invalidates the kind. The comment thread's read asks for as many
comments as are on screen, so a post does not shrink a thread the reader had paged into, and "load
older" is a write to the cache rather than a second query. `useTaskDetails` is not a query: it is an
edit form seeded from a read, and a refetch landing in a half-typed field is the wrong behaviour.

The list of users is one query (`['users']`, in `hooks/useUsers.ts`) read by the bench, the people list
and the search facets, so having two of them on screen is one request, and removing a person or saving
a limit is a write to that cache that every screen sees. Avatars are not part of it: they are blobs
with their own lifetime, loaded when the set of people changes (not when a limit does) and given back
when the screen goes. The bench stops waiting for them to leave its loading state. Search is
`['search', filters]` on a debounced copy of the filters (`hooks/useDebouncedValue.ts`, which settles on
contents, not identity), with the last results kept on screen while the next are read. The facet
chips are offered only when both labels and people could be read, as they were when the two reads were
one `Promise.all`.

The list of boards, the current board and the reader's invitations are queries too (`['boards',
'list']`, `['boards', 'current']`, `['invitations']`); which board is open stays state, chosen once
when the first two have answered (the one the reader had open if it is still theirs, else the
current one) and moved by `selectBoard`, so a later read of the list never moves the reader.
`loading` and `error` are no longer state that two hooks write: the context derives them from the
queries, so an error goes away when a later read succeeds, where it used to stay until a reload.

The reads that are one resource on one screen follow the same shape and need no more explanation than
their key: the activity feed (`['activity', board, page]`, where the page belongs to a board, so a board
switch starts on the first page without reading a page the new board may not have), the session list
(`['devices']`), a board's pending invitations (`['boardInvitations', board]`, read only for the
owner), and a task's children and parent (`['children', id]`, `['task', id]`). Revisiting a page or a
panel shows what was cached at once and reads again behind it.

**The sign-in screen is one form with several faces.** [HomePage.tsx](../frontend/src/components/HomePage.tsx)
owns a single React Hook Form instance holding every field the screen has (email, password, username,
the confirmation, the verification code and the three reset fields) and shares it through a
`FormProvider`. That keeps what the screen always did with separate `useState` pairs: an address
typed on the sign-in tab is still there on the register tab, the verification and reset flows
prefill it, and a reset clears the password. The handlers live in
[useAuthFlow.ts](../frontend/src/components/auth/useAuthFlow.ts), the captcha in `useCaptcha` and
`CaptchaField`, and each face in its own small component under `components/auth/`.

The shared submit button used to sit outside both `<form>` elements and call the handler from
`onClick`, so Enter did nothing and the `required` attributes were never checked. It is now a real
submit button tied to the visible form by `form="auth-form"`, and the browser validates before
`handleSubmit` runs. React Hook Form's `handleSubmit` is asynchronous, which is why a test that
asserts a server call did *not* happen has to let the event loop turn first or it passes on a
mutant. It also makes the sign-in page the heaviest part of the entry bundle: the library is about
12 kB gzipped of the 160 kB budget.

**Every drag has a keyboard equivalent, and it is not a second implementation.** HTML5 drag-and-drop
cannot be driven from a keyboard at all — there is no key that begins a drag — so a card that could
only be dragged could not be moved by anyone without a pointer, which on a Kanban board is the
gesture the board exists for. [keyboardMove.ts](../frontend/src/context/keyboardMove.ts) holds the
state machine and `KanbanContext` exposes it as `keyboardMove`, built on the same `handleMoveTask`
`handleDrop` calls — so the toast, the resync and the activity entry cannot drift from the dragged
path. Space picks a card up, the arrows choose a cell, Space or Enter drops it, Escape puts it back
(the ARIA authoring-practice set, not one invented here).

Three details carry it:

- **Nothing reaches the server until the drop.** The pending target lives in the hook; committing on
  each arrow press would move a card four times to cross four columns, with four toasts, four
  refreshes and four feed rows. A drop onto the cell the card came from is not a move at all.
- **The card does not leave its cell while it is held**, so the focused element never unmounts and
  there is nothing to restore focus to after a cancel. The cost is that "which card am I holding"
  and "where would it land" have to be drawn (`.keyboard-held`, `.keyboard-move-target`) and spoken
  (a `role="status"` live region on the board) rather than being visible from the card's position.
- **The announcement is a key and its values, never a sentence** — the activity feed's rule, for the
  same reason: a sentence composed in JavaScript is one the other eight bundles cannot translate.
  `Board.tsx` renders it through `t()`.

Drag payloads are typed through `dataTransfer` MIME types — `application/task`, `application/column`, `application/row` — and `handleDrop` branches on which type is present, with a `taskId`/`columnId` plain-text fallback.

## Native app

**The Android app is the web build, bundled, calling a deployed API.** [Capacitor](https://capacitorjs.com)
puts `dist` in a WebView served from `https://localhost`, so the page has no server of its own and
every relative `/api` URL would land on the device. `VITE_API_ORIGIN` is the fix, and it is applied in
exactly two places: [apiInterceptor.ts](../frontend/src/services/apiInterceptor.ts) prefixes a string
URL that starts with `/api` before it goes to `fetch`, and the two socket classes take
`socketOrigin()` for `/ws`. Services keep writing `/api/...`, so the web build, where the variable is
empty, behaves as it always did and `ClientRoutesExistTest` still reads the same paths. The prefix
is deliberately limited to `/api`: i18next loads `/locales/...` through `fetch` too, and those files
are the app's own.

Three things follow from running in a WebView on another origin.

- **The API has to allow the origin.** `https://localhost` is not in the default
  `security.cors.allowed-origins`, and is not added there, because a default is what every
  deployment inherits. The deployment the app points at lists it in `SECURITY_CORS_ALLOWED_ORIGINS`.
- **A build with no `VITE_API_ORIGIN` is refused** (`vite build --mode mobile`), because an app
  without it would start and fail every request.
- **Android backup is off** (`allowBackup="false"`). Both tokens live in `localStorage`, and a backup
  would copy them to the user's cloud account.

Notifications go through FCM with `@capacitor/push-notifications` (see **Threads, files,
notifications and linking**). The Firebase config, `frontend/android/app/google-services.json`, is
gitignored, and the Gradle build applies the Google services plugin only when the file is there, so
a build without it simply has no notifications. What this does not do yet: a release or signed
build, or an iOS project. `android-ci.yml` builds the debug APK on
changes to the Android project, its config or the frontend dependencies, and checks that the bundle and
the API origin made it in; it is not part of the gate in `kanban-ci.yml`, because a path-filtered
workflow cannot be a required check. `frontend/android` is generated by
`npx cap add android` and kept in the repository, minus the template's example tests, which name a
package this app does not have.

## Auth

JWT bearer tokens, stateless sessions, **fifteen-minute** access-token expiry
(`security.jwt.expiration-time`). `/api/auth/**` (signup, login, verify, resend, forgot-password,
reset-password, refresh, logout), the health/info actuator endpoints, `/ws/**`, the published
contract and the delivery-report webhook are public; everything else — the whole of `/api/**` —
requires authentication. The shell and the bundle are no longer on that list because they are no
longer served here at all; see **Two containers, one origin**. Signup goes through an emailed verification code before login works, and
login can require a Google reCAPTCHA check. **`POST /api/auth/verify` answers with a session**,
the same `LoginResponse` login returns, so a verified account is not left sitting on the
verification form. It answered `204` before, and the client had nothing to act on.

**Verification proves the mailbox, and the password has to be proved alongside it.** The code shows
that the caller reads the mailbox. It does not show that they chose the password on the row, and
until both were checked, anyone could register an address before its owner. A signup for an
address that already had an account returned early, so the owner's own signup changed nothing. The
owner then resent the code and verified, and the account came up with the first registrant's
password and name. The first registrant kept signing in from then on. Measured on the compose stack.
Two rules close it:

- A signup for an address that is **still unverified** replaces the pending password, name and
  locale, and mails a fresh code, so the latest signup wins. A verified address is still left
  alone, and all three cases answer `202` alike, so signup confirms nothing about an address.
- `verify` takes the password with the code, and a wrong one is reported as
  `INVALID_VERIFICATION_CODE`, like a wrong code. That closes the race the first rule leaves: a
  registrant who signs up again between the owner's signup and verify replaces the password, and
  the owner, who never typed that password, cannot complete. They sign up once more and win. The
  client sends the password still in the signup form, so nobody types it twice.

**The verification code is stored hashed, like the reset code.** `users.verification_code` holds a
BCrypt hash of the six digits it mailed, and `verify` checks with `passwordEncoder.matches`. Before,
it held the digits themselves, so anyone who could read that table, from a backup, a dump or a
slow-query log, could verify any pending account. Nothing reads the plain code back from the
database any more. The Cypress seed and `loadtest/seed.mjs` take it from the newest mail the outbox
queued for the address. The outbox keeps every composed mail even with ACS blank, which is how CI
and the compose stack run.

**A code survives five wrong guesses, then it is gone (`V28`).** Six digits are 900,000 values, and
a reset or verification code is reissued on demand, so the rate limiter alone does not protect it:
the per-account bucket is the only thing that does, and anything that skips it leaves only the
per-address bucket, which a pool of a thousand addresses walks through in hours.
`users.password_reset_attempts` and `users.verification_attempts` count wrong guesses, the way
`email_change_attempts` already did; the fifth clears the code, and a new code starts the count at
zero. `resetPassword` is `@Transactional(dontRollbackOn = GlobalException.class)` for the reason
`rotate` is: the count is saved and then the refusal is thrown. A wrong password on `verify` counts
too, since an attacker who signed up for the address knows it. Both read the account through
`findByEmailForUpdate`, a row lock, and `verifyUser` is transactional for it: without the lock,
guesses sent at the same moment each read a count of zero and wrote one, so any number of them
could be tried while the counter said one (`CodeGuessesDatabaseTest`).

A stranger who knows an address can spend its five guesses and void the code. That is accepted:
asking for a new code, or signing up again for an address still awaiting verification, already
replaces it with no guessing at all, and each is limited by the same per-account bucket.

**The rate-limit filter refuses what it cannot read rather than letting it past.** The per-account
bucket keys on the `email` in the body, so the filter has to read the body the way Spring will:
- **Every JSON media type.** Spring's Jackson converter binds `application/*+json` as well as
  `application/json`, so `application/x+json` reached the controller while the filter, which only
  read `application/json`, saw no account. It now parses the type and reads any `+json` subtype.
- **No account, no request.** On a route that names one (login, verify, signup, resend, forgot and
  reset), a body the filter cannot read an address from is a `400 MALFORMED_REQUEST` instead of a
  pass with only the address limit applied. That closes padding: 4 KiB of leading whitespace, or a
  field after `email` that runs past the buffer, used to make the filter's parse fail while Spring
  still bound the full body. The buffer is 16 KiB, well above any real auth body. `refresh` and
  `logout` name no account and pass as before.
- **The decoded path.** The rules are matched on `UrlPathHelper`'s decoded path, because Spring
  routes `/api/auth/%6Cogin` to the login handler; on the raw URI it matched no rule at all.

**A session is a row, not the JWT.** `RefreshToken` (`refresh_tokens`, `V7`) stores a SHA-256
digest of a 256-bit token, never the token, and `RefreshTokenService` is the only thing that reads
it. Login answers with both tokens; `POST /api/auth/refresh` exchanges a refresh token for a new
pair and **spends the one it was given** — presenting an already-rotated token is read as theft and
withdraws every live token the account holds. That withdrawal and the refusal that follows it share
one transaction, so `rotate` is `@Transactional(dontRollbackOn = GlobalException.class)`, the way
`EmailChangeService.confirmChange` keeps its attempt counter. Without it, the refusal rolled the
withdrawal back: the log reported the sessions withdrawn, but every one of them, the thief's
included, could still refresh. `RefreshTokenServiceTest` reads the transaction rule Spring
applies. `POST /api/auth/logout` withdraws one; changing or
resetting a password withdraws them all. Both new routes are public (the caller reaching for
`/refresh` is the one whose access token has just lapsed) and both are on the `CREDENTIALS` rate
limit — `SessionRoutesTest` fails the build if either stops being either. Access tokens stay at
fifteen minutes, but one is no longer good for all of them.

**Signing out everywhere ends what was already issued (`V26`).** Withdrawing every session (a
password change or reset, an email change, a detected token reuse) used to leave the access tokens
working until they expired. Worse, it left an open socket receiving board chat and direct messages
until it closed, which could be days. `RefreshTokenService` now stamps `users.sessions_revoked_at`
whenever it withdraws them all:

- **REST.** `JwtService.isTokenValid` refuses a token issued before the stamp, so the next request
  is a 401. The filter already loads the account on every request, so this costs nothing extra.
- **Sockets.** `StompSessionUsers` records each socket's token issue time at `CONNECT` and compares
  it with the stamp. One query every five seconds covers everyone connected to the replica, and runs
  only while frames flow. A signed-out session's next outbound frame becomes an `ERROR`
  (`SignedOutSessionInterceptor`), and Spring closes the socket after sending one. Its next `SEND`
  or `SUBSCRIBE` is refused the same way. The check reads the message type, not the command: a
  client may send a `MESSAGE` frame, and Spring routes it to the controllers exactly like a `SEND`,
  so a socket that stayed unsubscribed (and so never got an outbound frame to close it) kept
  posting chat as the account. The client answers a
  STOMP error with `renewOrSignOut`: a session that still renews reconnects with its new token, and
  one that was signed out everywhere ends.
- **Same-second issue.** `iat` has whole-second precision, so the comparison truncates the stamp
  to its second. Otherwise the session an email change issues, in the same request as its
  revocation, would be refused at once.

Ending a single device from the device list withdraws its refresh token only; its access token and
socket still last until the token expires.

**A session is also something its owner can see and end (`V9`).** `GET /api/devices` lists
every live token the caller holds and `DELETE /api/devices/{id}` withdraws one — the case
between logout (the session you are holding) and a password change (all of them), which is a device
you no longer have. Both are **authenticated**, which is why they live outside `/auth`, and
`SessionRoutesTest` fails the build if either becomes public; the rate limiter covers the
unauthenticated routes, so neither is on it. A row that is not the caller's live session — unknown
id, somebody else's, already revoked, expired — is one `404 SESSION_NOT_FOUND`, because ids here are
sequential. `V9` adds `ip_address`, `user_agent` (stamped on every issue, so they say where the
session is *now*) and `chain_started_at` (stamped at login and carried forward like
`absolute_expires_at`, because rotation rewrites `issued_at` and "signed in since" is the thing a
person scanning the list is checking). **Which row is "this device" is answered on the client**:
`LoginResponse` carries a `sessionId`, refreshed on every rotation, and the list is matched against
it — marking it server-side would mean the access token carrying its chain, a filter change and a
lookup on every request, for a fact the client was already handed.

**A sign-in replaces the account's live sessions from the same user agent and address.** A browser
that signs in again has already lost its old token (an incognito window, cleared storage, a client
path that forgets without calling `/logout`), so that row could never be renewed or ended from there
and only piled up in the list. It keys on the pair rather than a per-browser id because an id kept
in `localStorage` is lost in exactly those cases. It depends on `ClientIpResolver` answering the
caller's address: at a proxy's address every Chrome on Windows signing in to one account would
replace the others. Renewals replace nothing.

**The refresh token has two deadlines (`V8`).** `expires_at` slides — each rotation issues a
replacement `refresh-expiration-time` (30 days) out, so an account in regular use is never signed
out by it — and `absolute_expires_at` does not: it is stamped at the login that starts the chain
and copied forward unchanged through every rotation, and the effective expiry a check reads is the
earlier of the two. `refresh-absolute-expiration-time` (90 days, and validated at startup to be
≥ the sliding window) is the ceiling the window cannot slide past. It exists for the one theft
revocation cannot catch: a stolen refresh token whose holder rotates it ahead of the real client
is never flagged as reuse, and without a hard ceiling that chain lasts forever. Once the ceiling
passes, `RefreshTokenService.rotate` rejects the chain through the same expiry check that rejects
any lapsed token, and the account signs in again.

**The rate limiter is a burst then a doubling cooldown, not a quota.** `AuthRateLimiter` keys one
escalation per (rule, dimension, key): a key gets its free burst, and after that each attempt sets
the wait for the next one — 15s, 30s, 60s, and so on to a ceiling (5m for `CREDENTIALS`, 15m for
`EMAIL`). It replaced a bucket4j token bucket whose refill made the *first* refusal the worst one:
five signup mails an hour meant the sixth attempt was told to come back in eleven minutes, which
costs an attacker nothing and costs the person who mistyped their address the afternoon. Sustained
abuse converges on the ceiling, a lower long-run rate than the quota allowed, so the change is
kinder at the start and stricter at the end. Three invariants hold it together: escalation is
charged on the way **out**, so a refused attempt changes nothing and hammering neither extends the
wait nor escapes it; a refused attempt still counts as *activity*, so only real quiet (the
per-rule window) forgives a key; and the window must be at least the ceiling, or sitting out the
longest wait would hand the whole burst back.

**The escalation lives in Redis, not process memory (phase 3 of the container split).** Each
(rule, dimension, key) triple is one Redis hash, read, scored and rewritten by
`redis/auth-rate-limit.lua` in a single `EVAL` — the same reason the outbox claim and the deadline
sweep are native SQL rather than JPQL: the atomic unit has to live where the shared state lives, and
Redis running a script to completion before serving anything else on the keyspace is what makes two
replicas hitting the same key at once score it exactly once between them, the way two Caffeine
caches on two pods never could. "Now" is supplied by the caller as an epoch-millisecond `long` —
`AuthRateLimiter` reads `java.time.Clock`, not Redis's own clock — which is what lets a test drive
the escalation without waiting a cooldown out and keeps every replica scoring the same key against
the same reading rather than against its own uptime. `RedisEscalationStore` **fails the attempt
open** on anything Redis-shaped going wrong — an unreachable connection, a script the response
shape does not match — because the limiter is defence in depth, not the control that stops a stolen
password working, and losing the escalation for the length of an outage is a smaller cost than an
outage that also locks every caller out of authentication. `security.rate-limit.redis-host`
defaults to `localhost` (docker-compose and CI both run a plain `redis:7-alpine`); the deployment
points it at an **Azure Managed Redis** instance — Redis Enterprise underneath, and the resource
classic Cache for Redis is retiring in favour of, which this deployment learned the hard way: the
first apply against dev of the classic `azurerm_redis_cache` was refused outright with
`Azure Cache for Redis is retiring, create Azure Managed Redis instance instead` on a subscription
that had never created either kind before. It sits behind the private endpoint the storage account
and Key Vault already have, logged in to as the API's managed identity with an Entra token (access
keys are off, and Jedis renews the token on its pooled connections), on the
smallest SKU (`Balanced_B0`) — deliberate, the same way Basic would have been on a classic cache,
since what it holds is exactly the state the store already fails open on losing.

**Everything else is limited too, in two layers, because until then nothing was.** Measured on the
compose stack before this: one signed-in account spamming `/api/tasks` drove the API container to
four cores at 214 requests a second, all answered 200, and 3 000 requests with no token pinned it
at 100% doing nothing but refusing them. There is no server-side cache of board data, on purpose -
responses are per caller and change on every move, live sync already says when to re-read, and
Postgres sat at 16% while the JVM was at 400%, so caching would only have made the spam cheaper.

- **The edge limits by address** (`limit_req` in the nginx template): 50/s with a burst of 200 on
  `/api/` and `/v3/api-docs`, 5/s on `/ws/`, 20/s on the shell; `/assets/` is immutable and exempt.
  It is what stops a flood that never authenticates before a JVM parses a header. The key is the
  **last** `X-Forwarded-For` entry - the one the Container Apps ingress appends - because the first
  is the client's own text; with no header (compose) it is the socket address. The zones live in
  each nginx process, so at `web_max_replicas = 5` the edge limit is five times what it says, which
  is the accepted cost of a cheap layer. A refusal is `@rate_limited`: `429`, `Retry-After: 1`, the
  application's `{code, message}` body and the security-headers snippet, since Spring never sees it.
- **The API limits by account** (`ApiRateLimitFilter`, after the JWT filter): a token bucket per
  account in the rate limiter's Redis, `redis/api-rate-limit.lua`, 20/s with a burst of 100
  (`security.api-rate-limit.*`). Fleet-wide, since five replicas must not mean five buckets, and by
  account rather than address, so an office behind one NAT does not share one person's allowance. It
  fails open on Redis, like the auth limiter, and counts refusals in `kanban.api.ratelimit.refused`.
  A refused call takes no token, so hammering keeps being refused without lengthening the wait.
  It recognises `/api/` on the decoded path, for the auth limiter's reason: on the raw URI,
  `/%61pi/tasks` reached the tasks handler with no limit at all.
- **Socket sends have a bucket of their own** (`StompSendRateLimiter`, on the inbound channel after
  the destination policy): 5/s with a burst of 20 per account, in the same Redis script. The HTTP
  filter never sees a STOMP frame, so without it one connection could store and broadcast chat
  messages as fast as it could write them. A frame over the budget is dropped and counted in
  `kanban.board.subscription.dropped{reason="rate-limited"}`; `security.api-rate-limit.enabled=false`
  switches this off too.

`EdgeRateLimitTest` pins the edge's side: every proxying location is limited, the key is the last
hop, the 429 carries the headers, and the edge's API rate stays above the per-account one - so a
person meets the fleet-wide limit, with its real `Retry-After`, before the per-replica one.

On the client, [apiInterceptor.ts](../frontend/src/services/apiInterceptor.ts) monkey-patches
`window.fetch` at module load to attach `Authorization`, skipping every URL under `/api/auth/`.
**Everything under that prefix is pre-authentication**, and the server holds it to that:
`AuthRoutesArePublicTest` fails if a route under `/api/auth` is missing from
`PublicPaths.AUTH_ENDPOINTS`, or an entry there sits outside the prefix. The device routes once lived
at `/api/auth/devices` and broke the prefix rule, which the client then patched over with a
hand-kept copy of the public list; moving them to `/api/devices` removed the copy. The server still
permits each public route by name, so a new route under `/auth` is denied until it is listed — the
failure is a red test, never a route that is public by accident. Because it wraps the global, tests and any code path
using `fetch` inherit it. An expired access token now renews rather than redirecting, and an
unexpected 401 is retried once; only a refresh the server refuses ends the session and sends the
browser to `/`. [session.ts](../frontend/src/services/session.ts) owns the three `localStorage` keys
and **serialises renewal through one in-flight promise** — rotation means two concurrent refreshes
would present the same token twice, which the server reads as a stolen chain, so a normal board load
firing a dozen requests at once must make exactly one refresh call.

**That rule holds across tabs, not just within one.** Every tab reads the same `localStorage`, so
two tabs see the token lapse at the same moment, and a board event makes all of them re-read at once.
The promise is per tab, so each tab presented the one refresh token, and the second presentation
read as theft. Once reuse detection actually withdrew sessions, that signed the person out on every
device. `refreshSession` now runs under a Web Lock (`REFRESH_LOCK`) shared by every tab of the
origin. Holding it, the tab re-reads the stored refresh token: if another tab rotated it while this
one waited, it uses that tab's access token and makes no call. If the other tab's renewal was refused
and the session is gone, it ends signed out too, without presenting the spent token. A browser with
no `navigator.locks` falls back to the per-tab promise.

The server guards the same race from its side. `findByTokenHash` takes a `PESSIMISTIC_WRITE` lock on
the token row, so two refreshes that arrive together queue on it. The second finds the token spent
and is treated as reuse. Without the lock, both read it as live and both rotated it. Measured on the
compose stack: ten pairs of simultaneous refreshes all answered 200/200 and left two live sessions
each, a forked chain that reuse detection never sees. A thief who races the real client gets exactly
that fork.

`AuthProvider` listens for `storage` events: when another tab clears the access token, this tab
clears its own state and cached data, and `ProtectedLayout` sends it to `/`. Before, a tab stayed on
the board with no token until its next request failed.

The renewal has to happen **before** the token reaches the server, which is what makes an idle tab
survive: `storeSession` reads `LoginResponse.expiresIn` as the milliseconds it is (it is
`jwtService.getExpirationTime()` unchanged), so `isAccessTokenExpired` trips ~10s early and the
interceptor renews on the next request rather than sending a dead token. Reading it as seconds put
the stored expiry ten days out, so that check never fired and the fifteen-minute token only ever
failed by arriving expired. The reactive path is the backstop for when it still does: a bearer
token the filter cannot parse or verify — expired, tampered, signed with a retired key — is a
`401 INVALID_CREDENTIALS` via `GlobalExceptionHandler.handleInvalidJwt`, not the catch-all 500 it
used to be, so the interceptor's one retry can catch it and `handleGeneric`'s error-level log does
not fire on every lapsed session. Kicking an idle-but-present user to the sign-in screen buys
nothing here — the refresh token is in the same `localStorage` either way — so the client never
does it while a renewal is possible.

CORS allowed origins live in one place — [AllowedOriginsProperties](../backend/src/main/java/pl/myproject/kanbanproject2/config/AllowedOriginsProperties.java), a `@ConfigurationProperties` record bound from `security.cors.allowed-origins` (`SECURITY_CORS_ALLOWED_ORIGINS`, comma-separated), which both [SecurityConfiguration](../backend/src/main/java/pl/myproject/kanbanproject2/config/security/SecurityConfiguration.java) and [WebSocketConfig](../backend/src/main/java/pl/myproject/kanbanproject2/config/websocket/WebSocketConfig.java) read. The two used to hold a copy each and had drifted — the WebSocket list additionally allowed the `http://` variants of `kanbanproject.pl` — which is why the list is single-sourced now, with `AllowedOriginsTest` as the guard. The compiled default is the two HTTPS `kanbanproject.pl` origins plus the local development ones (`http://localhost` on 5173, 5174, 3000, 8080 and 80, `http://127.0.0.1:8080` and `http://app:8080`), so a deployment must always set the variable rather than rely on it. Terraform passes `SECURITY_CORS_ALLOWED_ORIGINS` to the container app, so a new deployment origin is a tfvars change rather than a rebuild.

**The browser is told what this application may load, and the page's policy lives in
[frontend/nginx/security-headers.conf](../frontend/nginx/security-headers.conf).** There are two
policies with two jobs. nginx serves `index.html` and the bundle, so its policy is the one a browser
applies to the document, and it is the only place a new host goes. The API answers JSON and never a
page, and its ingress is internal, so
[SecurityHeaders](../backend/src/main/java/pl/myproject/kanbanproject2/config/security/SecurityHeaders.java)
gives it the policy for a response that should load nothing: `default-src 'none'; frame-ancestors
'none'`, with no Permissions-Policy. The two were once one string kept identical in both files, which
handed the API a loose policy it had no use for and made every new host a two-file change.
Spring Security already sent `nosniff`, `X-Frame-Options: DENY` and a no-store `Cache-Control` by
default; what was missing until now was a `Content-Security-Policy`, which matters here more than
on most applications because one origin serves the bundle, the API and every uploaded attachment —
everything an injected script could reach is same-origin with the token that reaches it. It was
found by reading the OWASP ZAP baseline report `dast.yml` had been filing as a GitHub issue on a
schedule and nobody had opened.

Four things are worth knowing before editing the policy:

- **`script-src` has no `'unsafe-inline'`, and that is the half worth anything.** `index.html`
  carries no inline script and Vite emits the bundle as a hashed module, so `'self'` is enough. The
  two Google hosts are reCAPTCHA — `recaptchaLoader` injects `www.google.com/recaptcha/api.js`,
  which pulls its implementation from `www.gstatic.com`, a host no file in this repository names.
- **`style-src` keeps `'unsafe-inline'`, deliberately.** Removing it means nonces, which means a
  server-rendered shell this application does not have; nginx serves Vite's `index.html` as a
  static file. Injected CSS can restyle a page, not read a token.
- **`Strict-Transport-Security` is written unconditionally, and that is not sloppiness.** Spring
  Security sends it by default and had never sent it once: its default writer is gated on
  `request.isSecure()`, and TLS terminates at the Container Apps ingress, which is declared
  `transport = "http"` — so every request this application has ever served arrived as plain HTTP
  and the default fired on nothing. A default that fires on nothing looks exactly like a default
  that works, which is why it was found by a scanner asking the real hostname rather than by any
  suite here. `SecurityConfiguration` overrides the matcher with `AnyRequestMatcher.INSTANCE`; a
  user agent must ignore an HSTS header received over plain HTTP and the ingress redirects, so
  there is no case where writing it is wrong. **`server.forward-headers-strategy` is the other fix
  and is declined**: it would rewrite `getRemoteAddr()` from `X-Forwarded-For` for the whole
  application, which is exactly the decision `security.rate-limit.trusted-proxy-count` exists to
  make deliberately — `ClientIpResolver` reads that header itself and a count of `0` means *ignore
  it*. `preload` stays off: it is a one-way door and this origin is a subdomain of
  `azurecontainerapps.io`, which this deployment does not own.
- **`Cross-Origin-Embedder-Policy` is declined rather than forgotten**, and `SecurityHeadersTest`
  asserts its absence so that adding it is a deliberate act. `require-corp` buys cross-origin
  isolation — worth having for `SharedArrayBuffer` or high-resolution timers, neither of which this
  application uses — and it would break the reCAPTCHA frame, which carries no CORP header of its own.
- **Two guards, because a CSP does not go wrong on the day it is written.** It goes wrong when
  somebody adds a font. `CspMatchesTheClientTest` reads `frontend/src` and fails when the client
  names an `https://` host the policy does not allow — the same shape as
  `SupportedLocalesMatchClientTest`. `cypress/e2e/security/csp.cy.js` listens for
  `securitypolicyviolation` while a real browser loads the sign-in screen and the board, **with a
  control test that provokes a real violation**, because a listener that cannot fire is otherwise
  indistinguishable from a page that causes none.

One thing about running the e2e suite under it: **Cypress strips six CSP directives from the
responses it proxies** — `script-src`, `script-src-elem`, `default-src`, `form-action`, `child-src`
and `frame-src` — so a suite that passes "with a CSP" is, by default, a suite that ran with the
directives that matter removed. `experimentalCspAllowList` in `cypress.config.js` names all six so
the application under test runs under the real policy. `frame-ancestors` is stripped regardless and
cannot be named there, because the application under test genuinely does run in an iframe; that one
is checked by reading the header instead.

## Live socket

STOMP at `/ws` (the server registers it with SockJS; the client opens the plain WebSocket at
`/ws/websocket` and ships no SockJS code), relayed to a real broker (RabbitMQ, via its STOMP plugin — see
[StompRelayProperties](../backend/src/main/java/pl/myproject/kanbanproject2/config/websocket/StompRelayProperties.java)
and `terraform/modules/broker`) on `/topic` and `/queue`, app prefix `/app`, user prefix `/user`;
`WebSocketAuthInterceptor` authenticates the inbound channel. Board chat was replaced by the
encrypted board channels (see **Encrypted messaging**), which left the client sending nothing over the
socket: every write is a REST call, and `/app` has no handler.

**The page holds one connection, in [liveSocket.ts](../frontend/src/services/liveSocket.ts), and the
board and the messenger both subscribe on it.** It opens with the first user and closes with the last,
so opening the dock costs no second socket, sign-in or broker session. Each user subscribes again
in its `onConnect`, and drops the handles of the connection before without unsubscribing them: a
connection numbers its subscriptions from zero, so an old handle names somebody else's new
subscription. An `ERROR` makes the page renew its session, unless it comes from a connection the page
has already left: RabbitMQ closing its side can reach Spring before the goodbye is done.

**A subscription counts as live only when the broker confirms it.** RabbitMQ takes up to a second to
open one, and a frame published before then never reaches it. Each subscription that matters carries
a `receipt`, and on the `RECEIPT` the board, its open panels, the list of boards and the list of
conversations are read once more. Nothing unsubscribes before it either: Spring handles frames in
parallel, so an `UNSUBSCRIBE` could overtake its `SUBSCRIBE`, and RabbitMQ answers that by closing the
connection for the whole page. Spring's `setPreserveReceiveOrder` would keep the order, but it swallows
what the inbound interceptors throw, so a refused session would stay open.

**What the plaintext chat left behind.** The chat was the one feature
the boards-with-members model never reached until `V18`: its destination was built out of a client
supplied `roomId`, so any string named a topic and an empty one named a global room every account
read. Two rules outlived the code:

- **A user destination is subscribed to without a name.** `/user/queue/conversations` is the whole
  destination: Spring reads the account off the session it authenticated at CONNECT and rewrites the
  subscription to a queue of the session's own. The old client subscribed to
  `/user/{email}/queue/messages`, the *sending* form, which bound to a queue nothing publishes to; the
  broker held the frames with no consumer and **no direct message was delivered for as long as the
  relay had been in place**, with nothing erroring. Neither suite could see it, since Jest asserts a
  subscription was made to a string and the backend suite asserts a send was made.
- **`BoardScopedStompRoutesTest` is `BoardScopedRoutesTest`'s rule one channel over**: every
  `@MessageMapping` handler takes the caller it has to check, and nothing is excused, because the
  channel is authenticated at CONNECT. "CONNECT" means the message type, not the command: STOMP 1.2
  lets a client open with a `STOMP` frame, which Spring and the broker relay accept as a connect.
  There is no handler today; the rule is there for the next one. Handlers never throw: an exception on
  the inbound channel is a closed session.

**The old rows are gone (`V40`).** Nothing had written `chat_messages` since the encrypted board
channels replaced the chat, and the read-only "Earlier messages" view, its endpoints under `/api/chat`
and the nightly prune went with the table.

## Encrypted messaging

The end-to-end encrypted messenger, behind `app.messaging.enabled` (`MESSAGING_ENABLED`, on by
default). Phase 1 is keys and devices; phase 2 is direct messages and groups on `/messages`; phase 3 is
board channels and the dock, which replace the old board chat.

- **The server holds public keys and opaque bytes.** The Ed25519 identity key is generated in the
  browser and reaches the server only sealed: under the PIN exchange below (`identity_pins`), and
  optionally under a recovery key (`identity_keys.wrapped_private`). The server never
  receives the recovery key. New keys contain 52 random base32 symbols (260 bits) as input to HKDF
  for AES-256-GCM. Updated clients also accept previously issued 48-symbol keys (240 bits).
  Older clients need a refresh to enter a new key.
- **The PIN is protected by an attempt limit, not by hardware.** The browser hashes the PIN onto
  P-256 and blinds it; `PinEvaluator` answers with an ECDH under a per-PIN secret derived from
  `MESSAGING_PIN_KEY` (a Key Vault secret, never in the database), encrypted to a one-time ML-KEM key
  from the browser; the browser unblinds, derives the wrapping key and a proof, and the server
  releases the PIN-wrapped key only for the right proof. Every check of a set PIN is charged; ten
  without a correct unlock lock it (`identity_pins.failed_attempts`, an atomic update). A new PIN gets
  a random salt from the server, so answers asked for beforehand fit no PIN. A leaked database or
  backup cannot be brute-forced; whoever runs the server can. That is weaker than the HSM vaults Messenger and
  WhatsApp use, and the setup screen says so. Replacing `MESSAGING_PIN_KEY` invalidates every PIN.
- **A device belongs to a browser, not to a sign-in.** Signing out, session expiry and a password
  change keep it. `refresh_tokens.chain_id` (set at sign-in, copied by every rotation) records which
  sign-in it is attached to, and the browser re-attaches its device after each sign-in and refresh
  (`crypto/attach.ts`). Ending a session from Signed-in devices publishes `SessionEnded`, and
  `CryptoDeviceSessions` revokes that chain's device in the same transaction. "Forget this browser",
  starting over, and 180 days unused also revoke it. `MessagingKeysDatabaseTest` is the specification.
- **The server checks the identity's signature** over every device, PIN wrap and recovery wrap
  (`IdentitySignatures`, one label each, the bytes `crypto/keys.ts` signs), and that a device
  credential names the caller's account.
- **Key packages:** 100 one-time and one last-resort per device, topped up below 20 and capped at
  200, each valid for 90 days.
- **MLS is ts-mls, in a Web Worker.** `crypto/worker.ts` is the only code holding private keys;
  IndexedDB keeps the device's MLS secrets and the identity key sealed under a non-extractable AES
  key, and the page reads only `device-info`. The design named OpenMLS, but nobody publishes a
  maintained WASM build of it; the worker's RPC is the seam a switch would replace. ts-mls imports
  `@noble/hashes` without declaring it and pins `@noble/curves` at 2.0.1, hence both dependencies.

### Post-quantum migration (December 2026)

**Transport.** The web container offers `X25519MLKEM768` first on HTTPS requests to the API's
internal Container Apps ingress. It also sends an X25519 key share and retains OpenSSL's default
groups for other peers. SNI and certificate verification still apply. The API image's Temurin
25.0.5.1 offers the hybrid group by default through JSSE. This covers the client side of pgjdbc
(`DefaultJavaSSLFactory`), TLS-enabled Jedis and the Azure SDK's JDK HTTP client for Blob and ACS.
Each service selects a mutually supported group. CI exercises both shipped clients against
TLS 1.3 origins restricted to hybrid or classical key exchange.
[RFC 10024](https://www.rfc-editor.org/rfc/rfc10024.html) · [OpenSSL group configuration](https://docs.openssl.org/3.5/man3/SSL_CTX_set1_curves/)

Azure terminates public TLS before forwarding HTTP to the web container. On 3 December the
repository's `DEPLOYED_HOSTNAME` returned NXDOMAIN, so the public ingress group and the live
managed-service handshakes remain unverified. From a host with OpenSSL 3.5 or later, the following
reports the protocol and negotiated group for the deployed web hostname. Repeat with
`-groups X25519MLKEM768` to test hybrid-only support. A DNS, connection or certificate error
leaves the group unknown.

```bash
host=$(gh variable get DEPLOYED_HOSTNAME)
openssl s_client -connect "$host:443" -servername "$host" -verify_hostname "$host" \
  -verify_return_error -tls1_3 -groups '*X25519MLKEM768:*X25519:DEFAULT' -brief </dev/null
```

Keep the single dev deployment on Container Apps ingress. Front Door would add a billed edge
and a separate connection to the origin. Revisit it if hybrid key exchange on the browser leg
becomes a requirement and a live probe shows the ingress cannot provide it. The monitoring VM
terminates its own TLS with a private ECDSA CA, separately from the web container's upstream policy.
[Container Apps ingress settings](https://learn.microsoft.com/en-us/azure/container-apps/ingress-how-to) · [Front Door key exchange policy](https://learn.microsoft.com/en-us/azure/frontdoor/tls-key-exchange-policy)

**Monitoring VM.** Ubuntu 24.04's apt nginx (OpenSSL 3.0) cannot offer X25519MLKEM768, so the
`edge_proxy` role runs nginx under podman from the image `frontend/Dockerfile` pins (OpenSSL 3.5),
with `ssl_ecdh_curve X25519MLKEM768:X25519:prime256v1;`. Molecule checks that hybrid-only,
X25519-only and P-256-only clients connect and a secp384r1-only one is refused. The private CA
rolls over through `monitoring_cas`/`monitoring_active_ca`: `MONITORING-CA-CERT` carries every
listed root as one PEM, so the API and Grafana trust both roots during the overlap. The steps are
in [docs/post-quantum/monitoring-vm.md](post-quantum/monitoring-vm.md).

**Messenger.** Two suites are supported: 1 (X25519, AES-128-GCM, Ed25519) and `0x0010` from
[draft-ietf-mls-pq-ciphersuites](https://datatracker.ietf.org/doc/draft-ietf-mls-pq-ciphersuites/)
(ML-KEM-768 + X25519, AES-128-GCM, SHA-256, Ed25519). The X-Wing suites built into ts-mls derive
key pairs differently from the draft, so `frontend/src/crypto/hybridSuite.ts` supplies the suite, and
[interop/openmls](../interop/openmls/README.md) checks it against OpenMLS in both directions.

`key_packages.suite` and `conversations.suite` record the suite. Every browser keeps a stock of
packages for both, and the directory lists the suites a device can join. A group never changes its
suite: moving a conversation means a new MLS group at epoch 0, which members join after reading
what the old one still holds. Clients never step back to a weaker suite, and the server refuses a
request whose suite differs from the conversation's as `STALE_EPOCH`. A request without a suite
counts as suite 1, so clients from before this change keep working in suite 1 conversations and are
never sent a hybrid welcome.

New groups are founded on the hybrid suite when every live device of the members has packages for
it, and on suite 1 otherwise. An existing conversation moves with the first message sent after that
becomes true: the sender's founding commit names the epoch it replaces, and the server swaps the
group in one transaction, only if nothing changed meanwhile and the welcome reaches every live
device. Only a sender moves a conversation, because each attempt uses up a key package per device.
A browser that has not been opened since the hybrid release keeps its conversations on suite 1
until it is opened or expires after 180 days.

The daily `hybrid-mls-watch.yml` workflow comments on #816 for new IETF draft revisions,
the draft becoming an RFC, and stable ts-mls releases that add or renumber PQ suites or mention PQ or
interoperability in release notes, dependency bumps aside. It also flags all stable, non-yanked
crates.io releases of OpenMLS and mls-rs and their respective libcrux and AWS-LC providers for review.
These notifications do not imply interoperability.

Epochs recorded on suite 1 keep their original protection. Signatures inside a group stay Ed25519
until the draft's ML-DSA suites are final; the decision and the measured cost are in
[docs/post-quantum/group-authentication.md](post-quantum/group-authentication.md). Device identity
signatures are hybrid Ed25519 + ML-DSA-65 (below); PIN evaluation (P-256) has no post-quantum
replacement yet, only a smaller exposure.

**Device identity.** Identities are hybrid: an ML-DSA-65 key sits next to the Ed25519 one,
derived from the Ed25519 seed so every existing wrap carries it. Each key signs the pair, and a
hybrid identity's device registrations, PIN wraps and recovery wraps need both signatures, under
v2 labels that name the algorithm. New identities are created hybrid. Existing ones upgrade in place
(`PUT /crypto/identity/ml-dsa`, which signs every live device and revokes nothing), and clients
need a valid ML-DSA signature from a hybrid member's live devices. The cutoff (step 5) waits for
clients to catch up. Details in
[docs/post-quantum/device-identity-migration.md](post-quantum/device-identity-migration.md).

**Other keys.** Terraform generates 64 random alphanumeric characters for JWT signing, then
Base64-encodes them. `JwtService` decodes the value before JJWT enforces its 32-byte HMAC
minimum. Each messenger attachment gets 32 fresh random bytes for AES-256-GCM. Its key travels
inside the MLS message, so attachment confidentiality also depends on the conversation's suite.
Web Push (P-256), FCM service-account assertions (RS256) and keyless image signing depend on
their service providers for a signature or key-exchange migration.

**PIN evaluation.** No production post-quantum OPRF exists yet, so the blinded P-256 evaluator
stays. Version 2 gives each PIN its own scalar and encrypts the answer with ML-KEM-768, so
neither an attacker's own account nor a recording reveals the scalar behind somebody's PIN. A PIN set
with v1 still unlocks, and the browser then saves it again with v2. What remains exposed is in
[docs/post-quantum/pin-evaluation.md](post-quantum/pin-evaluation.md). The daily `pq-oprf-watch.yml` comments on #816 when
a post-quantum OPRF appears in the IETF datatracker.

### Conversations (phase 2)

- **The server orders, the clients encrypt.** `conversations.epoch` admits one commit per epoch:
  `ConversationLocks` refreshes the row under `PESSIMISTIC_WRITE` (a locking query would return the
  copy the membership check already loaded, so two commits could both pass), and application
  messages must name the current epoch. Racing clients get `STALE_EPOCH`, catch up and retry
  (`ConversationsDatabaseTest`). Bodies are opaque; the server keeps them 180 days, as long as an
  unused device lives.
- **Clients keep the MLS roster equal to the membership.** A member change, a new device or a
  revoked one raises `needs_commit`, and messages wait until some member's device commits: it adds
  each live device it is missing (claiming key packages with `FOR UPDATE SKIP LOCKED`) and removes
  every leaf that is not a live device of a member. Epoch 0 means no group yet, and any member's
  device may found it. A committer keeps its next state as pending until the commit is accepted, so
  a second tab adopts it instead of failing to process its own commit.
- **A welcome a device cannot join from releases its claim on the group.** A welcome carries the tree
  as it was at commit time, so it no longer verifies once a member in it has replaced their identity.
  The server recorded the device as a holder when it took the commit, so the client deletes such a
  welcome with `?rejected=true`, which forgets that holder and lets the restart below happen. A
  welcome whose directory cannot be read is kept for the next try.
- **A welcome is stored once for all the devices a commit adds (`V47`).** `mls_welcomes` says who is
  waiting, and `mls_welcome_bodies` holds the content, up to 1 MB, under the commit's
  `(conversation_id, seq)`. `MlsWelcomePrune` deletes the bodies nobody waits for, hourly: a welcome
  can also go by a cascade, and two devices joining at once would each see the other still waiting.
- **A group nobody can reach again restarts.** `conversation_devices` records the committer and every
  welcomed device. When no live device of a current member is left in it (everyone started over, or
  the last holder left), `GroupRestarts` sets the conversation back to epoch 0 under a new group id,
  and the next member's device founds it again. Earlier messages stay unreadable to the new devices.
- **Who sent what is signed inside the message.** ts-mls does not say which leaf sent an
  application message, so each payload carries the sending device's credential and a signature
  under its MLS key, checked against the directory (`GET /conversations/{id}/devices`), where each
  device is signed by its account's identity key.
- **History for newcomers is re-sent by a member's device**, from its local archive, as encrypted
  `history` messages addressed to the new devices: everything since the owner joined for another
  device of a member, and for a new member what the group's setting allows. A member whose identity
  key was replaced (**Start over**) after joining counts as neither: nothing is re-sent, because the
  reset promises that old history stays unreadable. The server never holds
  history it could read.
- **Strangers arrive as requests.** Anyone reachable by exact email (`POST /conversations/lookup`, the
  address in the body so it never reaches a URL; rate limited like sign-in) can be messaged; non-peers join as `REQUEST`, and a blocked person gets the
  answer an unknown account gets. Blocking removes the direct conversation.
- **Trust.** `key_log` appends every identity and device change per account, each entry hashing the
  previous one. Clients pin the last hash they saw and turn changes into notices: a changed
  security code (60 digits, the same on both sides) is a warning, a new device a calm note.
- **One tree over every key log.** A job (every minute) gives each new `key_log` entry a leaf in a single
  append-only Merkle tree (RFC 6962 hashing: `0x00` for leaves, `0x01` for inner nodes) and signs the
  head, the tree size and root, with an Ed25519 and an ML-DSA-65 key derived from `MESSAGING_LOG_KEY`.
  `GET /crypto/log/head`, `/consistency?from=&to=` and `/keys` serve the heads and proofs, and
  `GET /crypto/users/{id}/key-log` adds a leaf index and an inclusion proof to each entry the newest head
  covers. A leaf is the account id and the entry hash, kept in `log_leaves`, so deleting an account never
  changes the tree. Without the secret the tree still grows but no head is signed.
- **Clients check the tree.** A device checks the open conversation when it is opened, when its epoch
  changes and on a `MEMBERS` frame; new messages alone repeat the check at most once a minute, since it
  reads one key log per member. Each check fetches the head and the log keys, and `checkLog` in the
  crypto worker trusts the first head and log key it sees, then requires every later head to carry both
  signatures from that key, to extend the stored head through a consistency proof, and every key log
  entry it received under that head to have a valid inclusion proof. Any failure raises one `log-forked`
  notice per distinct bad head. A head the server has not published yet, a failed fetch or a missing proof
  is not a failure: nothing is flagged and the stored head stays where it was. The log key is pinned on
  first use, so rotating `MESSAGING_LOG_KEY` shows up as `log-forked` on every device until it is cleared.
- **Gossip and the witness.** Every message a device sends carries the newest log head it has verified
  (`lh`: size and root) inside the signed, encrypted payload. A receiver that holds a head of the same
  size with another root raises `log-forked` at once. A claim of another size is kept (one per sender,
  at most eight) until the next verified head, then checked against it with a consistency proof from the
  claim's size, so a server that showed two groups two histories cannot keep both. The scheduled
  workflow `key-log-witness.yml` logs in as a dedicated account every 30 minutes, checks that each head
  extends the last one it recorded, and appends it to `heads.jsonl` on the `key-log-heads` branch; a
  fork fails the job and opens the sweep alarm. It does nothing until the repository variable
  `KEY_LOG_URL` is set, and needs the secrets `KEY_LOG_WITNESS_EMAIL` and `KEY_LOG_WITNESS_PASSWORD`.
- **Pause and owner monitoring.** A fresh fork (a head, consistency or inclusion proof that fails, or a
  gossiped head that contradicts the device's own) sets `log:paused` in the crypto worker; the messenger
  then refuses every send with `LOG_UNVERIFIED` and the thread shows "Can't verify contact keys right
  now" with a "Send anyway" button, which clears the flag until the next new fork. A failed fetch or a
  missing proof never pauses. `checkOwnLog` follows the account's own key log from the position this
  browser last saw: a new `IDENTITY` entry other than this browser's identity key raises `own-key-added`,
  a new `DEVICE_ADDED` other than this browser's device raises `own-device-added`, and a broken chain
  raises `log-rewritten`. The first check on a browser only records the position.
- **Receipts are always on.** Each member has a delivered and a read position (`POST
  /conversations/{id}/delivered` and `/read`, both only moving forward), shared with the other
  members. A device syncs conversations with news in the background and reports what it decrypted.
  Your message shows sent, delivered or read by the lowest position among the people who were there
  when it was sent. Only an author sees that, so the live frame goes to the authors of the messages the
  position just passed, and for a read to the reader's own devices, whose unread count changed.
  Telling every member made one message in a group of 20 about 780 frames.
- **Typing goes over REST**, `POST /conversations/{id}/typing`, relayed as a frame and never stored.
  Every frame on `/user/queue/conversations` is `{type, conversationId, seq, userId}`.
- **The conversation list is loaded once and then kept up by those frames.** `listUpdates.ts` applies a
  message, or your own delivered or read position, to the cached list. Every load returns all members of
  all conversations, and it used to run two or three times per message for everyone in the chat. The list
  is loaded again when a frame does not fit (a skipped `seq`, an unknown chat or author, a load already
  under way), for `COMMIT` and `MEMBERS`, on reconnecting, and with the first news after five minutes,
  because a changed name or avatar is announced by nothing.

### Board channels (phase 3)

- **A board has one channel, and the board's roster is the channel's roster.** `conversations.board_id`
  (unique, `ON DELETE CASCADE`) marks the channel of a board and `kind` is `BOARD`. `BoardService`
  publishes `BoardRosterChanged` after a board is created, claimed, renamed or has a member added,
  removed or forgotten, and `BoardDeleting` before it is deleted; `BoardChannels` listens in the same
  transaction and seats exactly `Board.everyone()`: the owner as `ADMIN`, board viewers as `VIEWER`,
  everyone else as `MEMBER`. A removed person loses the seat in the transaction that removed them, so
  the fan-out to them stops at once, and the channel is marked `needs_commit`: the clients, as in a
  group, add and remove devices to match. Channels exist whether or not messaging is enabled, so
  switching it on needs no backfill; `V33` gave every existing board one.
- **No external proposals.** The design had the server post MLS Add and Remove proposals. Phase 2
  already keeps the MLS roster equal to the membership from the clients' side (`needs_commit` plus the
  plan each device computes from the directory), so board channels reuse that path and the server never
  authors an MLS message.
- **Posting is a write to the board.** `MessageDeliveryService.post` calls `BoardService.requireWritable`
  for a channel (`WriteAccessCoverageTest`), so a viewer is refused with `VIEWER_READ_ONLY`, the
  refusal every other board write gives, and the `VIEWER` seat only tells the client to show a note
  instead of a composer. Commits are open to every member, viewers included: adding a new device of a
  member is housekeeping, and a channel whose only online member is a viewer should still advance.
- **Nobody edits the roster by hand.** Adding, removing, promoting and leaving answer `400` for a
  channel, a channel cannot be created through `POST /conversations`, and `whoCanAdd` is not a setting
  of it. The owner (the `ADMIN` seat) sets how much history newcomers see; anyone else gets
  `NOT_BOARD_OWNER`.
- **A channel has no creator.** `conversations.created_by` is null for a board channel. Account
  deletion publishes the board events before it removes the user, and a managed `Conversation` whose
  `createdBy` is the user being deleted makes Hibernate throw at flush, which a locking `GroupRestarts`
  would have loaded. `ConversationService.forgetAccount` treats a channel as a leaver's seat only: it
  never promotes a successor (the board's new owner does that through the same event) and never deletes
  the channel because it is empty (deleting the board does).
- **The dock is the channel plus the last two conversations.** `MessageDock` replaces `Chat.tsx`: the
  toggle carries the unread count, the first tab is the channel of the board on screen, and an
  unset-up browser sees the same gate as `/messages`. `MessagesProvider` now lives in
  `ProtectedLayout` (through `MessagingLayer`), switched on by `enabled`, so delivery receipts and the
  unread count work on every page and the provider survives navigation; it must always be mounted,
  because mounting it only once keys are ready would remount the whole page under it.

### Threads, files, notifications and linking (phase 4)

- **Threads, mentions and the timer are fields of the signed payload.** A `text` payload may carry
  `thread` (the id of the first message), `mentions` (user ids) and `ttl` (seconds). Nothing about them
  is visible to the server. A reply whose first message is missing from the archive stays in the main
  list rather than vanishing. Mentions are found by matching `@Name` against the chat's members when the
  message is sent, so a name typed without picking it still counts, and a text is only highlighted for
  the people its `mentions` list names.
- **Disappearing messages are enforced twice.** `conversations.disappear_after_seconds` (V34; zero or
  null means never) is the one setting the server knows. `MessageDeliveryService.post` sets the stored
  ciphertext's `expires_at` to `min(retention, now + timer)`, so the nightly prune deletes it, and the
  sender stamps `ttl` on the payload so every client removes its own decrypted copy: a message that
  arrives already expired is never stored, an archive read purges what has lapsed, and the open thread
  drops it on a timer. Groups and board channels let an admin set it; in a direct chat either person may,
  and nothing else of a direct chat is a setting. It applies to messages sent after it is changed.
- **Search is local.** `engine.search` decrypts the archive of the conversations it is given inside the
  worker and compares text and file names with case and accents folded. The server never sees a query.
- **A file is sealed in the browser before it is uploaded.** `crypto/attachments.ts` encrypts it with a
  fresh AES-GCM key, `POST /conversations/{id}/blobs` stores the ciphertext (V35, `message_blobs`) and
  the key, name, type and size travel inside the MLS message as a `FileRef`. The server stores opaque bytes
  under `messages/<conversation>/<uuid>`, writes the blob before the row and removes it again if the row
  fails, and `MessageBlobs` is the `BlobOwner` that lets the orphan sweep reclaim anything left over. A
  blob expires with the same rule as a message (`MessageBlobPrune`), and uploading into a board channel is a
  write to the board. The multipart limit is 10 MB for the ciphertext, so the client allows 9 MB of file.
  Deleting a message drops its `FileRef`s, but the stored ciphertext lives until it expires.
- **Linking a browser needs no PIN.** `V36` adds `device_links`: the new browser makes an ephemeral P-256
  key and a random 32-byte pre-shared key (PSK), posts only the public key, and shows
  `v2.id.publicKey.secret` as a QR address ending in `/link#...` or as text. The approving device
  seals its identity with HPKE in PSK mode (DHKEM-P256, HKDF-SHA256, AES-256-GCM), using the
  link ID as the PSK identifier. Recorded server traffic still requires the PSK to decrypt even if
  P-256 is later broken. Anyone who also records the QR code obtains that PSK. Updated browsers
  can approve legacy 16-byte-secret codes. To approve a v2 code, refresh the approving browser.
  [RFC 9180, section 9.1.1](https://www.rfc-editor.org/rfc/rfc9180.html#section-9.1.1)
  A link lives five minutes, an account has one at a time, and it is answered
  once. The camera stays off in `Permissions-Policy`, which is why the approving side takes a pasted code
  or the `/link` page rather than scanning in the app.
- **Notifications carry two ids.** `PushQueue` runs inside `post`: for each active, unmuted member other
  than the sender it upserts one `push_outbox` row per registered endpoint and conversation (V37), so a
  burst collapses into one row holding the newest `seq`. `PushRelay` claims due rows with
  `FOR UPDATE SKIP LOCKED` on `PushOutboxClaimer`, a separate bean, leases them, sends outside any
  transaction and deletes what was delivered. A gone endpoint (404 or 410, `UNREGISTERED`) is deleted, any
  other failure retries with a doubling wait and is dropped after five (`PUSH_DEAD_LETTER` in the log).
  Web Push is RFC 8291 with a VAPID JWT, written with the JDK's own crypto; the payload is `{c, s}`. FCM
  gets an OAuth token from the service-account key, caches it, and sends the ids as data plus a
  notification whose text is an Android string resource, so the server holds no wording. The app cannot
  decrypt while it is closed (the keys live in the WebView's storage), so a notification says only that
  there is a new message.
- **Only real push services are ever called.** The endpoint URL comes from the browser, so `PushService`
  accepts only https on port 443 under `fcm.googleapis.com`, `android.googleapis.com`,
  `push.services.mozilla.com`, `push.apple.com` and `notify.windows.com`. Without that list a user could make the
  server request any address. A new browser vendor's push service goes into `PUSH_SERVICES` with a test.
- **Configuration.** `VAPID_PUBLIC_KEY`, `VAPID_PRIVATE_KEY`, `VAPID_SUBJECT` and `FCM_CREDENTIALS` are
  empty by default, and an empty value turns that kind off: nothing is queued and `/push/config` offers
  nothing. They are kept in step across `application.properties`, compose, `.env.example` and the
  container-app module; the private key and the FCM key are Key Vault secrets, written only when set.
  The web worker is `public/push-sw.js`, a plain file so it needs no build step and no CSP change; it
  gets its translated notice through its own URL and shows nothing while a window of the app is in front.

### The web bundle is attested (phase 5)

The keys never leave the browser, so the trust a user places in the messenger is the JavaScript the
server hands them. Kanban CD therefore hashes every file of the `kanbanproject-web` image
(`/usr/share/nginx/html`) and attaches the list to the image's digest as a cosign attestation of type
`https://kanbanproject.pl/attestations/web-bundle/v1`, signed keyless from `kanban-cd.yml` on `main`
like the image itself. `release-images.yml` refuses to tag a release whose web image has no such
attestation. `.github/scripts/verify-web-bundle.sh SITE_URL IMAGE@sha256:...` checks the attestation
against that identity and compares each file the site serves with the signed hash.

What it covers and what it does not: it proves a site serves what CI built, to someone who runs the
check. It does not stop a server from serving other code to someone who never does, and a browser does
not run it for them; Subresource Integrity on the entry scripts was left out because the hashed chunk
names make the hash of `index.html` the only fixed reference, and that file is itself in the list.
Closing that gap means a client that verifies itself, which a web app cannot do alone.

## Live board sync

A board is the same board for everybody on it, so a change one person makes appears on the others'
screens without a reload. The server announces it on **`/topic/boards.{id}`** — a dot, not a slash:
the STOMP broker relay forwards the destination to RabbitMQ's STOMP plugin as-is, and RabbitMQ
parses everything after `/topic/` as one AMQP routing key, refusing the whole destination the
moment it contains a further `/` — and the client re-reads; `board/event/` holds the publisher,
`config/websocket/BoardSubscriptionInterceptor` holds the check on who may listen, and
[boardEvents.ts](../frontend/src/services/boardEvents.ts) holds the client's subscriptions.

Six decisions carry it, and none of them is visible from the destination name:

- **The frame carries a kind and a board id, never the thing that changed.** A STOMP topic has no
  per-subscriber filtering - every subscriber of a destination gets every frame - so whatever is in
  the payload is readable by everyone on it, and keeping it to `{type, boardId}` means the
  subscription check is the only thing that has to be right rather than the payload as well. The
  second reason is drift: a DTO published here would be a second copy of the read model, free to
  disagree with what `GET /api/tasks` returns. A kind says "re-read", and the re-read goes back
  through the route that already decides what this caller may see.
- **It carries no actor either**, so nobody can filter out "their own" event. An account is not a
  client: the same account in a second tab is a different screen that does need the frame. The
  duplicate read is made cheap by coalescing instead, which is right in both cases.
- **A subscription is authorised, because the broker does not do it.** RabbitMQ's STOMP plugin
  relays frames; it has no notion of a board and cannot tell one destination from another that is
  wider or narrower, so `WebSocketAuthInterceptor` answering whether a caller is anybody is not
  enough on its own — without `BoardSubscriptionInterceptor` a subscriber holding any valid token
  could sit on any board's topic. It asks `BoardService.requireVisible`, so "may this caller see
  this board" is answered in the one place the REST routes answer it. **Order is load-bearing**: the
  authentication interceptor runs first, because it is what puts the principal on the session.
- **Which destinations a client may name at all is an allowlist, `StompDestinationPolicy`.** The
  board check above only reads destinations that start with `/topic/boards.`, and two holes sat
  beside it. A `SUBSCRIBE` to `/topic/#` or `/topic/*.*.chat` is a RabbitMQ wildcard binding across
  every board's routing key, and it passed untouched because it does not start with the board
  prefix: on the compose stack one account read another board's chat through it. A `SEND` to a
  broker destination (`/topic/boards.{id}.chat`, `/user/{email}/queue/messages`) is relayed
  straight to RabbitMQ and never reaches a controller, so any signed-in account could post into any
  board's chat or anyone's inbox under any sender name, skipping the membership, write-access and
  length checks of the controller that was meant to see it. Now a `SEND` must name `/app/**`, and a `SUBSCRIBE` must be one
  of the three shapes the client uses: `/topic/boards.{id}`, `/user/queue/boards` and
  `/user/queue/conversations`. Anything else is dropped the way a refused
  subscription is, and it is counted on the same meter under the reasons `unlisted-send` and
  `unlisted-subscribe`. A command only a server sends (`CONNECTED`, `MESSAGE`, `RECEIPT`, `ERROR`)
  is dropped under `server-command`: Spring decodes a client's `MESSAGE` frame and hands it to the
  `@MessageMapping` handlers as if it were a `SEND`, so a check keyed on `SEND` alone could be
  walked around by changing one word. `StompDestinationsMatchTheClientTest` reads the client's `subscribe(...)`
  and `destination:` literals, so a client destination the server would drop fails the build
  instead of becoming a screen that never updates.
- **A subscription is checked again on the way out, because access can end while it is open.**
  The board check runs once, at `SUBSCRIBE`, and RabbitMQ keeps relaying to the subscription after
  that. A member removed from a board, or everyone on a board that was deleted, went on receiving
  its chat and its live-sync frames until the socket closed. `BoardFrameAccessInterceptor` sits on
  the client *outbound* channel and asks `BoardViewers` before a board frame is written to a
  session. It is dropped, not refused, for the reason a refused subscription is.
  `StompSessionUsers` records each session's user at `CONNECT`, and `BoardViewers` keeps who may see
  a board for five seconds (`RECHECK_AFTER`), so a busy board costs one query every five seconds
  however many people have it open, and access ends at most five seconds after the removal. An
  accepted subscription adds its user to that list, or somebody who has just joined would get
  nothing until it is read again. Each replica holds only its own sessions, which is all it needs: a socket's frames
  leave through the replica that holds it.
- **A change to the boards themselves goes to each person, not to the board.** A rename, a deletion,
  a member joining or leaving, or an ownership handoff changes what people see in their board list,
  and the board's topic is the wrong place to say so. The check above withholds its frames from the
  person who was just removed, and from everyone once the board is deleted. So `BoardService`
  publishes `BoardsChanged` with everyone the change touches, the removed member included, and
  `BoardEventPublisher` sends each of them a `{type: "BOARDS"}` notice on `/user/queue/boards`
  after the commit. It is an application event rather than a call, because `BoardService` cannot
  depend on the publisher: the socket configuration already depends on `BoardService` through the
  subscription check, and the direct call is a cycle Spring refuses at startup. An invitation
  notifies the invitee too, if the address has an account, and so does revoking one. The notice
  names no board, so the client re-reads its boards and invitations and then decides about the
  open board. If it is gone, the client moves to another and says so
  (`notifications.boardNoLongerAvailable`) without re-reading the old one, which would answer 404
  and flash the error screen. If its entry in the list changed, the client re-reads it, because
  removing a member unassigns their cards with no event on the board's topic. Otherwise it leaves
  it alone.
- **A refused subscription is dropped, not refused out loud**, which is the 404-not-403 rule kept in
  the one form STOMP allows. Throwing is the obvious thing and is worse twice over: Spring turns an
  exception on the inbound channel into an ERROR frame and *closes the session*, so a member removed
  from a board while watching it would reconnect, resubscribe, be closed, and do it again every five
  seconds — and the refusal itself tells a caller the board is real. Returning `null` from `preSend`
  discards the frame: the connection survives with its other subscriptions intact, and a board the
  caller may not see looks exactly like a board where nothing is happening. The cost is that a
  misconfiguration here would look like a feature that quietly does nothing, so every drop is logged
  at WARN and that log is the diagnosis path.
- **The frame is sent after the commit, and that is correctness.** Published inside the transaction,
  it can reach a subscriber whose re-read then beats the commit and returns the state from *before*
  the change - leaving that client permanently stale, because it has spent its only notification.
  The same ordering means a rolled-back transaction announces nothing.
- **One frame per board per kind per transaction.** Reordering a cell of twelve cards saves twelve
  tasks and needs one re-read, so the events are collected against the transaction and sent once;
  the client then coalesces a burst into one fetch (`LIVE_REFRESH_WINDOW_MS`). Otherwise the
  busiest gesture on the board would be the noisiest thing on the wire.
- **It rides the page's one connection, and that connection belongs to no panel.** The old
  `ChatContext` connected when somebody opened the chat panel and disconnected when they closed it,
  so a board riding that connection would have stopped updating the moment anyone tidied their
  screen. `liveSocket.ts` opens with its first subscriber and closes with its last, and the board is
  a subscriber for as long as it is on screen (see **Live socket**). It renews its
  token in `beforeConnect` rather than in the constructor, because the CONNECT frame is the only
  place the fifteen-minute token is checked and a socket that drops an hour later would otherwise
  retry with a dead token every five seconds forever.

**A mutation that forgets to announce is silent**: the row is written, the response is right, every
unit test passes, and only somebody *else's* screen is wrong. So `TaskService`, `ColumnService`,
`RowService` and `SubTaskService` each funnel their save-and-map through a private
`saveAndAnnounce`, and `BoardEventCoverageTest` reads their source and fails the build when a
save-and-map appears outside it - turning "somebody forgot a line" into "somebody wrote a different
method call", which is a thing a check can see. Deletes map nothing, so they are named in that guard
separately, and so are `TaskAttachmentService`'s upload and delete, which are not that shape.

**A subtask is a card change, and that is why `TaskDto` carries `openSubtasks`.** `SubTaskService`
was the one writer left out of the list above: each card worked out its "unfinished
subtasks" warning with a fetch of its own on mount and never again, so somebody else ticking the
last subtask left the warning on every other screen until a reload. The count now rides on the task
listing, a subtask write announces `SUBTASKS`, and the client answers that with the same
`refreshTasks()` a `TASKS` frame gets - which also retired one request per card on every board load.
Attachments are the other shape: only the open task panel shows them, so `ATTACHMENTS` takes no
board read at all and invalidates the `['attachments']` queries, exactly as `COMMENTS` invalidates
`['comments']`. A subtask frame invalidates `['subtasks']` too, because the panel's own subtask
list is not something any task read reaches. Only a query somebody is looking at re-reads at once;
the rest are marked stale and read again when their panel next opens.

**The cross-replica half is tested by a spec that needs two replicas to exist.**
`cypress/replicas/cross-replica-sync.cy.js` opens the board through nginx — whose upstream is the
compose service `app` and which has never heard of `app2` — so the document's WebSocket,
its CONNECT and its SUBSCRIBE are all held by one replica, and then makes every change against the
*other* replica's own port. A card that appears crossed two JVMs and the broker between them;
there is no path that does not. It is outside Cypress's default `specPattern` rather than skipped
when a second replica is missing, because a spec that quietly does nothing is the failure
`external-scan.yml` spent a month being — `npm run cypress:run:replicas` runs it and
`kanban-ci.yml`'s e2e job runs that as a step of its own. What would silently turn it back into a
same-replica test is its address drifting onto `app`'s published port, one digit away;
`CrossReplicaStackTest` reads the compose file, the spec, `package.json` and the workflow and fails
the build when any of the four stop agreeing.

There is deliberately **no toast** for a remote change: a card moving under somebody is worth
showing and not worth interrupting them over, and `/activity` is the screen that answers who did it.

## Configuration and secrets

`application.properties` resolves everything from environment variables and imports `optional:file:.env[.properties]`, so a `.env` in the backend working directory supplies local values (template: `backend/.env.example`). The `--migrate-only` path reads it the same way, because `DatabaseMigration` is a Spring application too. A real environment variable outranks a `.env` entry of the same name. The file is parsed as `.properties`, not dotenv syntax: no `export` prefix and no surrounding quotes. Only names that `application.properties` references as a placeholder are read from it: a `@ConfigurationProperties` field with no placeholder line binds by relaxed binding alone, which maps real environment variables and not the keys of an imported file, so a `.env` entry for it is ignored. `.env` files are gitignored.

**Configuration is audited at build time, in both directions (`ConfigurationTest`).** Environment
variables are the one coupling in this repo with no compiler on either side: a variable the
application requires and an environment never sets is a container that will not start, and a secret
an environment supplies that nothing reads is a lie that survives every build. Both have happened
here - the `SPRING-MAIL-*` Key Vault secrets outlived the code that read them by two revisions,
and `CAPTCHA_SECRET` reached a verifier that did not exist. The test reads four
files and compares them: the `${VAR}` placeholders in `application.properties`, the
`@ConfigurationProperties` records, `docker-compose.yml` and
`terraform/modules/api_app/main.tf`.

Two things about it are worth knowing before adding a variable:

- **A variable can be read without appearing in `application.properties`.** Relaxed binding means
  `SECURITY_RATE_LIMIT_TRUSTED_PROXY_COUNT` reaches `AuthRateLimitProperties.trustedProxyCount`
  with nothing in between, which is how Terraform sets it. The test derives those names by
  reflection over the five records in `BOUND_PROPERTIES`; a record that is added and not listed
  there has its variables reported as dead configuration.
- **The `env` blocks in the container-app module are the audited list, not the Key Vault secret
  names.** A secret may exist in the vault without being passed to the app - that is what a rename
  in flight looks like - so the check is on what the container is handed.

**Mail goes out over the Azure Communication Services Email API, not SMTP.** [EmailConfiguration](../backend/src/main/java/pl/myproject/kanbanproject2/config/EmailConfiguration.java) builds an `AcsEmailSender` from `app.mail.*` — a connection string and a MailFrom address the linked domain actually has. There is no `spring-boot-starter-mail` and no `jakarta.mail` on the classpath; the `PersistentSmtpMailSender` that used to hold one Gmail connection open, ping it every four minutes and tell a dropped link from a rejected message is gone, and so is every knob that tuned it. The deployment is on Azure, a personal Gmail account is not a sending quota to build on, and an HTTPS request has no session to keep alive.

Three things about it are load-bearing:

- **`EmailService` composes, `EmailSender` transports.** Callers name a message — `sendVerificationCode`, `sendPasswordResetCode`, `sendTaskOverdue` — and `MailTemplates` writes it; they no longer assemble HTML themselves, which is what three near-identical copies of the same markup used to mean. Every message is an `EmailMessage` carrying **both** an HTML and a plain-text body, because a `text/plain` alternative part that is optional is one that gets left out; everything interpolated goes through one escape, including values that cannot currently contain markup. The wording lives in `backend/src/main/resources/mail/messages*.properties`, **one bundle per locale**, and every method on `EmailService` takes the recipient's `Locale` — see the i18n section. Callers see `EmailService` and an `EmailDeliveryException`; which provider carries the message is behind the interface. That seam is where the queue went: `OutboxEmailSender` is `@Primary` and writes a row, `EmailConfiguration` now builds the transport under the bean name `mailTransport`, and `OutboxRelay` is the only thing that asks for it by name. `OutboxWiringTest` fails the build if either annotation goes — two `EmailSender` beans with no primary is a context that does not start, and a swap would have the relay posting rows into the queue it is meant to drain.
- **`beginSend` has already posted by the time it returns.** The returned `SyncPoller` is dropped on purpose: `SyncOverAsyncPoller` runs its activation — the POST — inside its own constructor, so the message is with Azure and anything it objected to has already been thrown. Polling further would wait on *delivery*, which no request has any use for. The cost is that a message accepted and bounced later is reported nowhere; a delivery-report subscription on the resource is what would surface it, and there is not one yet. `AcsEmailSenderTest` drives the real SDK over a fake transport and fails if activation ever stops being eager.
- **The Netty transport is excluded in favour of `azure-core-http-jdk-httpclient`.** The SDK finds its HTTP client through a `ServiceLoader` at runtime, so nothing about that choice is visible to the compiler — `AzureTransportTest` asserts the resolved client is the JDK one and that Netty is not on the classpath at all. Versions come from the `azure-sdk-bom`; do not pin the Azure artifacts by hand.

With no connection string the bean is a `DisabledEmailSender`: the app starts and drops messages instead of refusing to boot, which is what lets CI and a fresh clone run without an Azure account. Nothing about a dropped message is logged — subjects carry task titles and bodies carry live verification codes, and the last rewrite of this configuration happened because `mail.debug` had been left on and was writing the SMTP dialogue to the application log. The startup warning naming the missing properties is the only signal, deliberately.

**Terraform owns the ACS resource and reads its secret.** `terraform/modules/mail` manages the Communication Services resource, the email service, its Azure-managed `*.azurecomm.net` domain and the link between them (dev's were made by hand and adopted with `import` blocks). Terraform reads the connection string and the `DoNotReply@` sender address from them, writes the `ACS-EMAIL-CONNECTION-STRING` Key Vault secret and passes `ACS_EMAIL_CONNECTION_STRING` / `ACS_EMAIL_SENDER_ADDRESS` to the container app, so nothing about mail is pasted into a tfvars file. With the `acs` variable unset, the app boots with mail disabled rather than failing.

**Mail is enqueued, not sent, on the request thread (`V10`).** `email_outbox` holds one composed
message per row — both bodies, exactly as `MailTemplates` built them, because re-running the template
at send time would mail a wording change to somebody who was queued before it. The row is written in
the caller's transaction, which is why `signup` and `resendVerificationCode` are now `@Transactional`
and save the account **before** the message rather than after: an account and the mail announcing it
either commit together or neither happens. Writing to Service Bus instead would not have that
property — a queue is a second system too, and an enqueue after the commit is lost if the process
dies in between; the outbox is what makes a later Service Bus hop safe rather than what it replaces.

`OutboxRelay` runs every 60 seconds beside the deadline sweep, takes the 50 oldest due rows, and
posts them one at a time. It is deliberately **not** transactional: a transaction around the loop
would hold a connection across fifty HTTPS round trips and roll back the record of forty-nine sent
messages because the fiftieth was refused. A refusal waits — one minute, doubling — and after five
attempts the row is `FAILED`, which is the dead letter. With
no mail account configured the relay marks rows `DROPPED` rather than `SENT`, via
`EmailSender.deliversMessages()` — the one table whose job is to be truthful about mail must not
claim a fresh clone sent anything.

**A row is claimed before it is posted, so a second relay cannot post it too.** `OutboxClaimer`
selects `FOR UPDATE SKIP LOCKED` and marks the batch `SENDING` in one short transaction that
commits before any HTTPS call; the relay then posts outside it, exactly as before. Four things
carry it, and none is visible from the query alone:

- **The lock partitions the batch; the status keeps the partition.** A row lock lives only as long
  as its transaction, and that transaction cannot last as long as the send — which is the same
  reason the relay is not transactional. So the lock is what makes two simultaneous selects
  disjoint, and `SENDING` is what keeps them disjoint afterwards, because the claim query asks only
  for `PENDING`. `SKIP LOCKED` rather than a plain `FOR UPDATE` because the second relay should
  take the *next* fifty rows, not block behind the first and drain the queue at one replica's
  speed however many are running.
- **The claim is its own bean because Spring's transactions are proxies.** A `@Transactional`
  private method of `OutboxRelay` would be called on `this`, run with no transaction at all, and
  read perfectly — which is the failure it exists to prevent, since the lock would then be released
  before `SENDING` was written. `OutboxClaimQueryTest` asserts the annotation and that the methods
  are `public`, because `@Transactional` on a package-private method is ignored without a word.
- **A claim carries a lease, in `next_attempt_at`.** A relay killed mid-batch leaves rows nothing
  intends to post; ten minutes later the next pass takes them back to `PENDING` and says so at
  WARN. The lease is not a timeout on one send — every row in a batch is claimed at the same
  instant and the fiftieth is posted last. Reclaiming **charges an attempt**, which is the only
  thing bounding a message whose own content kills the relay: five lapsed claims make it a dead
  letter carrying the same `MAIL_DEAD_LETTER` marker as a refusal.
- **It is at-least-once, deliberately.** A row already posted when the process died is posted again
  after its lease lapses. The other ordering — mark sent, then send — trades that duplicate for a
  verification code nobody ever receives, and a code arriving twice is the better failure.

The query is native, and that costs something worth naming: `QueryStringsResolveTest` compiles the
hand-written *HQL* and skips native queries, so nothing but a database checks this string.
`@Lock(PESSIMISTIC_WRITE)` with a `jakarta.persistence.lock.timeout` hint of `-2` is the portable
spelling and fails worse — a hint the provider does not honour is dropped silently, leaving a
blocking `FOR UPDATE` that looks identical until two replicas run. `OutboxClaimQueryTest` pins the
clause instead.

`MailHealthIndicator` gained a `sending` detail with it: a claimed row is no longer `PENDING`, so
without it a queue being worked reads as a queue that is empty, and a relay killed mid-batch reads
as nothing at all until the lease lapses.

The other constraints named here when this paragraph was written are addressed now too: the
deadline sweep claims its own rows the same way, `AuthRateLimiter`'s escalation lives in Redis
rather than each replica's own process memory (see the auth section below), `WebSocketConfig`
relays to a real broker rather than holding one in the JVM (see **Live socket** and **Live board sync**),
and `TaskAttachmentService`'s transfer semaphore divides by a replica-count hint instead of reading
as a per-replica limit (see **Attachments**). This — the outbox claim — went first because its
failure mode is the one that leaves the building. With all five cleared, phase 4 of the container
split raised `api_max_replicas` from 1 to 5 in `dev.tfvars`, matching `web_max_replicas` rather than
a new ceiling picked without a reason — this deployment has no data yet suggesting the API needs a
different one than the edge does. Applied to dev, `az containerapp show` confirmed `max_replicas=5`
on `kanban-api-dev`, and `cypress/replicas/cross-replica-sync.cy.js` (see **Live board sync**) is
the automated version of the live two-replica check `web_max_replicas` needed before it moved.

**Two things watch the dead letters, because moving the send off the request thread moved the
signal with it.** A refusal used to be a `500` on `/api/auth/register`, which the `http_5xx` alert
already fires on; it is now a row, and a dead-letter queue nobody watches is a silently dropped
mail with extra steps. `MailHealthIndicator` answers on `/actuator/health` under the key `mail`:
`OUT_OF_SERVICE` when no mail account is configured (with the `DROPPED` count, which is what that
costs), `DOWN` when the relay has given up on a message in the last 24 hours, `UP` otherwise, with
the queue depth as a detail. **It cannot take the deployment down** — the Dockerfile and all three
Container Apps probes address `/actuator/health/readiness` and `/actuator/health/liveness`, the two
*groups*, and a plain indicator joins neither; mail being off is a reason to tell somebody and not
a reason to restart the container. Details are hidden from anonymous callers by
`management.endpoint.health.show-details=when_authorized`, and nothing loads a row, because a
pending row's body is a live verification code.

For the far commoner case of nobody asking, a Log Analytics rule in
`terraform/modules/diagnostics/main.tf` fires on any increase of `kanban.mail.outbox.dead_letters`
across the fleet and mails the alert address, next to the 5xx and restart alerts. It used to match
the text `MAIL_DEAD_LETTER` in the console log, with a test holding the string to the Java; the
counter replaced that (see **Application metrics** below). `OutboxRelay` still writes the marker on
the give-up line for a person searching the logs, but nothing depends on it any more.

What a caller sees change: `POST /api/auth/register` no longer waits for Azure and no longer answers
`500 EMAIL_SEND_FAILED` when the provider refuses. `EmailDeliveryException` still exists and still
reaches the caller, but only when the *row* cannot be written — a database that will not take it is
a signup that was not going to work anyway.

**`SENT` means accepted, and since `V16` a row can say what happened afterwards.** Azure answering
`202` is acceptance; a hard bounce, a spam rejection or an address that does not exist all happen
later and out of band, and the outbox could not see any of it. It can now: Azure publishes a
delivery report per recipient over Event Grid, `MailDeliveryReportController` receives it at
`POST /api/mail/delivery-reports`, and `MailDeliveryReportService` writes the outcome onto the row
the report names. Five things carry it.

- **The join key is written at the moment of acceptance, and getting it costs one extra request.**
  `EmailSender.send` now returns the provider's id for the message and `AcsEmailSender` reads it
  with a single `SyncPoller.poll()` — one `GET` on the operation, never a walk to completion. That
  reverses a decision made deliberately when the transport landed ("a signup has no use for the
  answer and every reason not to hold a request thread open for it"), and the reason is that the
  premise expired: since the outbox, no request thread waits for a send at all. It is best-effort —
  the message is already with Azure by the time the id is read, so an unreadable id is `null` and a
  row that cannot be matched, never a send reported as refused.
- **It is the only unauthenticated write in the application, and it is off by default.** Event Grid
  holds no account here, so the URL is the credential: `app.mail.delivery-report-key`
  (`APP_MAIL_DELIVERY_REPORT_KEY`) must appear as `?key=`, compared with `MessageDigest.isEqual`
  rather than `equals`. Blank — the default, and the state of every fresh clone and CI run — makes
  the route answer `404` to everything, and Terraform creates no Event Grid subscription either. A
  wrong key is the same `404`, for the reason every other "you may not see this" here is a 404.
  `BoardScopedRoutesTest` names it explicitly alongside the auth routes, so a board route losing its
  token check still fails the build.
- **The handshake is answered in the body.** Event Grid will not deliver to an endpoint until the
  endpoint echoes a `validationCode` back, so a `200` with an empty body creates a subscription that
  exists and silently never delivers. Past the key check the route answers 2xx to everything,
  including a report naming a message this deployment never sent — ordinary, for a row queued before
  `V16` or a subscription aimed at another environment — because Event Grid reads anything else as
  "retry".
- **Later reports win, on the provider's clock rather than on arrival.** One message produces
  several reports and a retry can overtake what it is retrying; taking the last to arrive would let
  `OutForDelivery` land on top of `Delivered`. `delivery_reported_at` is the comparison.
- **`delivery_status` stores the provider's own word** — `Delivered`, `Bounced`, `Failed`,
  `Quarantined`, `FilteredSpam`, `Suppressed` — rather than an enum of this application's invention,
  and an unrecognised value is stored rather than refused. Which of those mean "did not arrive" is
  written down once, in `MailDeliveryStatuses.UNDELIVERED`: `MailDeliveryReportService` counts
  exactly those into `kanban.mail.delivery.undelivered`, and the bounce alert reads the counter.
  It used to be written twice, the second copy in the alert's KQL, and that copy had already been
  wrong once (its first draft omitted `Bounced` itself). The alert needs delivery reports flowing,
  so it is gated on the same key the Event Grid subscription is. The five counters are registered at
  start-up: one created by its first bounce reaches Prometheus already at 1, and `increase()` sees
  no rise in it until the second.

The Terraform half is an `azurerm_eventgrid_system_topic` on the Communication Services resource
(`location = "global"`, because ACS is global) and one subscription whose URL the diagnostics module
builds from the **web** app's FQDN plus that key — so the address and the credential cannot be
configured into disagreeing. It has to be the web app since the split: Event Grid calls the URL from
outside this VNet and cannot reach an internal ingress at all, and nginx proxies
`/api/mail/delivery-reports` like any other `/api` path, for free. It needs both
`acs` and `mail_delivery_report_key`, and it is **the one resource here with an ordering constraint against
the application rather than against other Terraform**: Event Grid validates the endpoint by calling
it at creation time, so the app has to be deployed and serving before this can apply.

**Attachment storage takes one of two ways in, never both.** `app.storage.endpoint` with no key is production — a managed identity against an account with shared-key access off — and `app.storage.connection-string` is a local Azurite container. Neither set turns attachments off rather than failing to boot. `AZURE_STORAGE_IDENTITY_CLIENT_ID` is read as a property rather than left to the SDK's own `AZURE_CLIENT_ID`, because a variable Terraform passes and nothing in this repo binds is one `ConfigurationTest` reports as dead configuration — and it would be right to.

**The connection pool is sized for the fleet, not for one replica.** HikariCP defaults
`maximum-pool-size` to 10 and `minimum-idle` to *whatever that is*, so an idle replica does not
merely allow ten connections — it holds ten. At `api_max_replicas = 5` that is fifty held at rest,
and the dev server has fifty in total of which fifteen are reserved: measured, not assumed, with
`az postgres flexible-server parameter show` reporting `max_connections = 50`,
`superuser_reserved_connections = 10` and `reserved_connections = 5`. Thirty-five usable, fifty
asked for — the fleet could not reach
its own replica ceiling, and the first sign would have been the `postgres_connections` alert firing
on refused connections, an alert whose description already names this mechanism. The alarm was
wired and the limit was not.

`api_db_connection_budget` is fleet-wide for the same reason `app.storage.max-concurrent-transfers`
is: what runs out is on the server, so a per-replica limit silently means that number times the
replica count. `modules/api_app` divides it by the same `var.max_replicas` it already feeds the
attachment semaphore, so the two cannot drift; `DB_MIN_IDLE` stays at the property default of 2,
which is the half that decides what an idle fleet holds.

**Where the ceiling itself lives is the part with no natural home.** Azure sizes `max_connections`
from the SKU and publishes it as no attribute of the resource, so `modules/postgres` records it as
a map and exposes `usable_connections` — the SKU's limit less both reserves — with an
unlisted SKU a plan failure rather than a `lookup()` default, because being wrong optimistically
here *is* the outage. The root module compares the budget against it on every plan, and
`DatabasePoolBudgetTest` makes the same comparison on every build: a Terraform `check` block warns
rather than fails and only runs where credentials do, which is not where this repository holds the
rest of its two-file rules.

**A new replica warms up before it takes traffic.** A JVM that has just started runs at 100% of its
one CPU for about a minute under load, and it used to spend that minute answering users. `WarmUp` is
an `ApplicationRunner`, so it runs before readiness turns on: for `WARM_UP_DURATION` it reads the
fullest board through the same services the API uses, and writes nothing. Terraform sets 20 s; the
default is 0, which is off. A failed read ends the warm-up and the replica starts cold.

**Flyway owns the schema; Hibernate only validates against it** (`spring.jpa.hibernate.ddl-auto=validate`). Migrations live in [backend/src/main/resources/db/migration/](../backend/src/main/resources/db/migration/) and run at startup.

`V5__add_boards.sql` is the one to read before adding another: it adds a column, backfills it, and
only then makes it `NOT NULL`, in that order, because any other order fails against a database that
already has rows. It puts everything an existing deployment already had onto one board and makes
every existing account a member of it, which is precisely the arrangement those accounts had before
— one shared board — except that it is now written down and checked.

A schema change is therefore two edits, not one: the entity, **and** a new `V<n>__description.sql`. `ddl-auto=validate` will not add a column for you — it refuses to start without it, which on Container Apps is a revision that never becomes healthy. `FlywayMigrationsMatchEntitiesTest` regenerates the DDL Hibernate would emit and fails the build when an entity has moved on without a migration, so that mismatch is caught at build time rather than at startup.

**Two branches that each add a migration have an order between them even when they share no line of code**, and it is invisible to `FlywayMigrationsMatchEntitiesTest` (which compares names, not history). Merge them the wrong way round — a lower `V<n>` appearing under a higher one already applied — and the build stays green while the *next* deploy migrates and then refuses. The `migration-order.yml` PR check is the guard: it reads the highest migration version on the base branch and fails a PR that adds one at or below it, so a branch that has fallen behind `main` must renumber before it can merge. `MigrationOrderTest` is the database-free companion that catches a duplicate or a gap left by a sloppy merge; it cannot see the deploy-order trap and says so in its own Javadoc.

**Postgres indexes no foreign key, so `V19` adds the sixteen that had none and
`ForeignKeysAreIndexedTest` keeps it that way.** Unlike MySQL, Postgres indexes the side a key
points *at* and leaves the referencing column bare — so each unindexed one was a sequential scan
on "which rows point at this", plus a full scan of the child table on every delete or update of a
referenced row. The nine indexes the earlier migrations declared were each added for a query
somebody had in hand; these are the set nobody had a reason to add yet, read out of the foreign
keys themselves. Four are on constant paths: `board_members (user_id)`, whose composite primary key
leads on `board_id` and so cannot answer "which boards is this account on"; the same asymmetry on
`user_task (user_id)`, behind `UserService.checkWipStatus`; `task_labels (task_id)`, an
`@ElementCollection` with no key at all; and `task_column_history (column_id)`, which `V17` taught
`ColumnService.deleteColumn` to write by.

The guard is worth more than the migration, because the migration is a one-off and the next foreign
key is not. It parses the migrations, collects every foreign key column and every index's **leading**
column, and fails the build on one with no cover. Two of its rules are load-bearing and neither is
obvious: only the leading column of a composite counts — reading `(board_id, user_id)` as covering
both is exactly the mistake that left the membership check unindexed — and **a partial index covers
nothing**, which is why `ux_board_invitations_pending` (`WHERE status = 'PENDING'`) does not answer
`BoardService.deleteBoard`'s lookup by board. It carries its own control case, so a parser that has
quietly stopped matching cannot pass as a schema with nothing to find.

A unique constraint counts as cover, so a key it leads with needs no index of its own. `V32` and `V37`
added six anyway and `V44` drops them. `MigrationsBuildTheMappedSchemaTest` asks the migrated schema
for both: no index repeating the start of another, and no foreign key left bare. The second matters
because the parser does not follow a `DROP`.

`V1__baseline_schema.sql` is the schema as `ddl-auto=update` left it, generated from the entity mappings under **Spring Boot's** naming strategies rather than Hibernate's bare defaults — that is the difference between `recipient_id` and `recipientId`, and between the `task` table and `Task`. `spring.flyway.baseline-on-migrate=true` means an environment that already has that schema is marked at V1 without re-running it, while a fresh database runs it like any other migration.

`backend/db.sql` is gone. The default columns it seeded are `V3__seed_default_columns.sql`, so local development gets them by the same route as every other environment — and an init script would have left the volume non-empty, which is exactly the state `baseline-on-migrate` reads as "already migrated".

**Captcha is verified server-side, and it takes two variables that have to be set together.**
`CaptchaVerifier` checks the token against Google's `siteverify` when `security.captcha.enabled` is
on; a missing token is a failure rather than a skip, an unanswerable check fails closed, and enabled
with no secret refuses to start. `CaptchaCoverageTest` fails the build if a credential route accepts
a token nothing checks.

The pairing is the part worth writing down, because neither half is any use alone and nothing at
runtime can tell you the other is missing. **`VITE_RECAPTCHA_SITE_KEY` is baked into the bundle at
Vite build time** (a Docker `ARG`, so it is fixed when the image is built and cannot be changed by
restarting the container), and **`CAPTCHA_SECRET` is read by the server at startup**. Set the secret
and enable the check with no site key and the widget never renders, so every login arrives with no
token and fails closed - the control locks everybody out instead of protecting anything. Set the
site key with `CAPTCHA_ENABLED=false` and the widget renders and is decorative, which is how it
once shipped here. `ConfigurationTest` audits which environments supply what; that the two agree in
*meaning* is not something any test here can see, so it is written here instead.


**Application metrics reach Azure Monitor through the Application Insights Java agent.** The app registers its own meters under `kanban.*` - outbox dead letters and pending
depth, undelivered mail, rate-limit refusals, edit conflicts, dropped board subscriptions, busy
attachment transfers, swept orphan blobs and push notifications sent and failed - and until this the numbers never left the container: `/actuator/metrics` on
one replica, reset on every restart. The backend image now carries the agent (pinned by version and
SHA-256), a workspace-based `azurerm_application_insights` in the root module receives it, and the
alerts in `modules/diagnostics` query the `AppMetrics` table. Five things carry it, and the first
three were measured on a capture of what the agent actually sends rather than read off its docs:

- **Only `kanban_*` leaves the container.** Spring publishes about 190 series per replica per export
  interval; unfiltered, five replicas would be the bulk of the workspace's bill for numbers no alert
  reads. `backend/applicationinsights.json`'s metric filter drops everything else, and the agent's
  log capture is off because the console logs already reach Log Analytics.
- **Names arrive with dots as underscores** (`kanban_mail_outbox_dead_letters`), counters as the
  increase over each interval (so `sum(Sum)` over a window counts across the fleet) and the outbox
  gauge as its value from every replica (so it is read with `max`). `MetricAlertsMatchTheMetersTest`
  fails the build when an alert names a metric the code does not register, or one the agent's filter
  would drop - it replaced `DeadLetterAlertTest` and `BounceStatusesMatchAlertTest`, since the
  coupling moved from a log string and a KQL list to a metric name rather than disappearing.
- **Probe requests are sampled out** (`/actuator.*` at 0%), since Container Apps probes every
  replica every few seconds and each would otherwise be a stored request.
- **No agent without a connection string, and docker-compose sets one.** The entrypoint adds
  `-javaagent` only when `APPLICATIONINSIGHTS_CONNECTION_STRING` is set. Compose points it at
  **`appinsights-sink`** (`observability/appinsights-sink/server.mjs`), a stand-in for the ingestion
  endpoint in the role azurite plays for Blob Storage - there is no official emulator, but the agent
  only POSTs JSON lines, so recording them is enough. The e2e job runs
  `assert-exported.mjs` after both Cypress runs: the metrics the alerts read arrived from both
  replicas, nothing outside `kanban_*` did, and no probe request was recorded. `curl :8099/summary`
  shows the same locally. `ConfigurationTest` exempts the `APPLICATIONINSIGHTS_*` variables from
  "passes nothing unread" only while the Dockerfile still attaches the agent.
- **No ingestion key.** The resource has `local_authentication_enabled = false`; the agent signs its
  exports as the API's managed identity (`APPLICATIONINSIGHTS_AUTHENTICATION_STRING`), which
  `modules/api_app` grants `Monitoring Metrics Publisher`. The connection string is then an address
  rather than a credential, which is why it is a container-app secret and not a Key Vault one.

The alerts: dead letters (any, severity 1), a mail backlog that has not once touched zero in an
hour (severity 2 - an hour because one refused message alone stays pending for about 31 minutes of
backoff before it dead-letters), bounces (any, gated on delivery reports), and four rate alerts at
severity 3 for refusals that happen in ordinary use and only mean something in bulk - thresholds
and reasons in `local.refusal_alerts`.
## CI/CD and infrastructure

- `kanban-ci.yml` — on PRs and pushes to `main`: backend job runs `mvnw clean verify` against Postgres and Redis containers (writing a `.env` from secrets first), which is the phase the JaCoCo `check` gate is bound to; frontend job builds, lints (**blocking** — the `continue-on-error` escape is gone), type-checks with `tsc --noEmit` and runs Jest with coverage; and a third **`e2e` job** brings the `docker-compose` stack up (mail and captcha off, `AZURE_STORAGE_CONNECTION_STRING` empty), seeds a test account via `npm run cypress:seed`, and runs Cypress headless against the built bundle on `:8080`. Cypress *is* run in CI now. Leg 1's stack comes up with **`--profile replicas`** and `--profile monitoring`; the other legs run the lean stack (one API replica, no Prometheus or Grafana). A further step on leg 1 runs `npm run cypress:run:replicas` — the cross-replica board-sync spec, which needs the second one. The step between them asserts `app` and `app2` really are two containers, because one container answering both ports would make that spec a slower copy of `live-sync.cy.js`, passing and proving nothing. One leg then seeds load-test accounts and runs the **k6 smoke** (`docker compose --profile loadtest run --rm --no-deps k6`, 60 s), failing on a k6 threshold or on any API `ERROR` line logged during it. Run against `main` before #388 it failed every time on the column-delete race. The reorder deadlock is a narrower timing race that did not reproduce at smoke rates; `RowLockConflictTest` is its guard.
  **The job is a four-leg matrix, and each leg brings up its own stack**, not a slice of one; leg 1 is the full stack and the others are lean (no second replica, no monitoring, so fewer images to pull and one JVM to start). Leg 1 carries the cross-replica spec and the Application Insights and Prometheus assertions (`full=true` from `shard.js`), and the planner charges it those plus ~30 s for the full stack itself (median 131 s against 102 s for a lean one over the four attempts of run 45926970435), so it gets fewer specs. The load smoke goes to whichever leg is lightest, usually a lean one: there k6 runs without its Prometheus output and only `app`'s log is checked, since nothing asserts on k6's metrics and `web` proxies only to `app`. The specs
  run in sequence (13 of them then) were 3½ minutes of a ~7-minute job, so each leg builds and seeds its own
  stack and runs a quarter of them. `frontend/cypress/shard.js` deals the specs out
  from `cypress.config.js`'s own `specPattern`, so there is no per-leg list to keep in step and a
  new spec cannot land in no leg. It deals by measured seconds (`cypress/shardPlan.js`), longest
  first onto the lightest leg, and the load smoke is dealt as an item
  too: dealt round-robin, with both on leg 1, that leg ran ~90 s longer than the others and set
  the length of every CI run. Each leg's first spec also carries the ~25 s Cypress spends
  connecting to Chromium, which is what a three-short-spec leg was planned without and ran 37 s
  over. A spec missing from the table counts as 20 s; a timing for a spec
  that no longer exists fails `cypressShardPlan.test.js`, and so do legs more than 30 s apart.
  The plan goes to `$GITHUB_OUTPUT`, and a leg dealt no specs skips its Cypress run, because an
  empty `--spec` means *every* spec to Cypress.
  **Both Cypress steps retry once, and only when Chromium never connected**
  (`cypress/retry-browser-connect.js`): about 0.8% of e2e jobs died that way before any test ran,
  on Cypress 16.0 and 16.1 alike. The match is one of Cypress's own two never-connected lines,
  `Timed out waiting for the browser to connect` and `Cypress failed to make a connection to the
  Chrome DevTools Protocol` (the debugging port refusing every attempt, `connect ECONNREFUSED`).
  A bare `ECONNREFUSED` is not matched, because a test that cannot reach the app prints one too.
  So a failing test is never retried, and a retry leaves a `::warning` on the run. The Cypress binary
  and its verified state share a cache keyed by runner OS, architecture and the locked Cypress
  version. Updates to other npm packages reuse that cache. The job no longer
  spends time on `compose down` on a runner that is discarded anyway. It dumps the API and edge
  logs on failure instead.
  **Compose builds the images itself, uncached.** Building them with `docker/bake-action` against
  the Actions cache was tried and measured: warm, the build took 32-45 s against ~52 s, and the
  Buildx builder's own setup and teardown took 12-23 s, so a leg was no faster. A frontend change
  also has to download the cached `node_modules` layer, which takes as long as `npm ci` does.
  `backend/Dockerfile` still resolves Maven dependencies in a layer of their own before
  `COPY src`, which CD's registry cache and local builds reuse. Shard planning reads the plain
  Cypress config before dependency installation. Each shard then installs its frontend dependencies
  while Compose builds and starts the stack. Both operations must succeed before account seeding.
  **A leg's first Cypress run used to wait 20-35 s for Chromium to connect**, while a second run
  on the same leg (the cross-replica spec) connected in 2 s. So the job runs an empty spec
  (`cypress/warmup/`, its own config file, no `baseUrl`) in the background while the stack builds,
  and waits for it to end before the real run: two Cypress runs at once share one browser profile.
  It replaces the background `cypress verify`, which a run includes. A failed warm-up fails
  nothing; the real run just pays the wait itself.
  A fourth **`image-scan` job**, matrixed the same way `kanban-cd.yml`'s `build-and-push` is, builds
  all three Dockerfiles locally (`load: true`, nothing pushed to GHCR) and runs the same Trivy gate
  `kanban-cd.yml` runs after merge — same severities, same `ignore-unfixed`, same exit code — so a
  base image that has picked up a fresh CRITICAL/HIGH between a PR opening and merging goes red on
  the PR itself rather than on `main` a day later, which is the shape #160 was.
  Each leg is named `image-scan (<image>)` and nothing more, because the `main` ruleset requires
  each one by that exact name. A name built from every matrix value changed when the Grafana leg's
  `trivy-skip-files` became `trivyignores`, and the PR waited on a required check that never reported.
  **It also runs on a daily `schedule` (and `workflow_dispatch`), which is the only trigger that
  covers a merge.** A push made with the default `GITHUB_TOKEN` starts no workflow run, and
  `dependabot-auto-merge.yml` merges with exactly that token — so an auto-merged dependency PR
  reaches `main` with nothing having run the suite against the *merged* tree. That is not
  hypothetical: it is how `react` and `react-dom` ended up on different versions with every React
  suite failing to start — green on the Dependabot branch, because the break belongs to the merged
  lockfile and to neither side of it, and found an hour later only because it broke somebody
  else's pull request. The `push` trigger is not wrong; it is simply never reached on that path.
  The sweep's `trunk-alarm` job is the half that tells somebody: it opens, comments on, or closes
  a `trunk-red` issue, and fires on the sweep triggers only, because a red pull request already has
  an author watching it. It reads `skipped` as red, deliberately — a job that did not run proved
  nothing. The script itself lives in **`sweep-alarm.yml`**, a `workflow_call` workflow every sweep
  shares; see below.
- **`sweep-alarm.yml`** — the alarm, once, for every workflow that runs with nobody watching it.
  The caller passes the results it collected and a phrase for the title; `github.ref_name`,
  `github.workflow` and the run URL come from the context, which inside a reusable workflow is the
  *caller's*. One issue per ref per sweep — per ref because a dispatch can sweep a branch and a
  green branch sweep must not close the issue saying `main` is broken, per sweep because a red DAST
  run and a red image scan are two different things to go and fix. **It assigns the issue it
  opens** (`vars.SECURITY_CONTACT`, falling back to the repository owner), best-effort so a failed
  assignment cannot lose an issue that was successfully opened: an unassigned issue notifies
  nobody, which is the whole failure this exists for rather than a detail of it.
  **Three couplings hold each caller together and nothing but a test can see any of them.** The
  alarm is only as wide as its `needs` list — a job added to a workflow and left out of that list
  fails while the alarm still reports success. It is only as wide as the `results` string, which is
  new with the reusable workflow: the alarm no longer reads `needs` itself, it reads a string the
  caller builds out of it, so a job in `needs` and not in that string is the same defect one level
  further in. And it is only as wide as the triggers its `if` names, which is how the whole alarm
  was once unreachable except by a red cron. `SweepAlarmCoverageTest` reads every workflow on its
  list (eleven today) and fails the build when any of the three disagree — the same rule-in-two-files-checked-in-one shape
  as `MetricAlertsMatchTheMetersTest`. **Its list of sweeps is maintained by hand**, so a new scheduled
  workflow added and not listed there is not covered; that is stated rather than solved, because
  guessing from the trigger block would silently cover workflows that were never meant to alarm.
- **`rerun-on-rate-limit.yml`** ("Rerun on rate limit") — a `workflow_run` job that, when a listed workflow's
  first attempt fails, reads each failed job's log and reruns the failed jobs once if a registry or API
  refused it with a 429 (`.github/scripts/rate_limit_rerun.py`). Registries, Maven Central and the GitHub API
  all rate-limit the runner's shared address, and none of them says anything a person can act on. A second
  failure stays red, and so does anything that is not a 429. The job checks out the default branch only, never
  the run it is reading. A new workflow has to be listed in it or named in `RateLimitRerunWorkflowTest`.
- **`dhi-pins-refresh.yml`** ("DHI package pins refresh") — keeps the monitoring VM's `deb:` pins in
  `ansible/group_vars/all.yml` matching what dhi.io's `Packages` index lists. dhi.io rebuilds these packages
  and has replaced a revision in place twice in three days, which fails the sweep's checksum until somebody
  re-pins by hand. Daily, it moves each pin to the newest revision of the *same upstream version* (it never
  crosses to another version or architecture, and a pin the index no longer lists fails rather than passes)
  and opens a `techdebt` PR through the `BASE_IMAGES_PR_TOKEN` PAT with auto-merge on, as the npm lockfile
  refresh does. `.github/scripts/dhi_pins_refresh.py` holds the logic; its tests run in Workflow lint.
- **Every job that pulls images goes through `mirror.gcr.io`, and none logs in to Docker Hub.**
  A personal Docker Hub account gets 200 pulls per 6 hours, and one PR's CI spends about 45 (three
  e2e legs of a dozen images each, the image scans, the backend job), so a handful of PRs at once
  runs the quota dry and every check goes red with `toomanyrequests` until the window rolls over.
  Anonymously the limit belongs to the runner's address, which GitHub shares with every other job on
  it, so logging in only ever raised the ceiling: a burst of merges on 9 Oct and a Dependabot wave on
  10 Oct both failed on logged-in pulls. `.github/actions/docker-hub-mirror` adds Google's cache to
  the runner daemon's `registry-mirrors` and restarts it. Its pulls do not count against Docker Hub,
  it needs no credentials (so a fork's PR gets it too), and on a miss the daemon falls through to
  Docker Hub by itself. Nothing changes an image reference, which is what keeps Dependabot watching
  the real upstream.
  **The Docker Hub login had to go for the mirror to work.** The daemon hands the docker.io login to
  the mirror as well, and `mirror.gcr.io` checks a forwarded login against Docker Hub: while the
  account's quota is spent it answers `unauthorized: authentication failed` even for an image it has
  cached, and the daemon falls through to a Docker Hub that refuses too. An anonymous request is
  served from the cache whatever the account's state. A miss now falls through to an anonymous
  Docker Hub pull, which is the rare case and the only one the runner's shared address limit still
  governs.
  **`dhi.io` is the one registry that still needs the secrets.** The frontend's build stage comes
  from Docker Hardened Images, which refuses an anonymous token, so the four jobs that build
  `frontend/Dockerfile` (e2e, image-scan, `kanban-cd`'s build-and-push, the DAST sweep) log in to
  `dhi.io` with `DOCKERHUB_USERNAME` / `DOCKERHUB_TOKEN`, a read-only token. Docker's tooling used to
  reuse the docker.io login for it, which is why it worked with no login of its own until the
  docker.io one went. The step is skipped when the username is empty, because Dependabot runs and
  forks get no repository secrets; the two secrets therefore live in **both** the Actions and the
  Dependabot secret stores.
  **A Buildx builder needs the mirror separately.** `setup-buildx-action` runs BuildKit in its own
  container, which never reads the daemon's config, so those jobs pass the action's
  `buildkitd-config` output to `buildkitd-config-inline`. A `docker compose --build` goes through the
  daemon's BuildKit and gets the mirror with no extra config.
  `DockerHubMirrorCoverageTest` finds every job that runs `docker compose|run|pull|build`, molecule or
  a Buildx action, and fails if one skips the mirror, sets it up after its first pull or before
  checkout, or creates a builder without it; it also fails any job that logs in to docker.io.
  **The backend job starts Postgres and Redis as steps, not `services:`.** A service is pulled before
  any step runs, so it would miss the mirror, and its `credentials:` cannot be skipped: an empty
  username makes GitHub reject the whole job, which is what a fork's PR would hit. If the mirror and
  Docker Hub both refuse, the step pulls the same official image from AWS's mirror
  (`public.ecr.aws/docker/library/...`) and tags it with the Docker Hub name, with a `::warning::`
  on the run. AWS carries only the official images (no Grafana, Prometheus or exporters) and has
  anonymous limits of its own, so it is the last resort rather than the mirror.
- `kanban-cd.yml` — on pushes to `main` **and on a daily sweep at 05:47 UTC**: builds
  `backend/Dockerfile`, `frontend/Dockerfile` and `observability/grafana/Dockerfile`, pushes them to
  `ghcr.io/<owner>/kanbanproject-app`, `-web` and `-grafana` tagged with the commit
  SHA, and scans each with Trivy
  (CRITICAL/HIGH, SARIF to the Security tab) before a separate `promote` job re-tags all three `latest` —
  a scan failure, a ref that is not the default branch, or a commit that's no longer the tip of it
  blocks promotion, so `latest` is always a SHA on `main` that both built clean and passed the scan.
  **The images are one matrix job rather than a job each, and that is load-bearing rather than
  tidy**: `cd-alarm` has to name every job in `needs` *and* in the `results` string it passes, and
  `SweepAlarmCoverageTest` fails the build when the two disagree — a matrix leg is not a job by that
  reckoning, `needs.build-and-push.result` aggregates every leg, so the matrix can grow without a
  third place to remember. The SARIF category and the SBOM artifact name carry the image name, or
  the second leg silently replaces the first's findings. **`promote` moves all three or none**, and it
  resolves the SHA tag rather than a digest — a matrix job's outputs are whichever leg wrote them
  last, and Terraform feeds one `app_image_tag` to both container apps, so a `latest` that is half
  one commit and half another is precisely the skew the split introduced, with nothing to say so.
  **The ref half of that was missing until the sweep landed**: the check asked only whether the
  commit was the tip of `github.ref_name`, which on a `workflow_dispatch` against a feature branch
  is perfectly true — so dispatching CD on a branch would have tagged that branch's build `latest`.
  Nothing ever did. Adding a schedule was the reason to make sure nothing can. Each leg also emits a CycloneDX SBOM
  (uploaded as a build artifact) and, with `id-token: write` for keyless OIDC, cosign-signs its image
  and attests the SBOM against it — both addressed by digest, not tag, so they can't drift onto a
  later build of the same tag.
  **The sweep is here for the same reason it is on CI, and it was measured before it was added.**
  A `GITHUB_TOKEN` merge starts no run here either, and on 12 Sep 2026 five consecutive merge
  commits (`974b764`, `f8817f7`, `b5c8f11`, `ed9d463`, `549e343`) reached `main` with no CI, no
  CodeQL and no CD behind any of them. On CI that gap is an untested trunk and the sweep already
  covers it; here it is quieter and reads as the opposite of a problem — no image is built for
  those commits at all, so `latest` stops being the tip of `main` and looks exactly like a
  deployment nobody has made yet. A daily rebuild of the tip is what makes `latest` converge again
  whoever did the merging, and `cd-alarm` is what says so when it cannot. The rebuild is cheap and
  idempotent: the SHA tags are the same tags, and `promote` re-tags `latest` at the same images.
- **`deployed-contract.yml`** — a daily sweep that asks the deployed origin whether it still
  answers what the trunk claims. It is the one direction nothing else here covers: every other
  guard reads source and compares it with source, Checkov reads what Terraform declares, and
  `terraform plan` reads what Terraform declared last time — **all of which stay green on an
  environment running eight-day-old code**, which is exactly what happened here. The claims are read
  out of the source at run time rather than copied into the script (the page's two policies from
  the nginx snippet, the API's from `SecurityHeaders`, `SpaRoutes.ALL`), because a copy is the drift every guard here exists to catch; a
  source file the script cannot parse is an error, never a skipped check. It needs no credentials
  — only the `DEPLOYED_ORIGIN` repository variable — and an unset origin fails rather than skips.
  **What it does not do is name the deployed commit**: nothing public says which one is running, so
  a revision that moves no claim is invisible to it. That is stated rather than solved.
- **`terraform-drift.yml`** — a nightly `plan -detailed-exitcode` of dev from `main`, through
  `sweep-alarm.yml`. It solves the retired PR plan job's problem the other way round: the
  gitignored values are read back out of Azure (`terraform/scripts/drift-inputs.sh`) rather than
  put into GitHub, so drift in those values is the one thing it cannot see. It logs in over
  OIDC as an identity `terraform/bootstrap` creates, and that root also manages the state account.
  See `terraform/README.md`, *Drift detection*.
- `codeql.yml` — CodeQL analysis of the Java, JavaScript/TypeScript, Python and GitHub Actions
  code, on pushes, PRs and a weekly cron. The weekly
  cron is why it is not in `SweepAlarmCoverageTest`'s list: its findings go to the Security tab,
  which has its own notifications, and there is no job result an alarm could add anything to.
- `migration-order.yml` — on PRs: fails a branch that adds a Flyway migration numbered at or below the highest version already on the base branch, forcing a stale branch to renumber before it merges (see the Flyway section). Its cheaper companion is the database-free `MigrationOrderTest`, which catches a duplicated or skipped `V<n>` after a sloppy merge.
- `hadolint.yml` — Dockerfile lint, on push and PR, as a matrix over the three application
  Dockerfiles (`backend/`, `frontend/`, `observability/grafana/`) and the three wrappers under
  `images/`. A matrix rather than steps so a failure names the image it is about, and so a new
  image is a line rather than a copied block (`BaseImagesCoverageTest` checks the wrappers are in it).
- `workflow-lint.yml` — actionlint with ShellCheck over the workflows' `run:` steps, ShellCheck
  over the repo's scripts, and **zizmor**, which audits the workflows themselves: a checkout that
  leaves the token in `.git/config` (every checkout sets `persist-credentials: false`; only
  `base-images.yml`'s pin job pushes, and it sets its own remote), a `${{ }}` expanded inside a
  `run:` script rather than passed through `env:` or the runner's `GITHUB_*` variables, an
  unpinned action. zizmor is pinned to a version so a new release's audits cannot turn unrelated
  PRs red; `.github/zizmor.yml` disables `self-repository`, whose `$/` form actionlint 1.7.12
  does not know and the coverage tests do not match.
  The CI `e2e` job logs in to `dhi.io`, pulls the hardened bases and logs out **before
  `npm ci`**: the warm-up Cypress run and every later step execute package code, and the login
  in `~/.docker/config.json` would be theirs to read for the rest of the job.
- `dependency-review.yml` — flags vulnerable/newly-added dependencies on a PR, commenting the
  summary and **failing at `high` or above**. It is a gate, not a note. The action's default
  `fail-on-severity` is `low`, which it had been running on while this file called it comment
  only — so a low advisory in any transitive dependency stopped work, and nothing said so.
  `high` is the line worth blocking a merge on; anything below it is in the PR comment.
- `dependabot-auto-merge.yml` — auto-merges Dependabot PRs that pass CI, and **only
  `semver-patch`, `semver-minor` and a Docker update that moves digests alone**: majors are held
  for a person. A digest bump keeps its tag, but `fetch-metadata` compares the old digest with the
  tag and calls it `semver-major`, so every `node:26-dev` refresh used to wait for a click. The
  workflow decides those from the PR's patch instead: every changed line carries an `@sha256:`
  digest, and the removed and added lines are the same once the digests are stripped. A group
  that also moves one tag fails that test and keeps the old rule. GitHub Actions and Terraform
  providers wait **7 days** in Dependabot's cooldown, the rest 3: once merged, that code runs
  beside the Azure OIDC login, the Key Vault secrets and the image-signing identity, so a
  hijacked release gets a week to be noticed and pulled upstream before it is proposed here. That rule has held every time
  it mattered — Spring Boot 4, azurerm 5 and the jjwt 0.12 API rewrite were each opened by a human
  and each needed source changes they got. The one bump that ever broke `main` was a *correctly
  classified* minor: `react-dom` reads `react`'s version at import and refuses to load when they
  differ, so the package's own semver understated its coupling. `react` and `react-dom` are a
  Dependabot **group** now — there is no pull request that moves one alone — and
  `frontend/src/__tests__/dependencyPairs.test.js` fails the build when the two declare different
  versions, on the branch proposing it rather than an hour later on somebody else's PR.
- `docker-compose.yml` and `observability/grafana/Dockerfile` share the `compose-and-grafana`
  multi-ecosystem group, because a Grafana bump has to move both in one pull request. The digest check
  above runs on every Dependabot PR: it reads the diff, and a combined PR names neither ecosystem.
- `dependabot-queue.yml` — every ten minutes and on push to `main`, **keeps auto-merge PRs from
  stalling behind it**. `main` requires an up-to-date branch and Dependabot rebases only for a
  conflict, so one merge left every other PR waiting. The job comments `@dependabot rebase` on the
  oldest one that is behind, one at a time, through `BASE_IMAGES_PR_TOKEN`; Dependabot does the
  rebase so the commit stays signed for `fetch-metadata`.
- `stale-exceptions.yml` — weekly, **removes the exceptions nothing needs any more** and opens one
  PR through the `BASE_IMAGES_PR_TOKEN` PAT, never auto-merged. An exception outlives its reason
  without one: a Trivy ignore hides the next finding on the same path until it expires, and an
  override pins a version long after the parent caught up. `.github/scripts/stale_exceptions.mjs`
  checks four kinds. A `.trivyignore.yaml` entry or path is stale when the published image,
  scanned without the file and with CI's severity and `ignore-unfixed`, has no finding it matches;
  a tracked ignore file with no scan given fails the run. An npm override is stale when, with every
  override removed and only the overridden packages cut out of the lock and resolved again,
  nothing lands in its range. A fresh resolve is no baseline, because the committed lock carries a
  peer conflict (`ts-mls` against `@noble/curves`) that one refuses, and `--force` accepts it
  without moving anything else. The fix edits `package.json` alone: the lock does not record
  overrides, and regenerating it after an edit let npm drop what the remaining `glob` and
  `minimatch` overrides hold. A non-import `dependencyManagement` pin is stale when Maven,
  without it, resolves the same or a newer version, or nothing at all. A `<properties>` entry that
  overrides one Spring Boot manages (`tomcat.version`, `jackson-bom.version`) is stale when Boot's own
  value is the same or newer, read from the `spring-boot-dependencies` pom of the parent version; it
  was the one kind of pin the check could not see, and `tomcat.version` sat a patch behind Boot's.
  On a PR that changes the workflow or the script it runs the same checks and prints the diff
  without pushing.
- `npm-lockfile-refresh.yml` — weekly, **moves the transitive npm dependencies Dependabot never
  touches**. Dependabot bumps what `package.json` names; a fixed release of something only
  depended on, inside a range the lock already satisfies, waited for an alert and a hand-written
  override (`zod` in #591). The job runs `npm update --package-lock-only` and opens one
  `build(deps)` PR through the `BASE_IMAGES_PR_TOKEN` PAT with auto-merge on, so the full CI suite
  is its gate. `--before` holds back anything published inside Dependabot's npm cooldown, so a
  refresh never takes a release Dependabot itself would wait on; a path can therefore come back
  older, and the PR body lists every one. `--force` is there because the committed lock carries a
  peer conflict (`ts-mls` against `@noble/curves`) that npm otherwise refuses to resolve. An edit
  to the overrides block followed by a lock regeneration once let npm stop applying `glob` and
  `minimatch`, so `.github/scripts/npm_lockfile_refresh.mjs` fails the run when any version in the
  refreshed lock escapes an override, before anything is pushed.
- `dependency-scan.yml`, `external-scan.yml`, `dast.yml` — scheduled (and `workflow_dispatch`)
  security sweeps: a dependency vulnerability sweep, an external attack-surface scan, and an OWASP
  ZAP DAST run. None gate a PR, and **all three now call `sweep-alarm.yml`**, because a weekly cron
  that goes red on a repository nobody watches is a finding that reaches nobody. `dast.yml` needs
  both halves: `fail_action: false` means the job is green whatever ZAP finds, so the alarm there
  only ever catches the sweep itself breaking, and the findings reach a person through the standing
  `ZAP Scan Baseline Report` issue — **which is now assigned and labelled**, because the first one
  sat open and unread for eight days with the absent `Content-Security-Policy` as its first
  finding. That is the same shape as the mail dead-letter queue nobody watched, and it cost the
  same. The assignment step is `continue-on-error`, deliberately: the scan has already run and its
  report is already filed by the time it executes, so it must not turn a green sweep red.
  **A finding that is a decision is written down in [.zap/rules.tsv](../.zap/rules.tsv), not left in
  the issue.** The second report (#283) held nothing new, only this file's own decisions read back
  to it: `style-src 'unsafe-inline'` and the absent COEP (both argued in the CSP section), the
  asset cache policy the edge split was for, and a "suspicious comment" that is `user` in a
  react-router warning string. An issue that re-files the same five decisions every Monday is one
  nobody opens by the third, which is how the first one sat for eight days. So each is an `IGNORE`
  line with its reason, the action drops them before filing, and an issue that appears means
  something new. The action also closes the open report on the first run with nothing new, which
  is how #283 was closed, so the issue tracks the scan rather than accumulating. `-j` adds the AJAX spider, which is what the "Modern Web Application" alert was
  asking for: the classic spider finds no links in a React shell and scans only `/`. Its first run
  raised one alert the classic spider cannot, "Information in Browser localStorage", on
  `i18nextLng` alone; it is ignored too, because an anonymous scan never sees the tokens and
  whether they belong in `localStorage` is the Auth section's question, not a scanner's.
  **`external-scan.yml` needed a third thing, which is that it had never scanned anything.** Its
  target came from a `PROD_HOSTNAME` repository variable that was never set — prod was retired
  before it existed — so every step carried `if: skip == false`, every step skipped, and the job
  reported success in five seconds. The alarm could not see it: the job genuinely succeeded. It
  reads `DEPLOYED_HOSTNAME` now (`PROD_HOSTNAME` still honoured), **an unset target is a failure
  rather than a skip**, and the four security-header checks are errors rather than warnings, since
  `SecurityHeaders` now makes each of them a claim the build asserts. The rule — *a sweep that did
  not do its work must not report that it passed*, which is the alarm's own `skipped`-is-red rule
  read one level in — is pinned by `SweepAlarmCoverageTest`, which fails the build on a swept
  workflow that writes a `skip=true` flag or gates a step on one.
  **`dependency-scan.yml` also scans every image Terraform pins**, because nothing else did. The
  three Dockerfiles' bases are scanned in the images they build, and `PinnedImagesTest` keeps the
  broker, Grafana and the monitoring VM's Prometheus on what Dependabot bumps in
  `docker-compose.yml`. The backup and `db_roles` jobs' `postgres` and `curl` images were tied to
  neither, and the curl one was fourteen months old, with two critical OpenSSL findings, when the
  scan was added. Those pins now move through `base-images.yml` (below); this sweep is the check
  that they did. Its first job lists every literal `image = "..."` under `terraform/` and fails when it finds none.
  The scan skips nothing.
  **It scans the binaries the monitoring VM installs too.** `ansible/group_vars/all.yml` pins
  Prometheus, `node_exporter` and `blackbox_exporter` by sha256, and no scanner looked at them.
  `node_exporter` 1.12.1 was the latest release, and its archive had fifteen high findings in the
  Go toolchain and `golang.org/x` modules it was built with. The job downloads each pin from where
  the role does (the GitHub release archive, or the package under `deb:`), checks its sha256,
  unpacks it and runs Trivy over the binaries. It fails when the list is empty, and when an
  executable the role installs is missing from what it unpacked. A red result means moving a
  pin: to a new release, or to a newer revision of the package. Prometheus and
  `blackbox_exporter` also move with `docker-compose.yml`, through `PinnedImagesTest`.
  **It checks the components Trivy cannot see against their vendors' own feeds.** Trivy reads
  distro package databases and language manifests. A component built from source, or installed
  from its vendor's repository, is invisible to it or matched against the wrong fixes:
  - the edge's **nginx** is nginx.org's mainline package, and Trivy matches it against Alpine's
    secdb, which records fixes for Alpine's own stable-branch build. On 18 Nov 2026 the secdb listed
    CVE-2026-123007 and CVE-2026-123633 as fixed in `nginx 1.30.7-r0`; `1.31.7-r1` sorts above
    that, so Trivy reported the image clean while it was in the range of ten advisories. Mainline
    always sorts above stable, so the blind spot is permanent;
  - the API's **Temurin JRE** is a tarball in `/opt/java/openjdk`; Trivy lists the jars and the
    Ubuntu packages, and no Java runtime;
  - the backup jobs' **curl**, the broker's **Erlang/OTP** and the jobs' **PostgreSQL** client are
    compiled by their upstream images; Trivy sees only the shared libraries next to them.

  `.github/scripts/component_advisories.py` reads the last `FROM` of each Dockerfile, asks the
  image for the version (`nginx -v`, `$JAVA_VERSION`, `curl --version`, `OTP_VERSION`,
  `pg_dump --version`) and fails on what the vendor says applies:

  | Component | Feed | Fails when |
  |---|---|---|
  | nginx | nginx.org security advisories | an advisory's vulnerable range holds the version and its fixed list does not |
  | curl | `curl.se/docs/vuln.json` (OSV) | a `SEMVER` range's introduced/fixed events leave the version affected |
  | Erlang/OTP | GitHub security advisories of `erlang/otp` | the version is past an advisory's first affected release and no fix covers it |
  | PostgreSQL | `postgresql.org/versions.json` | the major is unsupported, or a newer minor exists |
  | Temurin JRE | Adoptium's latest-release API | a newer Temurin release of the same feature version exists |

  A fixed list covers a version when it is past the newest fix, or past the fix on its own branch
  (`major.minor` for nginx, `major` for OTP). OTP publishes one open-ended range per branch, with no
  fix for the branches it no longer maintains, so only the union of an advisory's fixes means
  anything: read one entry at a time, every current release would sit in an old branch's range.
  Severity does not filter, since nginx.org rated a CVSS 8.1 use-after-free "medium", and it has
  since dropped the field from every entry, so a missing one reads as "unrated". The nginx
  `nginx/Windows` ranges and its one advisory rated "none" (CVE-2009-4487, by id now) are skipped. A feed that cannot be read,
  or that holds far fewer entries than it has for years, is an error and never a pass, and so is an
  image that prints no version. The broker's OpenSSL in `/opt/openssl` is not covered: OpenSSL
  publishes no machine-readable advisory feed. The image's `apk upgrade` cannot move any of these
  components, so the base image's version is the shipped one.
  It is a sweep and not a PR gate because a red result often has no remedy yet: three days after
  nginx.org released 1.31.9, `nginx-unprivileged` still had no image of it.
- `base-images.yml` ("Base images") — **every image Terraform pins is a thin wrapper under
  [images/](../images/)**: `FROM` the upstream image by digest, then `apk upgrade`. Upstream images
  lag their distro: `curlimages/curl:8.23.0` carried sixteen krb5 CVEs for weeks after Alpine had
  shipped the fix, and the only remedy was waiting. Dependabot bumps each `FROM` like any Dockerfile.
  Daily, the workflow rebuilds each wrapper and scans it against the image Terraform pins. **It
  publishes only when the rebuild resolves a finding, the `FROM` has moved or the wrapper itself
  changed** (read from the `org.opencontainers.image.base.name` label and from
  `kanbanproject.context-tree`, the git tree hash of the wrapper's directory), so an image changes
  only when that buys something. Without the third reason an edit to a wrapper waited, unpublished,
  for Dependabot's next bump of its base.
  **The wrappers run as their upstream's own unprivileged user** (`USER 70:70` for postgres,
  `USER 100:101` for rabbitmq; curl already does). Every Container Apps job and the broker set
  `command`, which replaces the image's entrypoint, so the entrypoint's `gosu` or `su-exec` that
  `checkov:skip=CKV_DOCKER_3` used to cite never ran: `pg_dump`, `psql` and the restore drill ran as
  root, and the broker ran `rabbitmq-plugins` as root before the entrypoint dropped it. The postgres
  wrapper deletes `gosu`, which nothing calls any more, and its 62 Go findings with it, so no scan
  needs to skip it.
  A rebuild with a finding the pin lacks fails the run. Published images are signed, checked to
  pull anonymously (the Azure jobs have no ghcr credentials), and one `ops(terraform)` PR on
  `ops/base-image-pins` moves every pin. It needs the `BASE_IMAGES_PR_TOKEN` secret, a PAT with
  contents and pull-request write: GitHub Actions may not open PRs here, and a PR pushed with
  `GITHUB_TOKEN` runs no CI, so without it the run pushes the branch and fails with the compare
  link. **The run turns on auto-merge for that PR**, so the required checks are its only gate: a
  PR the PAT opens is not Dependabot's, and `dependabot-auto-merge.yml` never sees it, which left
  every pin waiting on a click although the rebuild had already proved it adds no finding. A rebuild fixes OS packages only; a finding in a compiled binary (gosu, a Go module) still
  waits for upstream. On a PR that touches `images/` the same job builds and compares without
  publishing. `BaseImagesCoverageTest` keeps every wrapper in the matrix, in hadolint and in
  Dependabot, and refuses a Terraform image with no wrapper.
- `terraform-ci.yml` ("Infrastructure CI") — on changes under `terraform/`, to any
  Dockerfile, to any workflow or to `.checkov.yaml`: `fmt -check`, `init -backend=false`,
  `validate`, then **a blocking Checkov scan**. It used to scan `terraform/` alone —
  `.checkov.yaml` pinned both `directory` and `framework` to it — so Checkov's `dockerfile`
  and `github_actions` frameworks never ran, and the workflow's `paths:` filter meant a
  Dockerfile change could not have started it anyway. Widening the config without widening
  the trigger would have been the more dangerous half-fix of the two, since the scan would
  then pass by never running. The two have to stay as wide as each other. The scan reads [.checkov.yaml](../.checkov.yaml),
  which single-sources the invocation so `checkov --config-file .checkov.yaml` reproduces CI
  exactly — worth having now that a failure stops the build. **Every skip lives in that file**,
  one line each, and the reasoning is here rather than beside them: `CKV_AZURE_41`, because an
  expiry on a secret nothing rotates is a scheduled outage and the honest fix is rotation;
  `CKV_AZURE_136`, because geo-redundancy is `true` in `prod.tfvars` and deliberately false in dev
  and uat, which a scan reading the module default cannot see; and `CKV2_AZURE_57`, because the
  Postgres server is reached by VNet integration (a delegated subnet and a private DNS zone, with
  `public_network_access_enabled = false`), which is the alternative to a private endpoint rather
  than the absence of one. The attachment storage account adds two: `CKV_AZURE_33`, because
  there is no queue service on that account to log, and `CKV2_AZURE_1`, customer-managed encryption
  keys, which is the same trade `CKV_AZURE_41` names — a key nothing rotates buys the appearance of
  control and a scheduled outage.
  The wider scope adds three more, and all three are the scanner being wrong rather than
  this repository being lax: `CKV_DOCKER_4` (prefer `COPY` to `ADD`), because the one `ADD`
  is the Application Insights agent fetched by URL with `--checksum=sha256:…`, which `COPY`
  cannot do at all and which is the safer form rather than the laxer one; `CKV_GHA_7`
  (`workflow_dispatch` inputs must be empty), because the inputs are the `target` and
  `origin` overrides the sweeps are dispatched with, and removing them would mean editing a
  repository variable to scan anything by hand; and `CKV2_GHA_1` (top-level permissions must
  not be `write-all`), which fires on `codeql.yml` and `kanban-cd.yml` for **job-level**
  blocks that are neither top-level nor `write-all` — it is reading the wrong thing.
  `CKV_AZURE_59` is skipped because it reads only `public_network_access_enabled`,
  which azurerm 5 deprecates; `.checkov/policies` replaces it with `CKV2_KANBAN_1`,
  which passes an account whose public access is `Disabled` or whose network rules
  deny by default. `CKV_AZURE_189` is skipped the same way: it passes a vault that names
  any IP or subnet and never reads `default_action`, so it fails a vault that denies
  everything but its private endpoint and passes one left open. `CKV2_KANBAN_2` replaces it
  on the same terms as `CKV2_KANBAN_1`. The trigger names `.checkov/**` for the same reason
  it names `.checkov.yaml`.
  Checkov's lock is compiled with `--override overrides.txt`, and a Dependabot re-lock can
  drop the override (#705 put asteval back below its sandbox-escape fix), so the job fails
  when a pin in `overrides.txt` is missing from `requirements.txt`.
  The monitoring VM adds two: `CKV_AZURE_50`, because Run Command is an extension
  operation and it is the only way anyone configures that VM, which has no public IP and
  no inbound SSH; and `CKV_AZURE_93`, customer-managed disk keys, the trade `CKV2_AZURE_1`
  already names.
  The `ansible` framework adds one: `CKV2_ANSIBLE_1` (a `uri` call must use HTTPS), because
  the VM's managed identity token comes from the instance metadata service, which answers
  only on `http://169.254.169.254` - link-local, never routed off the host.
  Grafana adds `CKV_AZURE_249` (a GitHub Actions OIDC trust must be narrow): it reads every
  `azuread_application_federated_identity_credential` as a GitHub trust, and Grafana's trusts
  its own managed identity, issued by Entra. The drift workflow's real GitHub trust is an
  `azurerm_federated_identity_credential`, which the check never covered.
  **It briefly needed two more and earned both back**, which is the
  shape a skip should take whenever it can: `CKV2_AZURE_33` (private endpoint) went when the app's
  traffic moved onto one, and `CKV_AZURE_59` (public network access) went when the account was
  closed to the internet outright. If either fires again, the account has been reopened somewhere —
  see `terraform/front-door-private-origin.md`, which exists to stop that being the fix. They were briefly `# checkov:skip=` comments on the resource, which is
  the more precise home and the more fragile one: bundled with their justification they read as
  prose, and trimming the prose silently deleted the directive and turned CI red. A `skip-check`
  entry cannot be lost that way. What it costs is breadth — the skip applies to any future
  resource of that kind, and there is one Postgres server. **Checkov's version is pinned** — an
  unpinned scanner on a blocking step goes red on somebody else's release day, and the first
  response to that is always to put the escape back. **There is deliberately no `plan` job.** One
  existed, gated off behind `TF_PLAN_ENABLED` and never wired, and measuring it before wiring it
  showed it could not work: the values that gate `count` on the alerts, the Event Grid pair and
  three Key Vault secrets live in gitignored `<env>.local.tfvars`, which CI cannot
  read, so the exact command the job ran against real dev state plans **`0 to add, 2 to change, 15
  to destroy`** where a person's `./tf.sh dev plan` reads **`No changes`**. A permanent
  fifteen-resource destroy diff on every pull request is a standing false alarm in the place this project
  treats as its strongest signal, and the only way to make it truthful is dev's live ACS
  credential in GitHub secrets. Retired rather than fixed; the reasoning is in
  [terraform/README.md](../terraform/README.md). **`tf.sh apply` refuses a stale
  `app_image_tag`**, which is the other half of that variable being required at all: a mutable tag
  rolls no revision, and a *correct* tag nobody moves deploys a commit nobody has looked at. The
  second is what happened - the pin sat on phase 01's commit while ~25 PRs merged, and the apply
  that was meant to ship the broker relay rolled its Terraform onto week-old code with `plan`
  reading *No changes* afterwards, correctly. The check runs before `terraform init` (a refusal
  should not cost a round trip to the backend), compares against the local `origin/main` without
  fetching, and refuses a tag that is not a 40-character SHA, one that is not an ancestor of the
  tip, and one behind it. `--allow-stale-image` is the acknowledgement, for the two cases that are
  decisions rather than oversights: CD has not finished pushing the tip's image yet, or the
  rollback is deliberate. `PinnedImageTagGuardTest` pins the couplings nothing else can see - that
  it runs on `apply` only, that it runs before `init`, and that the flag is stripped before
  Terraform sees an argument it does not know. The Postgres JDBC URL uses
  `sslmode=verify-full`, not `require` — `require` encrypts without authenticating the server. **It
  carries `sslfactory=org.postgresql.ssl.DefaultJavaSSLFactory`, and that half is load-bearing**:
  pgjdbc's default for a verifying mode is `LibPQFactory`, which follows libpq's convention and
  reads `~/.postgresql/root.crt` off disk. It never consults the JDK trust store and does not fall
  back to it — it refuses to connect, with `Could not open SSL root certificate file`. That is not
  hypothetical: `verify-full` sat on `main` for six revisions and the first revision ever to use it
  reached `ActivationFailed` on exactly that. With the factory set, the original reasoning holds and
  is why no cert is bundled: the roots Azure presents ("DigiCert Global Root G2", "Microsoft RSA
  Root Certificate Authority 2017") are already in the JDK trust store.
- [terraform/](../terraform/) — Azure deployment (Container Apps behind a VNet, Postgres Flexible Server, Key Vault, a Storage account for attachments, Managed Redis, Log Analytics and Application Insights, a monitoring VM and a backup region) split into `modules/{vnet,key_vault,postgres,storage,redis,broker,api_app,web_app,grafana_app,mail,diagnostics,backup,db_roles,monitoring_vm}`. **The web/API split is two of the environment's four Container Apps** (the other two are `kanban-broker-<env>` and `kanban-grafana-<env>`): `kanban-web-<env>` (`modules/web_app`, nginx, the only external ingress for the application) and `kanban-api-<env>` (`modules/api_app`, the jar, `external_enabled = false`). Both land in the same `snet-backend`, so the split adds no subnet, no NSG rule and no private endpoint; the blob and Key Vault grants stay with the API identity alone, and the edge gets a second identity granted `Key Vault Secrets User` on the **`GHCR-TOKEN` secret alone** rather than on the vault — a vault-scoped grant would let the nginx container read the Postgres password. The edge proxies to `https://kanban-api-<env>.internal.<env-domain>`: internal ingress still terminates TLS and answers plain HTTP with a 301, and the certificate it presents carries `*.internal.<env-domain>` and verifies against the stock CA bundle, so the hop is authenticated rather than merely allowed by `allow_insecure_connections`. The two modules compose that name independently so neither depends on the other's resources, and a root-level `check` block asserts they still agree — the failure otherwise is a green apply and a 502 on every API call. Renaming a module that holds a generated secret is a state move, not a rebuild (the API module was once `module.container_app`): without `terraform state mv` the JWT secret is recreated with a fresh key and every signed-in user is signed out. The VNet is six subnets: the Container Apps infrastructure subnet, the delegated Postgres subnet, one private-endpoint subnet each for Key Vault, blob and Redis — separate so each service's reachability is its own NSG rule rather than one rule covering all three — and the monitoring VM's. The blob role assignment lives in `api_app` rather than `storage`, because the identity it is granted to is created there and the storage module would otherwise have to depend on the module that depends on it. Environments are separated by distinct backend state keys rather than workspaces: `terraform init -reconfigure -backend-config="key=env/dev/terraform.tfstate"`, then `terraform plan -var-file "dev.tfvars"`. See [terraform/README.md](../terraform/README.md) for the Azure RBAC prerequisites — it is the authoritative doc for infra work.

## i18n

Nine locales live in [frontend/public/locales/](../frontend/public/locales/) (`ar`, `de`, `en`, `es`, `fr`, `it`, `ja`, `pl`, `ru`), loaded at runtime by `i18next-http-backend` with browser language detection. User-facing strings — including every toast raised from `KanbanContext` — go through `t()` with a translation key, so a new message means adding the key to all locale files.

**`i18n.test.js` checks that claim two ways, and the second one is new.** Key parity across the
nine bundles has held all along; what it never looked at was the screen. It read source for one
pattern — a literal passed to `toast.*` — and never a JSX text node or a `title` / `aria-label` /
`placeholder` / `alt` attribute, which is exactly where the leaks were: three Polish strings in a
card popover that every non-Polish reader saw, a `title="row.delete"` rendering the translation
key itself, and around thirty English literals across the task panel, the bench and the demo
banner. Fifty-seven in all, against an artifact that had spotted fourteen by eye.

The widened half **parses the JSX with Babel's own parser rather than matching it with a regex**,
because the shapes that matter cannot be told apart by one: `{isOpen ? 'Hide' : 'Show'}` is prose
and `className={isOpen ? 'open' : ''}` is not, and both are a string literal inside a conditional.
The parser makes the distinction cheap — an expression that is a **child** of an element is on
screen, an expression that is an **attribute value** mostly is not — and it is why
`@babel/parser` is now a declared devDependency rather than something reached through hoisting.
It also reads `a || b` and template literals, which is how it caught a row of dead
`t('key') || 'Polish fallback'` expressions: `t()` never returns a falsy value, so the fallback
was unreachable code whose only effect was to hide a missing key from review.

Most of the Polish leaks needed no new wording at all — `taskActions.description`,
`taskActions.noSubtasks`, `bench.title` and the rest were already there, in all nine bundles,
beside the hardcoded string. That is the argument for the guard rather than for the fixes: the
keys were never the hard part.

**A server error reaches the screen as a sentence keyed by its `code`, never as its body.** Every
service throws through `services/apiError.ts`, which translates `errors.codes.<CODE>` and falls
back by status, then to `errors.generic`. Before that, most calls threw
`new Error(await response.text())`, so a wrong password showed
`{"code":"INVALID_CREDENTIALS",...}` in the sign-in box. **A new `ExceptionIdentifier` needs a
sentence in all nine bundles**: `ErrorCodesAreTranslatedTest` reads the enum, the literal codes in
`GlobalExceptionHandler` and the nginx template, and fails the build on one with no key.

**Mail is the tenth bundle set, and it is on the server (`V11`).** The client picks its own language;
the two moments mail is composed have no client to ask — a verification code is written by a route
whose browser may never be seen again, and an overdue notice by a scheduler with no request at all —
so the account carries a `locale` column and `MailTemplates` reads
`backend/src/main/resources/mail/messages*.properties` through a `ResourceBundleMessageSource`.
There are five messages: a verification code, a reset code, an email-change code, an overdue task
and a board invitation.
`messages.properties` **is** the English one, which is why there is no `messages_en`, and
`fallbackToSystemLocale` is off so an unmatched language falls back to that file rather than to
whatever locale the JVM was started in.

`SupportedLocales` is the single list of what counts as a language here, and
`SupportedLocalesMatchClientTest` fails the build when it stops matching the directories under
`frontend/public/locales` — **adding a tenth language means a client bundle, a `messages_<tag>.properties`
and an entry in `SupportedLocales.TAGS`**, and nothing but that test connects the three. Tags are
stored as the language subtag only (`de-AT` is `de`), because no bundle here has a regional variant.
Signup guesses — the client sends `i18n.language`, the controller falls back to `Accept-Language`,
and an unrecognised tag becomes English without complaint. `PATCH /api/users/{id}` with a `locale`
does not guess: an unsupported tag is `400 UNSUPPORTED_LOCALE`, because that one is a choice rather
than a header. The language switcher writes it whenever somebody is signed in, so the mail follows
the screen without a second control to find.

One trap in the bundles, and it is invisible to every compiler involved: Spring runs a message
through `MessageFormat` only when it is given arguments, so a lone apostrophe is harmless in a
message with no `{0}` and **swallows the rest of the pattern** in one that has them.
`MailTemplatesTest` renders every message in all nine locales and fails on a surviving brace,
which is what that mistake produces.

