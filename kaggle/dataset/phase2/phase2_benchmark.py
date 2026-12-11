"""Run two ByteMe jars in alternating rounds on one Kaggle CPU session."""

import argparse
from collections import Counter
from contextlib import contextmanager
import csv
import hashlib
import json
import os
from pathlib import Path
import platform
import secrets
import socket
from statistics import mean, median, quantiles
import subprocess
from tempfile import TemporaryDirectory
import time
from urllib.error import URLError
from urllib.parse import urlencode
from urllib.request import Request, urlopen
from zipfile import ZipFile


PASSWORD = 'ByteMeDemo!2026'
WORKLOADS = {
    'read': ('GET /api/foods', 'GET /api/foods/search', 'GET /api/orders'),
    'login': ('POST /api/auth/token',),
}
GAUGES = ('process.cpu.usage', 'hikaricp.connections.active', 'hikaricp.connections.idle',
          'hikaricp.connections.pending', 'hikaricp.connections.max')
JVM_ARGS = ('-Xms2g', '-Xmx6g')
HIKARI_MAX = '50'
TOMCAT_MAX = '200'


def command_version(*command):
    return subprocess.run(command, check=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                          text=True).stdout.strip()


def mysql_command(port):
    command = ['mysql', '--user=root', '--default-character-set=utf8mb4']
    if os.name == 'nt':
        command += ['--protocol=TCP', '--host=127.0.0.1', f'--port={port}']
    return command


def mysql(port, *args, sql_bytes):
    subprocess.run([*mysql_command(port), *args], input=sql_bytes, check=True)


@contextmanager
def seeded_database(jar, port):
    name = f'byteme_bench_{secrets.token_hex(6)}'
    password = secrets.token_hex(16)
    account = f"'{name}'@'localhost'"
    try:
        mysql(port, sql_bytes=(f"CREATE DATABASE `{name}`; CREATE USER {account} IDENTIFIED BY '{password}'; "
                               f'GRANT ALL PRIVILEGES ON `{name}`.* TO {account};').encode())
        with ZipFile(jar) as archive:
            for sql in ('schema.sql', 'seed.sql'):
                mysql(port, name, sql_bytes=archive.read(f'BOOT-INF/classes/db/{sql}'))
        yield name, password
    finally:
        mysql(port, sql_bytes=f'DROP DATABASE IF EXISTS `{name}`; DROP USER IF EXISTS {account};'.encode())


def request_json(base_url, path, token=None, data=None):
    headers = {'Authorization': f'Bearer {token}'} if token else {}
    if data is not None:
        headers['Content-Type'] = 'application/json'
    request = Request(f'{base_url}{path}', data=data, headers=headers)
    with urlopen(request, timeout=2) as response:
        return json.load(response)


@contextmanager
def running_server(jar, db_name, password, args, keys, log_path):
    base_url = f'http://127.0.0.1:{args.port}'
    with socket.socket() as probe:
        if probe.connect_ex(('127.0.0.1', args.port)) == 0:
            raise RuntimeError(f'Port {args.port} already has a listener')
    env = os.environ | {
        'DB_URL': (f'jdbc:mysql://127.0.0.1:{args.mysql_port}/{db_name}'
                   '?sslMode=DISABLED&allowPublicKeyRetrieval=true'),
        'DB_USERNAME': db_name,
        'DB_PASSWORD': password,
        'AUTH_JWT_PRIVATE_KEY_FILE': str(keys / 'private.pem'),
        'AUTH_JWT_PUBLIC_KEY_FILE': str(keys / 'public.pem'),
        'SERVER_ADDRESS': '127.0.0.1',
        'SERVER_PORT': str(args.port),
        'SPRING_DATASOURCE_HIKARI_MAXIMUM_POOL_SIZE': HIKARI_MAX,
        'SERVER_TOMCAT_THREADS_MAX': TOMCAT_MAX,
        'MANAGEMENT_ENDPOINTS_WEB_EXPOSURE_INCLUDE': 'health,metrics',
        'AUTH_BCRYPT_COST': '10',
        # Leave headroom in the shared IP/email quotas to measure the Phase 2 instance limit.
        'AUTH_LOGIN_IP_LIMIT': '1000000',
        'AUTH_LOGIN_EMAIL_LIMIT': '1000000',
        'AUTH_LOGIN_WINDOW_SECONDS': '900',
        'AUTH_LOGIN_INSTANCE_LIMIT': '20',
        'AUTH_LOGIN_INSTANCE_WINDOW_SECONDS': '1',
        'AUTH_LOGIN_BULKHEAD_THREADS': '2',
        'AUTH_LOGIN_BULKHEAD_QUEUE_CAPACITY': '4',
    }
    with log_path.open('wb') as log:
        server = subprocess.Popen(['java', *JVM_ARGS, '-jar', str(jar)], env=env, stdout=log,
                                  stderr=subprocess.STDOUT)
        try:
            deadline = time.monotonic() + 120
            while time.monotonic() < deadline and server.poll() is None:
                try:
                    if request_json(base_url, '/actuator/health')['status'] == 'UP':
                        break
                except (URLError, TimeoutError):
                    pass
                time.sleep(1)
            else:
                raise RuntimeError(f'Application failed to become healthy. See {log_path}')
            yield base_url
        finally:
            stop_process(server)


def stop_process(process):
    if process.poll() is None:
        process.terminate()
        try:
            process.wait(timeout=15)
        except subprocess.TimeoutExpired:
            process.kill()
            process.wait()


def token_for(base_url, email):
    body = json.dumps({'email': email, 'password': PASSWORD}).encode()
    return request_json(base_url, '/api/auth/token', data=body)['accessToken']


def preflight(base_url, employee, admin):
    request_json(base_url, '/api/foods?categoryId=1')
    request_json(base_url, f'/api/foods/search?{urlencode({"q": "phở"})}')
    orders = request_json(base_url, '/api/orders?page=0&size=5', employee)
    if len(orders['content']) != 5 or any(not order['items'] for order in orders['content']):
        raise RuntimeError('Benchmark requires five seeded orders with items')
    available = request_json(base_url, '/actuator/metrics', admin)['names']
    missing = set((*GAUGES, 'http.server.requests')) - set(available)
    if missing:
        raise RuntimeError(f'Missing Actuator metrics: {sorted(missing)}')


def sample_metrics(writer, base_url, admin, routes, start):
    metrics = [(gauge, '') for gauge in GAUGES]
    metrics += [('http.server.requests', route) for route in routes]
    for metric, route in metrics:
        tags = []
        if route:
            method, uri = route.split(' ', 1)
            tags = [('tag', f'method:{method}'), ('tag', f'uri:{uri}'), ('tag', 'status:200')]
        row = {'elapsed_s': round(time.monotonic() - start, 3), 'metric': metric, 'route': route}
        url = f'/actuator/metrics/{metric}' + (f'?{urlencode(tags)}' if tags else '')
        try:
            measurements = request_json(base_url, url, admin)['measurements']
            for entry in measurements:
                writer.writerow(row | {'statistic': entry['statistic'], 'value': entry['value']})
        except (URLError, TimeoutError, ValueError) as exc:
            writer.writerow(row | {'error': str(exc)})


def run_k6(script, args, workload, employee, rate, seconds, *, raw=None, samples=None, base_url=None, admin=None):
    env = os.environ | {
        'PORT': str(args.port), 'WORKLOAD': workload, 'RATE': str(rate),
        'DURATION_SECONDS': str(seconds), 'EMPLOYEE_TOKEN': employee,
    }
    command = ['k6', 'run', '--quiet', '--no-color']
    if raw is not None:
        command += ['--out', f'csv={raw}']
    command.append(str(script))
    if samples is None:
        subprocess.run(command, env=env, check=True, stdout=subprocess.DEVNULL)
        return

    with samples.open('w', newline='', encoding='utf-8') as handle:
        writer = csv.DictWriter(handle, fieldnames=['elapsed_s', 'metric', 'route', 'statistic', 'value', 'error'])
        writer.writeheader()
        process = subprocess.Popen(command, env=env, stdout=subprocess.DEVNULL)
        try:
            start = time.monotonic()
            while process.poll() is None:
                sample_metrics(writer, base_url, admin, WORKLOADS[workload], start)
                handle.flush()
                try:
                    process.wait(timeout=5)
                except subprocess.TimeoutExpired:
                    continue
            if process.returncode:
                raise subprocess.CalledProcessError(process.returncode, command)
        finally:
            stop_process(process)


def read_k6(raw, workload, seconds):
    statuses = {route: Counter() for route in WORKLOADS[workload]}
    durations = {route: [] for route in WORKLOADS[workload]}
    dropped = 0
    with raw.open(newline='', encoding='utf-8') as handle:
        for row in csv.DictReader(handle):
            if row['metric_name'] == 'dropped_iterations':
                dropped += int(float(row['metric_value']))
            if row['metric_name'] == 'http_req_duration' and row['name'] in statuses:
                name, status = row['name'], row['status']
                statuses[name][status] += 1
                if status == '200':
                    durations[name].append(float(row['metric_value']))

    summary = []
    for route, counts in statuses.items():
        total = sum(counts.values())
        if not total:
            raise RuntimeError(f'No k6 observations for {route} in {raw}')
        successful = durations[route]
        p95 = None
        if successful:
            p95 = quantiles(successful, n=100, method='inclusive')[94] if len(successful) > 1 else successful[0]
        summary.append({
            'endpoint': route, 'requests': total, 'http_200': counts['200'], 'http_429': counts['429'],
            'http_503': counts['503'], 'other_non_200': total - counts['200'] - counts['429'] - counts['503'],
            'non_200_pct': round(100 * (total - counts['200']) / total, 3),
            'requests_per_s': round(total / seconds, 3), 'success_per_s': round(counts['200'] / seconds, 3),
            'p95_200_ms': round(p95, 3) if p95 is not None else None, 'dropped_iterations': dropped,
        })
    return summary


def summarize_gauges(samples):
    values = {metric: [] for metric in GAUGES}
    with samples.open(newline='', encoding='utf-8') as handle:
        for row in csv.DictReader(handle):
            if row['metric'] in values and row['statistic'] == 'VALUE':
                value = float(row['value'])
                if value >= 0:
                    values[row['metric']].append(value)
    if any(not observations for observations in values.values()):
        raise RuntimeError(f'Missing gauge samples in {samples}')
    return {
        'cpu_mean_pct': round(100 * mean(values['process.cpu.usage']), 3),
        'pool_active_max': max(values['hikaricp.connections.active']),
        'pool_idle_min': min(values['hikaricp.connections.idle']),
        'pool_pending_max': max(values['hikaricp.connections.pending']),
        'pool_max': max(values['hikaricp.connections.max']),
    }


def write_csv(path, rows):
    with path.open('w', newline='', encoding='utf-8') as handle:
        writer = csv.DictWriter(handle, fieldnames=list(rows[0]))
        writer.writeheader()
        writer.writerows(rows)


def run_round(args, jars, script, keys, output, round_no, label):
    print(f'Round {round_no}/{args.rounds}: {label}', flush=True)
    run_dir = output / f'{round_no:02d}-{label}'
    run_dir.mkdir()
    jar = jars[label]
    with seeded_database(jar, args.mysql_port) as (db_name, password), running_server(
            jar, db_name, password, args, keys, run_dir / 'server.log') as base_url:
        admin = token_for(base_url, 'admin@byteme.example')
        employee = token_for(base_url, 'huong.employee@byteme.example')
        preflight(base_url, employee, admin)
        for workload in WORKLOADS:
            rate = getattr(args, f'{workload}_rate')
            seconds = getattr(args, f'{workload}_seconds')
            warmup_rate = 5 if workload == 'login' else rate
            run_k6(script, args, workload, employee, min(rate, warmup_rate), args.warmup_seconds)
            time.sleep(1)
            raw = run_dir / f'{workload}-k6.csv'
            samples = run_dir / f'{workload}-metrics.csv'
            run_k6(script, args, workload, employee, rate, seconds, raw=raw, samples=samples,
                   base_url=base_url, admin=admin)
            gauges = summarize_gauges(samples)
            for row in read_k6(raw, workload, seconds):
                yield {'round': round_no, 'version': label, 'workload': workload, **row, **gauges}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--input', type=Path, required=True, help='Directory containing both jars and phase2_load.js')
    parser.add_argument('--output', type=Path, required=True, help='New directory for results')
    parser.add_argument('--rounds', type=int, default=3)
    parser.add_argument('--port', type=int, default=18080)
    parser.add_argument('--mysql-port', type=int, default=3306, help='Local MySQL TCP port for JDBC')
    parser.add_argument('--warmup-seconds', type=int, default=10)
    parser.add_argument('--read-rate', type=int, default=20, help='Iterations per second, three GETs per iteration')
    parser.add_argument('--read-seconds', type=int, default=60)
    parser.add_argument('--login-rate', type=int, default=25, help='Login requests offered per second')
    parser.add_argument('--login-seconds', type=int, default=60)
    args = parser.parse_args()
    if (any(value < 1 for value in vars(args).values() if isinstance(value, int))
            or max(args.port, args.mysql_port) > 65535):
        parser.error('Rounds, port, rates and durations must be positive, and port must fit in 16 bits')
    input_dir, output = args.input.resolve(), args.output.resolve()
    jars = {label: input_dir / f'application-{label}.jar' for label in ('before', 'after')}
    script = input_dir / 'phase2_load.js'
    revisions = json.loads((input_dir / 'revisions.json').read_text(encoding='utf-8-sig'))
    metadata = {
        'revisions': revisions,
        'jar_sha256': {label: hashlib.sha256(jar.read_bytes()).hexdigest() for label, jar in jars.items()},
        'load_script_sha256': hashlib.sha256(script.read_bytes()).hexdigest(),
        'machine': platform.platform(),
        'cpus_available': len(os.sched_getaffinity(0)) if hasattr(os, 'sched_getaffinity') else os.cpu_count(),
        'java': command_version('java', '-version'),
        'mysql': command_version(*mysql_command(args.mysql_port), '-BN', '-e', 'SELECT VERSION()'),
        'k6': command_version('k6', 'version'),
        'jvm_args': JVM_ARGS,
        'hikari_max': int(HIKARI_MAX),
        'tomcat_max': int(TOMCAT_MAX),
        'settings': {key: value for key, value in vars(args).items() if key not in ('input', 'output')},
    }
    output.mkdir(parents=True)
    (output / 'metadata.json').write_text(json.dumps(metadata, indent=2) + '\n', encoding='utf-8')
    rows = []
    with TemporaryDirectory(prefix='byteme-bench-keys-') as temp:
        keys = Path(temp)
        subprocess.run(['openssl', 'genpkey', '-algorithm', 'RSA', '-pkeyopt', 'rsa_keygen_bits:2048',
                        '-out', str(keys / 'private.pem')], check=True, stderr=subprocess.DEVNULL)
        subprocess.run(['openssl', 'pkey', '-in', str(keys / 'private.pem'), '-pubout',
                        '-out', str(keys / 'public.pem')], check=True)
        for round_no in range(1, args.rounds + 1):
            for label in jars:
                rows.extend(run_round(args, jars, script, keys, output, round_no, label))
                write_csv(output / 'per-run.csv', rows)

    comparison = []
    for routes in WORKLOADS.values():
        for route in routes:
            for label in jars:
                matching = [row for row in rows if row['endpoint'] == route and row['version'] == label]
                p95s = [row['p95_200_ms'] for row in matching if row['p95_200_ms'] is not None]
                comparison.append({
                    'endpoint': route, 'version': label, 'runs': len(matching), 'runs_with_200': len(p95s),
                    'median_p95_200_ms': round(median(p95s), 3) if p95s else None,
                    **{f'median_{metric}': round(median(row[metric] for row in matching), 3)
                       for metric in ('requests_per_s', 'success_per_s', 'non_200_pct', 'cpu_mean_pct',
                                      'pool_active_max', 'pool_pending_max', 'dropped_iterations')},
                })
    write_csv(output / 'comparison.csv', comparison)
    print(f'Results saved in {output}', flush=True)


if __name__ == '__main__':
    main()
