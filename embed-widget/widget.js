/*!
 * AI Knowledge Assistant — embeddable chat widget.
 *
 * Usage (copy the exact snippet from Dashboard → Assistant):
 *   <script src="https://YOUR-BACKEND/widget.js" data-assistant-token="ast_..." async></script>
 *
 * Optional attributes on the script tag:
 *   data-api-base   Backend URL, if different from where this script is served.
 *   data-title      Header title (default: "Ask <organization name>").
 *   data-color      Accent colour, any CSS colour (default: #2563eb).
 *   data-position   "right" (default) or "left".
 *
 * Self-contained: no dependencies, renders inside a Shadow DOM so the host page's CSS
 * can't affect it (and vice versa). Answers are inserted as text, never as HTML.
 */
(function () {
  'use strict';

  var script = document.currentScript || document.querySelector('script[data-assistant-token]');
  if (!script) return;

  var token = (script.getAttribute('data-assistant-token') || '').trim();
  if (!token) {
    console.error('[assistant-widget] The script tag needs a data-assistant-token attribute.');
    return;
  }

  // One widget per token, even if the snippet is pasted twice.
  var registry = (window.__aiKnowledgeAssistantWidgets = window.__aiKnowledgeAssistantWidgets || {});
  if (registry[token]) return;
  registry[token] = true;

  var apiBase = (script.getAttribute('data-api-base') || new URL(script.src, window.location.href).origin)
    .replace(/\/+$/, '');
  var accent = script.getAttribute('data-color') || '#2563eb';
  var position = script.getAttribute('data-position') === 'left' ? 'left' : 'right';
  var customTitle = script.getAttribute('data-title');
  var REQUEST_TIMEOUT_MS = 90000;

  // ------------------------------------------------------------------ styles

  var css = [
    ':host { all: initial; }',
    '*, *::before, *::after { box-sizing: border-box; }',
    '.root { --accent: ' + accent + '; position: fixed; bottom: 20px; ' + position + ': 20px; z-index: 2147483000;',
    '  font: 14px/1.45 system-ui, -apple-system, "Segoe UI", Roboto, Helvetica, Arial, sans-serif; color: #1f2937; }',
    '.launcher { width: 56px; height: 56px; border-radius: 50%; border: 0; cursor: pointer; background: var(--accent);',
    '  color: #fff; box-shadow: 0 6px 20px rgba(0,0,0,.22); display: grid; place-items: center; margin-left: auto; }',
    '.launcher:hover { filter: brightness(1.08); }',
    '.launcher:focus-visible, button:focus-visible, textarea:focus-visible { outline: 3px solid rgba(37,99,235,.45); outline-offset: 2px; }',
    '.launcher svg { width: 26px; height: 26px; }',
    '.panel { position: absolute; bottom: 70px; ' + position + ': 0; width: 370px; height: 560px; max-height: calc(100vh - 110px);',
    '  background: #fff; border-radius: 14px; box-shadow: 0 12px 40px rgba(0,0,0,.25); display: flex; flex-direction: column; overflow: hidden; }',
    '.panel[hidden] { display: none; }',
    'header { background: var(--accent); color: #fff; padding: 14px 16px; display: flex; align-items: flex-start; gap: 8px; }',
    'header .titles { flex: 1; min-width: 0; }',
    'header .title { font-weight: 600; font-size: 15px; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }',
    'header .subtitle { font-size: 12px; opacity: .85; }',
    '.close { background: transparent; border: 0; color: #fff; font-size: 22px; line-height: 1; cursor: pointer; padding: 0 4px; }',
    '.messages { flex: 1; overflow-y: auto; list-style: none; margin: 0; padding: 14px; background: #f8fafc; display: flex; flex-direction: column; gap: 10px; }',
    '.msg { max-width: 88%; padding: 9px 12px; border-radius: 12px; white-space: pre-wrap; word-wrap: break-word; }',
    '.msg.user { align-self: flex-end; background: var(--accent); color: #fff; border-bottom-right-radius: 4px; }',
    '.msg.bot { align-self: flex-start; background: #fff; border: 1px solid #e5e7eb; border-bottom-left-radius: 4px; }',
    '.msg.notfound { background: #f3f4f6; border-color: #e5e7eb; color: #4b5563; }',
    '.msg.error { background: #fef2f2; border-color: #fecaca; color: #991b1b; }',
    '.label { display: block; font-size: 11px; font-weight: 600; text-transform: uppercase; letter-spacing: .04em; color: #6b7280; margin-bottom: 3px; }',
    '.refs { list-style: none; margin: 8px 0 0; padding: 0; display: flex; flex-wrap: wrap; gap: 6px; white-space: normal; }',
    '.ref { font-size: 12px; background: #eef2ff; color: #3730a3; border: 1px solid #e0e7ff; border-radius: 999px; padding: 2px 9px; }',
    '.typing { display: inline-flex; gap: 4px; }',
    '.typing span { width: 6px; height: 6px; border-radius: 50%; background: #9ca3af; animation: blink 1.2s infinite both; }',
    '.typing span:nth-child(2) { animation-delay: .2s; } .typing span:nth-child(3) { animation-delay: .4s; }',
    '@keyframes blink { 0%, 80%, 100% { opacity: .25; } 40% { opacity: 1; } }',
    'form { display: flex; gap: 8px; padding: 10px; border-top: 1px solid #e5e7eb; background: #fff; }',
    'textarea { flex: 1; resize: none; border: 1px solid #d1d5db; border-radius: 10px; padding: 8px 10px; font: inherit;',
    '  max-height: 96px; min-height: 38px; }',
    'form button { border: 0; border-radius: 10px; background: var(--accent); color: #fff; font: inherit; font-weight: 600;',
    '  padding: 0 14px; cursor: pointer; }',
    'form button:disabled, textarea:disabled { opacity: .55; cursor: not-allowed; }',
    '.note { font-size: 11px; color: #9ca3af; text-align: center; padding: 0 10px 8px; background: #fff; }',
    '@media (max-width: 480px) { .panel { width: calc(100vw - 24px); height: calc(100vh - 110px); } .root { ' + position + ': 12px; bottom: 12px; } }'
  ].join('\n');

  var chatIcon =
    '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" ' +
    'stroke-linejoin="round" aria-hidden="true"><path d="M21 15a2 2 0 0 1-2 2H7l-4 4V5a2 2 0 0 1 2-2h14a2 2 0 0 1 2 2z"/></svg>';

  // ------------------------------------------------------------------ DOM

  var host = document.createElement('div');
  host.setAttribute('data-ai-knowledge-assistant', '');
  var shadow = host.attachShadow({ mode: 'open' });
  shadow.innerHTML =
    '<style>' + css + '</style>' +
    '<div class="root">' +
    '  <section class="panel" role="dialog" aria-modal="false" aria-labelledby="aka-title" hidden>' +
    '    <header>' +
    '      <div class="titles"><div class="title" id="aka-title">Ask a question</div>' +
    '        <div class="subtitle">Answers come from this organization\'s documents</div></div>' +
    '      <button class="close" type="button" aria-label="Close chat">&times;</button>' +
    '    </header>' +
    '    <ol class="messages" aria-live="polite"></ol>' +
    '    <form novalidate>' +
    '      <textarea rows="1" maxlength="1000" placeholder="Type your question…" aria-label="Your question"></textarea>' +
    '      <button type="submit">Send</button>' +
    '    </form>' +
    '    <div class="note">AI-generated from uploaded documents. Check important details.</div>' +
    '  </section>' +
    '  <button class="launcher" type="button" aria-label="Open chat assistant" aria-expanded="false">' + chatIcon + '</button>' +
    '</div>';

  var panel = shadow.querySelector('.panel');
  var launcher = shadow.querySelector('.launcher');
  var closeButton = shadow.querySelector('.close');
  var titleEl = shadow.querySelector('.title');
  var messages = shadow.querySelector('.messages');
  var form = shadow.querySelector('form');
  var input = shadow.querySelector('textarea');
  var sendButton = shadow.querySelector('form button');

  var opened = false;
  var busy = false;

  function mount() {
    document.body.appendChild(host);
  }
  if (document.body) mount();
  else document.addEventListener('DOMContentLoaded', mount);

  // ------------------------------------------------------------------ behaviour

  function setOpen(open) {
    panel.hidden = !open;
    launcher.setAttribute('aria-expanded', String(open));
    launcher.setAttribute('aria-label', open ? 'Close chat assistant' : 'Open chat assistant');
    if (open) {
      if (!opened) {
        opened = true;
        greet();
      }
      input.focus();
    }
  }

  launcher.addEventListener('click', function () { setOpen(panel.hidden); });
  closeButton.addEventListener('click', function () { setOpen(false); launcher.focus(); });
  shadow.addEventListener('keydown', function (e) {
    if (e.key === 'Escape' && !panel.hidden) { setOpen(false); launcher.focus(); }
  });

  input.addEventListener('keydown', function (e) {
    if (e.key === 'Enter' && !e.shiftKey) {
      e.preventDefault();
      form.requestSubmit ? form.requestSubmit() : form.dispatchEvent(new Event('submit', { cancelable: true }));
    }
  });
  input.addEventListener('input', function () {
    input.style.height = 'auto';
    input.style.height = Math.min(input.scrollHeight, 96) + 'px';
  });

  form.addEventListener('submit', function (e) {
    e.preventDefault();
    var question = input.value.trim();
    if (!question || busy) return;
    input.value = '';
    input.style.height = 'auto';
    ask(question);
  });

  function greet() {
    request('GET', '/api/public/assistants/' + encodeURIComponent(token))
      .then(function (info) {
        var name = info.organizationName || 'this organization';
        titleEl.textContent = customTitle || 'Ask ' + name;
        addBotMessage({ answer: 'Hi! Ask me anything covered by ' + name + "'s documents.", references: [] });
      })
      .catch(function (err) {
        addErrorMessage(err.message);
        setComposerEnabled(false); // unusable token: there is nothing to ask
      });
  }

  function ask(question) {
    addMessage('user', question);
    var typing = addTyping();
    busy = true;
    setComposerEnabled(false);
    request('POST', '/api/ask', { assistantToken: token, question: question })
      .then(function (res) { typing.remove(); addBotMessage(res); })
      .catch(function (err) { typing.remove(); addErrorMessage(err.message); })
      .then(function () { busy = false; setComposerEnabled(true); input.focus(); });
  }

  function setComposerEnabled(enabled) {
    input.disabled = !enabled;
    sendButton.disabled = !enabled;
  }

  // ------------------------------------------------------------------ rendering

  function addMessage(kind, text) {
    var li = document.createElement('li');
    li.className = 'msg ' + kind;
    li.textContent = text;
    messages.appendChild(li);
    scrollToEnd();
    return li;
  }

  function addBotMessage(res) {
    var notFound = res.outcome === 'NOT_IN_KNOWLEDGE_BASE';
    var li = document.createElement('li');
    li.className = 'msg bot' + (notFound ? ' notfound' : '');
    if (notFound) {
      var label = document.createElement('span');
      label.className = 'label';
      label.textContent = 'Not in the knowledge base';
      li.appendChild(label);
    }
    li.appendChild(document.createTextNode(res.answer || ''));
    var refs = res.references || [];
    if (refs.length) {
      var ul = document.createElement('ul');
      ul.className = 'refs';
      ul.setAttribute('aria-label', 'Sources');
      refs.forEach(function (ref) {
        var chip = document.createElement('li');
        chip.className = 'ref';
        chip.textContent = ref.document + ' — Page ' + ref.page;
        ul.appendChild(chip);
      });
      li.appendChild(ul);
    }
    messages.appendChild(li);
    scrollToEnd();
  }

  function addErrorMessage(text) {
    addMessage('bot error', text);
  }

  function addTyping() {
    var li = document.createElement('li');
    li.className = 'msg bot pending';
    li.setAttribute('aria-label', 'Assistant is typing');
    li.innerHTML = '<span class="typing"><span></span><span></span><span></span></span>';
    messages.appendChild(li);
    scrollToEnd();
    return li;
  }

  function scrollToEnd() {
    messages.scrollTop = messages.scrollHeight;
  }

  // ------------------------------------------------------------------ network

  function request(method, path, body) {
    var controller = typeof AbortController !== 'undefined' ? new AbortController() : null;
    var timer = controller && setTimeout(function () { controller.abort(); }, REQUEST_TIMEOUT_MS);
    return fetch(apiBase + path, {
      method: method,
      headers: body ? { 'Content-Type': 'application/json' } : undefined,
      body: body ? JSON.stringify(body) : undefined,
      signal: controller ? controller.signal : undefined
    })
      .then(function (response) {
        return response.json().catch(function () { return {}; }).then(function (data) {
          if (!response.ok) {
            throw new Error(data.message || 'The assistant could not answer right now. Please try again.');
          }
          return data;
        });
      }, function (err) {
        throw new Error(err && err.name === 'AbortError'
          ? 'The assistant took too long to respond. Please try again.'
          : "Can't reach the assistant right now. Please try again later.");
      })
      .finally(function () { if (timer) clearTimeout(timer); });
  }
})();
