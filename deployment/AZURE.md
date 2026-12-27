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

The final measured verification and submission checklist will be added after the public tests complete. Historic Render results remain historical and are not Azure evidence.

References: [Spring forwarding](https://docs.spring.io/spring-boot/3.5/how-to/webserver.html), [Caddy header handling](https://caddyserver.com/docs/caddyfile/directives/reverse_proxy), [Caddy automatic HTTPS](https://caddyserver.com/docs/automatic-https), [Docker restart policies](https://docs.docker.com/engine/containers/start-containers-automatically/).
