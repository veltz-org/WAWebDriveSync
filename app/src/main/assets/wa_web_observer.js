(function () {
  if (window.__waDriveWebInstalled) {
    if (typeof window.__waDriveTick === 'function') {
      try { window.__waDriveTick(); } catch (e) {}
    }
    return;
  }
  window.__waDriveWebInstalled = true;

  var sentFingerprints = new Map();
  var trackedNormalized = [];
  var lastChatsSig = '';
  var knownChatsMap = new Map();
  var lastLoggedIn = null;
  var lastActiveChat = null;
  var lastUserInteractionMs = Date.now();
  var lastAutoVisitMs = 0;
  var autoVisitCursor = 0;
  var timer = null;
  var scrollTimer = null;
  var paneScrollBound = null;
  var imageSentIds = new Set();
  var isOffscreen = false;
  var MAX_IMAGE_BYTES = 1500000;
  var MAX_CACHE_ENTRIES = 1500;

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

  function parseDataId(dataId) {
    // Format: "false_120363012345678901@g.us_3EB0ABCD1234" or "true_972501234567@c.us_3EB0..."
    var m = String(dataId || '').match(/^(true|false)_([^_]+@(?:g\.us|c\.us|lid|broadcast))_(.+)$/i);
    if (!m) return { fromMe: String(dataId || '').indexOf('true_') === 0, chatJid: '', waMessageId: String(dataId || '') };
    return {
      fromMe: m[1].toLowerCase() === 'true',
      chatJid: m[2],
      waMessageId: m[3]
    };
  }

  function isLoggedIn() {
    return Boolean(document.querySelector('#pane-side'));
  }

  function isSubtitleNoise(text) {
    var t = normKey(text);
    if (!t) return true;
    return (
      t === 'online' ||
      t === 'typing...' ||
      t === 'recording audio...' ||
      t.indexOf('last seen') === 0 ||
      t.indexOf('click here for') === 0 ||
      t.indexOf('tap here for') === 0 ||
      t.indexOf('נראה לאחרונה') === 0 ||
      t.indexOf('מחובר') === 0 ||
      t.indexOf('מקליד') === 0 ||
      t.indexOf('לחץ כאן') === 0 ||
      t.indexOf('פרטי הקבוצה') !== -1
    );
  }

  function getActiveChatName() {
    var header = document.querySelector('#main header');
    if (!header) return '';
    var explicit = header.querySelector('[data-testid="conversation-info-header-chat-title"]');
    if (explicit) {
      var ev = String(explicit.getAttribute('title') || explicit.textContent || '').trim();
      if (ev && !isSubtitleNoise(ev)) return ev;
    }
    var spans = header.querySelectorAll('span[dir="auto"][title], span[title], span[dir="auto"], h2');
    for (var i = 0; i < spans.length; i++) {
      var txt = String(spans[i].getAttribute('title') || spans[i].textContent || '').trim();
      if (!txt || isSubtitleNoise(txt)) continue;
      return txt;
    }
    return '';
  }

  function parseUnreadCount(row) {
    var badge = row.querySelector('[aria-label*="unread" i], [aria-label*="שלא נקראו" i], span[data-testid="icon-unread-count"]');
    if (!badge) return 0;
    var raw = String(badge.getAttribute('aria-label') || badge.textContent || '');
    var m = raw.match(/(\d+)/);
    return m ? parseInt(m[1], 10) : 1;
  }

  function bindPaneScrollListener() {
    var side = document.querySelector('#pane-side');
    if (!side || paneScrollBound === side) return;
    paneScrollBound = side;
    side.addEventListener('scroll', function () {
      if (scrollTimer) clearTimeout(scrollTimer);
      scrollTimer = setTimeout(tick, 450);
    }, { passive: true });
  }

  function scanChats() {
    var side = document.querySelector('#pane-side');
    if (!side) return [];
    bindPaneScrollListener();
    var rows = side.querySelectorAll('[data-testid="cell-frame-container"], [role="listitem"], [role="row"]');
    for (var i = 0; i < rows.length; i++) {
      var row = rows[i];
      var titleEl = row.querySelector('[data-testid="cell-frame-title"] span[title], [data-testid="cell-frame-title"] span, span[title][dir="auto"], span[title]');
      if (!titleEl) continue;
      var name = String(titleEl.getAttribute('title') || titleEl.textContent || '').trim();
      if (!name || isSubtitleNoise(name)) continue;
      var key = normKey(name);
      if (!key) continue;
      var isGroup = Boolean(row.querySelector('[data-icon="default-group"], [data-icon="group"], [data-icon="community"], [data-icon="default-community-refreshed-32"]'));
      var unreadCount = parseUnreadCount(row);
      knownChatsMap.set(key, { name: name, isGroup: isGroup, unreadCount: unreadCount });
    }
    var out = [];
    knownChatsMap.forEach(function (val) { out.push(val); });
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

  function maybeAutoVisitTracked(forceCycle) {
    var side = document.querySelector('#pane-side');
    if (!side || !trackedNormalized.length) return false;
    var now = Date.now();
    // Never interrupt active user taps when visible on screen
    if (!isOffscreen && !forceCycle && now - lastUserInteractionMs < 12000) return false;
    if (now - lastAutoVisitMs < 2500) return false;

    var rows = side.querySelectorAll('[data-testid="cell-frame-container"], [role="listitem"], [role="row"]');
    var candidates = [];
    var seen = new Set();
    for (var i = 0; i < rows.length; i++) {
      var row = rows[i];
      var titleEl = row.querySelector('[data-testid="cell-frame-title"] span[title], span[title][dir="auto"], span[title]');
      if (!titleEl) continue;
      var name = String(titleEl.getAttribute('title') || titleEl.textContent || '').trim();
      var key = normKey(name);
      if (!key || seen.has(key) || !isTrackedName(name)) continue;
      seen.add(key);
      var unread = parseUnreadCount(row);
      candidates.push({ row: row, name: name, unread: unread });
    }
    if (!candidates.length) return false;

    // Prioritize unread tracked chats; when off-screen or force-cycling, round-robin ALL tracked chats to catch self-sent & backfill messages
    var picked = candidates.find(function (c) { return c.unread > 0; }) || null;
    if (!picked && (isOffscreen || forceCycle)) {
      picked = candidates[autoVisitCursor % candidates.length];
      autoVisitCursor++;
    }
    if (picked) {
      lastAutoVisitMs = now;
      bridge({ type: 'sync_state', syncing: true, currentGroup: picked.name, lastSyncMs: now });
      clickChatRow(picked.row);
      setTimeout(function () {
        var active = getActiveChatName();
        if (active) {
          var msgs = scanActiveMessages(active);
          if (msgs.length) {
            bridge({ type: 'messages', chatName: active, chatJid: msgs[0].chatJid || '', messages: msgs });
          }
        }
        bridge({ type: 'sync_state', syncing: false, currentGroup: picked.name, lastSyncMs: Date.now() });
      }, 1100);
      return true;
    }
    return false;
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
        if (a > 12) { day = a; month = b; } else { month = a; day = b; }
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

  function extractFallbackSender(el) {
    var senderEl = el.querySelector('[data-testid="author"], [aria-label*="Maybe"], span[dir="auto"][style*="color"]');
    if (!senderEl) return '';
    var txt = String(senderEl.textContent || '').trim();
    if (!txt || txt.length > 64) return '';
    return txt;
  }

  function extractQuoted(el) {
    var quoteBtn = el.querySelector('[aria-label*="Quoted message" i], [aria-label*="הודעה מצוטטת" i], .quoted-mention, [data-testid="quoted-message"]');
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
    var reactBtns = el.querySelectorAll('button[aria-label*="reaction" i], button[aria-label*="תגוב" i], [data-testid="reactions-bubble"] span');
    var seen = new Set();
    var out = [];
    for (var i = 0; i < reactBtns.length; i++) {
      var raw = String(reactBtns[i].getAttribute('aria-label') || reactBtns[i].textContent || '').trim();
      if (!raw) continue;
      var cleaned = raw
        .replace(/^reactions?\s*/i, '')
        .replace(/view reactions?/i, '')
        .replace(/הצגת\s+תגובות/i, '')
        .trim();
      if (cleaned && cleaned.length <= 24 && !seen.has(cleaned)) {
        seen.add(cleaned);
        out.push(cleaned);
      }
    }
    return out.join(' ');
  }

  function extractPollLines(el) {
    var poll = el.querySelector('[data-testid="poll-bubble"], [aria-label*="poll" i], [aria-label*="סקר" i]');
    if (!poll) return [];
    var items = poll.querySelectorAll('span[dir="auto"], [role="progressbar"]');
    var lines = [];
    for (var i = 0; i < items.length; i++) {
      var t = String(items[i].textContent || items[i].getAttribute('aria-label') || '').trim();
      if (t && lines.indexOf(t) === -1 && lines.length < 18) {
        lines.push(t);
      }
    }
    return lines;
  }

  function extractDocName(el) {
    var doc = el.querySelector('[data-testid="document-thumb"], [data-icon="document-PDF"], [data-icon="document-generic"], [data-icon="media-doc"]');
    if (!doc) return '';
    var container = doc.closest('[role="button"], .copyable-text') || el;
    var nameEl = container.querySelector('span[title], span[dir="auto"]');
    return nameEl ? String(nameEl.getAttribute('title') || nameEl.textContent || '').trim() : '';
  }

  function extractLocation(el) {
    var mapLink = el.querySelector('a[href*="maps.google"], a[href*="google.com/maps"], a[href*="maps.app.goo.gl"]');
    var locCard = el.querySelector('[data-testid="location-card"], [data-icon="location"], [aria-label*="location" i], [aria-label*="מיקום" i]');
    if (!mapLink && !locCard) return '';
    var url = mapLink ? String(mapLink.getAttribute('href') || '').trim() : '';
    var labelEl = (locCard || mapLink).closest('[role="button"], a') || el;
    var txt = String((labelEl.querySelector('span[dir="auto"]') || {}).textContent || '').trim();
    if (txt && url) return txt + ' (' + url + ')';
    if (txt) return txt;
    return url || 'Location';
  }

  function extractContact(el) {
    var vcard = el.querySelector('[data-testid="vcard"], [data-icon="default-user"], [aria-label*="view contact" i], [aria-label*="הצגת איש קשר" i]');
    if (!vcard) return '';
    var card = vcard.closest('[data-testid="msg-container"], [role="button"]') || el;
    var nameEl = card.querySelector('span[title], span[dir="auto"]');
    var name = nameEl ? String(nameEl.getAttribute('title') || nameEl.textContent || '').trim() : '';
    return name || 'Contact card';
  }

  function extractAudioLabel(el) {
    var audio = el.querySelector('[data-testid="audio-play"], [data-icon="ptt-status"], [data-icon="audio-play"], [aria-label*="voice message" i], [aria-label*="הודעה קולית" i]');
    if (!audio) return '';
    var durEl = el.querySelector('[data-testid="audio-duration"], span[aria-label*=":"]');
    var dur = durEl ? String(durEl.textContent || durEl.getAttribute('aria-label') || '').trim() : '';
    return dur ? ('Voice message (' + dur + ')') : 'Voice message';
  }

  function extractLinks(el) {
    var anchors = el.querySelectorAll('a[href^="http"]');
    var out = [];
    for (var i = 0; i < anchors.length; i++) {
      var href = String(anchors[i].getAttribute('href') || '').trim();
      if (href && out.indexOf(href) === -1 && href.indexOf('maps.google') === -1 && out.length < 5) {
        out.push(href);
      }
    }
    return out;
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
          bridge({ type: 'messages', chatName: chatName, chatJid: baseMsg.chatJid || '', messages: [copy] });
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

      var parsedId = parseDataId(dataId);
      var copyable = el.querySelector('.copyable-text[data-pre-plain-text]');
      var prePlainText = copyable ? String(copyable.getAttribute('data-pre-plain-text') || '').trim() : '';
      var textEl = el.querySelector('.selectable-text span, span.selectable-text');
      var text = textEl ? String(textEl.textContent || '').trim() : '';
      var rawContent = String(el.textContent || '');
      var isDeleted = /this message was deleted|you deleted this message|הודעה זו נמחקה|מחקת הודעה זו/i.test(rawContent);
      var metaText = String((el.querySelector('[data-testid="msg-meta"]') || el).textContent || '').slice(-48);
      var isEdited = /\bedited\b|נערכה/i.test(metaText);
      var isForwarded = Boolean(el.querySelector('[data-icon="forwarded"]')) || /forwarded|הועברה/i.test(rawContent.slice(0, 48));
      var quoted = extractQuoted(el);
      var reactions = extractReactions(el);
      var pollLines = extractPollLines(el);
      var docName = extractDocName(el);
      var locationText = extractLocation(el);
      var contactText = extractContact(el);
      var audioLabel = extractAudioLabel(el);
      var hasVideo = Boolean(el.querySelector('video, [data-testid="media-play"], [data-icon="media-play"]'));
      var hasSticker = Boolean(el.querySelector('[data-testid="sticker"], img[alt*="sticker" i]'));
      var hasGif = Boolean(el.querySelector('[data-icon="gif"], [aria-label*="GIF" i]'));
      var hasImg = Boolean(el.querySelector('img[src^="blob:"]'));
      var links = extractLinks(el);
      var mediaKind = hasVideo ? 'video' : (audioLabel ? 'audio' : (hasSticker ? 'sticker' : (hasGif ? 'gif' : (locationText ? 'location' : (contactText ? 'contact' : (docName ? 'document' : (pollLines.length ? 'poll' : (hasImg ? 'image' : ''))))))));

      if (!text && !isDeleted && !pollLines.length && !docName && !locationText && !contactText && !audioLabel && !hasVideo && !hasSticker && !hasGif && !hasImg) {
        continue;
      }

      if (text && links.length) {
        for (var l = 0; l < links.length; l++) {
          if (text.indexOf(links[l]) === -1) {
            text = text + '\n' + links[l];
          }
        }
      }

      var fromMe = parsedId.fromMe || Boolean(el.closest('.message-out'));
      var fallbackSender = (!fromMe && !prePlainText) ? extractFallbackSender(el) : '';
      var fp = [text, isDeleted ? '1' : '0', isEdited ? '1' : '0', reactions, pollLines.join('|'), docName, locationText, contactText, audioLabel, mediaKind].join('~');
      var prevFp = sentFingerprints.get(dataId);
      var msgObj = {
        id: dataId,
        waMessageId: parsedId.waMessageId || dataId,
        chatJid: parsedId.chatJid || '',
        chatName: chatName,
        prePlainText: prePlainText,
        senderName: fallbackSender,
        timestampMs: parsePrePlainTextMs(prePlainText) || (Date.now() + i),
        fromMe: fromMe,
        text: isDeleted ? '' : text,
        isDeleted: isDeleted,
        isEdited: isEdited,
        isForwarded: isForwarded,
        mediaKind: mediaKind,
        replyToSender: quoted.sender,
        replyToText: quoted.text,
        reactions: reactions,
        pollLines: pollLines,
        docName: docName,
        locationText: locationText,
        contactText: contactText,
        audioLabel: audioLabel
      };

      if (prevFp !== fp) {
        sentFingerprints.set(dataId, fp);
        batch.push(msgObj);
      }
      if (hasImg && !hasSticker && !isDeleted) {
        tryFetchBlobImage(el, dataId, chatName, msgObj);
      }
    }
    // Preserve exact chronological order
    batch.sort(function (a, b) { return (a.timestampMs || 0) - (b.timestampMs || 0); });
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
        bridge({ type: 'messages', chatName: active, chatJid: msgs[0].chatJid || '', messages: msgs });
        bridge({ type: 'sync_state', syncing: false, currentGroup: active, lastSyncMs: Date.now() });
      }
    }

    maybeAutoVisitTracked(false);
  }

  function schedule() {
    if (timer) clearTimeout(timer);
    timer = setTimeout(tick, isOffscreen ? 1200 : 700);
  }

  window.__waDriveTick = tick;

  window.__waDriveBackgroundTick = function (offscreen) {
    isOffscreen = Boolean(offscreen);
    if (document.documentElement) {
      document.documentElement.classList.toggle('__wa_offscreen', isOffscreen);
    }
    tick();
  };

  window.__waDriveSetOffscreen = function (offscreen) {
    isOffscreen = Boolean(offscreen);
    if (document.documentElement) {
      document.documentElement.classList.toggle('__wa_offscreen', isOffscreen);
    }
  };

  window.__waDrivePruneMemory = function () {
    if (sentFingerprints.size > MAX_CACHE_ENTRIES) {
      var keys = Array.from(sentFingerprints.keys());
      for (var i = 0; i < keys.length - 800; i++) {
        sentFingerprints.delete(keys[i]);
      }
    }
    if (imageSentIds.size > MAX_CACHE_ENTRIES) {
      imageSentIds.clear();
    }
  };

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
    lastChatsSig = '';
    maybeAutoVisitTracked(true);
    setTimeout(tick, 900);
  };

  var observer = new MutationObserver(schedule);
  observer.observe(document.documentElement || document.body, {
    childList: true,
    subtree: true
  });
  tick();
})();
