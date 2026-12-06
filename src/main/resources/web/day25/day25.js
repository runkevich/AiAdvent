const day25 = (id) => document.getElementById(`day25-${id}`);
let day25ConversationId = localStorage.getItem('ai-advent-day25-conversation');

async function day25Request(url, options = {}) {
  const response = await fetch(url, options);
  const data = await response.json();
  if (!response.ok) throw new Error(data.error || `HTTP ${response.status}`);
  return data;
}

function day25RenderMemory(memory = {}) {
  day25('goal').textContent = memory.goal || 'Появится из первого сообщения';
  day25('constraints').textContent = (memory.constraints || []).join(' · ') || '—';
  day25('clarified').textContent = (memory.clarified || []).join(' · ') || '—';
  day25('status').textContent = day25ConversationId ? 'Диалог сохранён' : 'Новый диалог';
}

function day25RenderHistory(messages = []) {
  const history = day25('history'); history.replaceChildren();
  messages.forEach((message) => {
    const item = document.createElement('article'); item.className = `day25-message day25-${message.role}`;
    const label = document.createElement('strong'); label.textContent = message.role === 'user' ? 'Вы' : 'Ассистент';
    const text = document.createElement('p'); text.textContent = message.text;
    item.append(label, text); history.append(item);
  });
  history.scrollTop = history.scrollHeight;
}

function day25RenderMatches(target, matches = []) {
  target.replaceChildren();
  if (!matches.length) { target.textContent = 'Подходящие чанки не найдены.'; return; }
  matches.forEach((match) => {
    const card = document.createElement('article'); card.className = 'day25-chunk';
    const title = document.createElement('strong'); title.textContent = `${match.source} · ${match.section} · ${Number(match.score).toFixed(3)}`;
    const text = document.createElement('p'); text.textContent = match.text;
    card.append(title, text); target.append(card);
  });
}

function day25RenderTurn(data) {
  day25('original-query').textContent = data.originalQuery;
  day25('restored-query').textContent = data.restoredQuery;
  day25RenderMatches(day25('raw-matches'), data.rawSearch?.matches);
  day25RenderMatches(day25('restored-matches'), data.restoredSearch?.matches);
  const citations = day25('citations'); citations.replaceChildren();
  if (!(data.citations || []).length) citations.textContent = 'Проверенных цитат нет. Ответ содержит отказ и перечень доступных источников.';
  (data.citations || []).forEach((citation) => {
    const item = document.createElement('article'); item.className = citation.verified ? 'day25-verified' : 'day25-invalid';
    const label = document.createElement('strong'); label.textContent = `${citation.chunkId} · ${citation.verified ? 'цитата подтверждена' : 'цитата не найдена в чанке'}`;
    const quote = document.createElement('blockquote'); quote.textContent = citation.quote;
    item.append(label, quote); citations.append(item);
  });
  day25('turn').hidden = false;
}

async function day25Send() {
  const message = day25('message').value.trim(); if (!message) return;
  day25('send').disabled = true; day25('notice').textContent = 'Сохраняю ход, восстанавливаю вопрос и ищу по индексу…';
  try {
    const data = await day25Request('/api/day25/chat', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ conversationId: day25ConversationId, message, strategy: day25('strategy').value, mode: day25('mode').value, threshold: Number(day25('threshold').value), candidateK: 8, resultK: 4 }) });
    day25ConversationId = data.conversationId; localStorage.setItem('ai-advent-day25-conversation', day25ConversationId);
    day25RenderMemory(data.memory); day25RenderHistory(data.messages); day25RenderTurn(data); day25('message').value = '';
    day25('notice').textContent = data.abstained ? 'Ответ отклонён: доказательств недостаточно. Доступные источники показаны ниже.' : 'Ответ сохранён с источниками; цитаты проверены на точное совпадение.';
  } catch (error) { day25('notice').textContent = `Не удалось отправить сообщение: ${error.message}`; }
  finally { day25('send').disabled = false; }
}

function day25RenderEvaluation(data) {
  day25('eval-results').hidden = false;
  day25('raw-score').textContent = `${data.rawHits}/${data.questionCount}`;
  day25('restored-score').textContent = `${data.restoredHits}/${data.questionCount}`;
  day25('source-score').textContent = `${data.sourceCoverage}/${data.questionCount}`;
  day25('goal-score').textContent = `${data.scenarios.filter((scenario) => scenario.goalPreservedThroughFinalQuestion).length}/${data.scenarios.length}`;
  const root = day25('scenarios'); root.replaceChildren();
  data.scenarios.forEach((scenario) => {
    const details = document.createElement('details'); details.className = 'day25-scenario';
    const summary = document.createElement('summary'); summary.textContent = `${scenario.title}: исходный поиск ${scenario.rawHits}/5, восстановленный ${scenario.restoredHits}/5, источники ${scenario.sourceCoverage}/5, цель к сообщению ${scenario.conversationMessages}: ${scenario.goalPreservedThroughFinalQuestion ? 'сохранена' : 'потеряна'}, источники в финале: ${scenario.closingSourcesPresent ? 'есть' : 'нет'}`;
    const table = document.createElement('div'); table.className = 'day25-eval-rows';
    scenario.rows.forEach((row) => {
      const card = document.createElement('article');
      const question = document.createElement('strong'); question.textContent = `Вопрос: ${row.message}`;
      const restored = document.createElement('p'); restored.textContent = `Восстановлено: ${row.restoredQuery}`;
      const score = document.createElement('p'); score.textContent = `Нужный чанк (${row.expectedSource}): исходный ${row.rawHit ? 'найден' : 'не найден'} · восстановленный ${row.restoredHit ? 'найден' : 'не найден'} · источники ответа ${row.sourcesPresent ? 'есть' : 'нет'}`;
      card.append(question, restored, score); table.append(card);
    });
    details.append(summary, table); root.append(details);
  });
}

day25('send').addEventListener('click', day25Send);
day25('message').addEventListener('keydown', (event) => { if (event.key === 'Enter' && !event.shiftKey) { event.preventDefault(); day25Send(); } });
day25('new').addEventListener('click', () => { day25ConversationId = null; localStorage.removeItem('ai-advent-day25-conversation'); day25RenderMemory(); day25RenderHistory(); day25('turn').hidden = true; day25('notice').textContent = 'Создан новый локальный диалог.'; });
day25('evaluate').addEventListener('click', async () => {
  day25('evaluate').disabled = true; day25('eval-notice').textContent = 'Выполняются 10 сравнений поиска, две итоговые проверки памяти и до 12 ответов. Это обратится к API эмбеддингов и модели.';
  try { const data = await day25Request('/api/day25/evaluation', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ strategy: day25('strategy').value, mode: day25('mode').value, threshold: Number(day25('threshold').value), candidateK: 8, resultK: 4 }) }); day25RenderEvaluation(data); day25('eval-notice').textContent = `Прогон завершён: ${data.questionCount} неполных вопросов в двух сценариях.`; }
  catch (error) { day25('eval-notice').textContent = `Проверка не выполнена: ${error.message}`; }
  finally { day25('evaluate').disabled = false; }
});

if (day25ConversationId) {
  day25Request(`/api/day25/chat/${encodeURIComponent(day25ConversationId)}`).then((conversation) => { day25RenderMemory(conversation.memory); day25RenderHistory(conversation.messages); }).catch(() => { localStorage.removeItem('ai-advent-day25-conversation'); day25ConversationId = null; day25RenderMemory(); });
}
