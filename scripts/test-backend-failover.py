"""Exercise Nginx failover on a local Compose project and restart the stopped replica."""

import argparse
from collections import Counter
from concurrent.futures import ThreadPoolExecutor
from http.client import IncompleteRead
import json
from pathlib import Path
import subprocess
import time
from urllib.error import HTTPError, URLError
from urllib.request import urlopen


ROOT = Path(__file__).resolve().parents[1]
REQUESTS_PER_PHASE = 20


def docker(*args, capture=False):
    return subprocess.run(["docker", *args], cwd=ROOT, check=True, timeout=20,
                          text=True, stdout=subprocess.PIPE if capture else subprocess.DEVNULL)


def sample(url):
    statuses = Counter()
    started = time.monotonic()
    for index in range(REQUESTS_PER_PHASE):
        time.sleep(max(0, started + index * 0.12 - time.monotonic()))
        try:
            with urlopen(url, timeout=2) as response:
                menu = json.load(response)
                statuses[str(response.status) if isinstance(menu, list) else "invalid-response"] += 1
        except HTTPError as error:
            statuses[str(error.code)] += 1
            error.close()
        except (URLError, TimeoutError, ConnectionError, IncompleteRead):
            statuses["transport-error"] += 1
        except (json.JSONDecodeError, UnicodeDecodeError):
            statuses["invalid-response"] += 1
    return dict(statuses)


def stop_under_load(container):
    time.sleep(0.5)
    docker("stop", "--time", "2", container)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--project", required=True, help="Name of the local Compose project to test")
    parser.add_argument("--port", type=int, default=8080)
    parser.add_argument("--replicas", type=int, choices=[1, 2], default=2)
    args = parser.parse_args()
    containers = docker("compose", "-p", args.project, "-f", "compose.yaml", "-f", "compose.scale.yaml",
                        "ps", "--status", "running", "-q", "backend", capture=True).stdout.split()
    if len(containers) != args.replicas:
        raise SystemExit(f"Expected {args.replicas} running backend container(s), found {len(containers)}")

    url = f"http://127.0.0.1:{args.port}/api/foods"
    all_ok = {"200": REQUESTS_PER_PHASE}
    before = sample(url)
    if before != all_ok:
        raise SystemExit(f"Stack was unhealthy before failover: {before}")

    victim = containers[0]
    try:
        with ThreadPoolExecutor(max_workers=1) as executor:
            stopping = executor.submit(stop_under_load, victim)
            during = sample(url)
            stopping.result()
        after = sample(url)
    finally:
        docker("start", victim)

    report = {"replicas": args.replicas, "before_stop": before, "during_stop": during, "after_stop": after}
    print(json.dumps(report, indent=2))
    if args.replicas == 2 and (during != all_ok or after != all_ok):
        raise SystemExit("Expected every request to succeed when one of two backends stops")
    if args.replicas == 1 and after.get("200", 0) != 0:
        raise SystemExit("Expected the control run to lose access with its only backend stopped")


if __name__ == "__main__":
    main()
