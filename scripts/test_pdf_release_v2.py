import base64, hashlib, io, unittest
from unittest.mock import patch
import pdf_release_v2 as v

def pointer(m,b='a'):
    return {"blob":b*40,"raw":base64.b64encode(v.encoded(m)).decode()}
def metadata(name,code,n,legacy):
    return dict(versionName=name,versionCode=code,size=n,apkUrl=v.legacy(name) if legacy else v.asset(name),
                sha256="1"*64, sourceCommit="2"*40,notes="verified")
class PublisherContract(unittest.TestCase):
    def setUp(self):
        self.old=pointer(metadata("3.1.1",17,45_000_000,True))
        self.v2=pointer(metadata("3.1.2",18,2_000_000_000,False),"b")
    def test_exact_bounds_and_urls(self):
        self.assertEqual(v.meta(v.decode(self.v2))["size"],2_000_000_000)
        for patch in (dict(size=2_000_000_001),dict(size=0),dict(apkUrl=v.legacy("3.1.2")),dict(sha256="wrong")):
            with self.assertRaises(ValueError):v.meta(dict(v.decode(self.v2),**patch))
        with self.assertRaises(ValueError):v.meta(dict(v.decode(self.old),size=58_766_987),True)
    def test_monotonic_and_keeps_legacy(self):
        p=v.plan_for(self.old,None,"3.1.2",18)
        self.assertEqual(p["legacy"],self.old);self.assertIsNone(p["previous"]);self.assertFalse(p["existing"])
        self.assertTrue(v.plan_for(self.old,self.v2,"3.1.2",18)["existing"])
        for previous,n,c in ((None,"3.1.1",17),(self.v2,"3.1.1",17),(self.v2,"3.1.1",19)):
            with self.assertRaises(ValueError):v.plan_for(self.old,previous,n,c)
    def test_snapshot_and_rollback_only_exact_pointer(self):
        p=v.plan_for(self.old,None,"3.1.2",18);m=v.decode(self.v2)
        with patch.object(v,"contents",side_effect=[self.old,None]):v.same_snapshot(p)
        with patch.object(v,"contents",side_effect=[self.old,self.v2]):
            with self.assertRaises(ValueError):v.same_snapshot(p)
        written={"content":{"sha":"c"*40},"commit":{"sha":"d"*40}}
        with patch.object(v,"contents",return_value=self.old),patch.object(v,"gh") as gh:
            self.assertFalse(v.rollback_if_own(p,m,written));gh.assert_not_called()
        with patch.object(v,"contents",return_value=pointer(m,"c")),patch.object(v,"gh",return_value=[{"sha":"e"*40}]) as gh:
            self.assertFalse(v.rollback_if_own(p,m,written));self.assertEqual(gh.call_count,1)
        with patch.object(v,"contents",return_value=pointer(m,"c")),patch.object(v,"gh",side_effect=[[{"sha":"d"*40}],{}]) as gh:
            self.assertTrue(v.rollback_if_own(p,m,written))
            self.assertEqual(gh.call_args.args[0:2],("contents/ota-v2.json","DELETE"))
            self.assertEqual(gh.call_args.args[2]["sha"],"c"*40)
        with patch.object(v,"gh",return_value=written) as gh:
            self.assertEqual(v.put_pointer(self.v2,metadata("3.1.3",19,37,False)),written);self.assertEqual(gh.call_args.args[0:2],("contents/ota-v2.json","PUT"))
            self.assertEqual(gh.call_args.args[2]["sha"],self.v2["blob"])
    def test_require_bootstrap_reader(self):
        with patch.object(v,"cmd",side_effect=["old-code","old-updater"]):
            with self.assertRaises(ValueError):v.known_bootstrap(v.decode(self.old))
        with patch.object(v,"cmd",side_effect=["2_000_000_000L","ota-v2.json PdfApkRoute.accepts"]):
            v.known_bootstrap(v.decode(self.old))
    def test_exact_stream(self):
        data=b"abcd"*300000;h=hashlib.sha256(data).hexdigest();out=io.BytesIO()
        class Bounded(io.BytesIO):
            def read(self,n=-1):
                if not 0<n<=v.BLOCK:raise AssertionError(n)
                return super().read(n)
        v.exact_stream(Bounded(data),out,len(data),h);self.assertEqual(out.getvalue(),data)
        for src,expected in [(data[:-1],h),(data+b"x",h),(data,"0"*64)]:
            with self.assertRaises(ValueError):v.exact_stream(Bounded(src),io.BytesIO(),len(data),expected)
