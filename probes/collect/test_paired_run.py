import unittest
from contextlib import redirect_stderr
from io import StringIO
from paired_run import command_sequence, main, parse_meta_signals, plan

class PairedRunTests(unittest.TestCase):
    def test_abba_order_and_pair_ids(self):
        values=plan('reader',2)
        self.assertEqual(['native','container','container','native'],[v['side'] for v in values])
        self.assertEqual([1,2,3,4],[v['order_index'] for v in values])
        self.assertEqual(['reader-cold_all-001']*2+['reader-cold_all-002']*2,[v['pair_id'] for v in values])
    def test_l3_requires_confirmation_and_serial(self):
        with redirect_stderr(StringIO()):
            with self.assertRaises(SystemExit):
                main(['--app-id','reader','--native-package','n','--container-package','c','--actor','agent','--evidence-level','L3_XIAOMI14','--perf-csv','/tmp/p.csv','--meta','/tmp/m.json'])
    def test_dry_run_command_sequence_contains_required_commands(self):
        commands=command_sequence('SERIAL','pkg.reader','cold_launch')
        flat=[c[3:] if c[1]=='-s' else c[1:] for c in commands]
        self.assertIn(['shell','am','force-stop','pkg.reader'],flat)
        self.assertIn(['shell','am','start','-W','-a','android.intent.action.MAIN','-c','android.intent.category.LAUNCHER','-p','pkg.reader'],flat)
        self.assertIn(['shell','dumpsys','connectivity'],flat)
        self.assertTrue(any(c[-1]=='ro.build.fingerprint' for c in commands))
        self.assertTrue(any(c[-1]=='ro.build.version.sdk' for c in commands))
        values,missing=parse_meta_signals('unavailable','unavailable')
        self.assertEqual({'battery_percent':None,'temperature_c':None,'refresh_hz':None},values)
        self.assertEqual({'battery_level','temperature','refresh_rate'},set(missing))
        frame=command_sequence(None,'pkg.reader','frames')
        self.assertEqual(['shell','dumpsys','gfxinfo','pkg.reader','reset'],frame[0][1:])
        stability=command_sequence(None,'pkg.reader','crash_count')
        self.assertTrue(any(c[-3:]==['activity','exit-info','pkg.reader'] for c in stability))

if __name__=='__main__': unittest.main()
