/* Old WebViews may not support the module syntax or WASM. Do not leave the reader spinning. */
window.setTimeout(function () {
  var status = document.getElementById('status');
  if (!status.hidden && status.textContent === 'Открываем документ…') {
    status.textContent = 'Не удалось загрузить просмотр. Проверьте файл и версию Android System WebView.';
  }
}, 45000);
