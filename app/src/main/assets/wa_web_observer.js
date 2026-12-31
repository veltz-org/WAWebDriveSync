(function () {
  if (window.__waDriveWebInstalled) return;
  window.__waDriveWebInstalled = true;

  var sentFingerprints = new Map();
  var trackedNormalized = [];
  var lastChatsSig = '';
  var lastLoggedIn = null;
  var lastActiveChat = null;
  var lastUserInteractionMs = Date.now();
  var lastAutoVisitMs = 0;
  var autoVisitCursor = 0;
  var timer = null;
  var imageSentIds = new Set();
  var MAX_IMAGE_BYTES = 1200000;

  function normKey(s) {
    return String(s || '')
      .replace(/[\u200E\u200F\u202A-\u202E\u2066-\u2069]/g, '')
      .replace(/\s+/g, ' ')
      .trim()
      .toLowerCase();
  }

  function bridge(obj) {
    try {
      if (window.WaDriveBridge && typeof window.WaDriveBridge.onPayload === 'function') {
        window.WaDriveBridge.onPayload(JSON.stringify(obj));
      }
    } catch (e) {}
  }

  function noteInteraction() {
    lastUserInteractionMs = Date.now();
  }
  ['pointerdown', 'keydown', 'touchstart', 'wheel'].forEach(function (evName) {
    document.addEventListener(evName, noteInteraction, { passive: true, capture: true });
  });

  function isLoggedIn() {
    return Boolean(document.querySelector('#pane-side'));
  }

  function getActiveChatName() {
    var header = document.querySelector('#main header');
    if (!header) return '';
    var titleEl = header.querySelector('span[title][dir="auto"], span[dir="auto"], h2');
    return titleEl ? String(titleEl.getAttribute('title') || titleEl.textContent || '').trim() : '';
  }

  function parseUnreadCount(row) {
    var badge = row.querySelector('[aria-label*="unread" i], span[data-testid="icon-unread-count"]');
    if (!badge) return 0;
    var raw = String(badge.getAttribute('aria-label') || badge.textContent || '');
    var m = raw.match(/(\d+)/);
    return m ? parseInt(m[1], 10) : 1;
  }

  function scanChats() {
    var side = document.querySelector('#pane-side');
    if (!side) return [];
    var seen = new Set();
    var out = [];
    var rows = side.querySelectorAll('[role="listitem"], [role="row"]');
    for (var i = 0; i < rows.length; i++) {
      var row = rows[i];
      var titleEl = row.querySelector('span[title][dir="auto"], span[title]');
      if (!titleEl) continue;
      var name = String(titleEl.getAttribute('title') || titleEl.textContent || '').trim();
      if (!name) continue;
      var key = normKey(name);
      if (!key || seen.has(key)) continue;
      seen.add(key);
      var isGroup = Boolean(row.querySelector('[data-icon="default-group"], [data-icon="group"], [data-icon="community"]'));
      var unreadCount = parseUnreadCount(row);
      out.push({ name: name, isGroup: isGroup, unreadCount: unreadCount });
    }
    return out;
  }

  function isTrackedName(name) {
    if (!trackedNormalized.length) return false;
    var key = normKey(name);
    if (!key) return false;
    for (var i = 0; i < trackedNormalized.length; i++) {
      if (trackedNormalized[i] === key) return true;
    }
    return false;
  }

  function clickChatRow(row) {
    try {
      var target = row.querySelector('[role="gridcell"], [tabindex], span[title]') || row;
      target.dispatchEvent(new MouseEvent('mousedown', { bubbles: true, cancelable: true, view: window }));
      target.dispatchEvent(new MouseEvent('mouseup', { bubbles: true, cancelable: true, view: window }));
      target.click();
      return true;
    } catch (e) {
      return false;
    }
  }

  function maybeAutoVisitTracked(forceScan) {
    var side = document.querySelector('#pane-side');
    if (!side || !trackedNormalized.length) return;
    var now = Date.now();
    if (!forceScan && now - lastUserInteractionMs < 10000) return;
    if (now - lastAutoVisitMs < 2000) return;

    var rows = side.querySelectorAll('[role="listitem"], [role="row"]');
    var candidates = [];
    for (var i = 0; i < rows.length; i++) {
      var row = rows[i];
      var titleEl = row.querySelector('span[title][dir="auto"], span[title]');
      if (!titleEl) continue;
      var name = String(titleEl.getAttribute('title') || titleEl.textContent || '').trim();
      if (!isTrackedName(name)) continue;
      var unread = parseUnreadCount(row);
      if (unread > 0 || forceScan) {
        candidates.push({ row: row, name: name, unread: unread });
      }
    }
    if (!candidates.length) return;

    var picked = null;
    if (forceScan) {
      picked = candidates[autoVisitCursor % candidates.length];
      autoVisitCursor++;
    } else {
      picked = candidates.find(function (c) { return c.unread > 0; }) || null;
    }
    if (picked) {
      lastAutoVisitMs = now;
      clickChatRow(picked.row);
    }
  }

  function parsePrePlainTextMs(raw) {
    if (!raw) return 0;
    var m = raw.match(/^\[(\d{1,2}):(\d{2})(?:\s*(AM|PM))?,\s*(\d{1,4})[\/.\-](\d{1,2})[\/.\-](\d{2,4})\]/i);
    if (!m) return 0;
    var hour = parseInt(m[1], 10);
    var min = parseInt(m[2], 10);
    var ampm = m[3] ? m[3].toUpperCase() : '';
    if (ampm === 'PM' && hour < 12) hour += 12;
    if (ampm === 'AM' && hour === 12) hour = 0;
    var a = parseInt(m[4], 10);
    var b = parseInt(m[5], 10);
    var c = parseInt(m[6], 10);
    var year, month, day;
    if (a > 31) {
      year = a; month = b; day = c;
    } else {
      year = c < 100 ? 2000 + c : c;
      if (ampm) {
        month = a; day = b;
      } else if (a > 12) {
        day = a; month = b;
      } else if (b > 12) {
        month = a; day = b;
      } else {
        day = a; month = b;
      }
    }
    var dt = new Date(year, Math.max(0, month - 1), day, hour, min, 0, 0);
    return isNaN(dt.getTime()) ? 0 : dt.getTime();
  }

  function extractQuoted(el) {
    var quoteBtn = el.querySelector('[aria-label*="Quoted message" i], .quoted-mention, [data-testid="quoted-message"]');
    if (!quoteBtn) return { sender: '', text: '' };
    var root = quoteBtn.closest('[role="button"]') || quoteBtn;
    var spans = root.querySelectorAll('span[dir="auto"], span[dir="ltr"], span[dir="rtl"]');
    var parts = [];
    for (var i = 0; i < spans.length; i++) {
      var t = String(spans[i].textContent || '').trim();
      if (t && parts.indexOf(t) === -1) parts.push(t);
    }
    if (parts.length >= 2) return { sender: parts[0], text: parts.slice(1).join(' ').slice(0, 240) };
    if (parts.length === 1) return { sender: '', text: parts[0].slice(0, 240) };
    return { sender: '', text: '' };
  }

  function extractReactions(el) {
    var reactBtns = el.querySelectorAll('button[aria-label*="reaction" i], [data-testid="reactions-bubble"] span');
    var seen = new Set();
    var out = [];
    for (var i = 0; i < reactBtns.length; i++) {
      var raw = String(reactBtns[i].getAttribute('aria-label') || reactBtns[i].textContent || '').trim();
      if (!raw) continue;
      var cleaned = raw.replace(/^reactions?\s*/i, '').replace(/view reactions?/i, '').trim();
      if (cleaned && cleaned.length <= 24 && !seen.has(cleaned)) {
        seen.add(cleaned);
        out.push(cleaned);
      }
    }
    return out.join(' ');
  }

  function extractPollLines(el) {
    var poll = el.querySelector('[data-testid="poll-bubble"], [aria-label*="poll" i]');
    if (!poll) return [];
    var items = poll.querySelectorAll('span[dir="auto"], [role="progressbar"]');
    var lines = [];
    for (var i = 0; i < items.length; i++) {
      var t = String(items[i].textContent || items[i].getAttribute('aria-label') || '').trim();
      if (t && lines.indexOf(t) === -1 && lines.length < 16) {
        lines.push(t);
      }
    }
    return lines;
  }

  function extractDocName(el) {
    var doc = el.querySelector('[data-testid="document-thumb"], [data-icon="document-PDF"], [data-icon="document-generic"]');
    if (!doc) return '';
    var container = doc.closest('[role="button"], .copyable-text') || el;
    var nameEl = container.querySelector('span[title], span[dir="auto"]');
    return nameEl ? String(nameEl.getAttribute('title') || nameEl.textContent || '').trim() : '';
  }

  function tryFetchBlobImage(el, msgId, chatName, baseMsg) {
    if (imageSentIds.has(msgId)) return;
    var img = el.querySelector('img[src^="blob:"]');
    if (!img || !img.src) return;
    imageSentIds.add(msgId);
    fetch(img.src)
      .then(function (r) { return r.blob(); })
      .then(function (blob) {
        if (!blob || blob.size === 0 || blob.size > MAX_IMAGE_BYTES) return;
        var reader = new FileReader();
        reader.onloadend = function () {
          var dataUrl = String(reader.result || '');
          if (!dataUrl || dataUrl.indexOf('data:image/') !== 0) return;
          var copy = Object.assign({}, baseMsg, { imageDataUrl: dataUrl });
          bridge({ type: 'messages', chatName: chatName, messages: [copy] });
        };
        reader.readAsDataURL(blob);
      })
      .catch(function () {});
  }

  function scanActiveMessages(chatName) {
    if (!chatName || !isTrackedName(chatName)) return [];
    var main = document.querySelector('#main');
    if (!main) return [];
    var nodes = main.querySelectorAll('[data-id]');
    var batch = [];
    for (var i = 0; i < nodes.length; i++) {
      var el = nodes[i];
      var dataId = String(el.getAttribute('data-id') || '').trim();
      if (!dataId) continue;

      var copyable = el.querySelector('.copyable-text[data-pre-plain-text]');
      var prePlainText = copyable ? String(copyable.getAttribute('data-pre-plain-text') || '').trim() : '';
      var textEl = el.querySelector('.selectable-text span, span.selectable-text');
      var text = textEl ? String(textEl.textContent || '').trim() : '';
      var rawContent = String(el.textContent || '');
      var isDeleted = /this message was deleted|you deleted this message/i.test(rawContent);
      var isEdited = /\bedited\b/i.test(String((el.querySelector('[data-testid="msg-meta"]') || el).textContent || '').slice(-40));
      var quoted = extractQuoted(el);
      var reactions = extractReactions(el);
      var pollLines = extractPollLines(el);
      var docName = extractDocName(el);
      var hasImg = Boolean(el.querySelector('img[src^="blob:"]'));

      if (!text && !isDeleted && !pollLines.length && !docName && !hasImg) continue;

      var fromMe = dataId.indexOf('true_') === 0 || Boolean(el.closest('.message-out'));
      var fp = [text, isDeleted ? '1' : '0', isEdited ? '1' : '0', reactions, pollLines.join('|'), docName].join('~');
      var prevFp = sentFingerprints.get(dataId);
      var msgObj = {
        id: dataId,
        chatName: chatName,
        prePlainText: prePlainText,
        timestampMs: parsePrePlainTextMs(prePlainText) || Date.now(),
        fromMe: fromMe,
        text: isDeleted ? '' : text,
        isDeleted: isDeleted,
        isEdited: isEdited,
        replyToSender: quoted.sender,
        replyToText: quoted.text,
        reactions: reactions,
        pollLines: pollLines,
        docName: docName
      };

      if (prevFp !== fp) {
        sentFingerprints.set(dataId, fp);
        batch.push(msgObj);
      }
      if (hasImg && !isDeleted) {
        tryFetchBlobImage(el, dataId, chatName, msgObj);
      }
    }
    return batch;
  }

  function tick() {
    var logged = isLoggedIn();
    var active = logged ? getActiveChatName() : '';
    if (logged !== lastLoggedIn || active !== lastActiveChat) {
      lastLoggedIn = logged;
      lastActiveChat = active;
      bridge({ type: 'status', loggedIn: logged, activeChat: active, url: location.href });
    }
    if (!logged) return;

    var chats = scanChats();
    var sig = JSON.stringify(chats.map(function (c) { return [c.name, c.isGroup ? 1 : 0, c.unreadCount]; }));
    if (chats.length && sig !== lastChatsSig) {
      lastChatsSig = sig;
      bridge({ type: 'chats', chats: chats });
    }

    if (active) {
      var msgs = scanActiveMessages(active);
      if (msgs.length) {
        bridge({ type: 'messages', chatName: active, messages: msgs });
      }
    }

    maybeAutoVisitTracked(false);
  }

  function schedule() {
    if (timer) clearTimeout(timer);
    timer = setTimeout(tick, 450);
  }

  window.__waDriveSetTracked = function (titlesJson) {
    try {
      var arr = typeof titlesJson === 'string' ? JSON.parse(titlesJson) : titlesJson;
      if (Array.isArray(arr)) {
        trackedNormalized = arr.map(normKey).filter(Boolean);
        sentFingerprints.clear();
        tick();
      }
    } catch (e) {}
  };

  window.__waDriveScanTrackedNow = function () {
    maybeAutoVisitTracked(true);
    setTimeout(tick, 900);
  };

  var observer = new MutationObserver(schedule);
  observer.observe(document.documentElement || document.body, {
    childList: true,
    subtree: true
  });
  setInterval(tick, 2500);
  tick();
})();
