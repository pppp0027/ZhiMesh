"""Shared harness for S6 isolated Docker Compose verification scripts.

All secrets are generated ephemerally per run and never written to the repo.
All runs stay strictly on the isolated internal Docker network and loopback.
"""
import hashlib
import json
import math
import os
import re
import secrets
import statistics
import subprocess
import threading
import time
import urllib.parse
import uuid
from pathlib import Path

import bcrypt
import requests

REPO_ROOT = Path(__file__).resolve().parents[2]
DOCKER_DIR = REPO_ROOT / "docker"
RESULTS_DIR = Path(__file__).resolve().parent / "results"
DEFAULT_ARTIFACTS_DIR = Path(os.environ.get("S6_ARTIFACTS_DIR", "/tmp/zhimesh-s6-artifacts"))

# Total backend resource budget shared equally across A, B, and C (4.0 vCPU / 3584 MiB).
# Column D uses the identical backend budget as C plus a separately accounted ArgusGate cap.
COLUMN_PROFILES = {
    "A": {
        "name": "A 单体直连",
        "services": ["api", "gateway"],
        "use_gateway": False,
        "use_argusgate_llm": False,
        "db_account_mode": "single",
        "env": {
            "S6_API_CPUS": "4.0",
            "S6_API_MEM_LIMIT": "3584m",
            "S6_API_JAVA_OPTS": "-Xms512m -Xmx2048m -XX:+UseG1GC -Xlog:gc*,gc+heap=info:file=/data/zhimesh-logs/gc-api.log:time,uptime,level,tags",
            "ZHIMESH_KNOWLEDGE_MODE": "local",
            "ZHIMESH_KNOWLEDGE_INDEXING_MODE": "local",
            "ZHIMESH_KNOWLEDGE_WRITE_MODE": "local",
            "ZHIMESH_API_INDEXING_CONSUMER_ENABLED": "true",
            "ZHIMESH_API_CLAIM_TYPES": "FULLTEXT,EMBEDDING",
            "ZHIMESH_API_RECOVERY_ENABLED": "true",
            "ZHIMESH_API_RECONCILE_ENABLED": "true",
            "ZHIMESH_API_LEGACY_RECOVERY_ENABLED": "false",
            "ZHIMESH_API_ROUTE_PROFILE_SCHEDULER_ENABLED": "true",
        },
    },
    "B": {
        "name": "B 独立 worker",
        "services": ["api", "indexing-worker", "gateway"],
        "use_gateway": False,
        "use_argusgate_llm": False,
        "db_account_mode": "mixed_b",
        "env": {
            "S6_API_CPUS": "2.5",
            "S6_API_MEM_LIMIT": "2560m",
            "S6_API_JAVA_OPTS": "-Xms512m -Xmx1408m -XX:+UseG1GC -Xlog:gc*,gc+heap=info:file=/data/zhimesh-logs/gc-api.log:time,uptime,level,tags",
            "S6_WORKER_CPUS": "1.5",
            "S6_WORKER_MEM_LIMIT": "1024m",
            "S6_WORKER_JAVA_OPTS": "-Xms256m -Xmx640m -XX:+UseG1GC -Xlog:gc*:file=/data/zhimesh-logs/gc-worker.log:time,uptime,level,tags",
            "ZHIMESH_KNOWLEDGE_MODE": "local",
            "ZHIMESH_KNOWLEDGE_INDEXING_MODE": "local",
            "ZHIMESH_KNOWLEDGE_WRITE_MODE": "local",
            "ZHIMESH_API_INDEXING_CONSUMER_ENABLED": "false",
            "ZHIMESH_API_CLAIM_TYPES": "",
            "ZHIMESH_API_RECOVERY_ENABLED": "false",
            "ZHIMESH_API_RECONCILE_ENABLED": "false",
            "ZHIMESH_API_LEGACY_RECOVERY_ENABLED": "false",
            "ZHIMESH_API_ROUTE_PROFILE_SCHEDULER_ENABLED": "true",
        },
    },
    "C": {
        "name": "C 2+1 直连",
        "services": ["api", "knowledge", "indexing-worker", "gateway"],
        "use_gateway": False,
        "use_argusgate_llm": False,
        "db_account_mode": "split",
        "env": {
            "S6_API_CPUS": "1.5",
            "S6_API_MEM_LIMIT": "1536m",
            "S6_API_JAVA_OPTS": "-Xms512m -Xmx1024m -XX:+UseG1GC -Xlog:gc*,gc+heap=info:file=/data/zhimesh-logs/gc-api.log:time,uptime,level,tags",
            "S6_KNOWLEDGE_CPUS": "1.25",
            "S6_KNOWLEDGE_MEM_LIMIT": "1024m",
            "S6_KNOWLEDGE_JAVA_OPTS": "-Xms256m -Xmx640m -XX:+UseG1GC -Xlog:gc*:file=/data/zhimesh-logs/gc-knowledge.log:time,uptime,level,tags",
            "S6_WORKER_CPUS": "1.25",
            "S6_WORKER_MEM_LIMIT": "1024m",
            "S6_WORKER_JAVA_OPTS": "-Xms256m -Xmx640m -XX:+UseG1GC -Xlog:gc*:file=/data/zhimesh-logs/gc-worker.log:time,uptime,level,tags",
            "ZHIMESH_KNOWLEDGE_MODE": "remote",
            "ZHIMESH_KNOWLEDGE_INDEXING_MODE": "remote",
            "ZHIMESH_KNOWLEDGE_WRITE_MODE": "remote",
            "ZHIMESH_API_INDEXING_CONSUMER_ENABLED": "false",
            "ZHIMESH_API_CLAIM_TYPES": "",
            "ZHIMESH_API_RECOVERY_ENABLED": "false",
            "ZHIMESH_API_RECONCILE_ENABLED": "false",
            "ZHIMESH_API_LEGACY_RECOVERY_ENABLED": "false",
            "ZHIMESH_API_ROUTE_PROFILE_SCHEDULER_ENABLED": "false",
        },
    },
    "D": {
        "name": "D 2+1 经网关",
        "services": ["api", "knowledge", "indexing-worker", "gateway", "argusgate"],
        "use_gateway": True,
        "use_argusgate_llm": True,
        "db_account_mode": "split",
        "env": {
            "S6_API_CPUS": "1.5",
            "S6_API_MEM_LIMIT": "1536m",
            "S6_API_JAVA_OPTS": "-Xms512m -Xmx1024m -XX:+UseG1GC -Xlog:gc*,gc+heap=info:file=/data/zhimesh-logs/gc-api.log:time,uptime,level,tags",
            "S6_KNOWLEDGE_CPUS": "1.25",
            "S6_KNOWLEDGE_MEM_LIMIT": "1024m",
            "S6_KNOWLEDGE_JAVA_OPTS": "-Xms256m -Xmx640m -XX:+UseG1GC -Xlog:gc*:file=/data/zhimesh-logs/gc-knowledge.log:time,uptime,level,tags",
            "S6_WORKER_CPUS": "1.25",
            "S6_WORKER_MEM_LIMIT": "1024m",
            "S6_WORKER_JAVA_OPTS": "-Xms256m -Xmx640m -XX:+UseG1GC -Xlog:gc*:file=/data/zhimesh-logs/gc-worker.log:time,uptime,level,tags",
            "S6_ARGUSGATE_CPUS": "1.0",
            "S6_ARGUSGATE_MEM_LIMIT": "512m",
            "S6_ARGUSGATE_JAVA_OPTS": "-Xms256m -Xmx384m -XX:+UseG1GC",
            "ZHIMESH_KNOWLEDGE_MODE": "remote",
            "ZHIMESH_KNOWLEDGE_INDEXING_MODE": "remote",
            "ZHIMESH_KNOWLEDGE_WRITE_MODE": "remote",
            "ZHIMESH_API_INDEXING_CONSUMER_ENABLED": "false",
            "ZHIMESH_API_CLAIM_TYPES": "",
            "ZHIMESH_API_RECOVERY_ENABLED": "false",
            "ZHIMESH_API_RECONCILE_ENABLED": "false",
            "ZHIMESH_API_LEGACY_RECOVERY_ENABLED": "false",
            "ZHIMESH_API_ROUTE_PROFILE_SCHEDULER_ENABLED": "false",
        },
    },
}


class S6Lab:
    """Manages an isolated S6 Docker Compose project with ephemeral credentials."""

    def __init__(self, prefix="s6", http_port=18771, artifacts_dir=None, extra_env=None):
        self.project = f"zhimesh-{prefix}-{secrets.token_hex(3)}"
        self.http_port = int(http_port)
        self.artifacts_dir = Path(artifacts_dir or DEFAULT_ARTIFACTS_DIR)
        for jar in (
            "zhimesh-bootstrap-0.0.1-SNAPSHOT.jar",
            "zhimesh-knowledge-0.0.1-SNAPSHOT.jar",
            "zhimesh-indexing-worker-0.0.1-SNAPSHOT.jar",
            "argusgate-gateway-core.jar",
        ):
            if not (self.artifacts_dir / jar).is_file():
                raise FileNotFoundError(f"Missing staged artifact: {self.artifacts_dir / jar}")

        self.secrets = {
            "S6_PASSWORD": "S6-" + secrets.token_hex(8),
            "S6_EXT_KEY": "s6ext-" + secrets.token_hex(16),
            "S6_LLM_KEY": "s6llm-" + secrets.token_hex(16),
            "S6_PROVIDER_KEY": "s6prov-" + secrets.token_hex(16),
            "POSTGRES_PASSWORD": secrets.token_hex(16),
            "ZHIMESH_REDIS_PASSWORD": secrets.token_hex(16),
            "ZHIMESH_CORE_DB_PASSWORD": secrets.token_hex(16),
            "ZHIMESH_KNOWLEDGE_DB_PASSWORD": secrets.token_hex(16),
            "ZHIMESH_WORKER_DB_PASSWORD": secrets.token_hex(16),
            "S6_SINGLE_DB_PASSWORD": secrets.token_hex(16),
            "ZHIMESH_KNOWLEDGE_INTERNAL_TOKEN": secrets.token_hex(16),
            "ZHIMESH_ENCRYPT_AES_KEY": secrets.token_hex(8),  # exactly 16 UTF-8 bytes
        }
        pass_hash = bcrypt.hashpw(
            self.secrets["S6_PASSWORD"].encode("utf-8"),
            bcrypt.gensalt(10, prefix=b"2a"),
        ).decode("utf-8")

        self.env = os.environ.copy()
        self.env.update({
            "COMPOSE_PROJECT_NAME": self.project,
            "COMPOSE_FILE": "docker-compose.yml:docker-compose.s6-test.yml",
            "COMPOSE_DISABLE_ENV_FILE": "1",
            "IMAGE_VERSION": "s51",
            "HTTP_BIND_ADDRESS": "127.0.0.1",
            "HTTP_PORT": str(self.http_port),
            "ZHIMESH_DB_HOST": "postgres",
            "S6_ARTIFACTS_DIR": str(self.artifacts_dir),
            "S6_ADMIN_EMAIL": "admin@s6.invalid",
            "S6_PASS_HASH": pass_hash,
            "S6_EXT_KEY_HASH": hashlib.sha256(self.secrets["S6_EXT_KEY"].encode()).hexdigest(),
            "S6_LLM_KEY_HASH": hashlib.sha256(self.secrets["S6_LLM_KEY"].encode()).hexdigest(),
            "S6_TRUSTED_PROXY": "127.0.0.1",
            "S6_LLM_LIMIT": "10000000",
            "S6_FIRST_CHUNK_MS": "50",
            "S6_CHUNK_INTERVAL_MS": "60",
            "S6_CHUNK_COUNT": "5",
            "ZHIMESH_CORE_DB_USERNAME": "svc_core",
            "ZHIMESH_KNOWLEDGE_DB_USERNAME": "svc_knowledge",
            "ZHIMESH_WORKER_DB_USERNAME": "svc_worker",
        })
        self.env.update(self.secrets)
        if extra_env:
            self.env.update({k: str(v) for k, v in extra_env.items()})
        self.base_url = f"http://127.0.0.1:{self.http_port}/api"
        self.session = requests.Session()
        adapter = requests.adapters.HTTPAdapter(pool_connections=64, pool_maxsize=64)
        self.session.mount("http://", adapter)

    def set_gateway_mode(self, enabled):
        files = "docker-compose.yml:docker-compose.s6-test.yml"
        if enabled:
            files += ":docker-compose.argusgate.yml"
        self.env["COMPOSE_FILE"] = files

    def set_db_account_mode(self, mode):
        if mode == "single":
            self.env["ZHIMESH_CORE_DB_USERNAME"] = "svc_single"
            self.env["ZHIMESH_CORE_DB_PASSWORD"] = self.secrets["S6_SINGLE_DB_PASSWORD"]
            self.env["ZHIMESH_KNOWLEDGE_DB_USERNAME"] = "svc_single"
            self.env["ZHIMESH_KNOWLEDGE_DB_PASSWORD"] = self.secrets["S6_SINGLE_DB_PASSWORD"]
            self.env["ZHIMESH_WORKER_DB_USERNAME"] = "svc_single"
            self.env["ZHIMESH_WORKER_DB_PASSWORD"] = self.secrets["S6_SINGLE_DB_PASSWORD"]
        elif mode == "mixed_b":
            self.env["ZHIMESH_CORE_DB_USERNAME"] = "svc_single"
            self.env["ZHIMESH_CORE_DB_PASSWORD"] = self.secrets["S6_SINGLE_DB_PASSWORD"]
            self.env["ZHIMESH_KNOWLEDGE_DB_USERNAME"] = "svc_knowledge"
            self.env["ZHIMESH_KNOWLEDGE_DB_PASSWORD"] = self.secrets["ZHIMESH_KNOWLEDGE_DB_PASSWORD"]
            self.env["ZHIMESH_WORKER_DB_USERNAME"] = "svc_worker"
            self.env["ZHIMESH_WORKER_DB_PASSWORD"] = self.secrets["ZHIMESH_WORKER_DB_PASSWORD"]
        elif mode == "split":
            self.env["ZHIMESH_CORE_DB_USERNAME"] = "svc_core"
            self.env["ZHIMESH_CORE_DB_PASSWORD"] = self.secrets["ZHIMESH_CORE_DB_PASSWORD"]
            self.env["ZHIMESH_KNOWLEDGE_DB_USERNAME"] = "svc_knowledge"
            self.env["ZHIMESH_KNOWLEDGE_DB_PASSWORD"] = self.secrets["ZHIMESH_KNOWLEDGE_DB_PASSWORD"]
            self.env["ZHIMESH_WORKER_DB_USERNAME"] = "svc_worker"
            self.env["ZHIMESH_WORKER_DB_PASSWORD"] = self.secrets["ZHIMESH_WORKER_DB_PASSWORD"]
        else:
            raise ValueError(f"Unknown db_account_mode: {mode}")

    def compose(self, *args, check=True, stdin_text=None, profiles=None):
        cmd = ["docker", "compose"]
        for prof in (profiles or []):
            cmd.extend(["--profile", prof])
        cmd.extend(args)
        proc = subprocess.run(
            cmd,
            cwd=str(DOCKER_DIR),
            env=self.env,
            input=stdin_text,
            text=True,
            capture_output=True,
        )
        if check and proc.returncode != 0:
            raise RuntimeError(
                f"docker compose {' '.join(args)} failed (rc={proc.returncode}):\n"
                f"STDOUT:\n{proc.stdout[-2000:]}\nSTDERR:\n{proc.stderr[-2000:]}"
            )
        return proc.stdout.strip()

    def sql(self, statement, user="postgres", password=None, check=True):
        cmd = ["exec", "-T"]
        if password is not None:
            cmd.extend(["-e", f"PGPASSWORD={password}"])
        cmd.extend(["postgres", "psql", "-XAt", "-U", user, "-d", "zhimesh", "-v", "ON_ERROR_STOP=1", "-c", statement])
        return self.compose(*cmd, check=check)

    def sql_script(self, script_text):
        return self.compose(
            "exec", "-T", "postgres", "psql", "-Xq", "-U", "postgres", "-d", "zhimesh",
            "-v", "ON_ERROR_STOP=1", stdin_text=script_text,
        )

    def redis(self, *args):
        return self.compose("exec", "-T", "redis", "redis-cli", "--raw", *args)

    def init_fresh_db(self, user_emails=None):
        """Initialize schema, seed admin + test users, vector tables, 051 roles, and svc_single."""
        user_emails = user_emails or ["user01@s6.invalid"]
        lines = [
            "\\set ON_ERROR_STOP on",
            "\\i /sql/all_ddl.sql",
            "\\getenv pass S6_PASS_HASH",
            "\\getenv admin_email S6_ADMIN_EMAIL",
            "SET zhimesh.admin_email = :'admin_email';",
            "SET zhimesh.admin_password_hash = :'pass';",
            "\\i /sql/all_dml.sql",
            "\\i /sql/all_dml_cn.sql",
            "\\i /sql/verify_schema.sql",
            "\\i /vector.sql",
            "\\i /sql/051_split_service_db_roles.sql",
        ]
        for idx, email in enumerate(user_emails, start=1):
            lines.append(
                f"INSERT INTO adi_user(name, password, uuid, email, user_status, is_admin) "
                f"VALUES ('S6User{idx:02d}', :'pass', replace(gen_random_uuid()::text, '-', ''), '{email}', 2, false);"
            )
            lines.append(
                f"INSERT INTO adi_character(uuid, user_id, is_agentic) "
                f"SELECT replace(gen_random_uuid()::text, '-', ''), id, false FROM adi_user WHERE email = '{email}';"
            )
        lines.extend([
            "UPDATE adi_ai_model SET is_enable = false;",
            "INSERT INTO adi_model_platform(name, base_url, api_key, is_openai_api_compatible) "
            "VALUES ('stub', 'http://stub:8000/v1', gen_random_uuid()::text, true);",
            "INSERT INTO adi_ai_model(name, platform, is_enable, is_free, max_input_tokens) "
            "VALUES ('s6-chat', 'stub', true, true, 8192);",
        ])
        self.sql_script("\n".join(lines) + "\n")
        self.compose("exec", "-T", "postgres", "bash", "/roles.sh")
        self.ensure_single_role()

    def ensure_single_role(self):
        """Create non-superuser full-schema role svc_single for A/B columns and local rollback."""
        pw = self.secrets["S6_SINGLE_DB_PASSWORD"].replace("'", "''")
        self.sql_script(f"""
DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'svc_single') THEN
        EXECUTE format('CREATE ROLE svc_single LOGIN PASSWORD %L', '{pw}');
    ELSE
        EXECUTE format('ALTER ROLE svc_single WITH LOGIN PASSWORD %L', '{pw}');
    END IF;
END $$;
GRANT USAGE, CREATE ON SCHEMA public TO svc_single;
GRANT ALL PRIVILEGES ON ALL TABLES IN SCHEMA public TO svc_single;
GRANT ALL PRIVILEGES ON ALL SEQUENCES IN SCHEMA public TO svc_single;
""")

    def gateway_ip(self):
        container = f"{self.project}-gateway-1"
        net = f"{self.project}_default"
        return subprocess.check_output(
            ["docker", "inspect", "-f", f'{{{{(index .NetworkSettings.Networks "{net}").IPAddress}}}}', container],
            text=True,
        ).strip()

    def stub_http(self, method, path, payload=None):
        """Invoke stub's internal HTTP control/events API from inside the isolated network."""
        body = json.dumps(payload) if payload is not None else ""
        code = (
            "import sys, urllib.request; "
            f"data = sys.stdin.read().encode() if {payload is not None} else None; "
            f"req = urllib.request.Request('http://127.0.0.1:8000{path}', data=data, method='{method}', "
            "headers={'Content-Type': 'application/json'}); "
            "print(urllib.request.urlopen(req, timeout=10).read().decode())"
        )
        out = self.compose("exec", "-T", "stub", "python", "-c", code, stdin_text=body)
        return json.loads(out)

    def internal_http(self, target_url, method="GET", headers=None, payload=None, timeout=15):
        """Send an HTTP request inside the isolated Docker network (e.g., directly to api or api-peer)."""
        req_spec = {
            "url": target_url,
            "method": method,
            "headers": headers or {},
            "payload": payload,
            "timeout": timeout,
        }
        code = """
import json, sys, urllib.request, urllib.error
spec = json.loads(sys.stdin.read())
body = None
headers = dict(spec['headers'])
if spec['payload'] is not None:
    body = json.dumps(spec['payload']).encode('utf-8')
    headers.setdefault('Content-Type', 'application/json')
req = urllib.request.Request(spec['url'], data=body, headers=headers, method=spec['method'])
try:
    with urllib.request.urlopen(req, timeout=spec['timeout']) as resp:
        print(json.dumps({"status": resp.status, "headers": dict(resp.headers), "body": resp.read().decode('utf-8', 'replace')}))
except urllib.error.HTTPError as err:
    print(json.dumps({"status": err.code, "headers": dict(err.headers), "body": err.read().decode('utf-8', 'replace')}))
"""
        out = self.compose("exec", "-T", "stub", "python", "-c", code, stdin_text=json.dumps(req_spec))
        return json.loads(out)

    def request(self, path, token=None, method="POST", timeout=90, **kwargs):
        headers = dict(kwargs.pop("headers", {}))
        if token:
            headers["Authorization"] = token
        headers.setdefault("X-Trace-Id", uuid.uuid4().hex)
        return self.session.request(method, self.base_url + path, headers=headers, timeout=timeout, **kwargs)

    def data(self, response):
        if response.status_code != 200:
            raise AssertionError(f"HTTP {response.status_code}: {response.text[:400]}")
        payload = response.json()
        if not payload.get("success"):
            raise AssertionError(f"API error: code={payload.get('code')} msg={payload.get('msg')}")
        return payload.get("data")

    def login(self, email):
        resp = self.request("/auth/login", json={"email": email, "password": self.secrets["S6_PASSWORD"]})
        return self.data(resp)["token"]

    def register_argusgate_llm_platform(self, admin_token):
        existing = self.sql("select id from adi_model_platform where name='argusgate' and not is_deleted")
        if existing:
            return int(existing)
        resp = self.request("/admin/model-platform/add", admin_token, json={
            "name": "argusgate",
            "title": "ArgusGate S6",
            "baseUrl": "http://argusgate:8080/v1",
            "isOpenaiApiCompatible": True,
            "isProxyEnable": False,
            "apiKey": self.secrets["S6_LLM_KEY"],
        })
        return self.data(resp)["id"]

    def bind_model_platform(self, admin_token, platform_name, model_name="s6-chat"):
        model_id = int(self.sql(f"select id from adi_ai_model where name='{model_name}' and is_enable"))
        self.data(self.request("/admin/model/edit", admin_token, json={"id": model_id, "platform": platform_name}))
        actual = self.sql(f"select platform from adi_ai_model where id={model_id}")
        assert actual == platform_name, f"Expected platform {platform_name}, got {actual}"
        return model_id

    def wait_indexing_done(self, kb_uuid, expected_items, index_types=("FULLTEXT", "EMBEDDING"), timeout_s=240):
        deadline = time.monotonic() + timeout_s
        types_sql = ",".join(f"'{t}'" for t in index_types)
        expected_tasks = expected_items * len(index_types)
        max_backlog = 0
        while True:
            row = self.sql(
                f"select "
                f"count(*) filter (where status='SUCCEEDED'), "
                f"count(*) filter (where status='FAILED'), "
                f"count(*) filter (where status in ('PENDING','RETRY_WAIT','RUNNING')) "
                f"from adi_knowledge_base_index_task "
                f"where kb_uuid='{kb_uuid}' and index_type in ({types_sql})"
            )
            succ, fail, active = [int(x) for x in row.split("|")]
            max_backlog = max(max_backlog, active)
            if fail > 0:
                errs = self.sql(
                    f"select index_type, error_type, left(coalesce(error_message,''), 160) "
                    f"from adi_knowledge_base_index_task where kb_uuid='{kb_uuid}' and status='FAILED' limit 5"
                )
                raise RuntimeError(f"Indexing failed ({fail} tasks) for kb {kb_uuid}:\n{errs}")
            if succ >= expected_tasks and active == 0:
                return {"succeeded": succ, "max_backlog": max_backlog}
            if time.monotonic() > deadline:
                raise TimeoutError(
                    f"Indexing timeout for kb {kb_uuid}: succ={succ}/{expected_tasks} active={active}"
                )
            time.sleep(0.3)

    def read_gc_log(self, service="api", filename="gc-api.log"):
        proc = subprocess.run(
            ["docker", "compose", "exec", "-T", service, "sh", "-c", f"cat /data/zhimesh-logs/{filename} 2>/dev/null || true"],
            cwd=str(DOCKER_DIR),
            env=self.env,
            text=True,
            capture_output=True,
        )
        return proc.stdout

    def credential_scan(self, services=None):
        """Verify zero ephemeral credentials leaked into container logs or app.log."""
        logs = self.compose("logs", "--no-log-prefix", check=False)
        try:
            app_log = self.compose("exec", "-T", "api", "sh", "-c", "cat /data/zhimesh-logs/app.log 2>/dev/null || true", check=False)
            logs += "\n" + app_log
        except Exception:
            pass
        leaked = [name for name, value in self.secrets.items() if value and value in logs]
        return leaked

    def down(self, volumes=True):
        args = ["down", "--remove-orphans"]
        if volumes:
            args.append("--volumes")
        self.compose(*args, check=False, profiles=["multi-api", "multi-knowledge", "multi-worker"])


GC_LINE_RE = re.compile(
    r"GC\(\d+\)\s+(Pause .+?)\s+(?:(\d+)M->(\d+)M\((\d+)M\)\s+)?([0-9.]+)ms$"
)


def parse_gc_metrics(log_text, start_line=0):
    """Parse Java 17 G1GC unified log lines after start_line."""
    lines = log_text.splitlines()[start_line:]
    pauses_ms = []
    heap_before_mb = []
    heap_after_mb = []
    for line in lines:
        m = GC_LINE_RE.search(line)
        if not m:
            continue
        before_m, after_m, _total_m, pause_ms = m.group(2), m.group(3), m.group(4), float(m.group(5))
        pauses_ms.append(pause_ms)
        if before_m is not None:
            heap_before_mb.append(int(before_m))
        if after_m is not None:
            heap_after_mb.append(int(after_m))
    return {
        "gc_events": len(pauses_ms),
        "gc_pause_p50_ms": round(percentile(pauses_ms, 50), 2) if pauses_ms else 0.0,
        "gc_pause_p95_ms": round(percentile(pauses_ms, 95), 2) if pauses_ms else 0.0,
        "gc_pause_max_ms": round(max(pauses_ms), 2) if pauses_ms else 0.0,
        "gc_pause_total_ms": round(sum(pauses_ms), 2),
        "heap_peak_mb": max(heap_before_mb) if heap_before_mb else (max(heap_after_mb) if heap_after_mb else 0),
        "heap_after_gc_max_mb": max(heap_after_mb) if heap_after_mb else 0,
        "total_lines": len(log_text.splitlines()),
    }


def percentile(values, p):
    if not values:
        return 0.0
    ordered = sorted(values)
    idx = max(0, min(len(ordered) - 1, math.ceil(len(ordered) * (p / 100.0)) - 1))
    return float(ordered[idx])


def summarize_ms(values):
    if not values:
        return {"count": 0, "p50": 0.0, "p95": 0.0, "max": 0.0, "mean": 0.0}
    return {
        "count": len(values),
        "p50": round(percentile(values, 50), 1),
        "p95": round(percentile(values, 95), 1),
        "max": round(max(values), 1),
        "mean": round(statistics.mean(values), 1),
    }


class ResourceSampler:
    """Polls pg_stat_activity (by DB user) and docker stats on background threads."""

    def __init__(self, lab, db_interval_s=0.25, docker_interval_s=0.5):
        self.lab = lab
        self.db_interval_s = db_interval_s
        self.docker_interval_s = docker_interval_s
        self._stop = threading.Event()
        self._threads = []
        self.db_peak_by_user = {}
        self.db_peak_total_app = 0
        self.docker_mem_peak_mib = {}
        self.docker_cpu_peak_pct = {}

    def start(self):
        t_db = threading.Thread(target=self._poll_db, daemon=True)
        t_dk = threading.Thread(target=self._poll_docker, daemon=True)
        self._threads = [t_db, t_dk]
        for t in self._threads:
            t.start()

    def stop(self):
        self._stop.set()
        for t in self._threads:
            t.join(timeout=5)
        return {
            "db_peak_by_user": dict(sorted(self.db_peak_by_user.items())),
            "db_peak_total_app": self.db_peak_total_app,
            "docker_mem_peak_mib": {k: round(v, 1) for k, v in sorted(self.docker_mem_peak_mib.items())},
            "docker_cpu_peak_pct": {k: round(v, 1) for k, v in sorted(self.docker_cpu_peak_pct.items())},
        }

    def _poll_db(self):
        query = (
            "select coalesce(usename, 'unknown'), count(*) from pg_stat_activity "
            "where datname = 'zhimesh' and backend_type = 'client backend' "
            "and usename <> 'postgres' group by usename"
        )
        while not self._stop.is_set():
            try:
                out = self.lab.sql(query, check=False)
                total = 0
                for line in out.splitlines():
                    if "|" not in line:
                        continue
                    user, cnt_str = line.split("|", 1)
                    cnt = int(cnt_str)
                    total += cnt
                    self.db_peak_by_user[user] = max(self.db_peak_by_user.get(user, 0), cnt)
                self.db_peak_total_app = max(self.db_peak_total_app, total)
            except Exception:
                pass
            self._stop.wait(self.db_interval_s)

    def _poll_docker(self):
        prefix = self.lab.project + "-"
        while not self._stop.is_set():
            try:
                out = subprocess.check_output(
                    ["docker", "stats", "--no-stream", "--format", "{{.Name}}|{{.MemUsage}}|{{.CPUPerc}}"],
                    text=True,
                    timeout=5,
                )
                for line in out.splitlines():
                    if not line.startswith(prefix):
                        continue
                    parts = line.split("|")
                    if len(parts) != 3:
                        continue
                    name = parts[0][len(prefix):]
                    mem_used = _parse_size_mib(parts[1].split("/")[0].strip())
                    cpu_pct = float(parts[2].strip().rstrip("%") or 0.0)
                    self.docker_mem_peak_mib[name] = max(self.docker_mem_peak_mib.get(name, 0.0), mem_used)
                    self.docker_cpu_peak_pct[name] = max(self.docker_cpu_peak_pct.get(name, 0.0), cpu_pct)
            except Exception:
                pass
            self._stop.wait(self.docker_interval_s)


def _parse_size_mib(text):
    m = re.match(r"([0-9.]+)\s*([KMGkmg]i?[Bb]?)", text)
    if not m:
        return 0.0
    val = float(m.group(1))
    unit = m.group(2).lower()
    if unit.startswith("g"):
        return val * 1024.0
    if unit.startswith("m"):
        return val
    if unit.startswith("k"):
        return val / 1024.0
    return val / (1024.0 * 1024.0)
