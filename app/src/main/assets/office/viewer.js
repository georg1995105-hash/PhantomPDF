const status = document.getElementById('status');
const warning = document.getElementById('warning');
const controls = document.getElementById('controls');
const host = document.getElementById('viewer');
let viewer;
const format = new URLSearchParams(location.search).get('format');
const error = () => {
  status.hidden = false;
  status.textContent = 'Не удалось открыть документ. Возможно, файл повреждён, защищён паролем или содержит неподдерживаемые элементы.';
  controls.hidden = true;
};
try {
  const options = {
    fonts: [],
    enableHyperlinks: false,
    resourceLimits: {
      maxArchiveEntryBytes: 32 * 1024 * 1024,
      maxTotalInflatedBytes: 96 * 1024 * 1024,
      maxArchiveEntries: 4096
    },
    workerTimeoutMs: 30000,
    onError: error,
    onPartFailure: () => { warning.hidden = false; },
  };
  switch (format) {
    case 'doc':
    case 'odt':
    case 'docx': {
      const {DocxScrollViewer} = await import('./vendor/docx.mjs');
      if (format === 'odt') {
        const {odt} = await import('./vendor/odf/odt.mjs');
        options.odt=odt;
      }
      if (format === 'doc') {
        const {createLegacyDoc} = await import('./vendor/legacy/doc.mjs');
        options.legacyDoc=createLegacyDoc({maxInputBytes:16*1024*1024});
      }
      viewer = new DocxScrollViewer(host, options);
      break;
    }
    case 'xls':
    case 'ods':
    case 'xlsx': {
      const {XlsxViewer} = await import('./vendor/xlsx.mjs');
      if (format === 'ods') {
        const {ods} = await import('./vendor/odf/ods.mjs');
        options.ods=ods;
      }
      if (format === 'xls') {
        const {createLegacyXls} = await import('./vendor/legacy/xls.mjs');
        options.legacyXls=createLegacyXls({maxInputBytes:16*1024*1024});
      }
      viewer = new XlsxViewer(host, {...options, showZoomSlider: true,
        xlsxWorksheetLimits: {maxRows:100000,maxCells:500000,maxOwnedUtf8Bytes:64*1024*1024,maxJsonBytes:64*1024*1024}});
      break;
    }
    case 'ppt':
    case 'odp':
    case 'pptx': {
      const {PptxScrollViewer} = await import('./vendor/pptx.mjs');
      if (format === 'odp') {
        const {odp} = await import('./vendor/odf/odp.mjs');
        options.odp=odp;
      }
      if (format === 'ppt') {
        const {createLegacyPpt} = await import('./vendor/legacy/ppt.mjs');
        options.legacyPpt=createLegacyPpt({maxInputBytes:16*1024*1024});
      }
      viewer = new PptxScrollViewer(host, options);
      break;
    }
    default: throw new Error('Unsupported format');
  }
  const response = await fetch('./document.bin', {cache:'no-store',credentials:'omit',redirect:'error'});
  const size=Number(response.headers.get('Content-Length'));
  if(!response.ok || size > 32*1024*1024) throw new Error('Document unavailable');
  const data = await response.arrayBuffer();
  if (!data.byteLength || data.byteLength > 32 * 1024 * 1024) throw new Error('Document size');
  await viewer.load(data);
  status.hidden = true;
  controls.hidden = false;
  if (['doc','xls','ppt'].includes(format)) {
    warning.hidden = false;
    warning.textContent = 'Предварительный просмотр Office 97–2003: поддерживаются не все элементы оформления.';
  } else if (['odt','ods','odp'].includes(format)) {
    warning.hidden = false;
    warning.textContent = 'Предварительный просмотр OpenDocument: сложное оформление может отличаться.';
  }
  document.getElementById('minus').onclick = () => viewer.zoomOut();
  document.getElementById('plus').onclick = () => viewer.zoomIn();
  document.getElementById('fit').onclick = () => viewer.fitWidth();
  window.addEventListener('pagehide', () => viewer.destroy(), {once:true});
} catch (_) {
  error();
}
