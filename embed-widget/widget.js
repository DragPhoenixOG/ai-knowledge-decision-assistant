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
 * can't affect it (and vice versa). Answers are inserted as text, never as HTML: their light
 * formatting (paragraphs, "- " lists, **bold**, [1] source markers) is built as DOM nodes.
 *
 * Remembers the conversation while the page is open: the last few questions and answers are
 * sent with each question, so a follow-up such as "what do they do?" is understood.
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
  var MAX_HISTORY_TURNS = 3;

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
    '.restart { background: rgba(255,255,255,.18); border: 0; color: #fff; font: inherit; font-size: 12px; border-radius: 6px;',
    '  padding: 3px 8px; cursor: pointer; margin-top: 1px; }',
    '.restart:hover { background: rgba(255,255,255,.3); } .restart[hidden] { display: none; }',
    '.messages { flex: 1; overflow-y: auto; list-style: none; margin: 0; padding: 14px; background: #f8fafc; display: flex; flex-direction: column; gap: 10px; }',
    '.msg { max-width: 88%; padding: 9px 12px; border-radius: 12px; white-space: pre-wrap; word-wrap: break-word; }',
    '.msg.user { align-self: flex-end; background: var(--accent); color: #fff; border-bottom-right-radius: 4px; }',
    '.msg.bot { align-self: flex-start; background: #fff; border: 1px solid #e5e7eb; border-bottom-left-radius: 4px; }',
    '.msg.notfound { background: #f3f4f6; border-color: #e5e7eb; color: #4b5563; }',
    '.msg.error { background: #fef2f2; border-color: #fecaca; color: #991b1b; }',
    '.label { display: block; font-size: 11px; font-weight: 600; text-transform: uppercase; letter-spacing: .04em; color: #6b7280; margin-bottom: 3px; }',
    '.msg.bot.formatted { white-space: normal; }',
    '.answer p { margin: 0 0 6px; } .answer p:last-child { margin-bottom: 0; }',
    '.answer ul, .answer ol { margin: 0 0 6px; padding-left: 18px; } .answer li { margin: 2px 0; }',
    '.answer ul { list-style: disc; } .answer ol { list-style: decimal; }',
    '.answer strong { font-weight: 600; color: #111827; }',
    '.cite { display: inline-block; min-width: 16px; height: 16px; line-height: 16px; padding: 0 4px; margin: 0 1px;',
    '  border-radius: 4px; background: #eef2ff; color: #3730a3; font-size: 10px; font-weight: 600; text-align: center;',
    '  text-decoration: none; vertical-align: super; }',
    '.cite:hover { background: var(--accent); color: #fff; }',
    '.sources { margin-top: 8px; padding-top: 6px; border-top: 1px solid #e5e7eb; }',
    '.refs { list-style: none; margin: 4px 0 0; padding: 0; display: flex; flex-direction: column; gap: 2px; }',
    '.ref { display: flex; align-items: center; gap: 6px; font-size: 12px; color: #374151; text-decoration: none;',
    '  border-radius: 6px; padding: 2px 4px; }',
    'a.ref:hover { background: #f3f4f6; color: #1f2937; }',
    '.ref .num { flex: none; width: 18px; height: 18px; border-radius: 4px; background: #eef2ff; color: #3730a3;',
    '  font-size: 11px; font-weight: 600; display: grid; place-items: center; }',
    '.ref .name { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; } .ref .pg { flex: none; color: #9ca3af; }',
    '.typing { display: inline-flex; gap: 4px; }',
    '.typing span { width: 6px; height: 6px; border-radius: 50%; background: #9ca3af; animation: blink 1.2s infinite both; }',
    '.typing span:nth-child(2) { animation-delay: .2s; } .typing span:nth-child(3) { animation-delay: .4s; }',
    '@keyframes blink { 0%, 80%, 100% { opacity: .25; } 40% { opacity: 1; } }',
    '.msg.preparing { width: 75%; color: #6b7280; }',
    '.preparing .status { display: flex; align-items: center; gap: 8px; }',
    '.skeleton { display: flex; flex-direction: column; gap: 7px; margin-top: 10px; }',
    '.skeleton span { display: block; height: 9px; border-radius: 9px; background-size: 200% 100%;',
    '  background-image: linear-gradient(90deg, #e5e7eb 25%, #f3f4f6 50%, #e5e7eb 75%); animation: shimmer 1.6s ease-in-out infinite; }',
    '.skeleton span:nth-child(2) { width: 90%; } .skeleton span:nth-child(3) { width: 60%; }',
    '@keyframes shimmer { from { background-position: 100% 0; } to { background-position: 0 0; } }',
    '@media (prefers-reduced-motion: reduce) { .typing span, .skeleton span, .caret { animation: none; } }',
    '.caret { display: inline-block; width: 6px; height: 13px; margin-left: 2px; vertical-align: -2px;',
    '  border-radius: 2px; background: var(--accent); animation: blink 1s infinite; }',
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
    '      <button class="restart" type="button" title="Start a new conversation" hidden>New chat</button>' +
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
  var restartButton = shadow.querySelector('.restart');
  var titleEl = shadow.querySelector('.title');
  var messages = shadow.querySelector('.messages');
  var form = shadow.querySelector('form');
  var input = shadow.querySelector('textarea');
  var sendButton = shadow.querySelector('form button');

  var opened = false;
  var busy = false;
  var history = []; // { question, answer } for each answered question, oldest first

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
  restartButton.addEventListener('click', function () {
    if (busy) return;
    history = [];
    while (messages.firstChild) messages.removeChild(messages.firstChild);
    restartButton.hidden = true;
    greet();
    input.focus();
  });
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
    var pending = addPreparing(); // until the first words arrive, then the answer as it is being written
    busy = true;
    setComposerEnabled(false);
    askStream({ assistantToken: token, question: question, history: history.slice(-MAX_HISTORY_TURNS) },
      function (soFar) {
        var refs = soFar.references || [];
        var li = document.createElement('li');
        li.className = 'msg bot formatted';
        li.appendChild(renderAnswer(soFar.text || '', refs, true));
        if (refs.length) li.appendChild(renderSources(refs));
        messages.replaceChild(li, pending);
        pending = li;
        scrollToEnd();
      })
      .then(function (res) {
        pending.remove();
        addBotMessage(res);
        history.push({ question: question, answer: res.answer || '' });
        restartButton.hidden = false;
      })
      .catch(function (err) { pending.remove(); addErrorMessage(err.message); })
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
    li.className = 'msg bot' + (notFound ? ' notfound' : ' formatted');
    if (notFound) {
      var label = document.createElement('span');
      label.className = 'label';
      label.textContent = 'Not in the knowledge base';
      li.appendChild(label);
      li.appendChild(document.createTextNode(res.answer || ''));
    } else {
      var refs = res.references || [];
      li.appendChild(renderAnswer(res.answer || '', refs));
      if (refs.length) li.appendChild(renderSources(refs));
    }
    messages.appendChild(li);
    scrollToEnd();
  }

  // Paragraphs, "- " and "1. " lists, **bold** and [n] source markers, built as DOM nodes.
  // While streaming, a caret marks the end and an unclosed ** already shows as bold.
  function renderAnswer(text, refs, streaming) {
    var byNumber = {};
    refs.forEach(function (ref) { if (ref.number) byNumber[ref.number] = ref; });
    var root = document.createElement('div');
    root.className = 'answer';
    var block = null;
    var blockKind = null;
    text.split(/\r?\n/).forEach(function (raw) {
      var line = raw.trim();
      if (!line) { block = null; blockKind = null; return; }
      var item = /^(?:[-*•]|(\d+)[.)])\s+(.*)$/.exec(line);
      if (item) {
        var kind = item[1] ? 'ol' : 'ul';
        if (blockKind !== kind) { block = document.createElement(kind); blockKind = kind; root.appendChild(block); }
        var li = document.createElement('li');
        appendInline(li, item[2], byNumber, streaming);
        block.appendChild(li);
      } else {
        if (blockKind !== 'p') { block = document.createElement('p'); blockKind = 'p'; root.appendChild(block); }
        else block.appendChild(document.createElement('br'));
        appendInline(block, line, byNumber, streaming);
      }
    });
    if (streaming) {
      var last = root.lastElementChild;
      var end = last ? (last.tagName === 'P' ? last : last.lastElementChild || last) : root;
      var caret = document.createElement('span');
      caret.className = 'caret';
      caret.setAttribute('aria-hidden', 'true');
      end.appendChild(caret);
    }
    return root;
  }

  function appendInline(parent, text, byNumber, streaming) {
    var token = /\*\*(.+?)\*\*|\[(\d+)\]/g;
    var last = 0;
    var match;
    while ((match = token.exec(text))) {
      if (match.index > last) parent.appendChild(document.createTextNode(text.slice(last, match.index)));
      if (match[1] !== undefined) {
        var strong = document.createElement('strong');
        strong.textContent = match[1];
        parent.appendChild(strong);
      } else {
        var ref = byNumber[match[2]];
        var url = ref && safeUrl(ref.url);
        if (url) {
          var a = document.createElement('a');
          a.className = 'cite';
          a.href = url;
          a.target = '_blank';
          a.rel = 'noopener noreferrer';
          a.title = (ref.title || ref.document) + ', page ' + ref.page;
          a.textContent = String(ref.number);
          parent.appendChild(a);
        } else {
          parent.appendChild(document.createTextNode(match[0]));
        }
      }
      last = token.lastIndex;
    }
    var rest = text.slice(last);
    var openBold = streaming ? rest.indexOf('**') : -1;
    if (openBold >= 0) {
      if (openBold > 0) parent.appendChild(document.createTextNode(rest.slice(0, openBold)));
      var bold = document.createElement('strong');
      bold.textContent = rest.slice(openBold + 2);
      parent.appendChild(bold);
    } else if (rest) {
      parent.appendChild(document.createTextNode(rest));
    }
  }

  function renderSources(refs) {
    var box = document.createElement('div');
    box.className = 'sources';
    var label = document.createElement('span');
    label.className = 'label';
    label.textContent = 'Sources';
    box.appendChild(label);
    var ol = document.createElement('ol');
    ol.className = 'refs';
    refs.forEach(function (ref, i) {
      var li = document.createElement('li');
      var url = safeUrl(ref.url);
      var link = document.createElement(url ? 'a' : 'span');
      link.className = 'ref';
      if (url) {
        link.href = url;
        link.target = '_blank';
        link.rel = 'noopener noreferrer';
        link.title = 'Open ' + ref.document + ' at page ' + ref.page;
      }
      var num = document.createElement('span');
      num.className = 'num';
      num.textContent = String(ref.number || i + 1);
      var name = document.createElement('span');
      name.className = 'name';
      name.textContent = ref.title || ref.document;
      var page = document.createElement('span');
      page.className = 'pg';
      page.textContent = '· p. ' + ref.page;
      link.appendChild(num);
      link.appendChild(name);
      link.appendChild(page);
      li.appendChild(link);
      ol.appendChild(li);
    });
    box.appendChild(ol);
    return box;
  }

  // Only web links are followed; anything else (javascript:, data:) is ignored.
  function safeUrl(url) {
    return typeof url === 'string' && /^https?:\/\//i.test(url) ? url : null;
  }

  function addErrorMessage(text) {
    addMessage('bot error', text);
  }

  // Shown until the answer's first words arrive. The steps advance on a timer: they tell the
  // visitor what kind of wait this is, they don't report the pipeline's real progress.
  var PREPARING_STEPS = [[0, 'Reading the documents…'], [1200, 'Checking the details…'], [2600, 'Writing the answer…']];

  function addPreparing() {
    var li = document.createElement('li');
    li.className = 'msg bot pending preparing';
    li.innerHTML = '<div class="status"><span class="typing" aria-hidden="true"><span></span><span></span><span></span></span>' +
      '<span class="step"></span></div><div class="skeleton" aria-hidden="true"><span></span><span></span><span></span></div>';
    var step = li.querySelector('.step');
    PREPARING_STEPS.forEach(function (s) {
      setTimeout(function () { if (li.isConnected) step.textContent = s[1]; }, s[0]);
    });
    step.textContent = PREPARING_STEPS[0][1];
    messages.appendChild(li);
    scrollToEnd();
    return li;
  }

  function scrollToEnd() {
    messages.scrollTop = messages.scrollHeight;
  }

  // ------------------------------------------------------------------ network

  // POST /api/ask/stream: the answer arrives as server-sent events while it is being written.
  // "answer" events carry the whole answer so far (passed to onAnswer); "done" carries the same
  // response as /api/ask; "error" the same error body. Problems found before the answer starts
  // are ordinary JSON errors. Falls back to /api/ask on a server without the stream endpoint.
  function askStream(body, onAnswer) {
    var controller = typeof AbortController !== 'undefined' ? new AbortController() : null;
    var timer = null;
    function stillWaiting() { // no data for this long means the connection is stuck
      if (timer) clearTimeout(timer);
      if (controller) timer = setTimeout(function () { controller.abort(); }, REQUEST_TIMEOUT_MS);
    }
    stillWaiting();
    var TOO_SLOW = 'The assistant took too long to respond. Please try again.';
    var LOST = 'The connection was lost before the answer was finished. Please try again.';
    var result = null;
    var failure = null;
    var buffer = '';
    function take(text) {
      buffer = (buffer + text).replace(/\r\n/g, '\n');
      var end;
      while ((end = buffer.indexOf('\n\n')) >= 0) {
        var block = buffer.slice(0, end);
        buffer = buffer.slice(end + 2);
        var name = 'message';
        var data = [];
        block.split('\n').forEach(function (line) {
          if (line.indexOf('event:') === 0) name = line.slice(6).trim();
          else if (line.indexOf('data:') === 0) data.push(line.slice(line.indexOf('data: ') === 0 ? 6 : 5));
        });
        if (!data.length) continue;
        var payload;
        try { payload = JSON.parse(data.join('\n')); } catch (e) { continue; }
        if (name === 'answer' && !result && !failure) onAnswer(payload);
        else if (name === 'done') result = payload;
        else if (name === 'error') failure = new Error(payload.message || 'The assistant could not answer right now. Please try again.');
      }
    }
    return fetch(apiBase + '/api/ask/stream', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Accept: 'text/event-stream, application/json' },
      body: JSON.stringify(body),
      signal: controller ? controller.signal : undefined
    })
      .then(function (response) {
        if (!response.ok) {
          return response.json().catch(function () { return {}; }).then(function (data) {
            if (response.status === 404 && data.error === 'NOT_FOUND') return request('POST', '/api/ask', body);
            throw new Error(data.message || 'The assistant could not answer right now. Please try again.');
          });
        }
        if (!response.body || !response.body.getReader) {
          return response.text().then(function (text) { take(text + '\n\n'); return finish(); });
        }
        var reader = response.body.getReader();
        var decoder = new TextDecoder();
        function next() {
          return reader.read().then(function (chunk) {
            if (chunk.done) { take('\n\n'); return finish(); }
            stillWaiting();
            take(decoder.decode(chunk.value, { stream: true }));
            if (failure || result) { reader.cancel().catch(function () {}); return finish(); }
            return next();
          }, function (err) {
            throw new Error(err && err.name === 'AbortError' ? TOO_SLOW : LOST);
          });
        }
        return next();
      }, function (err) {
        throw new Error(err && err.name === 'AbortError' ? TOO_SLOW : "Can't reach the assistant right now. Please try again later.");
      })
      .finally(function () { if (timer) clearTimeout(timer); });

    function finish() {
      if (failure) throw failure;
      if (!result) throw new Error(LOST);
      return result;
    }
  }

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
