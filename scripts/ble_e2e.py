#!/usr/bin/env python3
"""F1rth 0.3 hybrid-PQ normal-UI BLE QA. ONLY two disposable API-35 English-language emulators.
Installs the signed release; may replace an incompatible debug install ONLY on these emulators.
No personal phones, IP app transport, implicit verification, or automatic background chatting.
"""
import argparse
import json
import os
import re
import subprocess
import shlex
import time
from pathlib import Path
from bluetooth_e2e import Device, matching, has_delivered, StageError

ROOT = Path(__file__).resolve().parent.parent

class Suite:
    def __init__(self, a, b, output):
        self.a, self.b, self.output = a, b, output
        self.checks = []
        self.saved = {}
        self.stage = 'setup'
        self.safe = False
    def check(self, ok, label):
        if not ok: raise StageError(self.stage, label)
        self.checks.append(label); print('PASS:', label, flush=True)
    def setup(self):
        self.output.mkdir(parents=True, exist_ok=True)
        for d in (self.a, self.b):
            if d.run('shell','getprop','ro.kernel.qemu').strip() != '1': raise StageError('setup','Emulator-only test')
        self.safe = True
        for d in (self.a,self.b): d.wait_ready()
        for d in (self.a, self.b):
            d.run('shell','am','force-stop','io.github.perbellinioa.f1rth')
            # Debug smoke tests use another signing key. Replacement is restricted above to emulators.
            try: d.run('install','-r',str(ROOT/'app/build/outputs/apk/release/app-release.apk'))
            except StageError as e:
                if 'INSTALL_FAILED_UPDATE_INCOMPATIBLE' not in str(e): raise
                print('Replacing debug app on disposable',d.serial,flush=True)
                d.run('uninstall','io.github.perbellinioa.f1rth')
                d.run('install',str(ROOT/'app/build/outputs/apk/release/app-release.apk'))
            print('Resetting test app data on disposable',d.serial,flush=True)
            d.run('shell','pm','clear','io.github.perbellinioa.f1rth')
            self.saved[d.serial] = d.run('shell','settings','get','secure','stylus_handwriting_enabled').strip()
            d.run('shell','settings','put','secure','stylus_handwriting_enabled','0')
            for p in ['BLUETOOTH_SCAN','BLUETOOTH_CONNECT','BLUETOOTH_ADVERTISE','POST_NOTIFICATIONS']:
                d.run('shell','pm','grant','io.github.perbellinioa.f1rth','android.permission.'+p)
            d.run('shell','svc','bluetooth','enable'); d.run('shell','svc','wifi','disable'); d.run('shell','svc','data','disable')
            d.run('shell','input','keyevent','KEYCODE_WAKEUP'); d.run('shell','wm','dismiss-keyguard')
            d.run('shell','logcat','-b','crash','-c')
            d.run('shell','am','start','-n','io.github.perbellinioa.f1rth/app.f1rth.MainActivity')
            d.wait_text('Go nearby')
    def nearby(self,d,name):
        # Open settings via the settings button to set a deterministic test handle.
        root=d.wait(lambda r: any(n.get('content-desc','')=='Nearby mode settings' and n.get('clickable')=='true' for n in r.iter('node')),'open-settings')
        btn=next(n for n in root.iter('node') if n.get('content-desc','')=='Nearby mode settings' and n.get('clickable')=='true')
        d.tap_node(btn)
        d.wait_text('Your local handle')
        d.tap(cls='android.widget.EditText')
        d.run('shell','input keyevent KEYCODE_MOVE_END; input keyevent '+' '.join(['KEYCODE_DEL']*30))
        d.run('shell','input','text',name)
        d.wait(lambda r: (n:=matching(r,cls='android.widget.EditText')) is not None and n.get('text')==name,'handle-entry')
        d.run('shell','input','keyevent','KEYCODE_BACK') # hide IME, not the sheet
        d.tap(text='Start nearby mode')
        d.wait_text("You're nearby.",timeout=25)
    def request(self, accept=True):
        self.stage='BLE discovery'
        root=self.a.wait(lambda r: any(n.get('content-desc','')=='Request chat with @elm, identity not verified' for n in r.iter('node')),self.stage,timeout=70)
        row=next(n for n in root.iter('node') if n.get('content-desc','')=='Request chat with @elm, identity not verified')
        self.a.tap_node(row); self.a.tap(text='Request a chat')
        self.b.wait_text("Someone's here.",timeout=25)
        if accept: self.b.tap(text='Accept request')
        self.stage='Noise handshake'
    def code(self,d):
        root=d.wait_text('Every group must match.',timeout=30)
        for n in root.iter('node'):
            code=re.search(r'[A-F0-9]{4}(?: [A-F0-9]{4}){7}',n.get('content-desc',''))
            if code: return code.group()
        groups=[n.get('text','') for n in root.iter('node') if re.fullmatch(r'[A-F0-9]{4}',n.get('text',''))]
        if len(groups)!=8: raise StageError('code','All eight groups not found')
        return ' '.join(groups)
    def unverified(self):
        self.request()
        ca,cb=self.code(self.a),self.code(self.b)
        self.check(ca==cb,'Matching full 128-bit code over BLE transport')
        self.a.tap(text='Chat without verification'); self.a.tap(text='Continue unverified')
        root=self.a.wait_text('waiting for the other person')
        self.check(matching(root,resource='io.github.perbellinioa.f1rth:id/message_input') is None,'One-sided unverified consent has no composer')
        self.b.tap(text='Chat without verification'); self.b.tap(text='Continue unverified')
        for d in (self.a,self.b): d.wait_text('Encrypted · identity not verified')
        self.check(True,'Mutual explicit unverified consent opens clearly labelled encrypted chat')
        return ca
    def send(self,sender,receiver,body):
        self.stage='BLE text delivery'
        sender.tap(resource='io.github.perbellinioa.f1rth:id/message_input')
        sender.run('shell','input text '+shlex.quote(body.replace(' ','%s')))
        sender.wait(lambda r: (n:=matching(r,resource='io.github.perbellinioa.f1rth:id/message_input')) is not None and n.get('text')==body,'exact-draft')
        sender.tap(resource='io.github.perbellinioa.f1rth:id/send_message')
        receiver.wait(lambda r: matching(r,text=body) is not None,'remote-message',timeout=30)
        self.check(True,'Complete message received: '+body)
        sender.wait(lambda r: has_delivered(r,body),'matching-receipt',timeout=30)
        self.check(True,'Message-specific delivered receipt')
    def end(self):
        root=self.a.tree()
        button=next(n for n in root.iter('node') if n.get('content-desc','')=='End conversation' and n.get('clickable')=='true')
        self.a.tap_node(button); self.a.tap(text='End & clear')
        for d in (self.a,self.b): d.wait_text('Messages cleared')
    def verified(self):
        self.request(); ca,cb=self.code(self.a),self.code(self.b)
        self.check(ca==cb,'Fresh verified handshake has matching full code')
        self.a.tap(text='All eight groups match · remember')
        root=self.a.wait_text('waiting for the other person')
        self.check(matching(root,resource='io.github.perbellinioa.f1rth:id/message_input') is None,'One-sided code approval still has no composer')
        self.b.tap(text='All eight groups match · remember')
        for d in (self.a,self.b): d.wait_text('Verified contact · direct Bluetooth')
        self.check(True,'Code-verified identities become remembered verified contacts')
        return ca
    def run(self):
        self.setup(); self.nearby(self.a,'oak'); self.nearby(self.b,'elm')
        self.stage='user-started foreground availability'
        for d in (self.a,self.b):
            services=d.run('shell','dumpsys','activity','services','io.github.perbellinioa.f1rth')
            self.check('isForeground=true' in services,'Explicit Nearby mode runs as foreground service on '+d.serial)
        code=self.unverified()
        self.send(self.a,self.b,'Coffee first?'); self.send(self.b,self.a,'Tea instead!')
        self.send(self.a,self.b,'BLE fragmentation: '+('x'*145))
        self.a.run('shell','input','keyevent','KEYCODE_HOME')
        self.b.wait_text('Messages cleared')
        self.check(matching(self.b.tree(),text='Coffee first?') is None,'Backgrounding ends peer chat and clears messages')
        self.check('isForeground=true' in self.a.run('shell','dumpsys','activity','services','io.github.perbellinioa.f1rth'),'Nearby mode survives app switch, without keeping chat alive')
        self.a.run('shell','am','start','-n','io.github.perbellinioa.f1rth/app.f1rth.MainActivity'); self.a.wait_text("You're nearby.")
        verified_code=self.verified(); self.check(code!=verified_code,'Fresh ephemeral handshake despite persistent identities')
        self.send(self.a,self.b,'Remember this key, not this message.'); self.end()
        self.stage='cancel pending request'
        self.request(accept=False); self.a.tap(text='Cancel request')
        for d in (self.a,self.b): d.wait_text('Messages cleared')
        self.check(True,'Sender cancellation clears the unaccepted request on both phones')
        self.stage='decline'
        self.request(accept=False); self.b.tap(text='Not now')
        for d in (self.a,self.b): d.wait_text('Messages cleared')
        self.check(True,'Declining closes the pending connection on both phones')
        self.stage='remembered identity across process restart'
        for d in (self.a,self.b):
            d.run('shell','am','force-stop','io.github.perbellinioa.f1rth')
            d.run('shell','am','start','-n','io.github.perbellinioa.f1rth/app.f1rth.MainActivity'); d.wait_text('Go nearby')
            self.check('isForeground=true' not in d.run('shell','dumpsys','activity','services','io.github.perbellinioa.f1rth'),'Availability does not restart automatically after process stop on '+d.serial)
        self.nearby(self.a,'oak'); self.nearby(self.b,'elm'); self.request()
        for d in (self.a,self.b):
            d.wait_text('Verified contact · direct Bluetooth',timeout=35)
            self.check(matching(d.tree(),resource='io.github.perbellinioa.f1rth:id/message_input') is not None,'Known verified identity reconnects without code comparison on '+d.serial)
        self.send(self.b,self.a,'Verified again at a distance.')
        self.stage='process stop cleanup'
        self.a.run('shell','am','force-stop','io.github.perbellinioa.f1rth')
        self.b.wait_text('Messages cleared',timeout=65)
        self.check(matching(self.b.tree(),text='Verified again at a distance.') is None,'Process stop clears the peer conversation within a bounded disconnect deadline')
        self.a.run('shell','am','start','-n','io.github.perbellinioa.f1rth/app.f1rth.MainActivity'); self.a.wait_text('Go nearby')
        self.nearby(self.a,'oak'); self.request()
        for d in (self.a,self.b): d.wait_text('Verified contact · direct Bluetooth',timeout=35)
        self.end()
        self.check(True,'Explicit End remains usable after process-stop recovery')
        self.stage='stopping availability'
        for d in (self.a,self.b):
            d.tap(cls='android.widget.Switch'); d.wait_text('Go nearby')
            self.check('isForeground=true' not in d.run('shell','dumpsys','activity','services','io.github.perbellinioa.f1rth'),'Explicit Stop ends foreground availability on '+d.serial)
    def restore(self):
        for d in (self.a,self.b):
            if d.serial in self.saved:
                value=self.saved[d.serial]
                if value=='null': d.run('shell','settings','delete','secure','stylus_handwriting_enabled')
                else: d.run('shell','settings','put','secure','stylus_handwriting_enabled',value)
    def evidence(self):
        if not self.safe: return
        for d in (self.a,self.b):
            for name,args in [('crash',['logcat','-b','crash','-d']),('services',['shell','dumpsys','activity','services','io.github.perbellinioa.f1rth']),('bluetooth',['shell','dumpsys','bluetooth_manager'])]:
                try: (self.output/f'{name}-{d.serial}.txt').write_text(d.run(*args))
                except Exception as e: (self.output/f'{name}-{d.serial}.txt').write_text(str(e))
            try:
                root=d.tree(); import xml.etree.ElementTree as ET
                (self.output/f'ui-{d.serial}.xml').write_bytes(ET.tostring(root))
            except Exception: pass

if __name__=='__main__':
    p=argparse.ArgumentParser(); p.add_argument('a'); p.add_argument('b'); p.add_argument('--adb',default=os.environ.get('ADB', os.path.join(os.environ.get('ANDROID_HOME', ''), 'platform-tools', 'adb') if os.environ.get('ANDROID_HOME') else 'adb')); p.add_argument('--output',type=Path,default=ROOT/'build/validation-0.3.1/ble-e2e'); args=p.parse_args()
    if args.a==args.b: raise SystemExit('Two distinct disposable emulators required')
    suite=Suite(Device(args.adb,args.a),Device(args.adb,args.b),args.output)
    passed=False
    try:
        suite.run(); passed=True
    except Exception as e:
        suite.output.mkdir(parents=True,exist_ok=True); (suite.output/'failure.txt').write_text(f'{suite.stage}: {e}\n'); raise
    finally:
        suite.evidence(); suite.restore()
        (suite.output/'results.json').write_text(json.dumps({'passed':passed,'checks':suite.checks,'stage':suite.stage},indent=2)+'\n')
