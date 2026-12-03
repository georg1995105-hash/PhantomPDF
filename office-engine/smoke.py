from pathlib import Path
from http.server import ThreadingHTTPServer, SimpleHTTPRequestHandler
from threading import Thread
from playwright.sync_api import sync_playwright
from docx import Document
from openpyxl import Workbook
from pptx import Presentation
import os, shutil, tempfile, subprocess, zipfile
here=Path(__file__).resolve().parent
temporary=tempfile.TemporaryDirectory(prefix="pdf-pro-office-test-")
cwd=Path(temporary.name)
root=cwd/'generated'
subprocess.run(["node",str(here/"prepare.mjs"),str(root)], check=True)
shutil.copytree(here.parent/"app/src/main/assets/office",root/"office",dirs_exist_ok=True)
doc=Document(); doc.add_heading('PDF Pro smoke',0); doc.add_paragraph('Readable text and office fidelity'); doc.save(cwd/'demo.docx')
wb=Workbook(); wb.active.append(['Test','Value']); wb.active.append(['Document',42]); wb.save(cwd/'demo.xlsx')
prs=Presentation(); slide=prs.slides.add_slide(prs.slide_layouts[0]); slide.shapes.title.text='PDF Pro smoke'; slide.placeholders[1].text='Test presentation'; prs.save(cwd/'demo.pptx')

# Standards-conformant, locally generated ODF fixtures; uncompressed first mimetype entry.
odf_ns = 'xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0" xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0" xmlns:table="urn:oasis:names:tc:opendocument:xmlns:table:1.0" xmlns:draw="urn:oasis:names:tc:opendocument:xmlns:drawing:1.0" xmlns:presentation="urn:oasis:names:tc:opendocument:xmlns:presentation:1.0" xmlns:style="urn:oasis:names:tc:opendocument:xmlns:style:1.0" xmlns:svg="urn:oasis:names:tc:opendocument:xmlns:svg-compatible:1.0" xmlns:fo="urn:oasis:names:tc:opendocument:xmlns:xsl-fo-compatible:1.0"'
odf_bodies={
 'odt':('text','<office:text><text:h text:outline-level="1">PDF Pro smoke</text:h><text:p>Document with text</text:p></office:text>'),
 'ods':('spreadsheet','<office:spreadsheet><table:table table:name="Test"><table:table-row><table:table-cell office:value-type="string"><text:p>Document</text:p></table:table-cell><table:table-cell office:value-type="float" office:value="42"><text:p>42</text:p></table:table-cell></table:table-row></table:table></office:spreadsheet>'),
 'odp':('presentation','<office:presentation><draw:page draw:name="Slide 1" draw:master-page-name="Default"><draw:frame svg:x="1cm" svg:y="1cm" svg:width="18cm" svg:height="3cm"><draw:text-box><text:p>PDF Pro smoke</text:p></draw:text-box></draw:frame></draw:page></office:presentation>')
}
for ext,(subtype,body) in odf_bodies.items():
    mime='application/vnd.oasis.opendocument.'+subtype
    manifest=f'<manifest:manifest xmlns:manifest="urn:oasis:names:tc:opendocument:xmlns:manifest:1.0" manifest:version="1.2"><manifest:file-entry manifest:full-path="/" manifest:media-type="{mime}"/><manifest:file-entry manifest:full-path="content.xml" manifest:media-type="text/xml"/><manifest:file-entry manifest:full-path="styles.xml" manifest:media-type="text/xml"/></manifest:manifest>'
    with zipfile.ZipFile(cwd/f'demo.{ext}','w') as z:
        z.writestr('mimetype',mime,compress_type=zipfile.ZIP_STORED)
        z.writestr('content.xml',f'<office:document-content {odf_ns} office:version="1.2"><office:automatic-styles/><office:body>{body}</office:body></office:document-content>')
        z.writestr('styles.xml',f'<office:document-styles {odf_ns} office:version="1.2"><office:styles/><office:automatic-styles><style:page-layout style:name="DefaultLayout"><style:page-layout-properties fo:page-width="28cm" fo:page-height="21cm" style:print-orientation="landscape"/></style:page-layout></office:automatic-styles><office:master-styles><style:master-page style:name="Default" style:page-layout-name="DefaultLayout"/></office:master-styles></office:document-styles>')
        z.writestr('META-INF/manifest.xml',manifest)
class Handler(SimpleHTTPRequestHandler):
    def __init__(self,*a,**kw): super().__init__(*a,directory=str(root),**kw)
    extensions_map={**SimpleHTTPRequestHandler.extensions_map,'.mjs':'text/javascript','.wasm':'application/wasm'}
    def log_message(self,*a): pass
    def end_headers(self):
        self.send_header("X-Content-Type-Options","nosniff")
        self.send_header("Content-Security-Policy","default-src 'none'; script-src 'self' 'wasm-unsafe-eval'; worker-src 'self' blob:; connect-src 'self'; img-src 'self' blob: data:; font-src 'self' blob: data:; style-src 'self' 'unsafe-inline'; media-src 'none'; object-src 'none'; base-uri 'none'; form-action 'none'; frame-src 'none'")
        super().end_headers()
server=ThreadingHTTPServer(('127.0.0.1',0),Handler)
Thread(target=server.serve_forever,daemon=True).start()
origin=f'http://127.0.0.1:{server.server_port}'
with sync_playwright() as p:
 browser=p.chromium.launch(executable_path=os.environ.get('CHROMIUM_PATH'),args=['--no-sandbox'])
 failed=False
 formats=['docx','xlsx','pptx','odt','ods','odp']
 legacy_directory=os.environ.get('LEGACY_OFFICE_FIXTURES')
 if legacy_directory:
  for ext,name in [('doc','SampleDoc.doc'),('xls','Simple.xls'),('ppt','pictures.ppt')]:
   shutil.copyfile(Path(legacy_directory)/name,cwd/f'demo.{ext}')
   formats.append(ext)
 for ext in formats:
  shutil.copyfile(cwd/f'demo.{ext}',root/'office/document.bin')
  ctx=browser.new_context(viewport={'width':412,'height':800})
  page=ctx.new_page(); errors=[]; requests=[]
  page.on('pageerror',lambda exc: errors.append(str(exc)))
  ctx.on('request',lambda req: requests.append(req.url))
  ctx.route('**/*',lambda route: route.continue_() if route.request.url.startswith(origin+'/') else route.abort())
  page.goto(origin+'/office/index.html?format='+ext)
  try:
   page.locator('#controls').wait_for(state='visible',timeout=30000)
   page.locator('canvas').first.wait_for(state='visible',timeout=10000)
   canvases=page.locator('canvas').count()
   assert canvases>0
   # The active renderer should produce ink rather than only a blank canvas.
   page.wait_for_function("Array.from(document.querySelectorAll('canvas')).some(c => { try { if(c.width<8||c.height<8)return false; const i=c.getContext('2d').getImageData(0,0,c.width,c.height).data; let dark=0; for(let p=0;p<i.length;p+=4){if(i[p+3] > 0 && i[p]<190 && i[p+1]<190 && i[p+2]<190 && ++dark>20) return true;} } catch (_) {} return false;})",timeout=10000)
   assert not errors
   assert not [x for x in requests if not x.startswith(origin+'/')]
   print('PASS',ext,'canvases',canvases,'external requests',0,'errors',0)
  except Exception as exc:
   failed=True
   print('FAIL',ext,'status',page.locator('#status').inner_text(),'errors',errors, 'requests',requests[-8:])
  ctx.close()
 browser.close()
server.shutdown()

if failed: raise SystemExit(1)
