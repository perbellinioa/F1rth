#!/usr/bin/env python3
"""QA-only touch-device tap on the disposable 1080x2400 portrait emulator.
Use @X,Y for overlay tests to avoid querying accessibility between checking
InputDispatcher's actual overlay windows and sending an occlusion-sensitive tap.
"""
import os, re, subprocess, sys, tempfile, time
import xml.etree.ElementTree as ET
adb=os.environ.get('ADB','adb'); serial,label=sys.argv[1:]
assert serial.startswith('emulator-'), 'Disposable emulator only'
def run(*args): return subprocess.check_output([adb,'-s',serial,*args],text=True)
assert '1080x2400' in run('shell','wm','size'), 'Expected QA emulator dimensions'
if label.startswith('@'):
    px,py=map(int,label[1:].split(','))
else:
    run('shell','uiautomator','dump','/sdcard/hearth-native-tap.xml')
    with tempfile.TemporaryDirectory() as temp:
        path=os.path.join(temp,'ui.xml'); run('pull','/sdcard/hearth-native-tap.xml',path); root=ET.parse(path).getroot()
    for node in root.iter('node'):
        if node.get('clickable')=='true' and label.casefold() in node.get('text','').casefold():
            x1,y1,x2,y2=map(int,re.findall(r'\d+',node.get('bounds')))
            px,py=(x1+x2)//2,(y1+y2)//2
            break
    else: raise SystemExit('No clickable matching text')
x=round(px*32767/1079); y=round(py*32767/2399)
print(run('emu','event','send','EV_ABS:ABS_MT_SLOT:0','EV_ABS:ABS_MT_TRACKING_ID:47',
          'EV_ABS:ABS_MT_TOOL_TYPE:0',  # MT_TOOL_FINGER, never leave the IME in stylus mode.
          f'EV_ABS:ABS_MT_POSITION_X:{x}',f'EV_ABS:ABS_MT_POSITION_Y:{y}',
          'EV_ABS:ABS_MT_PRESSURE:500','EV_SYN:0:0').strip())
time.sleep(.1)
print(run('emu','event','send','EV_ABS:ABS_MT_PRESSURE:0','EV_ABS:ABS_MT_TRACKING_ID:-1','EV_SYN:0:0').strip())
print('Touch-device tap:',px,py)
