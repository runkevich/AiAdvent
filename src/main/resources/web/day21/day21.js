const day21 = (id) => document.getElementById(`day21-${id}`);

async function day21Request(url, options) {
  const response = await fetch(url, options);
  const data = await response.json();
  if (!response.ok) throw new Error(data.error || `HTTP ${response.status}`);
  return data;
}

function day21Metric(value) { return new Intl.NumberFormat('ru-RU').format(value ?? 0); }

function renderDay21(report) {
  day21('corpus').textContent = `${day21Metric(report.corpusDocuments)} документов · ${day21Metric(report.corpusCharacters)} символов`;
  day21('built-at').textContent = report.builtAt ? `Построено: ${new Date(report.builtAt).toLocaleString('ru-RU')}` : '';
  const body = day21('comparison-body');
  body.replaceChildren();
  (report.indexes || []).forEach((index) => {
    const metrics = index.metrics || {};
    const row = document.createElement('tr');
    [
      index.label,
      day21Metric(index.chunkCount),
      `${day21Metric(metrics.averageChars)} (${day21Metric(metrics.minChars)}–${day21Metric(metrics.maxChars)})`,
      day21Metric(metrics.sentenceBreaks),
      day21Metric(metrics.functionBreaks),
      day21Metric(metrics.listOrTableBreaks),
      day21Metric(metrics.contextlessChunks),
    ].forEach((value) => { const cell = document.createElement('td'); cell.textContent = value; row.append(cell); });
    body.append(row);
  });
  day21('results').hidden = false;
}

async function loadDay21Status() {
  try {
    const data = await day21Request('/api/day21/status');
    if (data.built && data.report) {
      renderDay21(data.report);
      day21('status').textContent = 'Индексы готовы';
      day21('notice').textContent = 'Сохранены обе версии SQLite-индекса и отчёт сравнения.';
    }
  } catch (_) {
    // The build screen stays usable when the server is only partially started.
  }
}

day21('build').addEventListener('click', async () => {
  day21('build').disabled = true;
  day21('status').textContent = 'Индексирование…';
  day21('notice').textContent = 'Собираю учебный корпус, нарезаю его двумя способами и запрашиваю эмбеддинги…';
  try {
    const data = await day21Request('/api/day21/build', { method: 'POST' });
    renderDay21(data.report);
    day21('status').textContent = 'Индексы готовы';
    day21('notice').textContent = 'Обе версии сохранены локально. Они станут общей базой для Дней 22–25.';
  } catch (error) {
    day21('status').textContent = 'Ошибка';
    day21('notice').textContent = `Индексы не построены: ${error.message}`;
  } finally {
    day21('build').disabled = false;
  }
});

loadDay21Status();
