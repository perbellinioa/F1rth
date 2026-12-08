#!/usr/bin/env python3
"""Tiny adb UI helper for manual emulator/device QA; not part of the app."""
import os, re, subprocess, sys, tempfile, xml.etree.ElementTree as ET
adb = os.environ.get('ADB', 'adb')
serial, action, *args = sys.argv[1:]
def run(*args):
    return subprocess.check_output([adb, '-s', serial, *args], text=True)
run('shell', 'uiautomator', 'dump', '/sdcard/hearth-qa.xml')
# Read only the generated XML; no app-private storage is accessed.
with tempfile.TemporaryDirectory() as temp:
    path = os.path.join(temp, 'ui.xml')
    run('pull', '/sdcard/hearth-qa.xml', path)
    root = ET.parse(path).getroot()
for n in root.iter('node'):
    text = n.attrib.get('text', '')
    if action == 'list' and text:
        print(text, n.attrib['bounds'])
    elif action == 'tap' and args[0].casefold() in text.casefold() and n.attrib.get('clickable') == 'true':
        x1, y1, x2, y2 = map(int, re.findall(r'\d+', n.attrib['bounds']))
        run('shell', 'input', 'tap', str((x1+x2)//2), str((y1+y2)//2))
        print('Tapped:', text)
        break
else:
    if action == 'tap':
        raise SystemExit('Text not found: ' + args[0])
