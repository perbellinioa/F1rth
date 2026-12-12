#!/usr/bin/env python3
"""Emulator-only overlay regression against a test-APK window fixture, not a Bluetooth session.
API 31+: assert the real third-party overlay is hidden before touch delivery.
API 26–30: assert the visible overlay's touch is rejected, then an unobscured tap succeeds.
--unprotected-control reproduces the old unguarded-dialog behavior on pre-31 only.
"""
import argparse
import os
from pathlib import Path
import re
import subprocess
import sys
import time
from bluetooth_e2e import Device, matching, StageError

def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('serial'); parser.add_argument('--unprotected-control',action='store_true')
    parser.add_argument('--output',type=Path,required=True)
    args=parser.parse_args()
    if not args.serial.startswith('emulator-'): parser.error('Disposable emulator only')
    root=Path(__file__).resolve().parent.parent
    d=Device(os.environ.get('ADB','adb'),args.serial)
    if d.run('shell','getprop','ro.kernel.qemu').strip()!='1': raise StageError('setup','Emulator required')
    api=int(d.run('shell','getprop','ro.build.version.sdk').strip())
    if args.unprotected_control and api>=31: parser.error('Unprotected fixture control is pre-31 only')
    args.output.mkdir(parents=True,exist_ok=True)
    overlay=root/'security-review/poc/overlay/build/outputs/apk/debug/HearthReviewOverlay-debug.apk'
    d.run('install','-r',str(overlay)); d.run('shell','appops','set','house.hearth.review.overlay','SYSTEM_ALERT_WINDOW','allow')
    d.run('shell','settings','put','system','screen_off_timeout','1800000')
    d.run('shell','input','keyevent','KEYCODE_WAKEUP'); d.run('shell','wm','dismiss-keyguard')
    d.run('shell','am','force-stop','io.github.perbellinioa.f1rth')
    cmd=[d.adb,'-s',d.serial,'shell','am','instrument','-w','-e','overlay_probe','true']
    if args.unprotected_control: cmd+=['-e','unprotected_control','true']
    cmd+=['io.github.perbellinioa.f1rth.test/app.f1rth.SmokeRunner']
    checks=0
    def check(value,label):
        nonlocal checks
        if not value: raise AssertionError(label)
        checks+=1; print('PASS:',label,flush=True)
    log=args.output/'fixture.log'
    with log.open('w') as stream:
        process=subprocess.Popen(cmd,stdout=stream,stderr=subprocess.STDOUT)
    try:
        deadline=time.monotonic()+30
        while 'PROBE_READY' not in log.read_text():
            if process.poll() is not None or time.monotonic()>deadline: raise StageError('fixture',log.read_text())
            time.sleep(.2)
        tree=d.tree(); button=matching(tree,text='Approve test',clickable=True)
        check(button is not None,'Test confirmation is visible before installing overlay')
        x1,y1,x2,y2=map(int,re.findall(r'\d+',button.get('bounds')))
        point=f'@{(x1+x2)//2},{(y1+y2)//2}'
        d.run('shell','am','start','-n','house.hearth.review.overlay/.MainActivity','--ef','alpha','0.75')
        time.sleep(1)
        windows=d.run('shell','dumpsys','window','windows'); inputs=d.run('shell','dumpsys','input')
        (args.output/'windows.txt').write_text(windows); (args.output/'input-before-touch.txt').write_text(inputs)
        blocks=[b for b in re.split(r'(?=  Window #\d+)',windows) if 'package=house.hearth.review.overlay ' in b]
        check(bool(blocks),'Overlay window was actually created (not a failed permission/setup)')
        lines=[line for line in inputs.splitlines() if 'name=' in line and 'house.hearth.review.overlay' in line]
        active=(any('NOT_VISIBLE' not in line and 'alpha=0.75' in line for line in lines) if api>=31
                else any('visible=true' in line for line in lines)
                and any('alpha=0.75' in b and 'isVisible=true' in b for b in blocks))
        if api>=31:
            check(not active and all('isVisible=false' in b or 'mForceHideNonSystemOverlayWindow=true' in b for b in blocks),
                  'Android hides the third-party overlay over protected app windows')
        else:
            check(active,'Legacy OS really displays the 0.75 overlay over the confirmation')
        def native_tap():
            subprocess.run([sys.executable,str(root/'security-review/poc/native_tap.py'),d.serial,point],check=True)
        native_tap()
        if api<31 and not args.unprotected_control:
            tree=d.tree()
            check('Overlay verification fixture' in d.texts(tree) and 'QA clean approval accepted' not in d.texts(tree),
                  'Visible-overlay touch cannot approve the protected dialog')
            d.run('shell','am','force-stop','house.hearth.review.overlay')
            time.sleep(.3); native_tap()
            d.wait_text('QA clean approval accepted')
            check(True,'Identical unobscured touch succeeds after overlay removal')
        else:
            d.wait_text('QA clean approval accepted')
            check(True,'Unprotected control accepts obscured touch' if args.unprotected_control
                  else 'Unobscured approval still works while hostile overlay is hidden')
        process.wait(timeout=55)
        check('Fixture closed normally' in log.read_text(),'Test fixture exits normally')
        print(f'PASS: {checks} overlay assertions, API {api}, unprotected_control={args.unprotected_control}',flush=True)
    finally:
        d.run('shell','am','force-stop','house.hearth.review.overlay')
        d.run('uninstall','house.hearth.review.overlay')
        if process.poll() is None:
            d.run('shell','am','force-stop','io.github.perbellinioa.f1rth'); process.wait(timeout=15)

if __name__=='__main__': main()
