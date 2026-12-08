"""Pure harness regressions; no adb processes or devices are used."""
import tempfile
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path
from ble_e2e import Suite

CODE='8F2A 41D7 C906 7BE3 A1F0 5D28 93BC E674'
class Fake:
    def __init__(self,qemu='1',tree=None): self.qemu=qemu; self.calls=[]; self.root=tree; self.serial='fake'
    def wait_ready(self): self.calls.append(('ready',))
    def run(self,*args):
        self.calls.append(args)
        if args==('shell','getprop','ro.kernel.qemu'): return self.qemu
        raise AssertionError('Unexpected device mutation: '+str(args))
    def wait_text(self,*args,**kwargs): return self.root

class HarnessTests(unittest.TestCase):
    def test_all_devices_checked_before_any_mutation(self):
        with tempfile.TemporaryDirectory() as path:
            a,b=Fake(),Fake('0'); suite=Suite(a,b,Path(path))
            with self.assertRaises(AssertionError): suite.setup()
            self.assertEqual(a.calls,[('shell','getprop','ro.kernel.qemu')])
            self.assertEqual(b.calls,[('shell','getprop','ro.kernel.qemu')])
    def test_refused_setup_collects_no_phone_evidence(self):
        a,b=Fake(),Fake(); suite=Suite(a,b,Path('.')); suite.evidence(); suite.restore()
        self.assertEqual(a.calls,[]); self.assertEqual(b.calls,[])
    def test_code_from_accessibility_description(self):
        root=ET.fromstring(f'<hierarchy><node content-desc="Security code: {CODE}"/></hierarchy>')
        self.assertEqual(Suite(None,None,Path('.')).code(Fake(tree=root)),CODE)
    def test_code_from_eight_individual_groups(self):
        root=ET.fromstring('<hierarchy>'+''.join(f'<node text="{g}"/>' for g in CODE.split())+'</hierarchy>')
        self.assertEqual(Suite(None,None,Path('.')).code(Fake(tree=root)),CODE)
    def test_shortened_code_not_accepted(self):
        root=ET.fromstring('<hierarchy><node text="8F2A"/><node text="41D7"/></hierarchy>')
        with self.assertRaises(AssertionError): Suite(None,None,Path('.')).code(Fake(tree=root))
    def test_failed_check_not_counted(self):
        suite=Suite(None,None,Path('.'))
        with self.assertRaises(AssertionError): suite.check(False,'failure')
        self.assertEqual(suite.checks,[])
    def test_fragmentation_fixture_crosses_application_chunk_boundary(self):
        body='BLE fragmentation: '+('x'*145)
        self.assertGreater(9+len(body.encode())+16,180)

if __name__=='__main__': unittest.main()
