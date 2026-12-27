# Tomato on the existing Azure VM

Public API: https://tomato-aryan.indiasouthcentral.cloudapp.azure.com

The existing VM runs host-installed Caddy and three Docker Compose services: Spring Boot/Java 17, PostgreSQL 17 and Redis 7.4. PostgreSQL is authoritative; Redis supplies GEO, heartbeats, Streams, Pub/Sub and rate limits. No new cloud resource is required.

```sh
cd ~/tomato
docker compose -f compose.yaml -f deployment/compose.azure.yaml up -d --build
sudo caddy validate --config deployment/Caddyfile.azure
sudo install -o root -g root -m 644 deployment/Caddyfile.azure /etc/caddy/Caddyfile
sudo systemctl reload caddy
```

Keep `.env` owner-only (`chmod 600 .env`) and ignored by Git. Set the JWT, SQL and AI credentials there; never paste them into tickets or commits. Keep `PAYMENT_WEBHOOK_SECRET=whsec_aiopen_r2_test` only for the required evaluator contract. `EVAL_MODE_ENABLED=true` deliberately enables the assignment actor endpoint; disable it when the evaluation period ends.

The Azure overlay publishes only `127.0.0.1:8080` for host Caddy. PostgreSQL and Redis have no host port bindings. Caddy alone exposes HTTP/HTTPS, redirects HTTP, manages renewal, and replaces incoming forwarding headers. Spring uses the `framework` forwarding strategy only behind this private proxy. The base Compose file defaults to `none` for direct local use.

All three containers use `unless-stopped` and persistent database/AOF volumes. Docker and Caddy must remain enabled in systemd. The VM runs independently of SSH sessions and the local computer; a local tunnel is not involved. Caddy's host certificate storage must persist under its systemd state directory. Do not delete volumes or run `docker compose down -v`.

The application is capped at 3 GiB with a 1 GiB heap, PostgreSQL at 2 GiB and Redis at 512 MiB. Normal SQL capacity is retained; do not apply the restrictive Render-free profile to Azure. Logs rotate at 10 MiB × 3 files per container.

For credential rotation, make a private PostgreSQL dump first, stop the app, change the actual PostgreSQL role password over stdin, atomically replace the ignored `.env`, and recreate the app/database containers using these same named volumes. Merely changing `POSTGRES_PASSWORD` does not change an existing role's password. Check old-password rejection, new-password acceptance, JWT revocation, row counts and volume identities. Never place secret values in process arguments or command output.

## Verified evaluation — 27 December 2026

The unchanged public 300-order/100-rider evaluation delivered **300/300**, created orders in **117.394 seconds** (120-second limit), and measured **566 / 1117 / 2170 ms** dispatch p50/p95/p99. There were **0 failed requests, 0 double assignments, 0 capacity violations and 0 counter mismatches**. It received **153 SSE events**, rejected the deliberately late acceptance with 409, and reassigned the expired offer. Direct SQL confirms all 300 payments, assignments and complete state histories.

See [final audit](../AUDIT_REPORT.md), [unchanged load JSON](../reports/azure-public-300.json), [direct SQL audit](../reports/azure-database-audit.json) and [resource samples](../reports/azure-load-resources.json). Both profiles pass all 35 actual-service integration tests. The public checks cover genuine Groq tool calls, signed/replayed/invalid payments, idempotent order creation, state permissions, SSE/ETA, surge, batching and actual rate limiting. [Swagger browser proof](../reports/azure-swagger-https.png) shows HTTPS Try it out returning 200.

Repeat the original workload from a separate machine (Node 20+), with the assignment webhook secret provided privately through the environment:

```sh
node scripts/simulate.mjs --url=https://tomato-aryan.indiasouthcentral.cloudapp.azure.com --orders=300 --duration=120 --label=azure-public --exercise-expiry=true
```

Do not overlap evaluations. Let previous rider heartbeats expire before independent runs. This unchanged command deliberately does not use `--audit-compose=true`, which would inspect the client machine's database. Audit the actual Azure database through SSH separately, using the order-ID set difference for that isolated run. Public contract and bonus checks are reproducible with `scripts/verify-azure-contracts.mjs` and `scripts/verify-azure-bonus.mjs`; both require PAYMENT_WEBHOOK_SECRET in the environment.

## Reliability and handoff

Data-volume recreation and actual app-process crash recovery were tested before load. Systemd keeps Docker/Caddy independent of SSH; the backend is not served by the MacBook. No VM reboot or physical Mac shutdown was performed. Certificate renewal is automatically configured; its future execution has not been observed. The certificate verified on 27 December expires 27 March 2027. Caddy stores certificate/account state persistently under `/var/lib/caddy/.local/share/caddy`.

Install the bounded Caddy failure-restart policy without changing HTTPS configuration:

```sh
sudo install -d -m 755 /etc/systemd/system/caddy.service.d
sudo install -o root -g root -m 644 deployment/caddy-restart.conf /etc/systemd/system/caddy.service.d/restart.conf
sudo systemctl daemon-reload
sudo systemctl enable docker caddy
```

The private pre-rotation SQL dump is `.local/azure-pre-rotation.dump` (mode 600) on the VM. It is a local safety copy, not an off-VM disaster-recovery system. Never delete the named volumes. Keep the existing evaluator webhook secret unchanged. Keep the evaluation endpoint enabled for submission, then disable it after evaluation. The administrator was bootstrapped once; disable ADMIN_BOOTSTRAP_ENABLED after provisioning. Credentials remain only in the protected remote environment; never commit them or put them in command arguments.

The original MySQL backup branch remains preserved. Older Render results are historical; no Railway/Render resource was changed during this Azure completion.

References: [Spring forwarding](https://docs.spring.io/spring-boot/3.5/how-to/webserver.html), [Caddy header handling](https://caddyserver.com/docs/caddyfile/directives/reverse_proxy), [Caddy automatic HTTPS](https://caddyserver.com/docs/automatic-https), [Docker restart policies](https://docs.docker.com/engine/containers/start-containers-automatically/).

## Resource measurements

35 read-only samples covered the workload and cooldown. Peak Docker CPU/memory (100% CPU means one core):

| Container | Peak CPU | Peak memory |
|---|---:|---:|
| tomato-app-1 | 158.19% | 601.3 MiB |
| tomato-postgres-1 | 29.63% | 107.9 MiB |
| tomato-redis-1 | 5.42% | 6.5 MiB |

No OOM or load-time restart occurred; all sampled capacity/assignment/counter invariants were zero. App startup log durations were 9.614 and 9.343 seconds. Post-load app CPU was 0.44–0.52% of one core with approximately 601 MiB resident container memory; host MemAvailable was approximately 6.23 GiB. These samples do not establish a production capacity ceiling. See [operations evidence](../reports/azure-operations.json) and [resource summary](../reports/azure-resource-summary.json). Caddy is enabled and now also uses an on-failure restart policy with a five-second delay.
