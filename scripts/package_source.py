#!/usr/bin/env python3
"""Package only allowlisted source roots: never recurse through signing keys or review snapshots."""
from pathlib import Path
import sys
import zipfile

root=Path(__file__).resolve().parent.parent
version=sys.argv[1]
if not version or any(c not in '0123456789.-abcdefghijklmnopqrstuvwxyz' for c in version):
    raise SystemExit('Invalid release version')
files=set()
for name in ('app','core','gradle','scripts','third_party','design','security-review/poc'):
    for p in (root/name).rglob('*'):
        rel=p.relative_to(root)
        if p.is_file() and not any(part in {'build','.gradle','__pycache__'} for part in rel.parts): files.add(p)
for name in ('build.gradle','settings.gradle','gradlew','gradlew.bat','.gitignore','LICENSE',
             'README.md','SECURITY.md','TESTING.md','PLAN.md','CHANGELOG.md',
             'security-review/REPORT.md','security-review/FIXES.md','security-review/RUNBOOK.md',
             'security-review/0.3.1/FIXES.md',
             'security-review/0.3.0/alternate-models/REVIEW-SUMMARY.md',
             'security-review/0.3.0/alternate-models/gemini-4-argon/REVIEW.md',
             'security-review/0.3.0/alternate-models/mai-code-2/REVIEW.md'):
    p=root/name
    if p.is_file(): files.add(p)
output=root/'dist'/f'F1rth-source-{version}.zip'
with zipfile.ZipFile(output,'w',zipfile.ZIP_DEFLATED) as archive:
    for p in sorted(files): archive.write(p,Path('F1rth')/p.relative_to(root))
print(output)
