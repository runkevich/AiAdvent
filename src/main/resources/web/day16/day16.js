const day16 = (id) => document.getElementById(`day16-${id}`);

day16('connect').addEventListener('click', loadDay16Tools);
day16('send').addEventListener('click', sendDay16);
day16('message').addEventListener('keydown', (event) => {
  if ((event.ctrlKey || event.metaKey) && event.key === 'Enter') sendDay16();
});
document.querySelectorAll('.day16-example').forEach((button) => button.addEventListener('click', () => {
  day16('message').value = button.dataset.prompt || '';
  day16('message').focus();
}));

async function day16Request(url, options) {
  const response = await fetch(url, options);
  const payload = await response.json();
  if (!response.ok) throw new Error(payload.error || `HTTP ${response.status}`);
  return payload;
}

function renderDay16Tools(tools) {
  const list = day16('tools');
  list.replaceChildren();
  for (const tool of tools) {
    const card = document.createElement('article');
    card.className = 'day16-tool';
    const top = document.createElement('div');
    const title = document.createElement('strong'); title.textContent = tool.name;
    const source = document.createElement('span'); source.textContent = tool.source;
    top.append(title, source);
    const description = document.createElement('p'); description.textContent = tool.description;
    const parameters = document.createElement('code'); parameters.textContent = JSON.stringify(tool.parameters);
    card.append(top, description, parameters); list.append(card);
  }
  day16('tools-panel').hidden = false;
}

async function loadDay16Tools() {
  day16('connect').disabled = true;
  day16('status').textContent = 'Подключение…';
  day16('notice').textContent = 'Запускаю memory-сервер и запрашиваю tools/list…';
  try {
    const tools = await day16Request('/api/day16/tools');
    renderDay16Tools(tools);
    const mcpCount = tools.filter((tool) => tool.source.includes('MCP')).length;
    day16('status').textContent = `Подключено · MCP: ${mcpCount}`;
    day16('notice').textContent = `Получено ${tools.length} схем. Host объединил локальные и MCP-инструменты в один каталог.`;
  } catch (error) {
    day16('status').textContent = 'Недоступно';
    day16('notice').textContent = `Подключение не установлено: ${error.message}`;
  } finally { day16('connect').disabled = false; }
}

async function sendDay16() {
  const message = day16('message').value.trim();
  if (!message) return;
  day16('send').disabled = true;
  day16('notice').textContent = 'Модель выбирает инструменты; host ждёт подтверждённые результаты…';
  day16('result').hidden = true;
  try {
    const payload = await day16Request('/api/day16/chat', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ message }) });
    renderDay16Tools(payload.tools || []);
    day16('answer').textContent = payload.answer;
    const calls = day16('calls'); calls.replaceChildren();
    for (const call of payload.toolCalls || []) {
      const item = document.createElement('article'); item.className = `day16-call ${call.succeeded ? 'day16-success' : 'day16-failed'}`;
      const heading = document.createElement('strong'); heading.textContent = `${call.succeeded ? 'Подтверждено' : 'Не подтверждено'} · ${call.name}`;
      const source = document.createElement('span'); source.textContent = call.source;
      const data = document.createElement('pre'); data.textContent = `Аргументы: ${call.arguments}\nРезультат: ${call.result}`;
      item.append(heading, source, data); calls.append(item);
    }
    day16('request').textContent = JSON.stringify(payload.modelRequest, null, 2);
    day16('result').hidden = false;
    day16('status').textContent = 'Выполнено';
    day16('notice').textContent = `Готово. Host обработал ${payload.toolCalls?.length || 0} вызов(а/ов) и вернул модели только их результаты.`;
  } catch (error) {
    day16('notice').textContent = `Запрос не выполнен: ${error.message}`;
  } finally { day16('send').disabled = false; }
}
