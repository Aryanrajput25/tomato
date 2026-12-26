#!/usr/bin/env python3
"""Run scratch-provider checks; credentials stay in an ignored local file."""
import json, os, subprocess, sys, time
from pathlib import Path
root = Path(__file__).resolve().parent.parent
os.chdir(root)
private = root / '.local'
private.mkdir(mode=0o700, exist_ok=True)
source = root / '.env.providers'
if not source.exists():
    sys.exit('Create the ignored .env.providers file from deployment/providers.env.example.')
source.chmod(0o600)
values = {}
for line in source.read_text().splitlines():
    line = line.strip()
    if line and not line.startswith('#'):
        k, sep, v = line.partition('=')
        if not sep:
            sys.exit('Invalid provider environment format; use plain KEY=value lines.')
        values[k.strip()] = v.strip().strip('\"\'')
required = ['DATABASE_URL', 'DATABASE_USER', 'DATABASE_PASSWORD', 'REDIS_HOST', 'REDIS_PORT', 'REDIS_PASSWORD']
if any(not values.get(k) for k in required) or 'POSTGRES_HOST' in values.get('DATABASE_URL', ''):
    sys.exit('Provider details are not ready. Fill .env.providers privately; no credentials displayed.')
if values.get('PROVIDER_PREFLIGHT_ISOLATED') != 'true':
    sys.exit('Set PROVIDER_PREFLIGHT_ISOLATED=true only for your isolated empty free provider database.')
if values.get('PGSSLROOTCERT'):
    sys.exit('A custom CA was specified; configure the PostgreSQL sslrootcert before running. Certificate verification stays enabled.')
# Compile/runtime output can contain private hostnames; capture it in an ignored 0600 log.
logpath = private / 'provider-preflight.log'
fd = os.open(logpath, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
with os.fdopen(fd, 'w') as log:
    commands = [
        ['./mvnw', '-q', '-DskipTests', 'compile', 'dependency:build-classpath', '-Dmdep.outputFile=.local/provider-classpath.txt'],
    ]
    for command in commands:
        if subprocess.run(command, stdout=log, stderr=log).returncode:
            sys.exit('Provider check build failed; private diagnostic log saved.')
    cp = str(root/'target/classes') + os.pathsep + (private/'provider-classpath.txt').read_text().strip()
    classes = private / 'provider-classes'
    classes.mkdir(exist_ok=True)
    if subprocess.run(['javac', '--release', '17', '-cp', cp, '-d', str(classes), 'scripts/provider/ProviderPreflight.java'], stdout=log, stderr=log).returncode:
        sys.exit('Provider check compilation failed; private diagnostic log saved.')
    child = os.environ.copy()
    child.update(values)
    started = time.time()
    result = subprocess.run(['java', '-Xmx192m', '-XX:ActiveProcessorCount=2', '-cp', str(classes)+os.pathsep+cp, 'com.tomato.ProviderPreflight'], env=child, stdout=log, stderr=log)
report_path = root/'reports/provider-preflight.json'
if not report_path.exists() or report_path.stat().st_mtime < started:
    sys.exit('Provider process failed before writing a report; private diagnostic log saved.')
report = json.loads(report_path.read_text())
print('Provider preflight: ' + ('PASS' if report.get('passed') else 'FAIL at ' + report.get('failed_phase', 'unknown')))
print('Sanitized evidence: reports/provider-preflight.json')
sys.exit(result.returncode)
