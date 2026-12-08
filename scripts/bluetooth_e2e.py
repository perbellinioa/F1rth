#!/usr/bin/env python3
"""Normal-UI Bluetooth QA on TWO DISPOSABLE English-language emulators.
No personal phones. No automatic unpairing, app reinstall, or security downgrade.
Use --rounds 2 to exercise repeated reconnects; failures retain stage-specific evidence.
"""
import argparse
import json
import os
from pathlib import Path
import re
import shlex
import subprocess
import tempfile
import time
import xml.etree.ElementTree as ET

MAC = re.compile(r'(?:[0-9A-F]{2}:){5}[0-9A-F]{2}', re.I)
FINGERPRINT = re.compile(r'[A-F0-9]{4}(?: [A-F0-9]{4}){7}')

class StageError(AssertionError):
    def __init__(self, stage, detail):
        self.stage = stage
        super().__init__(f'[{stage}] {detail}')

def matching(root, *, text=None, resource=None, cls=None, clickable=False):
    for n in root.iter('node'):
        if text is not None and n.get('text', '').casefold() != text.casefold(): continue
        if resource is not None and n.get('resource-id') != resource: continue
        if cls is not None and n.get('class') != cls: continue
        if clickable and (n.get('clickable') != 'true' or n.get('enabled') != 'true'): continue
        return n
    return None

def peer_candidate(root, address):
    return next((n for n in root.iter('node')
                 if address.upper() in n.get('text','').upper()
                 and n.get('clickable')=='true' and n.get('enabled')=='true'), None)

def has_delivered(root, body):
    for n in root.iter('node'):
        children = list(n)
        if any(c.get('text') == body for c in children) and any(c.get('text', '').startswith('Delivered') for c in children):
            return True
    return False

class Device:
    def __init__(self, adb, serial): self.adb, self.serial = adb, serial
    def run(self, *args):
        try:
            return subprocess.check_output([self.adb, '-s', self.serial, *args], text=True, stderr=subprocess.STDOUT, timeout=45)
        except subprocess.CalledProcessError as e:
            raise StageError('adb', f'{self.serial}: {args[:3]} failed ({e.returncode}): {e.output}') from e
    def wait_ready(self, timeout=90):
        # boot_completed alone can precede user storage/UI readiness after a cold emulator boot.
        until=time.monotonic()+timeout; last='not booted'
        while time.monotonic()<until:
            try:
                if self.run('shell','getprop','sys.boot_completed').strip()!='1': time.sleep(1); continue
                if '0=RUNNING_UNLOCKED' not in self.run('shell','dumpsys','user'): time.sleep(1); continue
                self.run('shell','touch','/sdcard/.hearth-qa-ready')
                self.run('shell','rm','-f','/sdcard/.hearth-qa-ready')
                return
            except StageError as e: last=str(e); time.sleep(1)
        raise StageError('emulator-startup',f'{self.serial}: boot/storage not ready: {last}')
    def tree(self):
        remote = '/sdcard/hearth-e2e.xml'
        for _ in range(3):
            # UIAutomator sometimes exits 0 on an idle failure. Never reuse its previous XML.
            self.run('shell', 'rm', '-f', remote)
            result = self.run('shell', 'uiautomator', 'dump', remote)
            if 'dumped to:' not in result:
                time.sleep(.5); continue
            with tempfile.TemporaryDirectory() as temp:
                local = os.path.join(temp, 'ui.xml')
                self.run('pull', remote, local)
                return ET.parse(local).getroot()
        raise StageError('ui-snapshot', f'{self.serial}: no fresh UI dump: {result}')
    @staticmethod
    def texts(root): return '\n'.join(n.get('text', '') for n in root.iter('node') if n.get('text'))
    def tap_node(self, node):
        x1,y1,x2,y2 = map(int, re.findall(r'\d+', node.get('bounds', '')))
        self.run('shell', 'input', 'tap', str((x1+x2)//2), str((y1+y2)//2))
    def wait(self, predicate, stage, timeout=30):
        until = time.monotonic()+timeout
        while time.monotonic()<until:
            root = self.tree()
            if predicate(root): return root
            time.sleep(.2)
        raise StageError(stage, f'{self.serial}: expected UI state not reached\n{self.texts(root)}')
    def wait_text(self, value, timeout=30):
        return self.wait(lambda r: value.casefold() in self.texts(r).casefold(), 'wait-ui', timeout)
    def tap(self, *, text=None, resource=None, cls=None):
        # Require unchanged bounds across fresh frames before a tap (IME/insets can move controls).
        last = None
        until = time.monotonic()+20
        while time.monotonic()<until:
            n = matching(self.tree(), text=text, resource=resource, cls=cls, clickable=True)
            if n is not None:
                signature = (n.get('bounds'), n.get('text'), n.get('resource-id'))
                if signature == last: self.tap_node(n); return
                last = signature
            else: last = None
        raise StageError('tap', f'{self.serial}: no stable enabled target {text or resource or cls}')

class Suite:
    def __init__(self, a, b, output):
        self.a,self.b,self.output = a,b,output
        self.checks=0; self.stage='setup'; self.target=None; self.saved_handwriting={}
    def check(self, ok, label):
        if not ok: raise StageError(self.stage, label)
        self.checks+=1; print('PASS:', label, flush=True)
    def setup(self, peer_address=None):
        metadata={}
        for d in (self.a,self.b):
            d.wait_ready()
            if d.run('shell','getprop','ro.kernel.qemu').strip()!='1': raise StageError('setup','Emulator-only test')
            d.run('shell','am','force-stop','house.hearth')
            # Raw emulator touch probes can leave Gboard in handwriting mode, which swallows
            # `input text` events. Normalize only disposable test devices and restore on exit.
            self.saved_handwriting[d.serial]=d.run('shell','settings','get','secure','stylus_handwriting_enabled').strip()
            d.run('shell','settings','put','secure','stylus_handwriting_enabled','0')
            ime=d.run('shell','settings','get','secure','default_input_method').strip()
            if ime.startswith('com.google.android.inputmethod.latin/'):
                d.run('shell','am','force-stop','com.google.android.inputmethod.latin')
            for p in ('SCAN','CONNECT','ADVERTISE'): d.run('shell','pm','grant','house.hearth','android.permission.BLUETOOTH_'+p)
            d.run('shell','svc','wifi','disable'); d.run('shell','svc','data','disable'); d.run('shell','svc','bluetooth','enable')
            d.run('shell','settings','put','system','screen_off_timeout','1800000')
            d.run('shell','input','keyevent','KEYCODE_WAKEUP'); d.run('shell','wm','dismiss-keyguard')
            bt=d.run('shell','dumpsys','bluetooth_manager')
            runtime_address=re.search(r'^\s+Address: ((?:[0-9A-F]{2}:){5}[0-9A-F]{2})\s*$',bt,re.M|re.I)
            own=(runtime_address.group(1) if runtime_address else
                 d.run('shell','settings','get','secure','bluetooth_address').strip()).upper()
            if MAC.fullmatch(own) is None: raise StageError('setup','Cannot determine emulator Bluetooth address')
            bonded=bt.split('Bonded devices:',1)[1].split('\n\n',1)[0] if 'Bonded devices:' in bt else ''
            addresses=MAC.findall(bonded)
            metadata[d.serial]={'own_address':own,'bonded_addresses':addresses}
            self.output.mkdir(parents=True,exist_ok=True)
            (self.output/f'preflight-{d.serial}.txt').write_text(bt)
            if own in [p.upper() for p in addresses]:
                # Netsim can leave an extra self-address alias even when a valid peer bond also exists.
                # This is diagnostic evidence, not proof that a working peer connection must fail.
                print(f'NOTE: {d.serial} has a self-address bond/alias; inspect pairing diagnostics if connection fails. '
                      'No automatic unpair/reset performed.',flush=True)
            d.run('shell','am','start','-n','house.hearth/.MainActivity')
            d.wait_text('Find nearby phones')
        self.target=(peer_address or metadata[self.b.serial]['own_address']).upper()
        if MAC.fullmatch(self.target) is None: raise StageError('setup','Invalid peer address')
        (self.output/'devices.json').write_text(json.dumps(metadata,indent=2)+'\n')
        self.b.tap(text='1. Make this phone visible'); self.b.tap(text='Allow')
    def request(self, after_pairing_retry=False):
        self.stage='discovery'
        self.a.tap(text='2. Find nearby phones')
        root=self.a.wait(lambda r: peer_candidate(r,self.target) is not None,'discovery',timeout=40)
        self.a.tap_node(peer_candidate(root,self.target)); self.a.tap(text='Request chat')
        self.stage='rfcomm/pairing'
        deadline=time.monotonic()+55; codes={}; approved=set()
        while time.monotonic()<deadline:
            roots={d.serial:d.tree() for d in (self.a,self.b)}
            if 'Nearby chat request' in self.b.texts(roots[self.b.serial]): return
            for d in (self.a,self.b):
                values=self.a.texts(roots[d.serial])
                if 'Bluetooth pairing code' in values:
                    match=re.search(r'Bluetooth pairing code\s+(\d{6})',values)
                    if match is None: raise StageError('pairing','Unsupported pairing UI; not approving blindly')
                    codes[d.serial]=match.group(1)
            if len(codes)==2:
                if len(set(codes.values()))!=1: raise StageError('pairing','Android pairing codes differ')
                for d in (self.a,self.b):
                    button=matching(roots[d.serial],text='Pair',clickable=True)
                    if button is not None and d.serial not in approved:
                        d.tap_node(button); approved.add(d.serial)
            if 'Messages erased' in self.a.texts(roots[self.a.serial]):
                if len(approved)==2 and not after_pairing_retry:
                    print('NOTE: Android pairing completed after initial socket ended; retrying request once.',flush=True)
                    return self.request(after_pairing_retry=True)
                raise StageError('rfcomm-connect','Connection ended before incoming approval; inspect saved pairing diagnostics')
        raise StageError('rfcomm/pairing','No incoming request; pairing never silently bypassed')
    def verify(self):
        self.request(); self.b.tap(text='Accept request')
        ca=self.a.texts(self.a.wait_text('Verify your private connection'))
        cb=self.b.texts(self.b.wait_text('Verify your private connection'))
        code_a=FINGERPRINT.search(ca); code_b=FINGERPRINT.search(cb)
        self.stage='fingerprint'
        self.check(code_a is not None and code_b is not None and code_a.group()==code_b.group(),'Matching 128-bit transcript fingerprint')
        self.a.tap(text='All groups match')
        only=self.a.wait_text('waiting for the other person')
        self.check(matching(only,cls='android.widget.EditText') is None,'One-sided verification has no composer')
        self.b.tap(text='All groups match'); self.a.wait_text('direct Bluetooth'); self.b.wait_text('direct Bluetooth')
        return code_a.group()
    def send(self, sender, receiver, body):
        self.stage='text-entry'
        sender.tap(cls='android.widget.EditText')
        # Wait for focus + stable editor bounds through IME startup before injecting keys.
        last=None
        def editor_ready(root):
            nonlocal last
            n=matching(root,cls='android.widget.EditText')
            if n is None or n.get('focused')!='true' or n.get('enabled')!='true': last=None; return False
            bounds=n.get('bounds'); stable=bounds==last; last=bounds; return stable
        sender.wait(editor_ready,'text-entry-focus')
        sender.run('shell', 'input text '+shlex.quote(body.replace(' ','%s')))
        sender.wait(lambda r: (n:=matching(r,cls='android.widget.EditText')) is not None and n.get('text')==body,
                    'text-entry-exact',timeout=10)
        # No Send is attempted if the draft is partial. Classify that as input, not Bluetooth loss.
        sender.tap(text='Send')
        self.stage='delivery'
        receiver.wait(lambda r: matching(r,text=body,cls='android.widget.TextView') is not None,'remote-message')
        self.check(True,f'{sender.serial} → {receiver.serial}: complete expected text received')
        sender.wait(lambda r: has_delivered(r,body),'delivery-receipt')
        self.check(True,'Receipt belongs to the expected message bubble')
    def round(self, number):
        print(f'ROUND {number}',flush=True)
        code=self.verify()
        self.send(self.a,self.b,'Tea in the kitchen?')
        self.send(self.b,self.a,'On my way!')
        self.send(self.a,self.b,'Second message: keep the keyboard open.')
        self.stage='background-cleanup'
        self.a.run('shell','input','keyevent','KEYCODE_HOME')
        self.check('On my way!' not in self.b.texts(self.b.wait_text('Messages erased')),'Backgrounding A clears B')
        self.a.run('shell','am','start','-n','house.hearth/.MainActivity')
        self.check('Tea in the kitchen?' not in self.a.texts(self.a.tree()),'A history cleared')
        self.request(); self.b.tap(text='Decline'); self.a.wait_text('Messages erased'); self.b.wait_text('Messages erased')
        self.check(True,'Decline disconnects both phones')
        self.request(); self.b.tap(text='Accept request'); self.a.wait_text('Verify your private connection'); self.b.wait_text('Verify your private connection')
        self.a.tap(text='Does not match'); self.a.wait_text('Messages erased'); self.b.wait_text('Messages erased')
        self.check(True,'Fingerprint rejection disconnects both phones')
        fresh=self.verify(); self.check(fresh!=code,'Reconnect creates a fresh fingerprint')
        self.a.tap(text='End conversation'); self.a.tap(text='End & clear'); self.a.wait_text('Messages erased'); self.b.wait_text('Messages erased')
        self.check(True,'Explicit end clears both sessions')
    def restore_test_settings(self):
        for d in (self.a,self.b):
            if d.serial in self.saved_handwriting:
                value=self.saved_handwriting[d.serial]
                if value=='null': d.run('shell','settings','delete','secure','stylus_handwriting_enabled')
                else: d.run('shell','settings','put','secure','stylus_handwriting_enabled',value)

    def collect_failure(self, failure):
        self.output.mkdir(parents=True,exist_ok=True)
        (self.output/'failure.txt').write_text(f'Stage: {self.stage}\n{failure}\n')
        for d in (self.a,self.b):
            for name,args in [('bluetooth',('shell','dumpsys','bluetooth_manager')),
                              ('ime',('shell','dumpsys','input_method')),
                              ('bt-log',('logcat','-d','-s','BluetoothSocket','BluetoothBondStateMachine','bt_btm_sec'))]:
                try: (self.output/f'{name}-{d.serial}.txt').write_text(d.run(*args))
                except Exception as e: (self.output/f'{name}-{d.serial}.txt').write_text(str(e))
            try: (self.output/f'ui-{d.serial}.xml').write_bytes(ET.tostring(d.tree()))
            except Exception: pass

def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument('a'); p.add_argument('b'); p.add_argument('--rounds',type=int,default=1,choices=range(1,6))
    p.add_argument('--peer-address'); p.add_argument('--output',type=Path,default=Path('dist/e2e-evidence'))
    args=p.parse_args()
    if not args.a.startswith('emulator-') or not args.b.startswith('emulator-') or args.a==args.b:
        p.error('Two different disposable emulators only')
    suite=Suite(Device(os.environ.get('ADB','adb'),args.a),Device(os.environ.get('ADB','adb'),args.b),args.output)
    try:
        suite.setup(args.peer_address)
        for number in range(1,args.rounds+1): suite.round(number)
        print(f'PASS: {suite.checks} Bluetooth E2E assertions across {args.rounds} round(s). Physical phones not tested.',flush=True)
    except Exception as e:
        suite.collect_failure(e); raise
    finally:
        suite.restore_test_settings()
if __name__=='__main__': main()
