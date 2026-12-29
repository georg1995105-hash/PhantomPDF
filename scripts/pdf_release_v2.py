"""Private review of existing workflow's opt-in assets-v2 publisher, never a new service."""
import base64, hashlib, json, os, re, shutil, subprocess as sp, sys, tempfile, time
from pathlib import Path
from urllib.parse import urlparse
from urllib.request import build_opener, HTTPRedirectHandler, Request

REPO="georg1995105-hash/PhantomPDF"
RAW="https://raw.githubusercontent.com/"+REPO+"/main/"
BASE="https://github.com/"+REPO+"/releases/download/"
CERT="651b9c853eda8e7f37f334a42b2a1946ef308a59f2c9de4f53664b03ab4c0521"
MAX=2_000_000_000
LEGACY_MAX=58_766_986  # existing signed bootstrap performance/compatibility gate unchanged
BLOCK=1024*1024

def require(ok,msg):
    if not ok: raise ValueError(msg)
def version(v):
    require(type(v) is str and bool(re.fullmatch(r"[0-9]+\.[0-9]+\.[0-9]+",v)),"invalid version")
    return tuple(map(int,v.split(".")))
def asset(v): return BASE+"v"+v+"/Phantom-PDF-"+v+".apk"
def legacy(v): return RAW+"releases/Phantom-PDF-"+v+".apk"
def meta(m,legacy_mode=False):
    v=m["versionName"];version(v)
    code=m["versionCode"];n=m["size"]
    require(type(code) is int and 0<code<2**31,"invalid Android version")
    require(type(n) is int and 0<n<=(LEGACY_MAX if legacy_mode else MAX),"invalid signed APK size")
    require(m["apkUrl"]==(legacy(v) if legacy_mode else asset(v)),"non-canonical channel URL")
    require(bool(re.fullmatch(r"[a-f0-9]{64}",m["sha256"])) and bool(re.fullmatch(r"[a-f0-9]{40}",m["sourceCommit"])),"missing exact signed/source identity")
    require(len(m.get("notes",""))<=4000 and len(encoded(m))<=65536,"metadata too large")
    return m
def encoded(m):return (json.dumps(m,ensure_ascii=False,indent=2)+"\n").encode()
def digest(path):
    with open(path,"rb") as f:return hashlib.file_digest(f,"sha256").hexdigest()
def exact_stream(src,out,n,h):
    require(type(n) is int and 0<n<=MAX and re.fullmatch(r"[a-f0-9]{64}",h),"invalid size/hash")
    m=hashlib.sha256();left=n;deadline=time.monotonic()+900
    while left:
        require(time.monotonic()<deadline,"APK transfer deadline")
        b=src.read(min(BLOCK,left));require(bool(b) and len(b)<=left,"short APK body")
        out.write(b);m.update(b);left-=len(b)
    require(not src.read(1) and m.hexdigest()==h,"wrong APK length/digest")
def cmd(args,timeout=60):
    return sp.check_output(args,timeout=timeout,text=True,stderr=sp.PIPE)
def gh(path,method="GET",data=None,missing=False):
    args=["gh","api","--method",method,"repos/"+REPO+"/"+path]
    if data is not None:args+=["--input","-"]
    p=sp.run(args,input=json.dumps(data) if data is not None else None,text=True,stdout=sp.PIPE,stderr=sp.PIPE,timeout=40)
    if p.returncode:
        if missing and method=="GET" and "HTTP 404" in p.stderr:return None
        raise RuntimeError("GitHub request refused: "+method+" "+path)
    return json.loads(p.stdout)
def contents(path,missing=False):
    j=gh("contents/"+path+"?ref=main",missing=missing)
    if j is None:return None
    require(type(j["size"]) is int and 0<j["size"]<=65536 and re.fullmatch("[a-f0-9]{40}",j["sha"]),"invalid metadata blob")
    raw=base64.b64decode(j["content"]);require(len(raw)==j["size"],"metadata blob length")
    return {"blob":j["sha"],"raw":base64.b64encode(raw).decode()}
def decode(s):return json.loads(base64.b64decode(s["raw"]))
def known_bootstrap(legacy_meta):
    # The existing small legacy signed release must have the verified v2-reader code.
    s=legacy_meta["sourceCommit"]
    route=cmd(["git","show",s+":app/src/main/java/pro/veor/phantompdf/PdfApkRoute.kt"])
    updater=cmd(["git","show",s+":app/src/main/java/pro/veor/phantompdf/Updates.kt"])
    require("2_000_000_000L" in route and "ota-v2.json" in updater and "PdfApkRoute.accepts" in updater,"first release the small signed compatibility bootstrap")
def current(legacy_ptr,v2_ptr):
    old=meta(decode(legacy_ptr),True)
    return old, meta(decode(v2_ptr)) if v2_ptr else old
def same_snapshot(plan):
    require(contents("ota.json")==plan["legacy"] and contents("ota-v2.json",True)==plan["previous"],"another publisher changed OTA metadata")
def plan_for(legacy_ptr,v2_ptr,v,code):
    old,previous=current(legacy_ptr,v2_ptr)
    require(code>=previous["versionCode"],"older version code")
    existing=code==previous["versionCode"]
    if existing:require(v2_ptr is not None and v==previous["versionName"],"v2 must first publish a strictly newer release")
    else:require(version(v)>version(previous["versionName"]),"older version name")
    return {"legacy":legacy_ptr,"previous":v2_ptr,"existing":existing,"baseline":previous}
def require_hosted(publish=True):
    require(os.environ.get("GITHUB_ACTIONS")=="true" and os.environ.get("RUNNER_ENVIRONMENT")=="github-hosted" and os.environ.get("GITHUB_REPOSITORY")==REPO,"existing hosted project workflow required")
    if publish:require(re.fullmatch(r"(?:source|work/pdf-[A-Za-z0-9._-]+)",os.environ["GITHUB_REF_NAME"]),"unreviewed publisher ref")
def prepare():
    require_hosted()
    old=contents("ota.json");prev=contents("ota-v2.json",True)
    known_bootstrap(meta(decode(old),True))
    v=os.environ["VERSION"];code=int(os.environ["VERSION_CODE"])
    p=plan_for(old,prev,v,code)
    if not p["existing"]:
        inventory=gh("releases?per_page=100")
        require(type(inventory) is list and len(inventory)<100 and not any(x["tag_name"]=="v"+v for x in inventory),"existing partial release or unbounded inventory: resume exact signed artifact without rebuilding")
        require(gh("git/ref/tags/v"+v,missing=True) is None,"tag already exists; no overwrite")
    tmp=Path(os.environ["RUNNER_TEMP"]);(tmp/"pdf-v2-plan.json").write_text(json.dumps(p))
    (tmp/"previous-ota.json").write_bytes(encoded(p["baseline"]))
    with open(os.environ["GITHUB_ENV"],"a") as out:out.write("ALREADY_PUBLISHED="+str(p["existing"]).lower()+"\n")
def release(m,draft=None,rid=None):
    j=gh("releases/"+str(rid) if rid is not None else "releases/tags/v"+m["versionName"])
    if rid is not None:require(j["id"]==rid,"wrong reviewed release ID")
    require(j["tag_name"]=="v"+m["versionName"] and j["prerelease"] is False,"wrong release channel/tag")
    if draft is not None:require(j["draft"] is draft,"unexpected draft state")
    found=[a for a in j["assets"] if a["name"]=="Phantom-PDF-"+m["versionName"]+".apk"]
    require(len(found)==1 and len(j["assets"])==1,"unexpected or missing release assets")
    a=found[0];require(a["state"]=="uploaded" and a["size"]==m["size"] and a["digest"]=="sha256:"+m["sha256"] and a["browser_download_url"]==m["apkUrl"],"remote APK differs")
def tag_source(m):
    j=gh("git/ref/tags/v"+m["versionName"])["object"]
    require(j["type"]=="commit" and j["sha"]==m["sourceCommit"],"release tag source mismatch")
class AssetRedirect(HTTPRedirectHandler):
    def __init__(self,url):self.url=url
    def redirect_request(self,r,fp,code,msg,headers,newurl):
        u=urlparse(newurl)
        require(r.full_url==self.url and u.scheme=="https" and u.hostname=="release-assets.githubusercontent.com" and u.port is None and not u.username and not u.password and not u.fragment and bool(re.fullmatch(r"/github-production-release-asset/1481197120/[a-zA-Z0-9_-]+",u.path)),"invalid APK redirect")
        return super().redirect_request(r,fp,code,msg,headers,newurl)
def fetch_baseline(url,h,n,path):
    require_hosted(False)
    match=re.fullmatch(re.escape(BASE)+r"v([0-9]+\.[0-9]+\.[0-9]+)/Phantom-PDF-\1\.apk",url)
    require(bool(match),"baseline URL outside exact release")
    require(type(n) is int and 0<n<=MAX,"invalid baseline size")
    path=Path(path)
    if path.exists():
        require(path.is_file() and not path.is_symlink() and path.stat().st_size==n and digest(path)==h,"existing baseline differs")
        return
    require(shutil.disk_usage(path.parent).free>=n+64*1024*1024,"insufficient baseline disk budget")
    with tempfile.TemporaryDirectory(dir=path.parent) as d:
        part=Path(d)/"baseline.part"
        with build_opener(AssetRedirect(url)).open(url,timeout=60) as response,part.open("xb") as out:
            require(response.status==200,"baseline response not full")
            length=response.headers.get("Content-Length")
            require(length is None or length==str(n),"wrong baseline Content-Length")
            exact_stream(response,out,n,h)
        require(not path.exists(),"baseline path changed")
        os.link(part,path)  # exclusive local final name, same filesystem
def verify_public(m):
    release(m,False);tag_source(m)
    tmp=Path(os.environ["RUNNER_TEMP"])
    require(shutil.disk_usage(tmp).free>=m["size"]+64*1024*1024,"insufficient verification staging")
    with tempfile.TemporaryDirectory(dir=tmp) as d:
        path=Path(d)/"verified.apk"
        with build_opener(AssetRedirect(m["apkUrl"])).open(m["apkUrl"],timeout=60) as response,path.open("xb") as out:
            require(response.status==200,"APK response not full")
            length=response.headers.get("Content-Length")
            require(length is None or length==str(m["size"]),"wrong APK Content-Length")
            exact_stream(response,out,m["size"],m["sha256"])
        bt=Path(os.environ["ANDROID_HOME"])/"build-tools/36.0.0"
        certs=re.findall(r"^Signer #[0-9]+ certificate SHA-256 digest: ([a-fA-F0-9]{64})$",cmd([str(bt/"apksigner"),"verify","--print-certs",str(path)],timeout=240),re.M)
        require([x.lower() for x in certs]==[CERT],"APK signing certificate differs")
        badge=cmd([str(bt/"aapt"),"dump","badging",str(path)],timeout=120)
        require(("package: name='pro.veor.phantompdf' versionCode='%s' versionName='%s'"%(m["versionCode"],m["versionName"])) in badge,"APK identity differs")
def put_pointer(previous,m):
    payload=dict(message="Publish verified PDF assets-v2 metadata",branch="main",content=base64.b64encode(encoded(m)).decode())
    if previous is not None:payload["sha"]=previous["blob"]
    written=gh("contents/ota-v2.json","PUT",payload)
    require(re.fullmatch(r"[a-f0-9]{40}",written["content"]["sha"]) and re.fullmatch(r"[a-f0-9]{40}",written["commit"]["sha"]),"missing exact pointer commit receipt")
    return written
def rollback_if_own(plan,m,written):
    now=contents("ota-v2.json",True)
    expected=base64.b64encode(encoded(m)).decode()
    if now is None or now["raw"]!=expected or now["blob"]!=written["content"]["sha"]:return False
    last=gh("commits?path=ota-v2.json&sha=main&per_page=1")
    if len(last)!=1 or last[0]["sha"]!=written["commit"]["sha"]:return False
    old=plan["previous"]
    if old is None:
        gh("contents/ota-v2.json","DELETE",dict(message="Rollback failed PDF v2 pointer",branch="main",sha=now["blob"]))
    else:
        gh("contents/ota-v2.json","PUT",dict(message="Rollback failed PDF v2 pointer",branch="main",sha=now["blob"],content=old["raw"]))
    return True
def raw_pointer(m):
    url=RAW+"ota-v2.json?run="+os.environ["GITHUB_RUN_ID"]
    for _ in range(12):
        try:
            from urllib.request import urlopen
            with urlopen(Request(url,headers={"Cache-Control":"no-cache"}),timeout=15) as f:
                if f.read(65537)==encoded(m): return
        except OSError:pass
        time.sleep(5)
    raise RuntimeError("v2 pointer not visible")
def publish():
    require_hosted();tmp=Path(os.environ["RUNNER_TEMP"])
    p=json.loads((tmp/"pdf-v2-plan.json").read_text());same_snapshot(p)
    if p["existing"]:verify_public(p["baseline"]);raw_pointer(p["baseline"]);return
    v=os.environ["VERSION"];apk=Path(os.environ["APK"])
    require(apk.name=="Phantom-PDF-"+v+".apk" and apk.is_file(),"wrong signed artifact name")
    n=apk.stat().st_size;require(0<n<=MAX,"signed APK exceeds 2 GB")
    m=meta(dict(versionCode=int(os.environ["VERSION_CODE"]),versionName=v,apkUrl=asset(v),size=n,
                sha256=digest(apk),notes=os.environ["NOTES"],sourceCommit=os.environ["GITHUB_SHA"]))
    require(plan_for(p["legacy"],p["previous"],v,m["versionCode"])==p,"publication plan changed")
    # Existing mandatory native build/sign/upgrade/merge gates ran before this workflow step.
    tag="v"+v
    draft=gh("releases","POST",dict(tag_name=tag,target_commitish=m["sourceCommit"],name="Phantom PDF "+v,body=m["notes"],draft=True,prerelease=False))
    rid=draft["id"];require(type(rid) is int and rid>0 and draft["tag_name"]==tag and draft["draft"] is True and not draft["assets"],"unexpected created draft")
    endpoint="https://uploads.github.com/repos/"+REPO+"/releases/"+str(rid)+"/assets?name="+apk.name
    uploaded=json.loads(cmd(["gh","api","--method","POST","-H","Content-Type: application/vnd.android.package-archive","--input",str(apk),endpoint],timeout=720))
    require(uploaded["name"]==apk.name and uploaded["size"]==m["size"] and uploaded["digest"]=="sha256:"+m["sha256"],"uploaded draft bytes differ")
    release(m,True,rid)
    gh("releases/"+str(rid),"PATCH",{"draft":False})
    verify_public(m)
    same_snapshot(p)
    written=None
    try:
        written=put_pointer(p["previous"],m)
        raw_pointer(m)
        require(contents("ota.json")==p["legacy"],"legacy bootstrap changed")
        release(m,False)  # same immutable asset already fully downloaded and verified
    except BaseException:
        if written is not None:rollback_if_own(p,m,written)
        else:print("Pointer write outcome unknown; reconcile exact current pointer before retry",file=sys.stderr)
        raise
    print("verified exact v2 APK and pointer; legacy OTA untouched")
if __name__=="__main__":
    if len(sys.argv)==6 and sys.argv[1]=="fetch-baseline":
        fetch_baseline(sys.argv[2],sys.argv[3],int(sys.argv[4]),sys.argv[5])
    else:
        require(len(sys.argv)==2 and sys.argv[1] in ("prepare","publish"),"invalid operation")
        (prepare if sys.argv[1]=="prepare" else publish)()
