#!/usr/bin/env python3
import argparse
import json
import os
import signal
import statistics
import subprocess
import time
import urllib.request


def read_proc_stat(pid: int) -> int:
    with open(f"/proc/{pid}/stat", "r", encoding="utf-8") as fh:
        raw = fh.read()
    after = raw[raw.rfind(")") + 2:].split()
    return int(after[11]) + int(after[12])


def read_proc_threads_and_ctxt(pid: int) -> tuple[int, int]:
    threads = 0
    total_ctxt = 0
    task_dir = f"/proc/{pid}/task"
    for tid in os.listdir(task_dir):
        status_path = os.path.join(task_dir, tid, "status")
        try:
            with open(status_path, "r", encoding="utf-8") as fh:
                threads += 1
                for line in fh:
                    if line.startswith("voluntary_ctxt_switches:") or line.startswith("nonvoluntary_ctxt_switches:"):
                        total_ctxt += int(line.split()[1])
        except FileNotFoundError:
            continue
    return threads, total_ctxt


def wait_ready(port: int, timeout_s: float = 15.0) -> dict:
    deadline = time.monotonic() + timeout_s
    url = f"http://127.0.0.1:{port}/api/status"
    while time.monotonic() < deadline:
        try:
            with urllib.request.urlopen(url, timeout=1.0) as resp:
                if resp.status == 200:
                    data = json.loads(resp.read().decode("utf-8"))
                    if data.get("up") == 1:
                        return data
        except Exception:
            pass
        time.sleep(0.1)
    raise RuntimeError(f"node on port {port} did not become ready within {timeout_s}s")


def run_trial(binary: str, profile: str | None, devnet_dir: str, db_dir: str, port: int, warmup_s: float, window_s: float) -> dict:
    cmd = [
        binary,
        "run",
        "--config", os.path.join(devnet_dir, "config.json"),
        "--topology", os.path.join(devnet_dir, "topology.json"),
        "--database-path", db_dir,
        "--host-addr", "127.0.0.1",
        "--port", "0",
        "--metrics-addr", f"127.0.0.1:{port}",
        "--disable-peer-sync",
        "--system-start-now",
        "--log-level", "warn",
    ]
    if profile is not None:
        cmd.extend(["--power-profile", profile])
    proc = subprocess.Popen(cmd, stdout=subprocess.DEVNULL, stderr=subprocess.PIPE)
    try:
        status_start = wait_ready(port)
        time.sleep(warmup_s)
        cpu0 = read_proc_stat(proc.pid)
        threads0, ctxt0 = read_proc_threads_and_ctxt(proc.pid)
        t0 = time.monotonic()
        time.sleep(window_s)
        t1 = time.monotonic()
        cpu1 = read_proc_stat(proc.pid)
        threads1, ctxt1 = read_proc_threads_and_ctxt(proc.pid)
        with urllib.request.urlopen(f"http://127.0.0.1:{port}/api/status", timeout=2.0) as resp:
            status_end = json.loads(resp.read().decode("utf-8"))
            http_ok = resp.status == 200 and status_end.get("up") == 1
        clk_tck = os.sysconf(os.sysconf_names["SC_CLK_TCK"])
        elapsed = t1 - t0
        cpu_pct = ((cpu1 - cpu0) / clk_tck) / elapsed * 100.0
        ctxt_per_s = (ctxt1 - ctxt0) / elapsed
        return {
            "label": profile if profile is not None else "baseline",
            "elapsed_s": round(elapsed, 3),
            "cpu_ticks": cpu1 - cpu0,
            "cpu_pct_one_core": round(cpu_pct, 3),
            "ctxt_switches": ctxt1 - ctxt0,
            "ctxt_per_s": round(ctxt_per_s, 1),
            "threads": threads1,
            "threads_start": threads0,
            "slot_start": status_start.get("slot_num"),
            "slot_end": status_end.get("slot_num"),
            "ok": http_ok,
        }
    finally:
        proc.send_signal(signal.SIGTERM)
        try:
            proc.wait(timeout=5.0)
        except subprocess.TimeoutExpired:
            proc.kill()
            proc.wait(timeout=2.0)


def summarize(items: list[dict]) -> dict:
    cpus = [x["cpu_pct_one_core"] for x in items]
    ctxts = [x["ctxt_per_s"] for x in items]
    thr = [x["threads"] for x in items]
    errs = sum(0 if x["ok"] else 1 for x in items)
    return {
        "runs": len(items),
        "errors": errs,
        "cpu_pct_median": round(statistics.median(cpus), 3),
        "cpu_pct_range": [round(min(cpus), 3), round(max(cpus), 3)],
        "ctxt_per_s_median": round(statistics.median(ctxts), 1),
        "ctxt_per_s_range": [round(min(ctxts), 1), round(max(ctxts), 1)],
        "threads_median": round(statistics.median(thr), 1),
        "threads_range": [min(thr), max(thr)],
    }


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--baseline-bin", required=True)
    parser.add_argument("--power-bin", required=True)
    parser.add_argument("--devnet-dir", required=True)
    parser.add_argument("--db-dir", required=True)
    parser.add_argument("--port", type=int, default=19450)
    parser.add_argument("--pairs", type=int, default=5)
    parser.add_argument("--balanced-runs", type=int, default=3)
    parser.add_argument("--warmup", type=float, default=2.0)
    parser.add_argument("--window", type=float, default=5.0)
    parser.add_argument("--out-json", default="")
    args = parser.parse_args()

    results: dict[str, list[dict]] = {"baseline": [], "eco": [], "balanced": []}
    for i in range(args.pairs):
        b = run_trial(args.baseline_bin, None, args.devnet_dir, args.db_dir, args.port, args.warmup, args.window)
        results["baseline"].append(b)
        print(f"pair {i + 1}/{args.pairs} baseline: cpu={b['cpu_pct_one_core']}% ctxt/s={b['ctxt_per_s']} threads={b['threads']} ok={b['ok']}", flush=True)
        e = run_trial(args.power_bin, "eco", args.devnet_dir, args.db_dir, args.port, args.warmup, args.window)
        results["eco"].append(e)
        print(f"pair {i + 1}/{args.pairs} eco:      cpu={e['cpu_pct_one_core']}% ctxt/s={e['ctxt_per_s']} threads={e['threads']} ok={e['ok']}", flush=True)
    for i in range(args.balanced_runs):
        m = run_trial(args.power_bin, "balanced", args.devnet_dir, args.db_dir, args.port, args.warmup, args.window)
        results["balanced"].append(m)
        print(f"balanced {i + 1}/{args.balanced_runs}:    cpu={m['cpu_pct_one_core']}% ctxt/s={m['ctxt_per_s']} threads={m['threads']} ok={m['ok']}", flush=True)

    summary = {k: summarize(v) for k, v in results.items() if v}
    payload = {"summary": summary, "trials": results}
    print(json.dumps(summary, indent=2), flush=True)
    if args.out_json:
        with open(args.out_json, "w", encoding="utf-8") as fh:
            json.dump(payload, fh, indent=2)


if __name__ == "__main__":
    main()
