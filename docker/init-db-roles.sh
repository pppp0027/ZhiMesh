#!/usr/bin/env bash
set -euo pipefail

psql_bin="${PSQL_BIN:-psql}"
if ! command -v "$psql_bin" >/dev/null 2>&1; then
    echo "psql is required (set PSQL_BIN to override)." >&2
    exit 1
fi

: "${ZHIMESH_CORE_DB_USERNAME:=svc_core}"
: "${ZHIMESH_KNOWLEDGE_DB_USERNAME:=svc_knowledge}"
: "${ZHIMESH_WORKER_DB_USERNAME:=svc_worker}"

for required_var in \
    ZHIMESH_CORE_DB_PASSWORD \
    ZHIMESH_KNOWLEDGE_DB_PASSWORD \
    ZHIMESH_WORKER_DB_PASSWORD; do
    if [[ -z "${!required_var:-}" ]]; then
        echo "Missing required environment variable: $required_var" >&2
        exit 1
    fi
done

for role_var in \
    ZHIMESH_CORE_DB_USERNAME \
    ZHIMESH_KNOWLEDGE_DB_USERNAME \
    ZHIMESH_WORKER_DB_USERNAME; do
    if [[ -z "${!role_var:-}" ]]; then
        echo "Missing required environment variable: $role_var" >&2
        exit 1
    fi
done

service_users=(
    "$ZHIMESH_CORE_DB_USERNAME"
    "$ZHIMESH_KNOWLEDGE_DB_USERNAME"
    "$ZHIMESH_WORKER_DB_USERNAME"
)
group_roles=(
    zhimesh_core_app
    zhimesh_knowledge_app
    zhimesh_worker_app
)

for ((i = 0; i < ${#service_users[@]}; i++)); do
    for ((j = i + 1; j < ${#service_users[@]}; j++)); do
        if [[ "${service_users[i]}" == "${service_users[j]}" ]]; then
            echo "Service usernames must be distinct: ${service_users[i]}" >&2
            exit 1
        fi
    done
    for group_role in "${group_roles[@]}"; do
        if [[ "${service_users[i]}" == "$group_role" ]]; then
            echo "Service username must not reuse 051 group role: $group_role" >&2
            exit 1
        fi
    done
done

if [[ -n "${ZHIMESH_DB_ADMIN_PASSWORD:-}" ]]; then
    export PGPASSWORD="$ZHIMESH_DB_ADMIN_PASSWORD"
fi

psql_args=()
if [[ -n "${ZHIMESH_DB_HOST:-}" ]]; then
    psql_args+=(--host "$ZHIMESH_DB_HOST")
fi
if [[ -n "${ZHIMESH_DB_PORT:-}" ]]; then
    psql_args+=(--port "$ZHIMESH_DB_PORT")
fi
if [[ -n "${ZHIMESH_DB_NAME:-}" ]]; then
    psql_args+=(--dbname "$ZHIMESH_DB_NAME")
fi
if [[ -n "${ZHIMESH_DB_ADMIN_USERNAME:-}" ]]; then
    psql_args+=(--username "$ZHIMESH_DB_ADMIN_USERNAME")
fi

export ZHIMESH_CORE_DB_USERNAME ZHIMESH_KNOWLEDGE_DB_USERNAME ZHIMESH_WORKER_DB_USERNAME
export ZHIMESH_CORE_DB_PASSWORD ZHIMESH_KNOWLEDGE_DB_PASSWORD ZHIMESH_WORKER_DB_PASSWORD

"$psql_bin" "${psql_args[@]}" --no-password --set ON_ERROR_STOP=1 <<'SQL'
\set QUIET 1
\getenv core_user ZHIMESH_CORE_DB_USERNAME
\getenv core_password ZHIMESH_CORE_DB_PASSWORD
\getenv knowledge_user ZHIMESH_KNOWLEDGE_DB_USERNAME
\getenv knowledge_password ZHIMESH_KNOWLEDGE_DB_PASSWORD
\getenv worker_user ZHIMESH_WORKER_DB_USERNAME
\getenv worker_password ZHIMESH_WORKER_DB_PASSWORD

SELECT set_config('zhimesh.init.core_user', :'core_user', false);
SELECT set_config('zhimesh.init.knowledge_user', :'knowledge_user', false);
SELECT set_config('zhimesh.init.worker_user', :'worker_user', false);

DO $$
DECLARE
    service_users TEXT[] := ARRAY[
        current_setting('zhimesh.init.core_user'),
        current_setting('zhimesh.init.knowledge_user'),
        current_setting('zhimesh.init.worker_user')
    ];
    group_roles TEXT[] := ARRAY[
        'zhimesh_core_app',
        'zhimesh_knowledge_app',
        'zhimesh_worker_app'
    ];
    i INTEGER;
    j INTEGER;
    role_row RECORD;
BEGIN
    FOR i IN 1..array_length(service_users, 1) LOOP
        IF service_users[i] IS NULL OR btrim(service_users[i]) = '' THEN
            RAISE EXCEPTION 'Service usernames must not be empty';
        END IF;
        IF service_users[i] = ANY(group_roles) THEN
            RAISE EXCEPTION 'Service username % must not reuse a 051 group role', service_users[i];
        END IF;
        FOR j IN (i + 1)..array_length(service_users, 1) LOOP
            IF service_users[i] = service_users[j] THEN
                RAISE EXCEPTION 'Service usernames must be distinct: %', service_users[i];
            END IF;
        END LOOP;
    END LOOP;

    IF (SELECT count(*) FROM pg_roles WHERE rolname = ANY(group_roles)) <> 3 THEN
        RAISE EXCEPTION 'Run server/db_migration/051_split_service_db_roles.sql before creating service logins';
    END IF;

    FOR role_row IN
        SELECT rolname, rolcanlogin, rolsuper, rolcreatedb, rolcreaterole, rolreplication, rolbypassrls
        FROM pg_roles
        WHERE rolname = ANY(group_roles)
    LOOP
        IF role_row.rolcanlogin
                OR role_row.rolsuper
                OR role_row.rolcreatedb
                OR role_row.rolcreaterole
                OR role_row.rolreplication
                OR role_row.rolbypassrls THEN
            RAISE EXCEPTION '051 group role % must be a NOLOGIN group role without elevated privileges',
                role_row.rolname;
        END IF;
    END LOOP;

    FOR role_row IN
        SELECT rolname, rolcanlogin, rolinherit, rolsuper, rolcreatedb, rolcreaterole, rolreplication, rolbypassrls
        FROM pg_roles
        WHERE rolname = ANY(service_users)
    LOOP
        IF NOT role_row.rolcanlogin
                OR NOT role_row.rolinherit
                OR role_row.rolsuper
                OR role_row.rolcreatedb
                OR role_row.rolcreaterole
                OR role_row.rolreplication
                OR role_row.rolbypassrls THEN
            RAISE EXCEPTION
                'Existing role % must be a plain LOGIN INHERIT role without elevated privileges',
                role_row.rolname;
        END IF;
    END LOOP;
END $$;

SELECT format('CREATE ROLE %I LOGIN PASSWORD %L', :'core_user', :'core_password')
WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = :'core_user')
\gexec
SELECT format('CREATE ROLE %I LOGIN PASSWORD %L', :'knowledge_user', :'knowledge_password')
WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = :'knowledge_user')
\gexec
SELECT format('CREATE ROLE %I LOGIN PASSWORD %L', :'worker_user', :'worker_password')
WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = :'worker_user')
\gexec

SELECT format('GRANT zhimesh_core_app TO %I', :'core_user')
\gexec
SELECT format('GRANT zhimesh_knowledge_app TO %I', :'knowledge_user')
\gexec
SELECT format('GRANT zhimesh_worker_app TO %I', :'worker_user')
\gexec

\set QUIET 0
\echo Service login accounts are ready and bound to the 051 group roles.
SQL
