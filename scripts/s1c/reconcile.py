"""Join one isolated business request to its model calls and committed records."""
import json
import re
import time


def cost(prompt, completion):
    # Both deployments use the same test tariff. Round each component per call.
    return ((prompt * 150000 + 999999) // 1000000
            + (completion * 600000 + 999999) // 1000000)


def fields(line):
    return dict(re.findall(r"(\w+)=([^\s]+)", line))


def provider_calls(compose):
    lines = compose("logs", "--no-log-prefix", "stub").splitlines()
    return [json.loads(line) for line in lines if line.startswith('{"at"')]


REJECTIONS = {"error", "kb_error", "quota"}


def load_rows(sql, start_id, scenario, count):
    # Chat completes SSE before committing its message and cost record.
    if scenario == "quota":
        time.sleep(10)
    deadline = time.monotonic() + 10
    while True:
        rows = sql("select id,uuid,source_type,source_id,model_platform,model_name,input_tokens,output_tokens "
                   f"from adi_llm_call_record where id>{start_id} order by id").splitlines()
        if len(rows) >= count or time.monotonic() > deadline:
            break
        time.sleep(0.2)
    assert len(rows) == count, rows
    return rows


def check_provider(platform, scenario, calls):
    statuses = [200, 200] if scenario == "workflow" else [200]
    if scenario == "quota":
        statuses = []
    elif scenario in REJECTIONS:
        statuses = [400]
    elif scenario == "failover":
        statuses = [503, 200]
    assert [call["status"] for call in calls] == statuses
    for index, call in enumerate(calls):
        model = "s1c-chat" if platform == "stub" else "stub-chat-v1"
        if scenario == "failover" and index == 1:
            model = "stub-chat-v2"
        assert call["model"] == model and call["path"] == "/v1/chat/completions"
        assert call["stream"] and call["include_usage"]


def reconcile(compose, sql, platform, scenario, trace, start_id, start_calls):
    rejected = scenario in REJECTIONS
    expected = 2 if scenario == "workflow" else 1
    count = 0 if rejected else expected
    rows = load_rows(sql, start_id, scenario, count)
    calls = provider_calls(compose)[start_calls:]
    print(scenario, trace, "records", rows, "provider", calls)
    check_provider(platform, scenario, calls)
    core = compose("exec", "-T", "api", "cat", "/data/zhimesh-logs/app.log").splitlines()
    mappings = [fields(line) for line in core if f"ArgusGate businessTrace={trace} " in line]
    gateway = platform == "argusgate"
    assert len(mappings) == (expected if gateway else 0), (trace, mappings)
    records = {}
    for row in rows:
        record, uuid, source, source_id, name, model, prompt, completion = row.split("|")
        assert name == platform and model == "s1c-chat"
        assert int(source) == {"workflow": 4, "kb": 2}.get(scenario, 1)
        assert int(source_id) > 0
        assert any(f"traceId={trace}]" in line and f"LLM cost record={record} " in line
                   and f"recordUuid={uuid}" in line for line in core), record
        records[uuid] = int(prompt), int(completion)
    assert len(records) == count
    if not rejected:
        assert sorted(records.values()) == ([(12, 3), (23, 5)] if expected == 2 else [(12, 3)])
    if not gateway:
        return
    assert len({entry["callId"] for entry in mappings}) == expected
    logs = compose("logs", "--no-log-prefix", "argusgate").splitlines()
    # Requests and workflow nodes in this lab run serially. ArgusGate sends only
    # provider credentials downstream, so partition the stub journal by upstreamAttempts.
    cursor = 0
    total = 0
    for mapping in mappings:
        call_id = mapping["callId"]
        child = mapping["gatewayTrace"]
        assert child == "llm_" + call_id and mapping["recordUuid"] == call_id
        matches = [line for line in logs if f"access traceId={child} " in line]
        assert len(matches) == 1, (child, len(matches))
        entry = fields(matches[0])
        print("gateway", matches[0].split()[0], {key: entry.get(key) for key in (
            "traceId", "status", "llmModel", "llmDeployment", "upstreamAttempts", "failover",
            "promptTokens", "completionTokens", "costMicrounits", "errorCode", "quotaResult", "usage_unknown")})
        assert entry["routeId"] == "s1c-chat" and entry["apiKeyId"] == "s1c-client"
        assert entry["method"] == "POST" and entry["path"] == "/v1/chat/completions"
        assert entry["llmModel"] == "s1c-chat" and entry["llmStream"] == "true"
        attempts = int(entry["upstreamAttempts"])
        assert attempts == {"quota": 0, "failover": 2}.get(scenario, 1)
        group = calls[cursor:cursor + attempts]
        assert len(group) == attempts
        for attempt, call in enumerate(group, 1):
            offset = round((call["at"] - group[0]["at"]) / 1_000_000, 3)
            print("callId", call_id, "attempt", attempt, "offset_ms", offset, "status", call["status"])
        cursor += attempts
        assert entry["failover"] == str(scenario == "failover").lower()
        if scenario == "quota":
            assert entry["quotaResult"] == "rejected"
            assert entry["status"] == "429" and entry["errorCode"] == "LLM_QUOTA_EXCEEDED"
        elif rejected:
            assert entry["status"] == "400" and entry["errorCode"] == "BAD_REQUEST"
        else:
            assert entry["status"] == "200"
            prompt, completion = records.pop(call_id)
            assert (int(entry["promptTokens"]), int(entry["completionTokens"])) == (prompt, completion)
            amount = cost(prompt, completion)
            assert int(entry["costMicrounits"]) == amount
            total += amount
        if rejected:
            assert entry["costMicrounits"] == "-"
    assert not records and cursor == len(calls)
    print("summary", trace, "calls", expected, "upstream_attempts", cursor,
          "reconciled_microunits", total if not rejected else "unavailable")
