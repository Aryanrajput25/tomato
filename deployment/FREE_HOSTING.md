# Free deployment runbook — checked 26 December 2026

**Superseded decision:** the newer requirement excludes payment-card details. OCI signup generally requires a card, so this OCI proposal no longer qualifies. See [the card-free assessment](CARD_FREE_ASSESSMENT.md) for Render, MySQL/Redis providers and ngrok. The prior instructions below are retained as a conditional reference, not a recommendation under the new constraint.

No resources were provisioned by preparing this runbook. Railway remains blocked, MailQ is untouched, and no paid plan is authorized. This is a deployment proposal, not cloud verification.

## Recommendation and assignment gate

Use one Oracle Cloud Always Free Ampere A1 VM running the existing Docker Compose stack, with Caddy terminating TLS. MySQL 8.4, Redis 7.4, Java 17, row locks, uniqueness/capacity constraints, asynchronous workers, Redis Streams, SSE and actual Groq tools remain unchanged. This creates a fresh evaluation deployment; it does not transfer or replace the current local database.

Oracle's current free allowance is **2 OCPUs / 12 GB RAM**, 1,500 OCPU-hours / 9,000 GB-hours monthly, with 200 GB combined boot/block storage across the tenancy. Do not use older 4-OCPU/24-GB tutorials. Choose the home region and count any existing allocations. Capacity is not guaranteed; idle instances can be reclaimed. Keep an unpaid Free Tier account: no Pay As You Go upgrade, trial-only services, paid images, NAT gateway or extra paid resources. Stop if the console cannot confirm Always Free eligibility. Budget alerts alone do not enforce a zero bill.

[Oracle resource limits](https://docs.oracle.com/en-us/iaas/Content/FreeTier/freetier_topic-Always_Free_Resources.htm), [account terms](https://docs.oracle.com/en-us/iaas/Content/FreeTier/freetier.htm). Signup generally requires identity/card verification; Oracle says it does not bill the card without an upgrade. Temporary authorization holds can occur: [FAQ](https://www.oracle.com/cloud/free/faq/).

The supplied brief asks for Railway-compatible configuration, which remains in the repository. It does not establish permission to substitute a hosting provider or submit a laptop tunnel. Obtain evaluator acceptance of Oracle hosting; separately obtain explicit acceptance before using local hosting for submission. Suggested clarification: “May I submit the unchanged Docker Compose backend on OCI Always Free, or temporarily through a stable Cloudflare named tunnel, because Railway requires payment?”

Fastest conditional choice: if Oracle already has available A1 capacity, use it. If signup/capacity blocks it and you already own a Cloudflare-managed domain, a named tunnel to the working local stack is faster for a supervised evaluation. Neither free option has guaranteed availability. A newly purchased domain would violate the zero-charge requirement.

## 1. Provision the free VM manually

In OCI Console, select the home region; create a separate `tomato` compartment and VM:

- Shape `VM.Standard.A1.Flex`, **2 OCPUs, 12 GB RAM**, Ubuntu 24.04 ARM64 image eligible for Always Free. Select on-demand capacity, not preemptible capacity.
- One 50-GB boot volume, within the tenancy's remaining free storage; no extra volumes or paid performance options. The Compose named volumes live on this disk.
- Public subnet, Internet Gateway and default route; one public IPv4. Do not add a load balancer, NAT gateway, managed database or Kubernetes.
- SSH public key; ingress TCP 22 only from your current IP `/32`, TCP 80/443 from the Internet. Keep 3306, 6379, 3307, 6380 and 8080 closed publicly. Allow outbound DNS, HTTPS for Groq/images and normal response traffic.
- Check the final free eligibility and tenancy totals before Create. If A1 is out of capacity, try another availability domain in the same home region or wait. Do not upgrade or substitute a paid shape.

Use an existing hostname, or register a free subdomain at [DuckDNS](https://www.duckdns.org/) and set its IPv4 to the VM address in the dashboard. DuckDNS provides a free hostname; it is not usable as your own Cloudflare zone. Avoid a stale AAAA record. DNS must resolve to this VM before certificate issuance.

## 2. Install Docker on the new Ubuntu VM

From your Mac, connect with `ssh -i /path/to/oci-private-key ubuntu@VM_PUBLIC_IP`. These commands target a fresh VM, not the existing local Docker environment. Docker supports ARM64; MySQL's official 8.4 image also publishes ARM64. Build the existing Dockerfile natively; do not force `linux/amd64` emulation.

```bash
sudo apt-get update
sudo apt-get install -y ca-certificates curl git python3
sudo install -m 0755 -d /etc/apt/keyrings
sudo curl -fsSL https://download.docker.com/linux/ubuntu/gpg -o /etc/apt/keyrings/docker.asc
sudo chmod a+r /etc/apt/keyrings/docker.asc
. /etc/os-release
printf 'Types: deb\nURIs: https://download.docker.com/linux/ubuntu\nSuites: %s\nComponents: stable\nArchitectures: %s\nSigned-By: /etc/apt/keyrings/docker.asc\n' "$VERSION_CODENAME" "$(dpkg --print-architecture)" | sudo tee /etc/apt/sources.list.d/docker.sources >/dev/null
sudo apt-get update
sudo apt-get install -y docker-ce docker-ce-cli containerd.io docker-buildx-plugin docker-compose-plugin
sudo systemctl enable --now docker
sudo docker compose version
```

Use Compose >=2.24.4 for the `!override` tag. If the VM image has an active host firewall, allow TCP 80/443 there as well without removing its SSH or OCI rules. Docker publishes ports independently of UFW; the OCI ingress policy and overlay's removed internal port mappings are essential.

[Docker Ubuntu installation](https://docs.docker.com/engine/install/ubuntu/), [Compose merging](https://docs.docker.com/reference/compose-file/merge/), [official MySQL architectures](https://raw.githubusercontent.com/docker-library/official-images/master/library/mysql).

## 3. Fetch the code and install the supplied deployment files

```bash
git clone https://github.com/Aryanrajput25/tomato.git
cd tomato
git checkout d501b534b2acedaaa5d32a11a7483588ba7f0a95
mkdir -p deployment
```

The free-hosting files accompanying this runbook have not yet been pushed. Secure-copy `deployment/compose.free.yaml` and `deployment/Caddyfile.free` from the local working tree into this checkout's `deployment/` directory. They contain no credentials. From the local repository root on your Mac, after the VM checkout exists:

```bash
scp -i /path/to/oci-private-key deployment/compose.free.yaml deployment/Caddyfile.free \
  ubuntu@VM_PUBLIC_IP:tomato/deployment/
```

They add restart policies, memory/log bounds and TLS, and remove host port mappings for MySQL, Redis and the application. They do not change any application logic or database settings.

## 4. Create a private environment without printing secrets

On the VM, inside the new checkout, run the following once. It refuses to replace an existing `.env`. Enter the existing Groq key only at the hidden prompt. Confirm in the Groq console that its organization is on **Free**, not the paid Developer plan, before using it; no paid upgrade is authorized. Free model/rate limits still apply.

```bash
umask 077
python3 - <<'PY'
from pathlib import Path
import getpass, secrets, json, os
if Path('.env').exists():
    raise SystemExit('Existing .env preserved; edit it privately instead.')
host = input('Public DNS hostname (no https://): ').strip()
email = input('Administrator email: ').strip()
key = getpass.getpass('Groq API key (hidden): ').strip()
if not host or any(c.isspace() for c in host) or '/' in host or not email or not key:
    raise SystemExit('Hostname, admin email and key are required.')
admin = secrets.token_urlsafe(30)
values = {
    'PUBLIC_HOST': host, 'PORT': '8080',
    'DATABASE_PASSWORD': secrets.token_hex(24),
    'MYSQL_ROOT_PASSWORD': secrets.token_hex(24),
    'JWT_SECRET': secrets.token_hex(48),
    'EVAL_MODE_ENABLED': 'true',
    'PAYMENT_WEBHOOK_SECRET': 'whsec_aiopen_r2_test',
    'RATE_LIMIT_API': '6000', 'RATE_LIMIT_LOCATION': '120',
    'AUTH_RATE_LIMIT': '30',
    'OFFER_TIMEOUT_SECONDS': '30', 'RIDER_OFFLINE_SECONDS': '60',
    'AI_BASE_URL': 'https://api.groq.com/openai/v1',
    'AI_MODEL': 'openai/gpt-oss-120b', 'AI_API_KEY': key,
    'ADMIN_BOOTSTRAP_ENABLED': 'true', 'ADMIN_EMAIL': email,
    'ADMIN_PASSWORD': admin,
}
if any('\n' in v or '\r' in v for v in values.values()):
    raise SystemExit('Multiline values are not supported.')
# Generated values are safe; quote operator-provided values for Compose .env.
def quote(v):
    return "'" + v.replace('\\', '\\\\').replace("'", "\\'") + "'"
fd = os.open('.env', os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
with os.fdopen(fd, 'w') as f:
    f.write(''.join(k + '=' + quote(v) + '\n' for k, v in values.items()))
Path('.local').mkdir(mode=0o700, exist_ok=True)
p = Path('.local/admin.json')
p.write_text(json.dumps({'email': email, 'password': admin}))
p.chmod(0o600)
print('Private environment and admin credential file created; no secrets displayed.')
PY
sudo docker compose --env-file .env -f compose.yaml -f deployment/compose.free.yaml config --quiet
sudo docker compose --env-file .env -f compose.yaml -f deployment/compose.free.yaml up -d --build --wait --wait-timeout 600
sudo docker compose --env-file .env -f compose.yaml -f deployment/compose.free.yaml ps
```

Do not run a full `docker compose config`, `printenv` or inspect container environments in shared output. The base Compose file already maps the correct database/Redis services and the required Groq variable names. Its 30/60-second dispatch settings remain unchanged. Redis has no public port; both stores remain on the private Compose network. Groq remains a real external API call, not a local mock. Keep the existing JWT secret stable after creation.

Caddy automatically obtains a trusted certificate for the public DNS hostname with ports 80/443 reachable. Its default handling flushes `text/event-stream` immediately; this configuration adds no compression, response buffering or short stream timeout. [Caddy HTTPS](https://caddyserver.com/docs/automatic-https), [streaming](https://caddyserver.com/docs/caddyfile/directives/reverse_proxy).

## 5. Verify the actual public deployment

Run Node scripts from a separate local checkout/work directory with current Node (built-in fetch), so generated cloud reports do not replace the existing local evidence. Reports are newly observed evidence, not a promised result.

```bash
export API_URL=https://YOUR_HOSTNAME
export PAYMENT_WEBHOOK_SECRET=whsec_aiopen_r2_test
export AI_MODEL=openai/gpt-oss-120b
curl -fsS "$API_URL/actuator/health"
curl -fLsS "$API_URL/docs" -o /tmp/tomato-swagger.html
curl -fsS "$API_URL/v3/api-docs" -o /tmp/tomato-openapi.json
node scripts/smoke.mjs
node scripts/verify-live-ai.mjs
```

The smoke test exercises evaluator actors, signed payment, async dispatch, acceptance and delivery. The live-AI test requires `ai_tool_call`, actual tool execution, latest rider coordinates, real response IDs and cross-customer 403. A fallback is a failed genuine-AI check. Confirm the model is still available in the account; free-tier 429s are not evidence of AI success. [Groq free/paid billing](https://console.groq.com/docs/billing-faqs), [account rate limits](https://console.groq.com/docs/rate-limits).

For admin checks, securely copy `.local/admin.json` into an ignored private local file, set `ADMIN_CREDENTIALS_FILE` to its absolute path, then run `node scripts/verify-ops.mjs`. It checks admin login, customer registration, grounded delay classification and 401/403 access. After bootstrap and checks, privately change `ADMIN_BOOTSTRAP_ENABLED=false` in the VM `.env`, then repeat the Compose `up -d --wait` command (without a rebuild). The persisted administrator remains valid.

Exercise public SSE with an actual authorized customer/order pair from the evaluator API:

```bash
curl -N --max-time 45 -H "Authorization: Bearer $CUSTOMER_TOKEN" \
  "$API_URL/api/orders/$ORDER_ID/track"
```

While this runs, send the assigned rider's location pings and valid order transitions from a second client. Require an immediate snapshot, current coordinates/status changes and subsequent heartbeat events before the connection closes; reconnect and check a fresh snapshot. Curl's timeout after 45 seconds is expected for this long-lived stream. Tokens must stay out of reports/history. Inspect the stream from an external network, not only localhost.

For load/SSE, run the existing scattered scenarios one at a time against isolated evaluation data, preserving separate output labels. Allow old rider heartbeats to expire (at least 65 seconds) between independent runs. For the strongest database invariants, run the simulator on the VM with Node installed and `--audit-compose=true`; it can query this same Compose MySQL instance. Never reset or delete an existing database/volume to obtain isolation without authorization.

```bash
node scripts/simulate.mjs --url="$API_URL" --orders=200 --duration=30 --label=oci-scattered --exercise-expiry=true
# After the first run completes and previous riders become offline:
node scripts/simulate.mjs --url="$API_URL" --orders=300 --duration=120 --label=oci-scattered --exercise-expiry=true
```

Check all orders delivered, zero request/invariant failures, rejected late acceptance, reassignment and live tracking events. Run the 27-test Testcontainers suite separately with `./mvnw spotless:check verify`; it verifies route-compatible batching, surge bounds, Redis 429s, capacity races, durable idempotency and payment replay. It is regression evidence, not proof of a remote request path. Also verify public batching with two compatible paid/READY orders assigned to one capacity-2 rider, surge radius via authenticated metrics under actual local demand, and 429/Retry-After using a dedicated fresh actor above the configured limit. Do not lower shared evaluator limits. Keep API=6000 and location=120.

Public API: `https://YOUR_HOSTNAME`; Swagger: `https://YOUR_HOSTNAME/docs`. These are templates until provisioning and public checks succeed. No free VM benchmark or public URL has yet been verified.

## Temporary fallback: named Cloudflare Tunnel to the local stack

Use only if the evaluator permits local hosting and an existing domain is already on Cloudflare. Publishing an application does not require a paid Access plan. Do not purchase a domain. **Quick Tunnels (`trycloudflare.com`) do not support SSE**, have a 200-in-flight-request limit and changing URLs, so they cannot meet this evaluation. [Named setup](https://developers.cloudflare.com/tunnel/get-started/), [free publishing](https://developers.cloudflare.com/cloudflare-one/networks/connectors/cloudflare-tunnel/routing-to-tunnel/), [Quick Tunnel limitations](https://developers.cloudflare.com/tunnel/get-started/quick-tunnels/).

Leave the working local Docker stack and private `.env` intact. Verify `http://localhost:8080/actuator/health` first. Install and run `cloudflared` on the Mac host so `localhost:8080` reaches the published application, rather than a different container's loopback:

```bash
brew install cloudflared
cloudflared tunnel login
cloudflared tunnel create tomato-evaluation
```

Save the resulting tunnel UUID. Create a private config at `$HOME/.cloudflared/tomato.yml` with the following contents, substituting the actual UUID, hostname and absolute credentials-file path reported by `create`:

```yaml
tunnel: YOUR_TUNNEL_UUID
credentials-file: /ABSOLUTE/PRIVATE/PATH/YOUR_TUNNEL_UUID.json
ingress:
  - hostname: tomato.YOUR_EXISTING_DOMAIN
    service: http://localhost:8080
  - service: http_status:404
```

```bash
chmod 600 "$HOME/.cloudflared/tomato.yml"
cloudflared tunnel route dns tomato-evaluation tomato.YOUR_EXISTING_DOMAIN
cloudflared tunnel --config "$HOME/.cloudflared/tomato.yml" ingress validate
cloudflared tunnel --config "$HOME/.cloudflared/tomato.yml" run tomato-evaluation
```

Keep the credential JSON private (mode 600). In Cloudflare, bypass caching for this API hostname and do not attach interactive Access authentication, bot challenges or login redirects that would block evaluator requests; the application's existing JWT/ownership checks remain active. Keep raw webhook bodies untouched. Allow cloudflared outbound port 7844. Validate health/docs, real AI, signed payments, SSE and both load scenarios through this hostname using the same checks above. A named tunnel must pass live SSE verification; configuration alone is insufficient. [Locally managed tunnel commands](https://developers.cloudflare.com/tunnel/features/locally-managed-tunnels/create-local-tunnel/).

Keep Docker Desktop running, the Mac powered and on a stable network, lid open and sleep disabled for the evaluation window (`caffeinate -is` in another terminal). The URL fails when the machine/network/tunnel stops. Do not submit this as an always-on cloud deployment. Electricity/network usage still exists even though no new cloud subscription is needed.

## Persistence and recovery

All three application services restart unless manually stopped; MySQL and Redis retain the existing named volumes and Redis AOF. Caddy retains certificates. Never use `docker compose down -v`. Securely back up MySQL, Redis persistence and `.env` off the VM before any destructive maintenance; backups and idle reclamation remain operator responsibilities. This is a single-node evaluation deployment, not high availability. Re-run public SSE and AI verification after a reboot or update.

Local preparation verification: the merged Compose model was validated with placeholder credentials; only Caddy ports 80/443 are published, restart policies exist and evaluation rate/timeouts are retained. The OCI deployment, ARM build, certificate issuance and external SSE/provider checks remain unexecuted. These local templates/runbook are not yet pushed to GitHub.
