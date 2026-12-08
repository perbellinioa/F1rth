#!/usr/bin/env python3
"""Poll existing review processes every minute; notify on completion/failure. Does not stop reviewers."""
from pathlib import Path
import collections
import datetime
import fcntl
import json
import os
import shutil
import subprocess
import time

ROOT = Path(__file__).resolve().parent
MODELS = {'gemini-4-argon': 'Gemini 4 Argon', 'mai-code-2': 'MAI Code 2'}
INTERVAL = 60
lock = (ROOT / 'monitor.lock').open('w')
try:
    fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
except BlockingIOError:
    raise SystemExit('A review monitor is already running')
(ROOT / 'monitor-pid.txt').write_text(str(os.getpid()) + '\n')
STATE = ROOT / 'monitor-state.json'
try:
    persisted = json.loads(STATE.read_text())
except (OSError, ValueError):
    persisted = {}
notified = set(persisted.get('notifications_sent', []))
missing = collections.Counter()

def now():
    return datetime.datetime.now(datetime.timezone.utc).isoformat()

def atomic_json(path, value):
    tmp = path.with_suffix(path.suffix + '.tmp')
    tmp.write_text(json.dumps(value, indent=2) + '\n')
    tmp.replace(path)

def alive(pid, model, runner=False):
    if not pid:
        return False
    try:
        os.kill(int(pid), 0)
        command = Path(f'/proc/{int(pid)}/cmdline').read_bytes().replace(b'\0', b' ').decode(errors='replace')
        return model in command and (not runner or 'run_review.py' in command)
    except (OSError, ValueError):
        return False

def progress(path):
    counts = collections.Counter()
    error = None
    if path.exists():
        # Inspect event TYPES only. Never turn partial reasoning into security findings.
        with path.open() as stream:
            for line in stream:
                try:
                    event = json.loads(line)
                except ValueError:
                    continue
                counts[event.get('type')] += 1
                if event.get('type') == 'message_end' and event.get('message', {}).get('role') == 'assistant':
                    message = event['message']
                    if message.get('stopReason') == 'error':
                        error = message.get('errorMessage')
    return {'event_count': sum(counts.values()), 'provider_retries': counts['auto_retry_start'], 'last_recorded_error': error}

while True:
    states = {}
    for model, title in MODELS.items():
        folder = ROOT / model
        try:
            metadata = json.loads((folder / 'RUN.json').read_text())
            state = {'title': title, 'status': metadata.get('status', 'unknown'),
                     'started_at': metadata.get('started_at'), 'finished_at': metadata.get('finished_at'),
                     'report': str(folder / 'REVIEW.md') if (folder / 'REVIEW.md').exists() else None,
                     'provider_error': metadata.get('provider_error'),
                     'reviewer_alive': alive(metadata.get('reviewer_pid'), model),
                     'runner_alive': alive(metadata.get('runner_pid'), model, runner=True)}
            state.update(progress(folder / 'events.jsonl'))
            if state['status'] == 'running' and not state['reviewer_alive'] and not state['runner_alive']:
                missing[model] += 1
                if missing[model] >= 2:
                    state['status'] = 'process-ended-without-final-status'
            else:
                missing[model] = 0
        except (OSError, ValueError) as error:
            state = {'title': title, 'status': 'status-unavailable', 'monitor_error': str(error)}
        states[model] = state
        terminal = state['status'] in {'completed', 'failed-without-completed-review', 'runner-error', 'process-ended-without-final-status'}
        key = model + ':' + state['status']
        if terminal and key not in notified:
            title_text = f'Hearth review: {title}'
            body = ('Review finished. Report is ready; findings need validation.' if state['status'] == 'completed'
                    else 'Review ended without a completed report. See the saved status/error logs.')
            delivered = False
            if shutil.which('notify-send'):
                try:
                    result = subprocess.run(['notify-send', '--app-name=Hearth security review', title_text, body],
                                            stdin=subprocess.DEVNULL, capture_output=True, text=True)
                    delivered = result.returncode == 0
                except OSError:
                    pass
            with (ROOT / 'monitor.log').open('a') as log:
                log.write(f'{now()} {model}: {state["status"]}; desktop notification delivered={delivered}\n')
            notified.add(key)
    ongoing = any(state['status'] in {'running', 'unknown', 'status-unavailable'} for state in states.values())
    snapshot = {'checked_at': now(), 'poll_interval_seconds': INTERVAL,
                'monitor_pid': os.getpid(), 'monitor_state': 'watching' if ongoing else 'finished',
                'review_execution_deadline': None, 'reviews': states,
                'notifications_sent': sorted(notified)}
    atomic_json(STATE, snapshot)
    lines = ['# Hearth security review monitor', '', f'Last checked (UTC): {snapshot["checked_at"]}',
             f'Checks every {INTERVAL} seconds while reviews are running. No review timeout or watchdog.', '']
    for model, state in states.items():
        lines += [f'## {state["title"]}', f'- Status: **{state["status"]}**']
        if state.get('report'):
            lines += [f'- Report: `{state["report"]}`']
        if state.get('provider_retries'):
            lines += [f'- Provider retries observed: {state["provider_retries"]}']
        if state.get('provider_error'):
            lines += [f'- Final provider error: {state["provider_error"]}']
        lines += ['']
    lines += ['The monitor checks status only; it does not validate findings, edit the app, restart/terminate reviewers, or post messages into the assistant conversation.',
              'Completed/error states produce a desktop notification. The monitor exits once both reviews have ended.']
    (ROOT / 'MONITOR.md').write_text('\n'.join(lines) + '\n')
    if not ongoing:
        break
    time.sleep(INTERVAL)
