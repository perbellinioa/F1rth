import unittest
from unittest.mock import patch
from pathlib import Path
import xml.etree.ElementTree as ET
from bluetooth_e2e import Device, Suite, StageError, matching, peer_candidate, has_delivered

class HarnessTests(unittest.TestCase):
    def test_selects_address_not_first_identical_name(self):
        root=ET.fromstring('''<hierarchy>
          <node text="sdk_gphone\n01:00:00:BB:BB:BB" clickable="true" enabled="true"/>
          <node text="sdk_gphone\n02:00:00:BB:BB:BB" clickable="true" enabled="true"/>
        </hierarchy>''')
        self.assertIn('02:00:00:BB:BB:BB',peer_candidate(root,'02:00:00:BB:BB:BB').get('text'))
    def test_disabled_target_not_tapped(self):
        root=ET.fromstring('<hierarchy><node text="Send" clickable="true" enabled="false"/></hierarchy>')
        self.assertIsNone(matching(root,text='Send',clickable=True))
    def test_receipt_must_belong_to_same_bubble(self):
        root=ET.fromstring('''<hierarchy>
          <node><node text="old"/><node text="Delivered · 09:00"/></node>
          <node><node text="new"/><node text="Sent · 09:01"/></node>
        </hierarchy>''')
        self.assertTrue(has_delivered(root,'old'))
        self.assertFalse(has_delivered(root,'new'))
    def test_failed_ui_dump_never_pulls_stale_xml(self):
        calls=[]
        class BrokenDump(Device):
            def run(self,*args):
                calls.append(args)
                return 'ERROR: could not get idle state.' if 'uiautomator' in args else ''
        with patch('bluetooth_e2e.time.sleep'):
            with self.assertRaises(StageError): BrokenDump('adb','emulator-5554').tree()
        self.assertEqual(3,sum('rm' in x for x in calls))
        self.assertFalse(any('pull' in x for x in calls))
    def test_wait_ready_checks_unlocked_writable_storage(self):
        calls=[]; writes=0
        class Starting(Device):
            def run(self,*args):
                nonlocal writes
                calls.append(args)
                if args[-1]=='sys.boot_completed': return '1\n'
                if args[-1]=='user': return 'Started users state: [0=RUNNING_UNLOCKED]'
                if 'touch' in args:
                    writes+=1
                    if writes==1: raise StageError('adb','Storage not mounted yet')
                return ''
        with patch('bluetooth_e2e.time.sleep'): Starting('adb','emulator-5554').wait_ready()
        self.assertEqual(2,writes)
        self.assertTrue(any('rm' in args for args in calls))
    def test_restores_null_and_explicit_handwriting_settings(self):
        calls=[]
        class Fake:
            def __init__(self,serial): self.serial=serial
            def run(self,*args): calls.append((self.serial,args)); return ''
        suite=Suite(Fake('A'),Fake('B'),Path('/unused'))
        suite.saved_handwriting={'A':'null','B':'1'}; suite.restore_test_settings()
        self.assertIn(('A',('shell','settings','delete','secure','stylus_handwriting_enabled')),calls)
        self.assertIn(('B',('shell','settings','put','secure','stylus_handwriting_enabled','1')),calls)
    def test_partial_draft_fails_before_send(self):
        tapped=[]
        class PartialDraft:
            serial='emulator-5554'
            def tap(self,**kwargs): tapped.append(kwargs)
            def run(self,*args): return ''
            def wait(self,predicate,stage,timeout=30):
                text='Tea' if stage=='text-entry-exact' else ''
                root=ET.fromstring(f'<hierarchy><node class="android.widget.EditText" focused="true" enabled="true" bounds="[0,0][100,100]" text="{text}"/></hierarchy>')
                predicate(root)
                if not predicate(root): raise StageError(stage,'Partial injected draft')
                return root
        suite=Suite(PartialDraft(),None,Path('/unused'))
        with self.assertRaisesRegex(StageError,'text-entry-exact'):
            suite.send(suite.a,None,'Tea in the kitchen?')
        self.assertNotIn({'text':'Send'},tapped)

if __name__=='__main__': unittest.main()
