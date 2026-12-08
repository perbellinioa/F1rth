#!/usr/bin/env python3
"""Run one tool-less, persistent security review. Intentionally no timeout/watchdog."""
from pathlib import Path
import datetime
import hashlib
import json
import os
import subprocess
import sys

MODELS = {'gemini-4-argon': 'Gemini 4 Argon', 'mai-code-2': 'MAI Code 2'}
model = sys.argv[1]
if model not in MODELS:
    raise SystemExit('Model must be one of the explicitly selected reviewers')
base = Path(__file__).resolve().parent
root = base / model
os.chdir(root)
metadata = json.loads((root / 'RUN.json').read_text())
(root / 'pid.txt').write_text(str(os.getpid()) + '\n')
args = ['pi', '--provider', 'github-copilot', '--model', model, '--thinking', 'high',
        '--models', 'github-copilot/' + model,
        '--session-dir', str(root / 'sessions'), '--session-id', metadata['session_id'],
        '--name', f'Hearth 0.3.0 security review — {MODELS[model]} High',
        '--no-tools', '--no-extensions', '--no-mcp', '--no-skills', '--no-prompt-templates',
        '--no-themes', '--no-context-files', '--no-approve',
        '--system-prompt', 'REVIEW-SYSTEM.md', '--mode', 'json',
        '@SOURCE-BUNDLE.txt', '@REVIEW-PROMPT.md']
try:
    with (root / 'events.jsonl').open('w') as events, (root / 'stderr.txt').open('w') as errors:
        child = subprocess.Popen(args, stdin=subprocess.DEVNULL, stdout=events, stderr=errors)
        metadata['reviewer_pid'] = child.pid
        metadata['runner_pid'] = os.getpid()
        (root / 'RUN.json').write_text(json.dumps(metadata, indent=2) + '\n')
        result = child.wait()  # No local execution deadline. Provider retries remain visible in the event log.
    (root / 'exit-code.txt').write_text(str(result) + '\n')
    messages = []
    for line in (root / 'events.jsonl').open():
        try: event = json.loads(line)
        except json.JSONDecodeError: continue
        if event.get('type') == 'message_end' and event.get('message', {}).get('role') == 'assistant':
            messages.append(event['message'])
    message = messages[-1] if messages else {}
    text = '\n'.join(block.get('text', '') for block in message.get('content', []) if block.get('type') == 'text').strip()
    complete = (message.get('model') == model and message.get('provider') == 'github-copilot'
                and message.get('stopReason') == 'stop' and bool(text))
    metadata.update({'finished_at': datetime.datetime.now(datetime.timezone.utc).isoformat(),
                     'process_exit_code': result, 'actual_model': message.get('model'),
                     'actual_provider': message.get('provider'), 'stop_reason': message.get('stopReason'),
                     'provider_error': message.get('errorMessage'), 'usage': message.get('usage'),
                     'session_files': [str(p.relative_to(root)) for p in sorted((root / 'sessions').glob('*.jsonl'))],
                     'status': 'completed' if complete else 'failed-without-completed-review'})
    if complete:
        (root / 'REVIEW.md').write_text(text + '\n')
        metadata['report_sha256'] = hashlib.sha256((root / 'REVIEW.md').read_bytes()).hexdigest()
        status = 'Completed final report: REVIEW.md. Findings still need validation; this is an AI source review, not an independent human audit.'
    else:
        if text:
            (root / 'PARTIAL-RESPONSE.md').write_text('# INCOMPLETE — not a completed security review\n\n' + text + '\n')
        status = 'Provider/process ended without a completed review. See RUN.json and stderr.txt. No timeout or watchdog was imposed locally; session is saved.'
except Exception as error:
    metadata.update({'status': 'runner-error', 'runner_error': str(error),
                     'finished_at': datetime.datetime.now(datetime.timezone.utc).isoformat()})
    status = 'Review runner failed; see RUN.json. No completed report should be inferred.'
(root / 'RUN.json').write_text(json.dumps(metadata, indent=2) + '\n')
(root / 'STATUS.md').write_text(f'# {MODELS[model]} · High security review\n\n{status}\n\nNo caller-imposed deadline; persistent session. Signing material, credentials and phone data excluded; all reviewer tools disabled.\n')
print(status, flush=True)
