"""Run from docker/ with S1B_DIR pointing at the isolated build directory."""
import hashlib
import os
from pathlib import Path
import secrets
import subprocess
import sys

import bcrypt

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))


def configure():
    if not __debug__:
        raise RuntimeError("Run with Python assertions enabled")
    if not os.environ.get("S1C_API_KEY"):
        raise RuntimeError("Set a fresh S1C_API_KEY for this run")
    os.environ.update(
        COMPOSE_PROJECT_NAME="zhimesh-s1c-" + secrets.token_hex(4),
        COMPOSE_FILE="docker-compose.yml:docker-compose.s1b-test.yml:docker-compose.s1c-test.yml",
        COMPOSE_DISABLE_ENV_FILE="1", ZHIMESH_DB_HOST="postgres", IMAGE_VERSION="s51",
        HTTP_PORT=os.getenv("HTTP_PORT", "18762"), S1B_ADMIN_EMAIL="admin@s1c.invalid",
        S1B_KEY_HASH=hashlib.sha256(os.environ["S1C_API_KEY"].encode()).hexdigest(),
        ZHIMESH_ENCRYPT_AES_KEY=secrets.token_hex(8), S1C_LIMIT="1000000",
    )
    for name in ("S1B_PASSWORD", "S1C_PROVIDER_KEY", "POSTGRES_PASSWORD", "ZHIMESH_REDIS_PASSWORD",
                 "ZHIMESH_CORE_DB_PASSWORD", "ZHIMESH_KNOWLEDGE_DB_PASSWORD",
                 "ZHIMESH_WORKER_DB_PASSWORD", "ZHIMESH_KNOWLEDGE_INTERNAL_TOKEN"):
        os.environ[name] = secrets.token_hex(16)
    os.environ["S1B_HASH"] = bcrypt.hashpw(os.environ["S1B_PASSWORD"].encode(),
                                          bcrypt.gensalt(10, prefix=b"2a")).decode()


def sql(statement):
    return lab.compose("exec", "-T", "postgres", "psql", "-XAt", "-U", "postgres",
                       "-d", "zhimesh", "-v", "ON_ERROR_STOP=1", "-c", statement)


def setup():
    print("project", os.environ["COMPOSE_PROJECT_NAME"])
    lab.compose("up", "-d", "--wait", "postgres", "redis", "stub", "user-web", "admin-web")
    with Path("../scripts/s1c/init.sql").open() as fixture:
        subprocess.run(["docker", "compose", "exec", "-T", "postgres", "psql", "-Xq",
                        "-U", "postgres", "-d", "zhimesh"], stdin=fixture, check=True,
                       stdout=subprocess.DEVNULL)
    lab.compose("exec", "-T", "postgres", "bash", "/roles.sh")
    lab.compose("up", "-d", "--wait", "api", "knowledge", "indexing-worker", "gateway", "argusgate")
    os.environ["S1B_CHARACTER"] = sql("select c.uuid from adi_character c join adi_user u "
                                      "on c.user_id=u.id where u.email='user@s1b.invalid'")
    assert "api:9999/" in lab.compose("exec", "-T", "gateway", "cat", "/etc/nginx/api.conf")


def register(admin):
    response = lab.request("/admin/model-platform/add", admin, json={
        "name": "argusgate", "title": "ArgusGate", "baseUrl": "http://argusgate:8080/v1",
        "isOpenaiApiCompatible": True, "isProxyEnable": False, "apiKey": os.environ["S1C_API_KEY"]
    })
    assert response.status_code == 200 and response.json()["success"]
    return response.json()["data"]["id"]


def bind(admin, platform):
    model_id = int(sql("select id from adi_ai_model where name='s1c-chat' and is_enable"))
    lab.data(lab.request("/admin/model/edit", admin, json={"id": model_id, "platform": platform}))
    assert sql(f"select platform from adi_ai_model where id={model_id}") == platform


def chat(token, platform, prompt):
    body = lab.chat(token, prompt)
    body.update(modelPlatform=platform, modelName="s1c-chat")
    return body


def run():
    setup()
    admin, user = lab.login("admin"), lab.login("user")
    platform_id = register(admin)
    for platform in ("stub", "argusgate", "stub"):
        bind(admin, platform)
        lab.timed_stream(user, "/chat/process", chat(user, platform, "hello"), ["first", "second", "hello"])
        print(platform, sql("select model_platform,input_tokens,output_tokens from adi_llm_call_record "
                            "order by id desc limit 1"))
    lab.data(lab.request(f"/admin/model-platform/del/{platform_id}", admin, json={}))


if __name__ == "__main__":
    configure()
    from s1b import verify as lab

    try:
        run()
    finally:
        lab.compose("down", "--volumes")
