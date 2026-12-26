"""Black-box test of a synthetic note, across signed APKs on the isolated CI device."""
import os
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

marker = os.environ["PDF_UPGRADE_FIXTURE"]
package = "pro.veor.phantompdf"
remote = "/sdcard/pdf-pro-upgrade-ui.xml"

def adb(*args):
    return subprocess.check_output(["adb", *args], timeout=15)

def locate(attribute, value):
    deadline = time.monotonic() + 40
    while time.monotonic() < deadline:
        try:
            adb("shell", "uiautomator", "dump", remote)
            root = ET.fromstring(adb("exec-out", "cat", remote))
            for node in root.iter("node"):
                if node.get("package")==package and node.get(attribute)==value:
                    bounds = re.findall(r"\d+", node.get("bounds",""))
                    if len(bounds)==4:
                        left,top,right,bottom = map(int,bounds)
                        if left<right and top<bottom:
                            return str((left+right)//2),str((top+bottom)//2)
        except (ET.ParseError, subprocess.SubprocessError):
            pass
        time.sleep(0.5)
    raise RuntimeError(f"Expected {attribute}={value!r} in the signed PDF app")
def tap(attribute, value):
    x,y = locate(attribute,value)
    adb("shell","input","tap",x,y)

if sys.argv[1]=="seed":
    locate("text",marker)
    tap("content-desc","Закрепить заметку")
    locate("content-desc","Открепить заметку")
elif sys.argv[1]=="verify":
    tap("text","Заметки")
    tap("text",marker)
    locate("text",marker)
    locate("content-desc","Открепить заметку")
else:
    raise ValueError("seed or verify")
