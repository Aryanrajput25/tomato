# Railway deployment plan — paid-plan approval required

Deploy the reviewed commit to a **new Tomato project**, with three services and two persistent volumes. The connected account's current project belongs to another application; do not modify it. No cloud resources have been created for this plan.

1. GitHub push and deployment were approved. Corrected commit `5c063765925446fb8c5c9a1f40035420b597cf20` is pushed; its [GitHub Actions run](https://github.com/Aryanrajput25/tomato/actions/runs/51952358994) succeeded. Railway rejected project creation with "Your trial has expired. Please select a plan to continue using Railway." No project or resources were created. Obtain paid-plan and spending-cap approval before provisioning.
2. Create a private Railway project named `tomato`, production environment. Create `mysql` from `mysql:8.4`, `redis` from `redis:7.4-alpine`, and `backend` from the reviewed repository commit using its Dockerfile. Keep data services on private networking.
3. Attach a persistent MySQL volume at `/var/lib/mysql` and Redis volume at `/data`. Set MySQL `MYSQL_DATABASE=tomato`, `MYSQL_USER=tomato`, and distinct random MYSQL_PASSWORD/MYSQL_ROOT_PASSWORD secrets. Set a random REDIS_PASSWORD secret.
4. Redis start command (Railway overrides ENTRYPOINT in exec form):

   ```sh
   /bin/sh -c 'exec /usr/local/bin/docker-entrypoint.sh redis-server --appendonly yes --dir /data --requirepass "$REDIS_PASSWORD"'
   ```

   This explicitly retains the official Redis entrypoint, including its data-directory ownership and user handling. The shell expands the password inside the container rather than placing it in configuration source. See [Railway start-command documentation](https://docs.railway.com/deployments/start-command#configure-the-start-command).
5. Set backend variables securely:

   | Variable | Value |
   |---|---|
   | DATABASE_URL | `jdbc:mysql://${{mysql.RAILWAY_PRIVATE_DOMAIN}}:3306/tomato?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true` |
   | DATABASE_USER | `tomato` |
   | DATABASE_PASSWORD | `${{mysql.MYSQL_PASSWORD}}` |
   | REDIS_HOST | `${{redis.RAILWAY_PRIVATE_DOMAIN}}` |
   | REDIS_PORT | `6379` |
   | REDIS_PASSWORD | `${{redis.REDIS_PASSWORD}}` |
   | JWT_SECRET | Newly generated random secret, at least 32 bytes; retain across restarts |
   | EVAL_MODE_ENABLED | `true` |
   | PAYMENT_WEBHOOK_SECRET | `whsec_aiopen_r2_test` |
   | RATE_LIMIT_API | `6000` |
   | RATE_LIMIT_LOCATION | `120` |
   | OFFER_TIMEOUT_SECONDS | `30` |
   | RIDER_OFFLINE_SECONDS | `60` |
   | AI_API_KEY | Groq key entered through Railway secret variables; never source control |
   | AI_BASE_URL | `https://api.groq.com/openai/v1` |
   | AI_MODEL | `openai/gpt-oss-120b` (available and tool-tested during this audit) |
   | ADMIN_BOOTSTRAP_ENABLED | `true` for initial bootstrap |
   | ADMIN_EMAIL | Operator-selected administrator address |
   | ADMIN_PASSWORD | Random secret meeting the 12-character / 72-byte password bounds |

   Railway supplies PORT. The application sets MySQL session time zone to UTC and runs Flyway, then Hibernate validation. Disable ADMIN_BOOTSTRAP_ENABLED after the account is provisioned; subsequent starts never overwrite an existing password or upgrade an ordinary account.
6. Commit the staged Railway changes only after approval. Wait for database readiness and successful backend health. Obtain a public backend domain with TLS, directed to the backend PORT. Use `/actuator/health` for the configured health check.
7. Verify the public deployment using the following commands with secrets supplied through the operator environment:

   ```sh
   curl -fsS "$API_URL/actuator/health"
   curl -fL "$API_URL/docs"
   PAYMENT_WEBHOOK_SECRET=... API_URL="$API_URL" node scripts/smoke.mjs
   PAYMENT_WEBHOOK_SECRET=... API_URL="$API_URL" AI_MODEL=openai/gpt-oss-120b node scripts/verify-live-ai.mjs
   ```

   These exercise evaluator actors, signed payment, real dispatch/acceptance, location, delivery and genuine support tool calls. Separately log in through `/api/auth/login`, then call `/api/ops/delays?limit=50` with the ADMIN JWT; repeat as a customer and without a JWT to confirm 403/401. Open an authenticated SSE subscription through the public proxy, move the assigned rider and change order state, and verify snapshot/movement/status/heartbeat events, reconnection and cleanup. Run both scattered simulator scenarios against isolated deployment evaluation data. Check all three bonus features with explicit compatibility, surge-demand and reduced-rate-limit probes; restore RATE_LIMIT_API=6000 afterward.
8. Save the actual public URL, deployed commit, live CI run, health/SSE/provider/probe results before marking cloud verification complete. Never substitute local results for deployment verification.

The corrected source commit has verified green remote CI. The public backend deployment is **blocked by the expired Railway trial and paid-plan approval**, not verified. Hosting consumes Railway resources; the project has a backend service, MySQL service, Redis service and two volumes. Exact usage charges depend on the account plan and runtime consumption; no cost estimate is invented here.
