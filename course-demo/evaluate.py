"""Evaluate one Kuma Case using one persistent Java Agent session."""

import json
import logging
import os
import time
from contextlib import contextmanager
from pathlib import Path

from kuma import create_run, to_json
from kuma.errors import KumaError
from kuma.otlp import OtlpTraceReceiver
from kuma.requests import list_requests

from java_session import JavaSession


LOGGER = logging.getLogger(__name__)


def check_trace(item):
    """Check retained Evidence without printing bodies or claiming complete capture."""
    trace = to_json(item.submission)["extensions"].get("trace_evidence", {})
    spans = trace.get("spans", [])
    models = [span for span in spans if "model_content" in span]
    tools = [span for span in spans if "tool_content_status" in span]
    accepted = {"present", "redacted"}
    model_ok = any(
        all(
            span["model_content"].get(field, {}).get("status") in accepted
            for field in ("input", "output")
        )
        for span in models
    )
    tool_ok = any(
        all(
            span["tool_content_status"].get(field) in accepted
            for field in ("arguments", "result")
        )
        for span in tools
    )
    print("Trace spans/models/tools:", len(spans), len(models), len(tools))
    print("Trace reasons:", trace.get("reasons", []))
    if not spans:
        print("Capture note: no Trace spans were retained; evaluation can continue.")
    if not model_ok:
        print("Capture note: model request/response observations are missing.")
    if not tool_ok:
        print("Capture note: executed-tool arguments/result are missing.")
    print("Redacted or partial Evidence is not complete capture.")



@contextmanager
def stage(name, *args):
    """Log progress and identify the failed stage without logging payloads."""
    LOGGER.info(name, *args)
    try:
        yield
    except Exception:
        LOGGER.error("Failed during: " + name, *args)
        raise


def log_kuma_failure(error, started_at):
    LOGGER.error(
        "KUMA error type=%s code=%s retryable=%s request_id=%s support_code=%s",
        type(error).__name__, error.code, error.retryable, error.request_id, error.support_code,
    )
    try:
        records = list_requests(repo_path="/workspace", storage_path="/results")
    except (KumaError, OSError) as ledger_error:
        LOGGER.warning("Could not read KUMA request metadata (%s).", type(ledger_error).__name__)
        return

    for record in records:
        if record.updated_at >= started_at:
            LOGGER.error(
                "KUMA request type=%s status=%s client_request_id=%s operation_id=%s",
                record.request_type, record.status, record.client_request_id, record.operation_id,
            )


def main():
    """Generate and judge one Case; keep the Java session alive across Inputs."""
    max_steps = int(os.environ.get("KUMA_MAX_STEPS", "3"))
    if not 1 <= max_steps <= 10:
        raise ValueError("KUMA_MAX_STEPS must be between 1 and 10")
    results = Path("/results")
    LOGGER.info("Starting local OTLP receiver")
    with OtlpTraceReceiver() as receiver:
        with stage("Initializing hosted KUMA run and generating case (max_steps=%d)", max_steps):
            run = create_run(
                repo_path="/workspace",
                storage_path=results,
                agent_profile_path="/workspace/requirement.md",
                max_steps=max_steps,
                track_files=True,
                upload_diff=False,
                save_local=True,
                trace_evidence=receiver.capture,
            )
        try:
            with stage("Saving generated case for run %s", run.run_id):
                run.save_case(run.run_id + "-case.json")
            group = run.executed_strategy_group
            if group:
                print(
                    "Group:",
                    group["strategy_group_id"],
                    group["strategy_group_version"],
                )
            LOGGER.info("Starting Java evaluation session")
            with JavaSession() as agent:
                step = 1
                while True:
                    with stage("Getting input %d", step):
                        case_input = run.get_input(full=True)
                    if case_input is None:
                        break
                    with stage("Running Java for input %d", step):
                        with receiver.step() as settings:
                            output = agent.ask(case_input.payload, settings)
                    with stage("Submitting input %d (final submission invokes hosted Judge)", step):
                        run.submit(output)
                    step += 1
            with stage("Saving Judge report for run %s", run.run_id):
                report = to_json(run.report)
                path = results / (report["run_id"] + ".json")
                path.write_text(json.dumps(report, indent=2), encoding="utf-8")
            print("Report:", path.name)
            for item in run.history:
                check_trace(item)
            print("Run state:", run.state)
            print("Status:", report["status"])
            print("Issues:", len(report["issues"]))
            print("Evidence gaps:", len(report["evidence_gaps"]))
            print("Runtime warnings:", run.runtime_warnings)
        finally:
            if run.state in {"ready", "input_delivered"}:
                run.cancel()


if __name__ == "__main__":
    logging.basicConfig(format="%(asctime)s %(levelname)s %(message)s")
    LOGGER.setLevel(logging.INFO)
    started_at = time.time()
    try:
        main()
    except KumaError as error:
        log_kuma_failure(error, started_at)
        raise
