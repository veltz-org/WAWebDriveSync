/**
 * WADriveSync Google Apps Script Linker & Fast Web App Viewer
 *
 * What this script does:
 * 1. Auto-Linker (`syncDriveLinks` / 1-minute trigger):
 *    Scans your synced Google Drive root folder and rewrites `data-drive-path` placeholders
 *    in `index.html` and every `<Group>/messages.html` into real Google Drive URLs.
 * 2. Fast Safari / iPhone Web App Viewer (`doGet(e)` + `google.script.run` SPA + `PropertiesService` + `CacheService`):
 *    - Caches Drive folder & file IDs persistently in `PropertiesService.getScriptProperties()` and hot L1
 *      `CacheService.getScriptCache()` so `doGet(e)` and view swaps skip walking `DriveApp` folders.
 *    - Caches rendered HTML views in `CacheService` (chunked when > 85 KB) keyed by `fileId + lastUpdatedMs`
 *      so unchanged files load in ~100ms while Android updates bust cache immediately.
 *    - Uses in-page `google.script.run` swapping for chat cards and `All Groups` back links instead of
 *      `target="_top"` reloads, eliminating 3-5s cold Apps Script reloads between views.
 *
 * Setup (one time for your own copy):
 * 1. Open https://script.google.com/home/start and create a New project
 *    (name it "WADriveSync Linker" or any name you prefer).
 * 2. Paste this entire script into Code.gs and Save.
 * 3. Optional (recommended for large archives): in the left sidebar click Services (+) -> Drive API (v3) -> Add
 *    for fast batch scans (falls back automatically to DriveApp if Drive API is not enabled).
 * 4. Optional: set `ROOT_WA_FOLDER_ID` in Project Settings -> Script Properties (or below) to your
 *    Google Drive archive folder ID, or leave blank to auto-detect the folder containing index.html.
 * 5. Select `syncDriveLinks` in the toolbar and click Run once to grant Drive permissions.
 * 6. Select `installWADriveSyncTrigger` and click Run once to update Drive links automatically.
 * 7. Click Deploy -> New deployment -> Web app (Execute as: Me, Who has access: Anyone),
 *    paste the `/exec` URL into WADriveSync, and tap Verify Connection.
 */
var SCRIPT_VERSION = '1.0.169';
var SCRIPT_PROTOCOL_VERSION = 2;
var MIN_COMPAT_APP_VERSION = '1.0.100';
var ROOT_WA_FOLDER_ID = '';
var ROOT_FOLDER_ID_PROP_KEY = 'wa_root_folder_id';
var ROOT_META_CACHE_PREFIX = 'wa_root_meta_v1:';
var GROUP_MAP_CACHE_TTL_SEC = 21600;
var HTML_PAGE_CACHE_TTL_SEC = 3600;
var VIEW_HOT_CACHE_TTL_SEC = 180;
var UNLINKED_HTML_CACHE_TTL_SEC = 15;
var MAX_CACHE_CHUNK_BYTES = 85000;
var MAX_CACHE_CHUNKS = 10;
var GROUP_MAP_CACHE_PREFIX = 'wa_group_map_v5:';
var GROUP_MAP_PROPS_PREFIX = 'wa_group_map_props_v5:';
var LINK_STATE_PROPS_PREFIX = 'wa_link_state_v1:';
var LINK_CURSOR_PROPS_PREFIX = 'wa_link_cursor_v1:';
var VIEW_CACHE_PREFIX = 'wa_view_v17:';
var VIEW_HOT_PREFIX = 'wa_view_hot_v18:';
var LINKS_CACHE_PREFIX = 'wa_links_v5:';
var LINKS_CACHE_TTL_SEC = 120;
var DRIVE_API_PARENT_BATCH_SIZE = 20;
var DRIVE_API_MAX_RETRIES = 4;
var MAX_SYNC_RUNTIME_MS = 240000;

function isIgnoredArchiveFolderName_(name) {
  if (!name) return true;
  var lower = String(name).trim().toLowerCase();
  return !lower || lower === 'deleted groups' || lower === 'group icons';
}

function isIgnoredArchiveFileName_(name) {
  if (!name) return true;
  var lower = String(name).trim().toLowerCase();
  if (!lower) return true;
  if (/\.gs(?:\.txt)?$/i.test(lower)) return true;
  if (/^\.wadrivesync_.*\.tmp$/i.test(lower)) return true;
  return lower === 'tracked_groups.json' || lower === 'pending_events.jsonl' || lower === '_wa_gas_runtime.json';
}

function getConfiguredRootFolderId_() {
  var inlineId = typeof ROOT_WA_FOLDER_ID === 'string' ? ROOT_WA_FOLDER_ID.trim() : '';
  if (inlineId) return inlineId;
  try {
    var props = PropertiesService.getScriptProperties();
    var propId = props ? String(props.getProperty('ROOT_WA_FOLDER_ID') || '').trim() : '';
    if (propId) return propId;
  } catch (e) {}
  return '';
}

function hasDriveAdvancedService_() {
  try {
    return typeof Drive !== 'undefined' && Drive.Files && typeof Drive.Files.list === 'function';
  } catch (e) {
    return false;
  }
}

function toEpochMsString_(rawVal) {
  if (rawVal === null || rawVal === undefined || rawVal === '') return '';
  if (typeof rawVal === 'number') {
    return isFinite(rawVal) && rawVal > 0 ? String(Math.round(rawVal)) : '';
  }
  var s = String(rawVal).trim();
  if (!s) return '';
  if (/^\d{10,}$/.test(s)) return s;
  var parsed = Date.parse(s);
  return isFinite(parsed) && parsed > 0 ? String(parsed) : s;
}

function getFileMetaFast_(fileId) {
  if (!fileId || !hasDriveAdvancedService_() || !Drive.Files || typeof Drive.Files.get !== 'function') {
    return null;
  }
  try {
    var meta = null;
    try {
      meta = executeDriveApiWithBackoff_(function () {
        return Drive.Files.get(fileId, { fields: 'id,trashed,modifiedTime' });
      });
    } catch (_v3Err) {
      meta = executeDriveApiWithBackoff_(function () {
        return Drive.Files.get(fileId, { fields: 'id,labels,modifiedDate' });
      });
    }
    if (!meta || !meta.id) return null;
    var isTrashed = meta.trashed === true || !!(meta.labels && meta.labels.trashed === true);
    if (isTrashed) return { id: meta.id, trashed: true, lastUpdatedMs: 0 };
    var modMs = Number(toEpochMsString_(meta.modifiedTime || meta.modifiedDate) || '0');
    return {
      id: meta.id,
      trashed: false,
      lastUpdatedMs: isFinite(modMs) && modMs > 0 ? modMs : 0
    };
  } catch (_err) {
    return null;
  }
}

function getFastRootFolderInfo_(cache, props, cacheScope) {
  var configuredId = getConfiguredRootFolderId_();
  var candidateId = configuredId || '';
  if (!candidateId && cache) {
    try {
      var cachedRootRaw = cache.get(ROOT_META_CACHE_PREFIX + cacheScope);
      if (cachedRootRaw) {
        var parsedRoot = JSON.parse(cachedRootRaw);
        if (parsedRoot && parsedRoot.id && parsedRoot.name) {
          candidateId = parsedRoot.id;
        }
      }
    } catch (_cErr) {}
  }
  if (!candidateId && props) {
    try {
      candidateId = String(props.getProperty(ROOT_FOLDER_ID_PROP_KEY) || '').trim();
    } catch (_pErr) {}
  }
  if (candidateId && hasDriveAdvancedService_() && Drive.Files && typeof Drive.Files.get === 'function') {
    try {
      var rootMeta = null;
      try {
        rootMeta = executeDriveApiWithBackoff_(function () {
          return Drive.Files.get(candidateId, { fields: 'id,name,trashed' });
        });
      } catch (_v3RootErr) {
        rootMeta = executeDriveApiWithBackoff_(function () {
          return Drive.Files.get(candidateId, { fields: 'id,title,labels' });
        });
      }
      var rootTrashed = rootMeta && (rootMeta.trashed === true || (rootMeta.labels && rootMeta.labels.trashed === true));
      var rootName = rootMeta ? (rootMeta.name || rootMeta.title || '') : '';
      if (rootMeta && rootMeta.id && !rootTrashed && rootName) {
        var info = { id: rootMeta.id, name: rootName };
        if (cache) {
          try { putCacheSafe_(cache, ROOT_META_CACHE_PREFIX + cacheScope, JSON.stringify(info), GROUP_MAP_CACHE_TTL_SEC); } catch (_ce) {}
        }
        return info;
      }
    } catch (_getErr) {}
  }
  var fallbackFolder = findWADriveSyncRootFolder_(true);
  if (!fallbackFolder) return null;
  var resolvedInfo = { id: fallbackFolder.getId(), name: fallbackFolder.getName() };
  if (cache) {
    try { putCacheSafe_(cache, ROOT_META_CACHE_PREFIX + cacheScope, JSON.stringify(resolvedInfo), GROUP_MAP_CACHE_TTL_SEC); } catch (_ce2) {}
  }
  return resolvedInfo;
}

function invalidateViewHotCacheForMeta_(cache, cacheScope, hfMeta) {
  if (!cache || !hfMeta) return;
  try {
    var rel = String(hfMeta.relPath || '');
    var keysToClear = [];
    if (rel === 'index.html' || !hfMeta.groupPrefix) {
      keysToClear.push(VIEW_HOT_PREFIX + cacheScope + ':index:__index__');
    } else {
      keysToClear.push(VIEW_HOT_PREFIX + cacheScope + ':group:' + normalizeDriveMatchKey_(hfMeta.groupPrefix));
    }
    for (var i = 0; i < keysToClear.length; i++) {
      cache.remove(keysToClear[i] + ':meta');
      cache.remove(keysToClear[i]);
    }
  } catch (_e) {}
}

function executeDriveApiWithBackoff_(fn) {
  var lastErr = null;
  for (var attempt = 0; attempt <= DRIVE_API_MAX_RETRIES; attempt++) {
    try {
      return fn();
    } catch (err) {
      lastErr = err;
      var msg = String(err && err.message ? err.message : err).toLowerCase();
      var retryable = msg.indexOf('429') !== -1 ||
        msg.indexOf('500') !== -1 ||
        msg.indexOf('502') !== -1 ||
        msg.indexOf('503') !== -1 ||
        msg.indexOf('504') !== -1 ||
        msg.indexOf('userratelimitexceeded') !== -1 ||
        msg.indexOf('rate limit') !== -1 ||
        msg.indexOf('ratelimit') !== -1 ||
        msg.indexOf('too many requests') !== -1 ||
        msg.indexOf('too many times') !== -1 ||
        msg.indexOf('limit exceeded') !== -1 ||
        msg.indexOf('backend error') !== -1 ||
        msg.indexOf('service error') !== -1 ||
        msg.indexOf('internal error') !== -1 ||
        msg.indexOf('timed out') !== -1 ||
        msg.indexOf('temporarily unavailable') !== -1 ||
        msg.indexOf('quota') !== -1;
      if (!retryable || attempt >= DRIVE_API_MAX_RETRIES) {
        throw err;
      }
      var jitterMs = Math.floor(Math.random() * 250);
      var delayMs = Math.min(8000, 350 * Math.pow(2, attempt) + jitterMs);
      Utilities.sleep(delayMs);
    }
  }
  throw lastErr;
}

function escapeDriveQueryLiteral_(val) {
  return String(val || '').replace(/\\/g, '\\\\').replace(/'/g, "\\'");
}

/**
 * Queries children of up to 20 parent folders in a SINGLE Drive Advanced Service RPC
 * using targeted `q` filters, exponential rate-limit backoff, and strict `fields` projection.
 */
function listChildrenForParentsFast_(parentIds) {
  if (!parentIds || !parentIds.length || !hasDriveAdvancedService_()) {
    return null;
  }
  var byParent = {};
  for (var initIdx = 0; initIdx < parentIds.length; initIdx++) {
    byParent[parentIds[initIdx]] = [];
  }
  try {
    for (var start = 0; start < parentIds.length; start += DRIVE_API_PARENT_BATCH_SIZE) {
      var slice = parentIds.slice(start, start + DRIVE_API_PARENT_BATCH_SIZE);
      var clauses = [];
      for (var j = 0; j < slice.length; j++) {
        clauses.push("'" + escapeDriveQueryLiteral_(slice[j]) + "' in parents");
      }
      var query = '(' + clauses.join(' or ') + ') and trashed = false';
      var pageToken = null;
      var pageGuard = 0;
      do {
        var res = null;
        try {
          // Drive API v3 (default in Apps Script)
          var optsV3 = {
            q: query,
            pageSize: 1000,
            fields: 'nextPageToken,files(id,name,mimeType,parents,modifiedTime)',
            supportsAllDrives: true,
            includeItemsFromAllDrives: true
          };
          if (pageToken) optsV3.pageToken = pageToken;
          res = executeDriveApiWithBackoff_(function () {
            return Drive.Files.list(optsV3);
          });
        } catch (v3Err) {
          // Drive API v2 compatibility fallback
          var optsV2 = {
            q: query,
            maxResults: 1000,
            fields: 'nextPageToken,items(id,title,mimeType,parents/id,modifiedDate)'
          };
          if (pageToken) optsV2.pageToken = pageToken;
          res = executeDriveApiWithBackoff_(function () {
            return Drive.Files.list(optsV2);
          });
        }
        var items = (res && (res.files || res.items)) ? (res.files || res.items) : [];
        for (var k = 0; k < items.length; k++) {
          var item = items[k];
          if (!item || !item.id) continue;
          var itemName = item.name || item.title || '';
          var itemMime = item.mimeType || '';
          var itemMod = item.modifiedTime || item.modifiedDate || '';
          var parents = item.parents || [];
          for (var p = 0; p < parents.length; p++) {
            var pId = typeof parents[p] === 'string' ? parents[p] : (parents[p] && parents[p].id ? parents[p].id : '');
            if (pId && Object.prototype.hasOwnProperty.call(byParent, pId)) {
              byParent[pId].push({
                id: item.id,
                name: itemName,
                mimeType: itemMime,
                modifiedTime: itemMod,
                isFolder: itemMime === 'application/vnd.google-apps.folder'
              });
            }
          }
        }
        pageToken = res && res.nextPageToken ? res.nextPageToken : null;
        pageGuard++;
      } while (pageToken && pageGuard < 40);
    }
    return byParent;
  } catch (e) {
    Logger.log('WADriveSync_Linker: Drive.Files.list fallback to DriveApp: ' + e);
    return null;
  }
}

/**
 * Fast breadth-first tree index using Drive Advanced Service batch queries (finishes in ~1-2s).
 * Returns { pathToUrl, pathToId, htmlFileIds, groupMap } or null if Drive API is unavailable.
 */
function indexTreeFastWithDriveApi_(rootId, rootName, filterGroupNames) {
  var level1Map = listChildrenForParentsFast_([rootId]);
  if (!level1Map) return null;

  var filterSet = null;
  if (filterGroupNames && filterGroupNames.length) {
    filterSet = {};
    for (var f = 0; f < filterGroupNames.length; f++) {
      var nKey = normalizeDriveMatchKey_(filterGroupNames[f]);
      if (nKey) {
        filterSet[nKey] = true;
        filterSet[normalizeDriveLooseGroupKey_(nKey)] = true;
      }
    }
  }

  var pathToUrl = {};
  var pathToId = {};
  var htmlFileIds = [];
  var seenFileIds = {};
  var seenFolderIds = {};
  var groupMap = {
    rootId: rootId,
    rootName: rootName,
    indexFileId: '',
    groups: {}
  };

  var rootChildren = level1Map[rootId] || [];
  var bestIndexModTime = '';
  var bestMsgModTimeByGroup = {};
  var activeFolders = []; // { id, relPath, groupName, depth }
  for (var i = 0; i < rootChildren.length; i++) {
    var child = rootChildren[i];
    if (!child.isFolder) {
      if (isIgnoredArchiveFileName_(child.name)) continue;
      if (child.name === 'index.html' && !seenFileIds[child.id]) {
        seenFileIds[child.id] = true;
        var childMod = child.modifiedTime || '';
        if (!pathToUrl['index.html'] || (childMod && childMod > bestIndexModTime)) {
          pathToUrl['index.html'] = 'https://drive.google.com/file/d/' + child.id + '/view';
          pathToId['index.html'] = child.id;
          groupMap.indexFileId = child.id;
          bestIndexModTime = childMod;
        }
        htmlFileIds.push({
          id: child.id,
          name: 'index.html',
          relPath: 'index.html',
          groupPrefix: '',
          modifiedTime: childMod
        });
      }
      continue;
    }
    if (isIgnoredArchiveFolderName_(child.name) || seenFolderIds[child.id]) {
      continue;
    }
    if (filterSet) {
      var cNorm = normalizeDriveMatchKey_(child.name);
      var cLoose = normalizeDriveLooseGroupKey_(child.name);
      if (!filterSet[cNorm] && !filterSet[cLoose]) continue;
    }
    seenFolderIds[child.id] = true;
    var gKeyInit = child.name.trim().toLowerCase();
    if (!pathToUrl[child.name]) {
      pathToUrl[child.name] = 'https://drive.google.com/drive/folders/' + child.id;
    }
    if (!groupMap.groups[gKeyInit]) {
      groupMap.groups[gKeyInit] = {
        name: child.name,
        folderId: child.id,
        messagesFileId: ''
      };
    }
    activeFolders.push({ id: child.id, relPath: child.name, groupName: child.name, depth: 1 });
  }

  // BFS batch traversal across all group folders and media subfolders (typically only 2 RPC batches total)
  var depthGuard = 0;
  while (activeFolders.length > 0 && depthGuard < 4) {
    var batchIds = [];
    for (var b = 0; b < activeFolders.length; b++) {
      batchIds.push(activeFolders[b].id);
    }
    var childrenByParent = listChildrenForParentsFast_(batchIds);
    if (!childrenByParent) return null;
    var nextFolders = [];
    for (var a = 0; a < activeFolders.length; a++) {
      var parentMeta = activeFolders[a];
      var entries = childrenByParent[parentMeta.id] || [];
      for (var e = 0; e < entries.length; e++) {
        var entry = entries[e];
        if (!entry.name) continue;
        if (entry.isFolder) {
          if (isIgnoredArchiveFolderName_(entry.name) || seenFolderIds[entry.id]) continue;
          seenFolderIds[entry.id] = true;
          var subRel = parentMeta.relPath + '/' + entry.name;
          if (!pathToUrl[subRel]) {
            pathToUrl[subRel] = 'https://drive.google.com/drive/folders/' + entry.id;
          }
          nextFolders.push({ id: entry.id, relPath: subRel, groupName: parentMeta.groupName, depth: parentMeta.depth + 1 });
        } else {
          if (isIgnoredArchiveFileName_(entry.name)) continue;
          var fileRel = parentMeta.relPath + '/' + entry.name;
          var isGroupMessagesHtml = (parentMeta.depth === 1 && entry.name === 'messages.html');
          var entryMod = entry.modifiedTime || '';
          if (isGroupMessagesHtml && !seenFileIds[entry.id]) {
            seenFileIds[entry.id] = true;
            var gKey = parentMeta.groupName.trim().toLowerCase();
            var prevMod = bestMsgModTimeByGroup[gKey] || '';
            var isNewerMsg = !pathToUrl[fileRel] || (entryMod && entryMod > prevMod);
            if (isNewerMsg) {
              pathToUrl[fileRel] = 'https://drive.google.com/file/d/' + entry.id + '/view';
              pathToId[fileRel] = entry.id;
              pathToUrl[parentMeta.groupName] = 'https://drive.google.com/drive/folders/' + parentMeta.id;
              bestMsgModTimeByGroup[gKey] = entryMod;
              if (groupMap.groups[gKey]) {
                groupMap.groups[gKey].folderId = parentMeta.id;
                groupMap.groups[gKey].messagesFileId = entry.id;
              }
            }
            htmlFileIds.push({
              id: entry.id,
              name: 'messages.html',
              relPath: fileRel,
              groupPrefix: parentMeta.groupName,
              modifiedTime: entryMod
            });
          } else {
            if (!pathToUrl[fileRel]) {
              pathToUrl[fileRel] = 'https://drive.google.com/file/d/' + entry.id + '/view';
            }
            if (!pathToId[fileRel]) {
              pathToId[fileRel] = entry.id;
            }
          }
        }
      }
    }
    activeFolders = nextFolders;
    depthGuard++;
  }

  return {
    pathToUrl: pathToUrl,
    pathToId: pathToId,
    htmlFileIds: htmlFileIds,
    groupMap: groupMap
  };
}

function parseRequestedGroupList_(singleGroup, commaGroups) {
  var list = [];
  if (commaGroups) {
    var parts = String(commaGroups).split(',');
    for (var i = 0; i < parts.length; i++) {
      var trimmed = parts[i].trim();
      if (trimmed) list.push(trimmed);
    }
  } else if (singleGroup) {
    var one = String(singleGroup).trim();
    if (one) list.push(one);
  }
  return list;
}

function doGet(e) {
  var params = (e && e.parameter) ? e.parameter : {};
  var action = params.action ? String(params.action).trim().toLowerCase() : '';
  var requestedGroup = params.group ? String(params.group).trim() : '';
  var requestedGroupsRaw = params.groups ? String(params.groups).trim() : '';
  var forceRefresh = params.refresh === '1' || params.nocache === '1';

  if (action === 'ping' || action === 'version' || action === 'status') {
    return handlePingJson_(forceRefresh);
  }
  if (action === 'links') {
    return handleResolveLinksJson_(requestedGroup, requestedGroupsRaw, forceRefresh);
  }
  if (action === 'auto_update' || action === 'autoupdate') {
    return handleAutoUpdateJson_(null, params.expectedVersion ? String(params.expectedVersion).trim() : '');
  }
  if (action === 'install_trigger') {
    return handleInstallTriggerJson_();
  }
  if (action === 'run_sync' || action === 'sync_now') {
    try { CacheService.getScriptCache().remove('wa_gas_runtime_v1'); } catch (_ce) {}
    var scopedGroups = parseRequestedGroupList_(requestedGroup, requestedGroupsRaw);
    return handleRunSyncNowJson_(scopedGroups.length ? scopedGroups : null);
  }

  var baseUrl = getWebAppBaseUrl_();
  var payload = requestedGroup
    ? getWebAppGroupView(requestedGroup)
    : getWebAppIndexView();

  return assembleWebAppHtmlOutput_(payload, baseUrl);
}

function doPost(e) {
  var bodyObj = {};
  try {
    if (e && e.postData && e.postData.contents) {
      bodyObj = JSON.parse(String(e.postData.contents));
    }
  } catch (_parseErr) {}
  var params = (e && e.parameter) ? e.parameter : {};
  var action = String(bodyObj.action || params.action || '').trim().toLowerCase();
  if (action === 'auto_update' || action === 'autoupdate') {
    var incomingScript = bodyObj.scriptContent ? String(bodyObj.scriptContent) : null;
    var expectedVer = String(bodyObj.expectedVersion || params.expectedVersion || '').trim();
    return handleAutoUpdateJson_(incomingScript, expectedVer);
  }
  if (action === 'install_trigger') {
    return handleInstallTriggerJson_();
  }
  if (action === 'run_sync' || action === 'sync_now') {
    try { CacheService.getScriptCache().remove('wa_gas_runtime_v1'); } catch (_ce2) {}
    var postGroup = String(bodyObj.group || params.group || '').trim();
    var postGroupsRaw = Array.isArray(bodyObj.groups)
      ? bodyObj.groups.join(',')
      : String(bodyObj.groups || params.groups || '').trim();
    var postScoped = parseRequestedGroupList_(postGroup, postGroupsRaw);
    return handleRunSyncNowJson_(postScoped.length ? postScoped : null);
  }
  if (action === 'links') {
    var lGroup = String(bodyObj.group || params.group || '').trim();
    var lGroupsRaw = Array.isArray(bodyObj.groups)
      ? bodyObj.groups.join(',')
      : String(bodyObj.groups || params.groups || '').trim();
    var lRefresh = bodyObj.refresh === true || params.refresh === '1' || params.nocache === '1';
    return handleResolveLinksJson_(lGroup, lGroupsRaw, lRefresh);
  }
  return handlePingJson_(true);
}

function getSafeScriptId_() {
  try {
    return ScriptApp.getScriptId() || '';
  } catch (e) {
    return '';
  }
}

function getSafeEditorUrl_() {
  var id = getSafeScriptId_();
  return id ? ('https://script.google.com/home/projects/' + id + '/edit') : 'https://script.google.com/home/start';
}

function hasSyncTriggerInstalled_() {
  try {
    var triggers = ScriptApp.getProjectTriggers();
    for (var i = 0; i < triggers.length; i++) {
      var fn = triggers[i].getHandlerFunction();
      if (fn === 'syncDriveLinks' || fn === 'linkWADriveSyncFiles') {
        return true;
      }
    }
  } catch (e) {}
  return false;
}

function extractScriptVersionFromSource_(source) {
  if (!source) return '';
  var m = String(source).match(/var\s+SCRIPT_VERSION\s*=\s*['"]([^'"]+)['"]/);
  return (m && m[1]) ? String(m[1]).trim() : '';
}

function compareSemver_(a, b) {
  function parseParts(v) {
    var clean = String(v || '').trim().replace(/^v/i, '');
    if (!clean) return [];
    var raw = clean.split('.');
    var out = [];
    for (var i = 0; i < raw.length; i++) {
      var n = parseInt(raw[i].replace(/[^0-9].*$/, ''), 10);
      out.push(isNaN(n) ? 0 : n);
    }
    return out;
  }
  var pa = parseParts(a);
  var pb = parseParts(b);
  var maxLen = Math.max(pa.length, pb.length);
  for (var j = 0; j < maxLen; j++) {
    var va = j < pa.length ? pa[j] : 0;
    var vb = j < pb.length ? pb[j] : 0;
    if (va < vb) return -1;
    if (va > vb) return 1;
  }
  return 0;
}

function handleInstallTriggerJson_() {
  var result = {
    ok: false,
    action: 'install_trigger',
    scriptVersion: SCRIPT_VERSION,
    protocolVersion: SCRIPT_PROTOCOL_VERSION,
    minCompatAppVersion: MIN_COMPAT_APP_VERSION,
    scriptId: getSafeScriptId_(),
    editorUrl: getSafeEditorUrl_(),
    triggerInstalled: false
  };
  try {
    installWADriveSyncTrigger();
    result.ok = true;
    result.triggerInstalled = hasSyncTriggerInstalled_();
  } catch (e) {
    result.error = String(e && e.message ? e.message : e);
  }
  return ContentService.createTextOutput(JSON.stringify(result))
    .setMimeType(ContentService.MimeType.JSON);
}

function handleRunSyncNowJson_(targetGroups) {
  var result = {
    ok: false,
    action: 'run_sync',
    scriptVersion: SCRIPT_VERSION,
    protocolVersion: SCRIPT_PROTOCOL_VERSION,
    minCompatAppVersion: MIN_COMPAT_APP_VERSION,
    scriptId: getSafeScriptId_(),
    editorUrl: getSafeEditorUrl_(),
    triggerInstalled: false,
    scopedGroups: targetGroups && targetGroups.length ? targetGroups : []
  };
  try {
    var summary = (targetGroups && targetGroups.length)
      ? syncDriveLinksForGroups_(targetGroups)
      : syncDriveLinks();
    result.ok = true;
    result.triggerInstalled = hasSyncTriggerInstalled_();
    if (summary) {
      result.updatedCount = summary.updatedCount || 0;
      result.skippedCount = summary.skippedCount || 0;
      result.timedOut = !!summary.timedOut;
    }
  } catch (e) {
    result.error = String(e && e.message ? e.message : e);
  }
  return ContentService.createTextOutput(JSON.stringify(result))
    .setMimeType(ContentService.MimeType.JSON);
}

function handleAutoUpdateJson_(incomingScriptSource, expectedVersion) {
  // Never create or overwrite plain-text .gs files in Google Drive.
  // Ensure the 1-minute trigger is active, run syncDriveLinks(), and report honest version status.
  var candidateVersion = extractScriptVersionFromSource_(incomingScriptSource || '') || expectedVersion || SCRIPT_VERSION;
  var verCmp = compareSemver_(candidateVersion, SCRIPT_VERSION);
  var alreadyMatches = (verCmp <= 0);
  var downgradeBlocked = (verCmp < 0);
  var manualUpdateRequired = (verCmp > 0);
  var triggerOk = hasSyncTriggerInstalled_();
  if (!triggerOk) {
    try {
      installWADriveSyncTrigger();
      triggerOk = hasSyncTriggerInstalled_();
    } catch (e) {}
  }
  try {
    syncDriveLinks();
  } catch (e) {}

  var cache = CacheService.getScriptCache();
  var props = PropertiesService.getScriptProperties();
  var cacheScope = getCacheScopeKey_();
  var groupMapData = null;
  try {
    groupMapData = getOrBuildGroupMap_(cache, props, cacheScope, true);
  } catch (e) {}

  var result = {
    ok: true,
    app: 'WADriveSync',
    action: 'auto_update',
    alreadyUpToDate: alreadyMatches,
    downgradeBlocked: downgradeBlocked,
    manualUpdateRequired: manualUpdateRequired,
    autoUpdated: false,
    scriptVersion: SCRIPT_VERSION,
    protocolVersion: SCRIPT_PROTOCOL_VERSION,
    minCompatAppVersion: MIN_COMPAT_APP_VERSION,
    previousVersion: SCRIPT_VERSION,
    targetVersion: candidateVersion,
    scriptId: getSafeScriptId_(),
    editorUrl: getSafeEditorUrl_(),
    fastApi: hasDriveAdvancedService_(),
    triggerInstalled: triggerOk,
    scriptFileInDrive: false,
    rootFound: !!(groupMapData && groupMapData.rootId),
    rootName: (groupMapData && groupMapData.rootName) ? groupMapData.rootName : '',
    rootId: (groupMapData && groupMapData.rootId) ? groupMapData.rootId : '',
    indexFound: !!(groupMapData && groupMapData.indexFileId),
    groupCount: (groupMapData && groupMapData.groups) ? Object.keys(groupMapData.groups).length : 0,
    updateNote: downgradeBlocked
      ? ('Kept newer script v' + SCRIPT_VERSION + ' (ignored older request v' + candidateVersion + ').')
      : (alreadyMatches
          ? ('Already running latest v' + SCRIPT_VERSION + '.')
          : ('Script update to v' + candidateVersion + ' requires pasting the updated code into Code.gs at script.google.com and deploying a New version.'))
  };
  return ContentService.createTextOutput(JSON.stringify(result))
    .setMimeType(ContentService.MimeType.JSON);
}

/**
 * Lightweight health & version verification endpoint (`?action=ping`).
 * Called by WADriveSync's in-app verification check to confirm deployment access,
 * script version parity, trigger status, and Drive archive folder detection.
 */
function handlePingJson_(forceRefresh) {
  var result = {
    ok: true,
    app: 'WADriveSync',
    scriptVersion: SCRIPT_VERSION,
    matchedAppVersion: SCRIPT_VERSION,
    protocolVersion: SCRIPT_PROTOCOL_VERSION,
    minCompatAppVersion: MIN_COMPAT_APP_VERSION,
    minCompatScriptVersion: SCRIPT_VERSION,
    scriptId: getSafeScriptId_(),
    editorUrl: getSafeEditorUrl_(),
    fastApi: hasDriveAdvancedService_(),
    triggerInstalled: hasSyncTriggerInstalled_(),
    scriptFileInDrive: false,
    driveScriptVersion: '',
    rootFound: false,
    rootName: '',
    rootId: '',
    indexFound: false,
    groupCount: 0,
    configuredRootFolderId: getConfiguredRootFolderId_()
  };
  try {
    var cache = CacheService.getScriptCache();
    try { if (cache) cache.removeAll(['wa_gas_runtime_v1', 'wa_gas_runtime_v2']); } catch (_rtClrErr) {}
    var props = PropertiesService.getScriptProperties();
    var cacheScope = getCacheScopeKey_();
    var groupMapData = getOrBuildGroupMap_(cache, props, cacheScope, !!forceRefresh);
    if (groupMapData && groupMapData.rootId) {
      result.rootFound = true;
      result.rootName = groupMapData.rootName || '';
      result.rootId = groupMapData.rootId || '';
      result.indexFound = !!groupMapData.indexFileId;
      result.groupCount = groupMapData.groups ? Object.keys(groupMapData.groups).length : 0;
    }
  } catch (e) {
    result.error = String(e && e.message ? e.message : e);
  }
  return ContentService.createTextOutput(JSON.stringify(result))
    .setMimeType(ContentService.MimeType.JSON);
}

/**
 * Called by in-page SPA via `google.script.run.getWebAppGroupView(groupFolder)`.
 */
function getWebAppGroupView(requestedGroup) {
  var targetGroup = String(requestedGroup || '').trim();
  if (!targetGroup) {
    return getWebAppIndexView();
  }
  return loadVersionedViewPayload_('group', targetGroup);
}

/**
 * Called by in-page SPA via `google.script.run.getWebAppIndexView()`.
 */
function getWebAppIndexView() {
  return loadVersionedViewPayload_('index', '');
}

function loadVersionedViewPayload_(kind, requestedGroup) {
  var cache = CacheService.getScriptCache();
  var props = PropertiesService.getScriptProperties();
  var cacheScope = getCacheScopeKey_();
  var baseUrl = getWebAppBaseUrl_();

  var groupMapData = getOrBuildGroupMap_(cache, props, cacheScope, false);
  if (!groupMapData) {
    return buildErrorViewPayload_(
      'WADriveSync Root Folder Not Found',
      'Could not find your synced Google Drive folder containing index.html. ' +
        'Set ROOT_WA_FOLDER_ID at the top of Code.gs to your Drive folder ID and try again.',
      baseUrl,
      kind,
      requestedGroup
    );
  }

  var entry = null;
  var fileId = '';
  var file = null;
  var fallbackTitle = 'WADriveSync - Tracked Chats';
  var hotViewKey = '';

  if (kind === 'group') {
    entry = lookupGroupMapEntry_(groupMapData, requestedGroup);
    if (!entry) {
      groupMapData = getOrBuildGroupMap_(cache, props, cacheScope, true);
      entry = groupMapData ? lookupGroupMapEntry_(groupMapData, requestedGroup) : null;
    }
    if (!entry) {
      return buildErrorViewPayload_(
        'Chat Not Found',
        'No folder matching "' + requestedGroup + '" was found inside "' + (groupMapData ? groupMapData.rootName : 'WADriveSync') + '".',
        baseUrl,
        'group',
        requestedGroup
      );
    }
    fallbackTitle = entry.name + ' - WADriveSync';
    fileId = entry.messagesFileId || '';
    hotViewKey = VIEW_HOT_PREFIX + cacheScope + ':group:' + normalizeDriveMatchKey_(entry.name);
  } else {
    fileId = groupMapData.indexFileId || '';
    hotViewKey = VIEW_HOT_PREFIX + cacheScope + ':index:__index__';
  }

  // Hot L1 cache: zero Drive RPCs for rapid repeated clicks & navigation (20s TTL, cleared on write)
  if (hotViewKey) {
    var hotCachedJson = getChunkedCache_(cache, hotViewKey);
    if (hotCachedJson) {
      try {
        var hotParsed = JSON.parse(hotCachedJson);
        if (hotParsed && hotParsed.ok && hotParsed.bodyHtml) {
          return hotParsed;
        }
      } catch (_hotErr) {}
    }
  }

  var lastUpdatedMs = 0;
  var fastMeta = fileId ? getFileMetaFast_(fileId) : null;
  if (fastMeta && !fastMeta.trashed && fastMeta.lastUpdatedMs > 0) {
    lastUpdatedMs = fastMeta.lastUpdatedMs;
  } else {
    if (fileId) {
      file = getNonTrashedFileById_(fileId);
    }
    if (kind === 'group') {
      if (!file && entry.folderId) {
        var resolved = refreshSingleEntryMessagesFile_(cache, props, cacheScope, groupMapData, entry);
        if (resolved) {
          file = resolved;
          fileId = resolved.getId();
        }
      }
      // If still not found, force-rebuild the full group map in case a duplicate/recreated Drive folder holds messages.html
      if (!file) {
        var rebuiltMap = getOrBuildGroupMap_(cache, props, cacheScope, true);
        var rebuiltEntry = lookupGroupMapEntry_(rebuiltMap, requestedGroup);
        if (rebuiltEntry && rebuiltEntry.messagesFileId) {
          var rebuiltFile = getNonTrashedFileById_(rebuiltEntry.messagesFileId);
          if (rebuiltFile) {
            entry = rebuiltEntry;
            file = rebuiltFile;
            fileId = rebuiltFile.getId();
          }
        }
      }
      if (!file) {
        return buildErrorViewPayload_(
          'Messages Not Synced Yet',
          'No messages.html file was found inside "' + entry.name + '".',
          baseUrl,
          'group',
          entry.name
        );
      }
    } else {
      if (!file) {
        groupMapData = getOrBuildGroupMap_(cache, props, cacheScope, true);
        if (groupMapData && groupMapData.indexFileId) {
          fileId = groupMapData.indexFileId;
          file = getNonTrashedFileById_(fileId);
        }
      }
      if (!file) {
        return buildErrorViewPayload_(
          'WADriveSync Folder Connected',
          'Archive folder "' + (groupMapData ? groupMapData.rootName : 'WADriveSync') + '" is ready. Track a chat and tap Sync in WADriveSync to view messages here.',
          baseUrl,
          'index',
          ''
        );
      }
    }
    try {
      lastUpdatedMs = file.getLastUpdated().getTime();
    } catch (e) {
      lastUpdatedMs = 0;
    }
  }

  var verKey = VIEW_CACHE_PREFIX + cacheScope + ':' + fileId + ':' + lastUpdatedMs;
  var cachedJson = getChunkedCache_(cache, verKey);
  if (cachedJson) {
    try {
      var parsed = JSON.parse(cachedJson);
      if (parsed && parsed.ok && parsed.bodyHtml) {
        if (hotViewKey) {
          try { putChunkedCache_(cache, hotViewKey, cachedJson, VIEW_HOT_CACHE_TTL_SEC); } catch (_hcErr) {}
        }
        return parsed;
      }
    } catch (e) {}
  }

  if (!file) {
    file = getNonTrashedFileById_(fileId);
    if (!file) {
      return buildErrorViewPayload_(
        kind === 'group' ? 'Messages Not Synced Yet' : 'index.html Not Found',
        'Could not open file in Google Drive. Sync again or refresh the folder cache.',
        baseUrl,
        kind,
        entry ? entry.name : requestedGroup
      );
    }
  }

  var rawHtml = file.getBlob().getDataAsString('UTF-8');
  var hasPlaceholderHref = rawHtml.indexOf('href="#"') !== -1 || rawHtml.indexOf("href='#'") !== -1;
  var hasUnlinkedImgDrivePath = /<img\b[^>]*\bdata-drive-path\s*=/i.test(rawHtml);
  if (kind === 'group' && (hasPlaceholderHref || hasUnlinkedImgDrivePath)) {
    try {
      var quickPathMap = null;
      if (groupMapData && groupMapData.rootId) {
        var fastSingle = indexTreeFastWithDriveApi_(groupMapData.rootId, groupMapData.rootName || '', [entry.name]);
        if (fastSingle && fastSingle.pathToUrl) {
          quickPathMap = fastSingle.pathToUrl;
        }
      }
      if (!quickPathMap) {
        var groupFolderObj = DriveApp.getFolderById(entry.folderId);
        quickPathMap = {};
        indexFolderTree_(groupFolderObj, entry.name, quickPathMap, []);
      }
      rawHtml = rewriteHtmlStringLinks_(rawHtml, quickPathMap, true, buildDriveUrlLookupIndex_(quickPathMap));
    } catch (e) {}
  }

  var hasUnlinkedMedia = rawHtml.indexOf('href="#"') !== -1 || rawHtml.indexOf("href='#'") !== -1;
  if (kind === 'group') {
    rawHtml = hydrateLinkedAnchorImgSrcs_(rawHtml);
    rawHtml = rewriteBackLinksForWebApp_(rawHtml, baseUrl);
  } else {
    rawHtml = rewriteIndexCardsForWebApp_(rawHtml, baseUrl);
  }
  rawHtml = sanitizeRenderedHeaderPhones_(rawHtml);

  var parts = extractHtmlDocumentParts_(rawHtml, fallbackTitle);
  var payload = {
    ok: true,
    kind: kind,
    groupFolder: entry ? entry.name : '',
    title: parts.title || fallbackTitle,
    themeMode: parts.themeMode || '',
    styleCss: parts.styleCss,
    bodyHtml: parts.bodyHtml,
    fileId: fileId,
    lastUpdatedMs: lastUpdatedMs
  };

  var ttlSec = hasUnlinkedMedia ? UNLINKED_HTML_CACHE_TTL_SEC : HTML_PAGE_CACHE_TTL_SEC;
  try {
    var payloadStr = JSON.stringify(payload);
    putChunkedCache_(cache, verKey, payloadStr, ttlSec);
    if (!hasUnlinkedMedia && hotViewKey) {
      putChunkedCache_(cache, hotViewKey, payloadStr, VIEW_HOT_CACHE_TTL_SEC);
    }
  } catch (e) {}

  return payload;
}

function getNonTrashedFileById_(fileId) {
  if (!fileId) return null;
  try {
    var f = DriveApp.getFileById(fileId);
    if (f && !f.isTrashed()) {
      return f;
    }
  } catch (e) {}
  return null;
}

function refreshSingleEntryMessagesFile_(cache, props, cacheScope, groupMapData, entry) {
  try {
    var folder = DriveApp.getFolderById(entry.folderId);
    if (!folder || folder.isTrashed()) return null;
    var msgFile = findNonTrashedFileByName_(folder, 'messages.html');
    if (msgFile) {
      entry.messagesFileId = msgFile.getId();
      saveGroupMapEverywhere_(cache, props, cacheScope, groupMapData);
      return msgFile;
    }
  } catch (e) {}
  return null;
}

function handleResolveLinksJson_(requestedGroup, requestedGroupsRaw, forceRefresh) {
  var cache = CacheService.getScriptCache();
  var props = PropertiesService.getScriptProperties();
  var cacheScope = getCacheScopeKey_();
  var requestedGroups = [];
  if (requestedGroupsRaw) {
    var split = String(requestedGroupsRaw).split(',');
    for (var s = 0; s < split.length; s++) {
      var trimmed = split[s].trim();
      if (trimmed) requestedGroups.push(trimmed);
    }
  } else if (requestedGroup) {
    requestedGroups.push(requestedGroup);
  }

  var scopeTag = requestedGroups.length
    ? requestedGroups.map(normalizeDriveMatchKey_).sort().join('|')
    : '__root__';
  var linksCacheKey = LINKS_CACHE_PREFIX + cacheScope + ':' + Utilities.computeDigest(Utilities.DigestAlgorithm.MD5, scopeTag)
    .map(function(b) { return ('0' + (b & 0xff).toString(16)).slice(-2); }).join('').slice(0, 24);
  if (!forceRefresh) {
    var cachedLinksJson = getChunkedCache_(cache, linksCacheKey) || cache.get(linksCacheKey);
    if (cachedLinksJson) {
      return ContentService.createTextOutput(cachedLinksJson)
        .setMimeType(ContentService.MimeType.JSON);
    }
  }
  var groupMapData = getOrBuildGroupMap_(cache, props, cacheScope, false);
  var rootFolder = null;
  if (groupMapData && groupMapData.rootId) {
    try {
      var cachedRoot = DriveApp.getFolderById(groupMapData.rootId);
      if (cachedRoot && !cachedRoot.isTrashed()) rootFolder = cachedRoot;
    } catch (e) {}
  }
  if (!rootFolder) {
    rootFolder = findWADriveSyncRootFolder_();
  }
  if (!rootFolder) {
    return ContentService.createTextOutput(JSON.stringify({ ok: false, error: 'root_not_found' }))
      .setMimeType(ContentService.MimeType.JSON);
  }

  // Fast Drive Advanced Service batch path (resolves all requested groups in 1-2s via Drive.Files.list)
  var fastTree = indexTreeFastWithDriveApi_(rootFolder.getId(), rootFolder.getName(), requestedGroups.length ? requestedGroups : null);
  if (fastTree) {
    if (groupMapData && groupMapData.groups) {
      var gKeys = Object.keys(fastTree.groupMap.groups);
      for (var gk = 0; gk < gKeys.length; gk++) {
        groupMapData.groups[gKeys[gk]] = fastTree.groupMap.groups[gKeys[gk]];
      }
      if (fastTree.groupMap.indexFileId) groupMapData.indexFileId = fastTree.groupMap.indexFileId;
      saveGroupMapEverywhere_(cache, props, cacheScope, groupMapData);
    }
    var fastPayloadJson = JSON.stringify({
      ok: true,
      fastApi: true,
      fileIds: fastTree.pathToId,
      links: fastTree.pathToUrl
    });
    putChunkedCache_(cache, linksCacheKey, fastPayloadJson, LINKS_CACHE_TTL_SEC);
    return ContentService.createTextOutput(fastPayloadJson)
      .setMimeType(ContentService.MimeType.JSON);
  }

  // Graceful DriveApp fallback when Drive Advanced Service is not enabled in project settings
  var pathToUrl = {};
  var pathToId = {};
  var fallbackIndexId = (groupMapData && groupMapData.indexFileId) ? groupMapData.indexFileId : '';
  if (!fallbackIndexId) {
    var rootIdxFallback = findNonTrashedFileByName_(rootFolder, 'index.html');
    if (rootIdxFallback) fallbackIndexId = rootIdxFallback.getId();
  }
  if (fallbackIndexId) {
    pathToId['index.html'] = fallbackIndexId;
    pathToUrl['index.html'] = 'https://drive.google.com/file/d/' + fallbackIndexId + '/view';
  }
  if (requestedGroups.length) {
    for (var rgIdx = 0; rgIdx < requestedGroups.length; rgIdx++) {
      var targetGroup = requestedGroups[rgIdx];
      var groupFolder = null;
      var cachedEntry = groupMapData ? lookupGroupMapEntry_(groupMapData, targetGroup) : null;
      if (cachedEntry && cachedEntry.folderId) {
        try {
          var f = DriveApp.getFolderById(cachedEntry.folderId);
          if (f && !f.isTrashed()) groupFolder = f;
        } catch (e) {}
      }
      if (!groupFolder) {
        groupFolder = findGroupSubfolder_(rootFolder, targetGroup);
      }
      if (!groupFolder) continue;
      var groupName = groupFolder.getName();
      pathToUrl[groupName] = 'https://drive.google.com/drive/folders/' + groupFolder.getId();
      var htmlFiles = [];
      indexFolderTreeWithIds_(groupFolder, groupName, pathToUrl, pathToId, htmlFiles);
      var scopedLookupIdx = buildDriveUrlLookupIndex_(pathToUrl);
      for (var i = 0; i < htmlFiles.length; i++) {
        rewriteHtmlFileLinks_(htmlFiles[i], pathToUrl, scopedLookupIdx);
        if (htmlFiles[i].getName() === 'messages.html' && groupMapData && groupMapData.groups) {
          groupMapData.groups[groupName.trim().toLowerCase()] = {
            name: groupName,
            folderId: groupFolder.getId(),
            messagesFileId: htmlFiles[i].getId()
          };
        }
      }
    }
    if (groupMapData) {
      saveGroupMapEverywhere_(cache, props, cacheScope, groupMapData);
    }
    var payloadJson = JSON.stringify({ ok: true, fileIds: pathToId, links: pathToUrl });
    putChunkedCache_(cache, linksCacheKey, payloadJson, LINKS_CACHE_TTL_SEC);
    return ContentService.createTextOutput(payloadJson)
      .setMimeType(ContentService.MimeType.JSON);
  }

  syncDriveLinks();
  var topPayloadJson = JSON.stringify({ ok: true });
  putCacheSafe_(cache, linksCacheKey, topPayloadJson, LINKS_CACHE_TTL_SEC);
  return ContentService.createTextOutput(topPayloadJson)
    .setMimeType(ContentService.MimeType.JSON);
}

function loadLinkStateMap_(props, cacheScope) {
  if (!props) return {};
  try {
    var raw = props.getProperty(LINK_STATE_PROPS_PREFIX + cacheScope);
    if (raw) {
      var parsed = JSON.parse(raw);
      if (parsed && typeof parsed === 'object') {
        return parsed;
      }
    }
  } catch (e) {}
  return {};
}

function saveLinkStateMap_(props, cacheScope, stateMap, validFileIds) {
  if (!props) return;
  try {
    var pruned = {};
    var keys = Object.keys(stateMap);
    for (var i = 0; i < keys.length; i++) {
      var k = keys[i];
      if (!validFileIds || Object.prototype.hasOwnProperty.call(validFileIds, k)) {
        pruned[k] = stateMap[k];
      }
    }
    var serialized = JSON.stringify(pruned);
    if (serialized.length < 360000) {
      props.setProperty(LINK_STATE_PROPS_PREFIX + cacheScope, serialized);
    }
  } catch (e) {}
}

function loadLinkResumeCursor_(props, cacheScope) {
  if (!props) return '';
  try {
    return String(props.getProperty(LINK_CURSOR_PROPS_PREFIX + cacheScope) || '').trim();
  } catch (e) {
    return '';
  }
}

function saveLinkResumeCursor_(props, cacheScope, nextFileId) {
  if (!props) return;
  try {
    var key = LINK_CURSOR_PROPS_PREFIX + cacheScope;
    if (nextFileId) {
      props.setProperty(key, String(nextFileId));
    } else {
      props.deleteProperty(key);
    }
  } catch (e) {}
}

/**
 * Rotates an array of HTML file entries so a checkpointed run resumes at `resumeFileId`
 * without starving groups later in the alphabet across 100+ group archives.
 */
function orderHtmlItemsForResume_(items, resumeFileId, getIdFn) {
  if (!items || items.length <= 1 || !resumeFileId) return items || [];
  var resumeIdx = -1;
  for (var i = 0; i < items.length; i++) {
    if (getIdFn(items[i]) === resumeFileId) {
      resumeIdx = i;
      break;
    }
  }
  if (resumeIdx <= 0) return items;
  return items.slice(resumeIdx).concat(items.slice(0, resumeIdx));
}

/**
 * Pre-buckets `pathToUrl` entries once per sync in O(P) time so computing per-group
 * link signatures across 100+ groups is O(paths-in-group) instead of O(G * P).
 */
function buildGroupPathsBucket_(pathToUrl) {
  var indexParts = [];
  var byGroup = {};
  var indexEntry = '';
  if (pathToUrl) {
    var keys = Object.keys(pathToUrl);
    for (var i = 0; i < keys.length; i++) {
      var k = keys[i];
      var entry = k + '=' + pathToUrl[k];
      if (k === 'index.html') {
        indexEntry = entry;
        indexParts.push(entry);
        continue;
      }
      var slashIdx = k.indexOf('/');
      if (slashIdx === -1) {
        indexParts.push(entry);
        if (!byGroup[k]) byGroup[k] = [];
        byGroup[k].push(entry);
      } else {
        var groupName = k.substring(0, slashIdx);
        if (!byGroup[groupName]) byGroup[groupName] = [];
        byGroup[groupName].push(entry);
        if (k.slice(-14) === '/messages.html') {
          indexParts.push(entry);
        }
      }
    }
  }
  return {
    indexEntry: indexEntry,
    indexParts: indexParts,
    byGroup: byGroup
  };
}

function hashSignatureParts_(parts) {
  var sorted = parts.slice().sort();
  var digest = Utilities.computeDigest(Utilities.DigestAlgorithm.MD5, sorted.join('\n'));
  var hex = '';
  for (var j = 0; j < digest.length; j++) {
    hex += ('0' + (digest[j] & 0xff).toString(16)).slice(-2);
  }
  return hex.slice(0, 16);
}

function computeGroupLinksSignatureFromBucket_(groupPrefix, bucket) {
  if (!groupPrefix) {
    return hashSignatureParts_(bucket.indexParts || []);
  }
  var groupParts = (bucket.byGroup && bucket.byGroup[groupPrefix]) ? bucket.byGroup[groupPrefix].slice() : [];
  if (bucket.indexEntry) {
    groupParts.push(bucket.indexEntry);
  }
  return hashSignatureParts_(groupParts);
}

function computeGroupLinksSignature_(groupPrefix, pathToUrl) {
  var bucket = buildGroupPathsBucket_(pathToUrl);
  return computeGroupLinksSignatureFromBucket_(groupPrefix, bucket);
}

function syncDriveLinks() {
  return runDriveLinksSyncInternal_(null);
}

function syncDriveLinksForGroups_(targetGroups) {
  var clean = (targetGroups && targetGroups.length) ? targetGroups : null;
  return runDriveLinksSyncInternal_(clean);
}

function runDriveLinksSyncInternal_(targetGroups) {
  var lock = LockService.getScriptLock();
  if (!lock.tryLock(5000)) {
    Logger.log('WADriveSync_Linker: Another syncDriveLinks run is already holding the script lock; skipping overlap.');
    return { updatedCount: 0, skippedCount: 0, errorCount: 0, remainingCount: 0, timedOut: false, durationMs: 0 };
  }
  var runStartedMs = Date.now();
  try {
    var cache = CacheService.getScriptCache();
    try { if (cache) cache.removeAll(['wa_gas_runtime_v1', 'wa_gas_runtime_v2']); } catch (_rtClrErr) {}
    var props = PropertiesService.getScriptProperties();
    var cacheScope = getCacheScopeKey_();
    var rootInfo = getFastRootFolderInfo_(cache, props, cacheScope);
    if (!rootInfo || !rootInfo.id) {
      Logger.log('WADriveSync_Linker: Could not find a Drive folder containing index.html.');
      return { updatedCount: 0, skippedCount: 0, errorCount: 0, remainingCount: 0, timedOut: false, durationMs: Date.now() - runStartedMs };
    }

    var rootId = rootInfo.id;
    var rootName = rootInfo.name || 'WADriveSync';
    var isScoped = !!(targetGroups && targetGroups.length);
    Logger.log('WADriveSync_Linker v' + SCRIPT_VERSION + ': Scanning root folder "' + rootName + '"' + (isScoped ? (' (scoped: ' + targetGroups.length + ' group(s))') : ''));

    var linkState = loadLinkStateMap_(props, cacheScope);
    var resumeCursorId = isScoped ? '' : loadLinkResumeCursor_(props, cacheScope);
    var linkStateDirty = false;

    // Fast path: Drive Advanced Service batch query + O(1) lookup index + O(P) signature bucket + incremental resume cursor
    var fastTree = indexTreeFastWithDriveApi_(rootId, rootName, isScoped ? targetGroups : null);
    if (fastTree) {
      if (!isScoped) {
        saveGroupMapEverywhere_(cache, props, cacheScope, fastTree.groupMap);
      } else {
        var existingMap = getOrBuildGroupMap_(cache, props, cacheScope, false);
        if (existingMap && existingMap.groups) {
          var scopedKeys = Object.keys(fastTree.groupMap.groups);
          for (var sk = 0; sk < scopedKeys.length; sk++) {
            existingMap.groups[scopedKeys[sk]] = fastTree.groupMap.groups[scopedKeys[sk]];
          }
          if (fastTree.groupMap.indexFileId) existingMap.indexFileId = fastTree.groupMap.indexFileId;
          saveGroupMapEverywhere_(cache, props, cacheScope, existingMap);
        }
      }

      var lookupIndex = buildDriveUrlLookupIndex_(fastTree.pathToUrl);
      var sigBucket = buildGroupPathsBucket_(fastTree.pathToUrl);
      var allDiscoveredFastIds = {};
      for (var dIdx = 0; dIdx < fastTree.htmlFileIds.length; dIdx++) {
        allDiscoveredFastIds[fastTree.htmlFileIds[dIdx].id] = true;
      }
      var orderedFastFiles = orderHtmlItemsForResume_(fastTree.htmlFileIds, resumeCursorId, function (m) {
        return m.id;
      });
      var fastUpdated = 0;
      var fastSkipped = 0;
      var fastUnchangedChecked = 0;
      var fastErrors = 0;
      var fastErrorSample = [];
      var fastTimedOut = false;
      var fastNextCursorId = '';
      var fastRemaining = 0;

      for (var fi = 0; fi < orderedFastFiles.length; fi++) {
        var hfMeta = orderedFastFiles[fi];
        if (Date.now() - runStartedMs >= MAX_SYNC_RUNTIME_MS) {
          fastTimedOut = true;
          fastNextCursorId = hfMeta.id;
          fastRemaining = orderedFastFiles.length - fi;
          Logger.log('WADriveSync_Linker: Reached safe runtime budget (' + MAX_SYNC_RUNTIME_MS + 'ms); checkpointing at "' + hfMeta.relPath + '" (' + fastRemaining + ' file(s) remaining for next run).');
          break;
        }
        var expectedSig = computeGroupLinksSignatureFromBucket_(hfMeta.groupPrefix || '', sigBucket);
        var prev = linkState[hfMeta.id];
        var curModMs = toEpochMsString_(hfMeta.modifiedTime);
        var prevModMs = prev ? toEpochMsString_(prev.m) : '';
        if (prev && curModMs && prevModMs === curModMs && prev.s === expectedSig) {
          fastSkipped++;
          continue;
        }
        try {
          var hf = executeDriveApiWithBackoff_(function () {
            return DriveApp.getFileById(hfMeta.id);
          });
          if (hf && !hf.isTrashed()) {
            var didRewrite = rewriteHtmlFileLinks_(hf, fastTree.pathToUrl, lookupIndex);
            var finalModMs = curModMs;
            if (didRewrite) {
              fastUpdated++;
              invalidateViewHotCacheForMeta_(cache, cacheScope, hfMeta);
              try { finalModMs = String(hf.getLastUpdated().getTime()); } catch (_modErr) {}
            } else {
              fastUnchangedChecked++;
            }
            linkState[hfMeta.id] = { m: finalModMs || String(hf.getLastUpdated().getTime()), s: expectedSig };
            linkStateDirty = true;
          }
        } catch (fileErr) {
          fastErrors++;
          if (fastErrorSample.length < 5) {
            fastErrorSample.push((hfMeta.relPath || hfMeta.id) + ': ' + String(fileErr && fileErr.message ? fileErr.message : fileErr));
          }
        }
      }
      if (!isScoped) {
        saveLinkResumeCursor_(props, cacheScope, fastTimedOut ? fastNextCursorId : '');
      }
      if (linkStateDirty) {
        // Never prune linkState on scoped or timed-out runs so unvisited groups preserve their cached signatures
        saveLinkStateMap_(props, cacheScope, linkState, (isScoped || fastTimedOut) ? null : allDiscoveredFastIds);
      }
      var fastDurationMs = Date.now() - runStartedMs;
      Logger.log(
        'WADriveSync_Linker (Drive API v3, ' + fastDurationMs + 'ms): Indexed ' +
          Object.keys(fastTree.pathToUrl).length +
          ' paths across ' +
          fastTree.htmlFileIds.length +
          ' HTML files; updated=' + fastUpdated +
          ', skipped=' + fastSkipped +
          ', verifiedNoChange=' + fastUnchangedChecked +
          ', errors=' + fastErrors +
          (fastTimedOut ? (', remaining=' + fastRemaining + ' (checkpointed)') : '') +
          (fastErrorSample.length ? (' | errorsSample=' + fastErrorSample.join(' ; ')) : '') +
          '.'
      );
      return {
        updatedCount: fastUpdated,
        skippedCount: fastSkipped + fastUnchangedChecked,
        errorCount: fastErrors,
        remainingCount: fastRemaining,
        timedOut: fastTimedOut,
        durationMs: fastDurationMs
      };
    }

    var rootFolder = DriveApp.getFolderById(rootId);
    if (!rootFolder || rootFolder.isTrashed()) {
      rootFolder = findWADriveSyncRootFolder_();
    }
    if (!rootFolder) {
      return { updatedCount: 0, skippedCount: 0, errorCount: 0, remainingCount: 0, timedOut: false, durationMs: Date.now() - runStartedMs };
    }
    var filterSet = null;
    if (isScoped) {
      filterSet = {};
      for (var tg = 0; tg < targetGroups.length; tg++) {
        var normTg = normalizeDriveMatchKey_(targetGroups[tg]);
        if (normTg) {
          filterSet[normTg] = true;
          filterSet[normalizeDriveLooseGroupKey_(normTg)] = true;
        }
      }
    }

    var pathToUrl = {};
    var htmlFiles = [];
    var htmlGroupPrefixes = {};
    var seenFolderIds = {};
    var seenFileIds = {};
    var scanTimedOut = false;
    var groupMap = {
      rootId: rootId,
      rootName: rootName,
      indexFileId: '',
      groups: {}
    };

    var rootIndexFiles = rootFolder.getFilesByName('index.html');
    var bestRootIdxTs = -1;
    while (rootIndexFiles.hasNext()) {
      var rootIdxFile = rootIndexFiles.next();
      if (!rootIdxFile.isTrashed() && !seenFileIds[rootIdxFile.getId()]) {
        seenFileIds[rootIdxFile.getId()] = true;
        var rTs = 0;
        try { rTs = rootIdxFile.getLastUpdated().getTime(); } catch (_rtsErr) {}
        if (!pathToUrl['index.html'] || rTs > bestRootIdxTs) {
          pathToUrl['index.html'] = 'https://drive.google.com/file/d/' + rootIdxFile.getId() + '/view';
          groupMap.indexFileId = rootIdxFile.getId();
          bestRootIdxTs = rTs;
        }
        htmlGroupPrefixes[rootIdxFile.getId()] = '';
        htmlFiles.push(rootIdxFile);
      }
    }

    var groupFolders = rootFolder.getFolders();
    while (groupFolders.hasNext()) {
      if (Date.now() - runStartedMs >= MAX_SYNC_RUNTIME_MS) {
        scanTimedOut = true;
        Logger.log('WADriveSync_Linker: Runtime budget reached during DriveApp scan; stopping cleanly.');
        break;
      }
      var groupFolder = groupFolders.next();
      if (groupFolder.isTrashed()) {
        continue;
      }
      var groupFolderId = groupFolder.getId();
      if (seenFolderIds[groupFolderId]) {
        continue;
      }
      seenFolderIds[groupFolderId] = true;
      var groupName = groupFolder.getName();
      if (isIgnoredArchiveFolderName_(groupName)) {
        continue;
      }
      if (filterSet) {
        var gnNorm = normalizeDriveMatchKey_(groupName);
        var gnLoose = normalizeDriveLooseGroupKey_(groupName);
        if (!filterSet[gnNorm] && !filterSet[gnLoose]) continue;
      }
      if (!pathToUrl[groupName]) {
        pathToUrl[groupName] = 'https://drive.google.com/drive/folders/' + groupFolderId;
      }
      var groupKey = groupName.trim().toLowerCase();
      var msgFile = findNonTrashedFileByName_(groupFolder, 'messages.html');
      if (!groupMap.groups[groupKey] || (!groupMap.groups[groupKey].messagesFileId && msgFile)) {
        groupMap.groups[groupKey] = {
          name: groupName,
          folderId: groupFolderId,
          messagesFileId: msgFile ? msgFile.getId() : ''
        };
      }
      if (msgFile) {
        htmlGroupPrefixes[msgFile.getId()] = groupName;
      }
      indexFolderTreeWithIds_(groupFolder, groupName, pathToUrl, null, htmlFiles, seenFolderIds, seenFileIds);
    }

    if (!isScoped && !scanTimedOut) {
      saveGroupMapEverywhere_(cache, props, cacheScope, groupMap);
    }

    var fallbackLookup = buildDriveUrlLookupIndex_(pathToUrl);
    var fallbackSigBucket = buildGroupPathsBucket_(pathToUrl);
    var allFallbackIds = {};
    for (var fIdx = 0; fIdx < htmlFiles.length; fIdx++) {
      allFallbackIds[htmlFiles[fIdx].getId()] = true;
    }
    var orderedFallbackFiles = orderHtmlItemsForResume_(htmlFiles, resumeCursorId, function (f) {
      return f.getId();
    });
    var updatedCount = 0;
    var skippedCount = 0;
    var unchangedCheckedCount = 0;
    var errorCount = 0;
    var errorSample = [];
    var timedOut = scanTimedOut;
    var nextCursorId = '';
    var remainingCount = 0;

    for (var i = 0; i < orderedFallbackFiles.length; i++) {
      var curFile = orderedFallbackFiles[i];
      var curId = curFile.getId();
      if (Date.now() - runStartedMs >= MAX_SYNC_RUNTIME_MS) {
        timedOut = true;
        nextCursorId = curId;
        remainingCount = orderedFallbackFiles.length - i;
        Logger.log('WADriveSync_Linker: Reached safe runtime budget during DriveApp rewrite; checkpointing (' + remainingCount + ' file(s) remaining).');
        break;
      }
      try {
        var modStamp = '';
        try { modStamp = String(curFile.getLastUpdated().getTime()); } catch (_tsErr) {}
        var prefix = Object.prototype.hasOwnProperty.call(htmlGroupPrefixes, curId) ? htmlGroupPrefixes[curId] : '';
        var sig = computeGroupLinksSignatureFromBucket_(prefix, fallbackSigBucket);
        var prevFallback = linkState[curId];
        if (prevFallback && modStamp && prevFallback.m === modStamp && prevFallback.s === sig) {
          skippedCount++;
          continue;
        }
        if (rewriteHtmlFileLinks_(curFile, pathToUrl, fallbackLookup)) {
          updatedCount++;
          try { modStamp = String(curFile.getLastUpdated().getTime()); } catch (_tsErr2) {}
        } else {
          unchangedCheckedCount++;
        }
        linkState[curId] = { m: modStamp, s: sig };
        linkStateDirty = true;
      } catch (fbErr) {
        errorCount++;
        if (errorSample.length < 5) {
          errorSample.push(curId + ': ' + String(fbErr && fbErr.message ? fbErr.message : fbErr));
        }
      }
    }
    if (!isScoped) {
      saveLinkResumeCursor_(props, cacheScope, timedOut ? nextCursorId : '');
    }
    if (linkStateDirty) {
      saveLinkStateMap_(props, cacheScope, linkState, (isScoped || timedOut) ? null : allFallbackIds);
    }

    var fallbackDurationMs = Date.now() - runStartedMs;
    Logger.log(
      'WADriveSync_Linker (DriveApp, ' + fallbackDurationMs + 'ms): Indexed ' +
        Object.keys(pathToUrl).length +
        ' paths across ' +
        htmlFiles.length +
        ' HTML files; updated=' + updatedCount +
        ', skipped=' + skippedCount +
        ', verifiedNoChange=' + unchangedCheckedCount +
        ', errors=' + errorCount +
        (timedOut ? (', remaining=' + remainingCount + ' (checkpointed)') : '') +
        (errorSample.length ? (' | errorsSample=' + errorSample.join(' ; ')) : '') +
        '.'
    );
    return {
      updatedCount: updatedCount,
      skippedCount: skippedCount + unchangedCheckedCount,
      errorCount: errorCount,
      remainingCount: remainingCount,
      timedOut: timedOut,
      durationMs: fallbackDurationMs
    };
  } finally {
    try {
      lock.releaseLock();
    } catch (_lockErr) {}
  }
}

/**
 * Legacy entry-point alias preserved for existing deployments.
 */
function linkWADriveSyncFiles() {
  return syncDriveLinks();
}

/**
 * Creates a recurring 1-minute time-driven trigger for syncDriveLinks().
 */
function installWADriveSyncTrigger() {
  var triggers = ScriptApp.getProjectTriggers();
  for (var i = 0; i < triggers.length; i++) {
    var handler = triggers[i].getHandlerFunction();
    if (handler === 'syncDriveLinks' || handler === 'linkWADriveSyncFiles') {
      ScriptApp.deleteTrigger(triggers[i]);
    }
  }
  ScriptApp.newTrigger('syncDriveLinks')
    .timeBased()
    .everyMinutes(1)
    .create();
  Logger.log('WADriveSync_Linker: Installed 1-minute recurring trigger for syncDriveLinks().');
}

function getCacheScopeKey_() {
  var configuredId = getConfiguredRootFolderId_();
  return configuredId || 'auto';
}

function getOrBuildGroupMap_(cache, props, cacheScope, forceRefresh) {
  var mapKey = GROUP_MAP_CACHE_PREFIX + cacheScope;
  var propsKey = GROUP_MAP_PROPS_PREFIX + cacheScope;
  if (!forceRefresh) {
    var cachedRaw = cache.get(mapKey);
    if (cachedRaw) {
      try {
        return JSON.parse(cachedRaw);
      } catch (e) {}
    }
    try {
      var persistedRaw = props.getProperty(propsKey);
      if (persistedRaw) {
        var parsedProps = JSON.parse(persistedRaw);
        if (parsedProps && parsedProps.rootId && parsedProps.groups) {
          putCacheSafe_(cache, mapKey, persistedRaw, GROUP_MAP_CACHE_TTL_SEC);
          return parsedProps;
        }
      }
    } catch (e) {}
  }

  var rootInfo = getFastRootFolderInfo_(cache, props, cacheScope);
  if (!rootInfo || !rootInfo.id) {
    return null;
  }
  var rootId = rootInfo.id;
  var rootName = rootInfo.name || 'WADriveSync';

  // Fast Drive API v3 batch build (2 RPCs total regardless of group count)
  var level1 = listChildrenForParentsFast_([rootId]);
  if (level1 && level1[rootId]) {
    var fastData = {
      rootId: rootId,
      rootName: rootName,
      indexFileId: '',
      groups: {}
    };
    var groupFolderIds = [];
    var groupFolderMetaById = {};
    var rootItems = level1[rootId];
    var bestMapIdxMod = '';
    for (var r = 0; r < rootItems.length; r++) {
      var it = rootItems[r];
      if (!it.isFolder) {
        if (isIgnoredArchiveFileName_(it.name)) continue;
        if (it.name === 'index.html') {
          var itMod = it.modifiedTime || '';
          if (!fastData.indexFileId || (itMod && itMod > bestMapIdxMod)) {
            fastData.indexFileId = it.id;
            bestMapIdxMod = itMod;
          }
        }
        continue;
      }
      if (isIgnoredArchiveFolderName_(it.name)) continue;
      var keyLower = it.name.trim().toLowerCase();
      if (!fastData.groups[keyLower]) {
        fastData.groups[keyLower] = {
          name: it.name,
          folderId: it.id,
          messagesFileId: ''
        };
      }
      groupFolderIds.push(it.id);
      groupFolderMetaById[it.id] = keyLower;
    }
    if (groupFolderIds.length > 0) {
      var level2 = listChildrenForParentsFast_(groupFolderIds);
      if (level2) {
        var bestKidModByGroup = {};
        for (var gf = 0; gf < groupFolderIds.length; gf++) {
          var fId = groupFolderIds[gf];
          var kids = level2[fId] || [];
          var gKeyFast = groupFolderMetaById[fId];
          var bestKidMod = bestKidModByGroup[gKeyFast] || '';
          for (var c = 0; c < kids.length; c++) {
            if (!kids[c].isFolder && kids[c].name === 'messages.html') {
              var kidMod = kids[c].modifiedTime || '';
              if (!fastData.groups[gKeyFast].messagesFileId || (kidMod && kidMod > bestKidMod)) {
                fastData.groups[gKeyFast].folderId = fId;
                fastData.groups[gKeyFast].messagesFileId = kids[c].id;
                bestKidMod = kidMod;
                bestKidModByGroup[gKeyFast] = kidMod;
              }
            }
          }
        }
      }
    }
    saveGroupMapEverywhere_(cache, props, cacheScope, fastData);
    return fastData;
  }

  var rootFolder = DriveApp.getFolderById(rootId);
  var indexFile = findNonTrashedFileByName_(rootFolder, 'index.html');
  var data = {
    rootId: rootId,
    rootName: rootName,
    indexFileId: indexFile ? indexFile.getId() : '',
    groups: {}
  };
  var folders = rootFolder.getFolders();
  while (folders.hasNext()) {
    var folder = folders.next();
    if (folder.isTrashed()) {
      continue;
    }
    var gName = folder.getName();
    if (isIgnoredArchiveFolderName_(gName)) {
      continue;
    }
    var msgFile = findNonTrashedFileByName_(folder, 'messages.html');
    var gKey = gName.trim().toLowerCase();
    var existingEntry = data.groups[gKey];
    var newMsgId = msgFile ? msgFile.getId() : '';
    // Never overwrite a duplicate folder that has a real messages.html with an empty sibling folder!
    if (existingEntry && existingEntry.messagesFileId && !newMsgId) {
      continue;
    }
    if (existingEntry && existingEntry.messagesFileId && newMsgId) {
      try {
        var prevFile = getNonTrashedFileById_(existingEntry.messagesFileId);
        if (prevFile && prevFile.getLastUpdated().getTime() >= msgFile.getLastUpdated().getTime()) {
          continue;
        }
      } catch (_dupCmpErr) {}
    }
    data.groups[gKey] = {
      name: gName,
      folderId: folder.getId(),
      messagesFileId: newMsgId
    };
  }
  saveGroupMapEverywhere_(cache, props, cacheScope, data);
  return data;
}

function saveGroupMapEverywhere_(cache, props, cacheScope, data) {
  try {
    var serialized = JSON.stringify(data);
    putCacheSafe_(cache, GROUP_MAP_CACHE_PREFIX + cacheScope, serialized, GROUP_MAP_CACHE_TTL_SEC);
    if (props && serialized.length < 400000) {
      props.setProperty(GROUP_MAP_PROPS_PREFIX + cacheScope, serialized);
    }
  } catch (e) {}
}

function putCacheSafe_(cache, key, text, ttlSec) {
  try {
    if (text && Utilities.newBlob(text).getBytes().length < MAX_CACHE_CHUNK_BYTES) {
      cache.put(key, text, ttlSec);
    }
  } catch (e) {}
}

function putChunkedCache_(cache, key, text, ttlSec) {
  try {
    if (!text) return;
    var len = text.length;
    if (len <= 42000 && Utilities.newBlob(text).getBytes().length <= MAX_CACHE_CHUNK_BYTES) {
      var singleBatch = {};
      singleBatch[key + ':meta'] = '1';
      singleBatch[key + ':0'] = text;
      cache.putAll(singleBatch, ttlSec);
      return;
    }
    var chunks = [];
    var cursor = 0;
    var maxCharsPerSlice = 40000;
    while (cursor < len && chunks.length < MAX_CACHE_CHUNKS) {
      var end = Math.min(len, cursor + maxCharsPerSlice);
      var piece = text.substring(cursor, end);
      while (piece.length > 1000 && Utilities.newBlob(piece).getBytes().length > MAX_CACHE_CHUNK_BYTES) {
        end = cursor + Math.floor((end - cursor) * 0.8);
        piece = text.substring(cursor, end);
      }
      chunks.push(piece);
      cursor = end;
    }
    if (cursor < len) return;
    var batch = {};
    batch[key + ':meta'] = String(chunks.length);
    for (var i = 0; i < chunks.length; i++) {
      batch[key + ':' + i] = chunks[i];
    }
    cache.putAll(batch, ttlSec);
  } catch (e) {}
}

function getChunkedCache_(cache, key) {
  try {
    var meta = cache.get(key + ':meta');
    if (!meta) return null;
    var count = parseInt(meta, 10);
    if (!count || count < 1 || count > MAX_CACHE_CHUNKS) return null;
    var keys = [];
    for (var i = 0; i < count; i++) {
      keys.push(key + ':' + i);
    }
    var map = cache.getAll(keys);
    var out = '';
    for (var j = 0; j < count; j++) {
      var part = map[keys[j]];
      if (part === undefined || part === null) return null;
      out += part;
    }
    return out;
  } catch (e) {
    return null;
  }
}

function lookupGroupMapEntry_(groupMapData, requestedGroup) {
  if (!groupMapData || !groupMapData.groups) {
    return null;
  }
  var key = String(requestedGroup || '').trim().toLowerCase();
  if (Object.prototype.hasOwnProperty.call(groupMapData.groups, key)) {
    return groupMapData.groups[key];
  }
  var normTarget = normalizeDriveMatchKey_(requestedGroup);
  var keys = Object.keys(groupMapData.groups);
  for (var i = 0; i < keys.length; i++) {
    if (normalizeDriveMatchKey_(groupMapData.groups[keys[i]].name) === normTarget) {
      return groupMapData.groups[keys[i]];
    }
  }
  return null;
}

var _cachedWebAppBaseUrl = null;
function getWebAppBaseUrl_() {
  if (_cachedWebAppBaseUrl !== null) return _cachedWebAppBaseUrl;
  try {
    _cachedWebAppBaseUrl = ScriptApp.getService().getUrl() || '';
    return _cachedWebAppBaseUrl;
  } catch (e) {
    return '';
  }
}

function buildErrorViewPayload_(title, message, backUrl, kind, groupFolder) {
  var safeTitle = escapeHtmlAttr_(title);
  var safeMsg = escapeHtmlAttr_(message);
  var backHref = backUrl ? escapeHtmlAttr_(backUrl) : '#';
  var backArrowSvg = '<svg viewBox="0 0 24 24" width="15" height="15" aria-hidden="true" style="vertical-align:middle;flex-shrink:0;"><path d="M20 11H7.83l5.59-5.59L12 4l-8 8 8 8 1.41-1.41L7.83 13H20v-2z" fill="currentColor"/></svg>';
  var backHtml = '<p style="margin:14px 0 0 0;"><a class="back-link wa-err-back" href="' + backHref + '">' + backArrowSvg + '<span>Back to All Groups</span></a></p>';
  var errCss =
    ':root{--bg:#f5f5f7;--card:#ffffff;--border:transparent;--text:#111827;--muted:#5f6368;--accent:#1a73e8;--accent-soft:rgba(26,115,232,0.12);--accent-border:transparent;}' +
    '@media (prefers-color-scheme:dark){:root:not([data-theme="light"]){--bg:#000000;--card:#121212;--border:transparent;--text:#f2f2f7;--muted:#9ca3af;--accent:#60a5fa;--accent-soft:rgba(96,165,250,0.16);--accent-border:transparent;}}' +
    'html[data-theme="dark"]{--bg:#000000;--card:#121212;--border:transparent;--text:#f2f2f7;--muted:#9ca3af;--accent:#60a5fa;--accent-soft:rgba(96,165,250,0.16);--accent-border:transparent;color-scheme:dark;}' +
    'html[data-theme="light"]{--bg:#f5f5f7;--card:#ffffff;--border:transparent;--text:#111827;--muted:#5f6368;--accent:#1a73e8;--accent-soft:rgba(26,115,232,0.12);--accent-border:transparent;color-scheme:light;}' +
    '#wa-theme-btn{display:none !important;}' +
    'body{margin:0;padding:18px 14px;background:var(--bg);color:var(--text);font-family:-apple-system,BlinkMacSystemFont,"Segoe UI",Roboto,"Helvetica Neue",Arial,sans-serif,"Apple Color Emoji","Segoe UI Emoji","Noto Color Emoji";line-height:1.5;}' +
    '.container.wa-err-card{max-width:560px;margin:16px auto;background:var(--card);border:none;outline:none;border-radius:18px;padding:18px 20px;box-sizing:border-box;box-shadow:0 4px 18px rgba(0,0,0,0.10);}' +
    '.wa-err-pill{display:inline-flex;align-items:center;padding:3px 10px;border-radius:999px;background:var(--accent-soft);border:none;color:var(--accent);font-size:0.72rem;font-weight:700;letter-spacing:0.01em;margin-bottom:8px;}' +
    '.wa-err-card h2{margin:0 0 6px 0;font-size:1.08rem;font-weight:700;color:var(--text);}' +
    '.wa-err-card p{margin:0;font-size:0.9rem;color:var(--muted);overflow-wrap:anywhere;}' +
    '.wa-err-back{display:inline-flex;align-items:center;gap:6px;padding:8px 15px;border-radius:999px;background:var(--accent-soft);border:none;outline:none;color:var(--accent);font-size:0.84rem;font-weight:600;text-decoration:none;}' +
    '.wa-err-back:hover{background:var(--bg);}';
  return {
    ok: false,
    kind: kind || 'error',
    groupFolder: groupFolder || '',
    title: title,
    styleCss: errCss,
    bodyHtml: '<div class="container wa-err-card"><div class="wa-err-pill">WADriveSync Viewer</div><h2>' + safeTitle + '</h2><p>' + safeMsg + '</p>' + backHtml + '</div>'
  };
}

function extractHtmlDocumentParts_(html, fallbackTitle) {
  var str = String(html || '');
  var title = fallbackTitle || 'WADriveSync';
  var titleMatch = str.match(/<title[^>]*>([\s\S]*?)<\/title>/i);
  if (titleMatch && titleMatch[1]) {
    title = decodeHtmlEntities_(titleMatch[1].replace(/\s+/g, ' ').trim());
  }

  var themeMode = '';
  var htmlTagMatch = str.match(/<html\b[^>]*>/i);
  if (htmlTagMatch && htmlTagMatch[0]) {
    var tmMatch = htmlTagMatch[0].match(/\bdata-theme-mode\s*=\s*(?:"([^"]*)"|'([^']*)')/i);
    var rawTm = tmMatch ? String(tmMatch[1] !== undefined ? tmMatch[1] : tmMatch[2]).trim().toLowerCase() : '';
    if (rawTm === 'dark' || rawTm === 'light') {
      themeMode = rawTm;
    }
  }

  var styles = [];
  var styleRegex = /<style[^>]*>([\s\S]*?)<\/style>/gi;
  var m;
  while ((m = styleRegex.exec(str)) !== null) {
    if (m[1]) styles.push(String(m[1]).replace(/<\/style/gi, '<\\/style'));
  }

  var bodyMatch = str.match(/<body[^>]*>([\s\S]*?)<\/body>/i);
  var bodyContent = bodyMatch
    ? bodyMatch[1]
    : str.replace(/<!doctype[^>]*>/gi, '')
        .replace(/<head\b[^>]*>[\s\S]*?<\/head>/gi, '')
        .replace(/<\/?(?:html|body)[^>]*>/gi, '');
  bodyContent = bodyContent.replace(/<script\b[^>]*>[\s\S]*?<\/script>/gi, '').trim();

  return {
    title: title,
    themeMode: themeMode,
    styleCss: styles.join('\n'),
    bodyHtml: bodyContent
  };
}

function serializeSafeInlineJson_(obj) {
  return JSON.stringify(obj)
    .replace(/</g, String.fromCharCode(92) + 'u003c')
    .replace(/>/g, String.fromCharCode(92) + 'u003e');
}

function assembleWebAppHtmlOutput_(viewPayload, baseUrl) {
  var safeTitle = escapeHtmlAttr_(viewPayload.title || 'WADriveSync');
  var rawThemeMode = (viewPayload && viewPayload.themeMode) ? String(viewPayload.themeMode).trim().toLowerCase() : '';
  var themeModeAttr = (rawThemeMode === 'dark' || rawThemeMode === 'light')
    ? (' data-theme-mode="' + rawThemeMode + '"')
    : '';
  var spaChromeCss =
    '#wa-spa-progress{position:fixed;top:0;left:0;right:0;height:3px;' +
    'background:linear-gradient(90deg,var(--accent,#1a73e8),var(--accent-btn,#2563eb));box-shadow:0 1px 6px var(--accent-soft,rgba(26,115,232,0.22));transform-origin:0 50%;' +
    'transform:scaleX(0);opacity:0;transition:transform 0.25s ease,opacity 0.2s ease;' +
    'z-index:10000;pointer-events:none;}' +
    '#wa-spa-progress.active{opacity:1;transform:scaleX(0.78);}' +
    '#wa-spa-progress.done{opacity:0;transform:scaleX(1);}' +
    '#wa-spa-loading-pill{display:none !important;visibility:hidden !important;opacity:0 !important;pointer-events:none !important;}' +
    '#wa-spa-root{border:none;outline:none;box-sizing:border-box;transition:opacity 0.14s ease;}' +
    '#wa-spa-root.wa-loading{opacity:0.72;pointer-events:none;}' +
    'html.in-gas-frame:not([data-theme-mode]){color-scheme:light dark;}' +
    'html.in-gas-frame,html.in-gas-frame body,#wa-spa-root{touch-action:pan-x pan-y !important;-webkit-text-size-adjust:100% !important;text-size-adjust:100% !important;}' +
    'html.in-gas-frame,html.in-gas-frame body{width:100%;height:100%;margin:0;padding:0;overflow:hidden;overscroll-behavior:none;background:var(--bg,#f5f5f7);color:var(--text,#111827);}' +
    'html.in-gas-frame .group-list,html.in-gas-frame .messages{scrollbar-width:thin;scrollbar-color:var(--accent-border,rgba(26,115,232,0.32)) transparent;touch-action:pan-y !important;}' +
    'html.in-gas-frame #media-lightbox .media-lightbox-stage{touch-action:pan-y !important;}' +
    'html.in-gas-frame .media-album-strip{touch-action:pan-x pan-y !important;}' +
    'html.in-gas-frame .top-chrome,html.in-gas-frame header.index-header,html.in-gas-frame #media-lightbox{touch-action:none !important;}' +
    'html.in-gas-frame a,html.in-gas-frame button,html.in-gas-frame [role="button"],html.in-gas-frame label,html.in-gas-frame summary{touch-action:manipulation !important;}' +
    'html.in-gas-frame input,html.in-gas-frame textarea,html.in-gas-frame select{font-size:16px !important;touch-action:manipulation !important;}' +
    '#wa-spa-root[data-view-kind="index"],#wa-spa-root[data-view-kind="group"]{position:fixed;inset:0;width:100%;height:100%;top:0;right:0;bottom:0;left:0;display:flex;flex-direction:column;overflow:hidden;min-height:0;padding:0 !important;background:var(--bg,#f5f7f6);color:var(--text,#161d1a);}' +
    '#wa-spa-root[data-view-kind="index"] > .container:not(.index-shell),#wa-spa-root[data-view-kind="group"] > .container:not(.chat-shell){flex:1 1 auto;overflow-y:auto;-webkit-overflow-scrolling:touch;overscroll-behavior-y:contain;min-height:0;padding:12px !important;}' +
    'html.in-gas-frame .container.index-shell,html.in-gas-frame .container.chat-shell{padding-top:0 !important;flex:1 1 auto;display:flex;flex-direction:column;min-height:0;height:100% !important;max-height:100% !important;width:100% !important;margin:0 auto !important;}' +
    '@media (min-width:820px){html.in-gas-frame .container.index-shell,html.in-gas-frame .container.chat-shell{max-width:920px !important;padding-left:24px !important;padding-right:24px !important;}}' +
    'html.in-gas-frame .index-view-shell,html.in-gas-frame .chat-view-shell{display:flex;flex-direction:column;flex:1 1 auto;min-height:0;height:100%;width:100%;overflow:hidden;}' +
    'html.in-gas-frame header.index-header{margin-top:0 !important;padding-top:10px !important;background:var(--bg) !important;-webkit-transform:translateZ(0);transform:translateZ(0);-webkit-backface-visibility:hidden;backface-visibility:hidden;isolation:isolate;}' +
    'html.in-gas-frame .top-chrome{padding-top:4px !important;background:var(--bg) !important;-webkit-transform:translateZ(0);transform:translateZ(0);-webkit-backface-visibility:hidden;backface-visibility:hidden;isolation:isolate;}' +
    'html.in-gas-frame .sticky-header{display:flex;align-items:center;gap:8px;min-height:42px;padding:4px 0 6px 0 !important;margin-bottom:0 !important;overflow:hidden;background:var(--bg) !important;backdrop-filter:none !important;-webkit-backdrop-filter:none !important;}' +
    'html.in-gas-frame .sticky-header .back-link{flex:0 0 auto;display:inline-flex;align-items:center;}' +
    'html.in-gas-frame .sticky-header h1{flex:1 1 0%;min-width:0;unicode-bidi:plaintext;text-align:left;margin:0;}' +
    'html.in-gas-frame .header-actions{display:inline-flex;align-items:center;gap:6px;flex:0 0 auto;}' +
    'html.in-gas-frame main.messages{gap:5px !important;padding:8px 10px 20px 10px !important;background-color:var(--bg,#f5f5f7);background-image:none !important;}' +
    'html.in-gas-frame .group-card{border-radius:14px !important;transition:transform .14s ease,box-shadow .16s ease,border-color .16s ease !important;box-shadow:0 1px 3px rgba(0,0,0,.06) !important;}' +
    'html.in-gas-frame .group-card:active{transform:scale(.992) !important;}' +
    'html.in-gas-frame .message-card{border-radius:14px !important;box-shadow:0 1px 2px rgba(0,0,0,.07) !important;padding:5px 9px !important;font-size:0.84rem !important;line-height:1.34 !important;max-width:84% !important;}' +
    'html.in-gas-frame .message-card.self{box-shadow:0 1px 3px rgba(0,0,0,.10) !important;}' +
    'html.in-gas-frame .message-header{gap:6px !important;margin-bottom:2px !important;}' +
    'html.in-gas-frame .sender{font-size:0.78rem !important;}' +
    'html.in-gas-frame .timestamp{font-size:0.66rem !important;}' +
    'html.in-gas-frame .date-divider{margin:4px 0 2px 0 !important;}' +
    'html.in-gas-frame .date-divider span{border-radius:999px !important;font-size:0.66rem !important;padding:2px 10px !important;box-shadow:0 1px 2px rgba(0,0,0,.06) !important;}' +
    'html.in-gas-frame .sticky-header .back-link,html.in-gas-frame .header-actions button,html.in-gas-frame #wa-theme-btn{border-radius:999px !important;}' +
    'html.in-gas-frame .wa-mention{display:inline;padding:0 4px;border-radius:5px;background:var(--accent-soft);color:var(--accent);font-weight:600;}' +
    'html.in-gas-frame .filter-search-input::-webkit-search-cancel-button,html.in-gas-frame .filter-search-input::-webkit-search-decoration{-webkit-appearance:none;appearance:none;display:none;}' +
    'html.in-gas-frame .filter-clear-btn{width:26px;height:26px;right:6px;top:50%;transform:translateY(-50%);padding:0;margin:0;box-sizing:border-box;-webkit-appearance:none;appearance:none;line-height:0;display:inline-flex;align-items:center;justify-content:center;}' +
    'html.in-gas-frame *{box-sizing:border-box;}' +
    'html.in-gas-frame .message-body,html.in-gas-frame .quote-text,html.in-gas-frame .wa-contact-title,html.in-gas-frame .wa-contact-sub,html.in-gas-frame .group-name,html.in-gas-frame .preview-text{overflow-wrap:anywhere;word-break:break-word;}' +
    'html.in-gas-frame .wa-contact-actions,html.in-gas-frame .doc-actions,html.in-gas-frame .filter-chips{flex-wrap:wrap;}';

  var initialPayloadJson = serializeSafeInlineJson_(viewPayload);
  var escapedBaseUrl = serializeSafeInlineJson_(baseUrl || '');
  var noZoomViewport = 'width=device-width, initial-scale=1.0, minimum-scale=1.0, maximum-scale=1.0, user-scalable=no, viewport-fit=cover';

  var runtimeBundle = loadDriveGasRuntime_();
  var runtimeMetaTag = '<script type="text/javascript">window.__WA_SCRIPT_VERSION=' + serializeSafeInlineJson_(SCRIPT_VERSION) + ';window.__WA_RUNTIME_VERSION=' + serializeSafeInlineJson_(runtimeBundle.version || '') + ';</script>';
  var runtimeCssTag = runtimeBundle.extraCss ? ('<style id="wa-gas-runtime-css">' + runtimeBundle.extraCss + '</style>') : '';
  var runtimeJsTag = runtimeBundle.extraJs ? ('<script id="wa-gas-runtime-js" type="text/javascript">\n' + runtimeBundle.extraJs + '\n</script>') : '';

  var fullHtml =
    '<!DOCTYPE html><html lang="en" class="in-gas-frame"' + themeModeAttr + '><head><meta charset="UTF-8">' +
    '<meta name="viewport" content="' + noZoomViewport + '">' +
    '<link rel="preconnect" href="https://lh3.googleusercontent.com" crossorigin>' +
    '<link rel="dns-prefetch" href="https://drive.google.com">' +
    '<title>' + safeTitle + '</title>' +
    '<style id="wa-spa-style">' + (viewPayload.styleCss || '') + '</style>' +
    '<style id="wa-spa-chrome-style">' + spaChromeCss + '</style>' +
    runtimeCssTag +
    runtimeMetaTag +
    '</head><body>' +
    '<div id="wa-spa-progress" aria-hidden="true"></div>' +
    '<div id="wa-spa-loading-pill" role="status" aria-hidden="true">Loading view...</div>' +
    '<div id="wa-spa-root" data-view-kind="' + escapeHtmlAttr_(viewPayload.kind || 'index') + '" data-group-folder="' + escapeHtmlAttr_(viewPayload.groupFolder || '') + '">' +
    (viewPayload.bodyHtml || '') +
    '</div>' +
    '<script type="text/javascript">\n' +
    getSharedWebAppRuntimeJs_(initialPayloadJson, escapedBaseUrl) + '\n' +
    '</script>' + runtimeJsTag + '</body></html>';

  return HtmlService.createHtmlOutput(fullHtml)
    .setTitle(viewPayload.title || 'WADriveSync')
    .addMetaTag('viewport', noZoomViewport)
    .setXFrameOptionsMode(HtmlService.XFrameOptionsMode.ALLOWALL);
}

function loadDriveGasRuntime_() {
  var empty = { version: '', extraCss: '', extraJs: '' };
  try {
    var cache = CacheService.getScriptCache();
    var cached = cache ? cache.get('wa_gas_runtime_v2') : null;
    if (cached) {
      var parsedCache = JSON.parse(cached);
      if (parsedCache && typeof parsedCache === 'object') return parsedCache;
    }
    var props = PropertiesService.getScriptProperties();
    var rtFile = null;
    var cachedId = props ? String(props.getProperty('wa_gas_runtime_file_id') || '').trim() : '';
    if (cachedId) {
      try {
        var f = DriveApp.getFileById(cachedId);
        if (f && !f.isTrashed() && f.getName() === '_wa_gas_runtime.json') rtFile = f;
      } catch (_idErr) {}
    }
    if (!rtFile) {
      var rootFolder = findWADriveSyncRootFolder_(false);
      if (!rootFolder) return empty;
      rtFile = findNonTrashedFileByName_(rootFolder, '_wa_gas_runtime.json');
      if (rtFile && props) {
        try { props.setProperty('wa_gas_runtime_file_id', rtFile.getId()); } catch (_pErr) {}
      }
    }
    if (!rtFile) return empty;
    var raw = rtFile.getBlob().getDataAsString('UTF-8');
    if (!raw || raw.length > 65000) return empty;
    var parsed = JSON.parse(raw);
    var result = {
      version: String((parsed && parsed.version) || ''),
      extraCss: String((parsed && parsed.extraCss) || ''),
      extraJs: String((parsed && parsed.extraJs) || '')
    };
    if (cache) cache.put('wa_gas_runtime_v2', JSON.stringify(result), 120);
    return result;
  } catch (_rtErr) {
    return empty;
  }
}

function getSharedWebAppRuntimeJs_(initialPayloadJson, baseUrlJson) {
  return (
    'window.__WA_INITIAL_VIEW=' + initialPayloadJson + ';\n' +
    'window.__WA_BASE_URL=' + baseUrlJson + ';\n' +
    'try{var __tm=window.__WA_INITIAL_VIEW&&window.__WA_INITIAL_VIEW.themeMode;if(__tm==="dark"||__tm==="light"){document.documentElement.setAttribute("data-theme-mode",__tm);}else{document.documentElement.removeAttribute("data-theme-mode");}}catch(_tmErr){}\n' +
    "function isDriveOriginOrReferrer() {\n      var host = (window.location && window.location.hostname ? window.location.hostname : '').toLowerCase();\n      var href = (window.location && window.location.href ? window.location.href : '').toLowerCase();\n      var ref = (document.referrer || '').toLowerCase();\n      var haystacks = [host, href, ref];\n      if (window.location && window.location.ancestorOrigins) {\n          for (var j = 0; j < window.location.ancestorOrigins.length; j++) {\n              haystacks.push(String(window.location.ancestorOrigins[j] || '').toLowerCase());\n          }\n      }\n      for (var i = 0; i < haystacks.length; i++) {\n          var s = haystacks[i];\n          if (!s) continue;\n          if (s.indexOf('drive.google.com') !== -1 ||\n              s.indexOf('docs.google.com') !== -1 ||\n              s.indexOf('script.google.com') !== -1 ||\n              s.indexOf('script.googleusercontent.com') !== -1 ||\n              s.indexOf('googleusercontent.com') !== -1 ||\n              s.indexOf('drive-usercontent.com') !== -1) {\n              return true;\n          }\n      }\n      return false;\n  }\n  var isLocalMode = !window.WADriveBridge && (location.protocol === 'file:' || (location.hostname.indexOf('drive.google.com') === -1 && location.hostname.indexOf('googleusercontent.com') === -1 && !isDriveOriginOrReferrer()));\n  function isLocalFileMode() {\n      return isLocalMode;\n  }\n  function encodeLocalPathSegments(rawPath, addTrailingSlash) {\n      if (!rawPath) return '';\n      var parts = String(rawPath).split('/');\n      var encoded = [];\n      for (var i = 0; i < parts.length; i++) {\n          var part = parts[i];\n          if (part && part !== '.' && part !== '..') {\n              encoded.push(encodeURIComponent(part));\n          }\n      }\n      var joined = encoded.join('/');\n      if (addTrailingSlash && joined && joined.charAt(joined.length - 1) !== '/') {\n          joined += '/';\n      }\n      return joined;\n  }\n  function extractDriveIdFromLink(url) {\n      if (!url || url === '#') return '';\n      var m1 = String(url).match(/\\/file\\/d\\/([a-zA-Z0-9_-]+)/);\n      if (m1 && m1[1]) return m1[1];\n      var m2 = String(url).match(/[?&]id=([a-zA-Z0-9_-]+)/);\n      if (m2 && m2[1]) return m2[1];\n      return '';\n  }\n  function applyThumbFallback(img) {\n      if (!img) return;\n      var step = parseInt(img.getAttribute('data-fallback-step') || '0', 10) || 0;\n      if (isLocalMode || window.WADriveBridge) {\n          if (img.getAttribute('data-fallback-applied') === '1') return;\n          var localPath = img.getAttribute('data-local-path') || '';\n          var fallbackSrc = encodeLocalPathSegments(localPath, false);\n          if (!fallbackSrc) return;\n          img.setAttribute('data-fallback-step', '1');\n          img.setAttribute('data-fallback-applied', '1');\n          img.setAttribute('src', fallbackSrc);\n          return;\n      }\n      var parentLink = img.closest ? img.closest('a.media-thumb-link') : null;\n      var linkHref = parentLink ? (parentLink.getAttribute('data-drive-href') || parentLink.getAttribute('href') || '') : '';\n      var fileId = extractDriveIdFromLink(linkHref);\n      if (fileId) {\n          if (step === 0) {\n              img.setAttribute('data-fallback-step', '1');\n              img.setAttribute('src', 'https://drive.google.com/thumbnail?id=' + encodeURIComponent(fileId) + '&sz=w1000');\n              return;\n          }\n          if (step === 1) {\n              img.setAttribute('data-fallback-step', '2');\n              img.setAttribute('src', 'https://drive.google.com/uc?export=view&id=' + encodeURIComponent(fileId));\n              return;\n          }\n      }\n      var embeddedThumb = (img.getAttribute('data-thumb-src') || '').trim();\n      if (embeddedThumb && img.getAttribute('src') !== embeddedThumb) {\n          img.setAttribute('data-fallback-step', '3');\n          img.setAttribute('src', embeddedThumb);\n      }\n  }\n  function hydrateDriveInlineImages() {\n      if (isLocalMode || window.WADriveBridge) return;\n      var imgs = document.querySelectorAll('img.media-thumb-img');\n      for (var h = 0; h < imgs.length; h++) {\n          (function(img) {\n              if (!img._waDriveImgBound) {\n                  img._waDriveImgBound = true;\n                  img.addEventListener('error', function() { applyThumbFallback(img); });\n              }\n              var curSrc = (img.getAttribute('src') || '').trim();\n              if (curSrc && curSrc.indexOf('data:') === 0 && !img.getAttribute('data-thumb-src')) {\n                  img.setAttribute('data-thumb-src', curSrc);\n                  return;\n              }\n              if (!curSrc || (curSrc.indexOf('data:') !== 0 && curSrc.indexOf('https://') !== 0 && curSrc.indexOf('http://') !== 0)) {\n                  var parentLink = img.closest ? img.closest('a.media-thumb-link') : null;\n                  var linkHref = parentLink ? (parentLink.getAttribute('data-drive-href') || parentLink.getAttribute('href') || '') : '';\n                  var fileId = extractDriveIdFromLink(linkHref);\n                  if (fileId) {\n                      img.setAttribute('src', 'https://lh3.googleusercontent.com/d/' + encodeURIComponent(fileId) + '=w1000');\n                  }\n              } else if (img.complete && img.naturalWidth === 0) {\n                  applyThumbFallback(img);\n              }\n          })(imgs[h]);\n      }\n  }\n  function applyLocalFileMode() {\n      var allThumbs = document.querySelectorAll('img.media-thumb-img');\n      for (var t = 0; t < allThumbs.length; t++) {\n          var thumbSrc = (allThumbs[t].getAttribute('src') || '').trim();\n          if (thumbSrc && thumbSrc.indexOf('data:') === 0 && !allThumbs[t].getAttribute('data-thumb-src')) {\n              allThumbs[t].setAttribute('data-thumb-src', thumbSrc);\n          }\n      }\n      hydrateDriveInlineImages();\n      if (!isLocalMode) return;\n      if (window.WADriveBridge) return;\n      var backLinks = document.querySelectorAll('a.back-link');\n      for (var i = 0; i < backLinks.length; i++) {\n          backLinks[i].setAttribute('href', '../index.html');\n          backLinks[i].removeAttribute('target');\n      }\n      var groupCards = document.querySelectorAll('a.group-card[data-drive-path]');\n      for (var i = 0; i < groupCards.length; i++) {\n          var drivePath = groupCards[i].getAttribute('data-drive-path') || '';\n          var encodedGroupHref = encodeLocalPathSegments(drivePath, false);\n          if (encodedGroupHref) {\n              groupCards[i].setAttribute('href', './' + encodedGroupHref);\n              groupCards[i].removeAttribute('target');\n          }\n      }\n      var localLinks = document.querySelectorAll('a[data-local-path]');\n      for (var i = 0; i < localLinks.length; i++) {\n          var link = localLinks[i];\n          var prevHref = (link.getAttribute('href') || '').trim();\n          if (prevHref && prevHref.indexOf('https://') === 0 && !link.getAttribute('data-drive-href')) {\n              link.setAttribute('data-drive-href', prevHref);\n          }\n          var localPath = link.getAttribute('data-local-path') || '';\n          var isFolder = !!(link.classList && link.classList.contains('media-folder-btn'));\n          var encodedLocalHref = encodeLocalPathSegments(localPath, isFolder);\n          if (encodedLocalHref) {\n              link.setAttribute('href', encodedLocalHref);\n              link.removeAttribute('target');\n          }\n      }\n      var thumbs = document.querySelectorAll('img.media-thumb-img[data-local-path]');\n      for (var i = 0; i < thumbs.length; i++) {\n          (function(img) {\n              img.addEventListener('error', function() {\n                  applyThumbFallback(img);\n              });\n              var rawSrc = (img.getAttribute('src') || '').trim();\n              if (!rawSrc || rawSrc.indexOf('https://') === 0 || (img.complete && img.naturalWidth === 0)) {\n                  applyThumbFallback(img);\n              }\n          })(thumbs[i]);\n      }\n  }\n  applyLocalFileMode();\n(function initMediaLightbox() {\n      if (window.__waMediaLightboxInit) return;\n      window.__waMediaLightboxInit = true;\n  \n      function lbClosest(node, selector) {\n          if (!node) return null;\n          var el = node.nodeType === 1 ? node : node.parentElement;\n          return (el && typeof el.closest === 'function') ? el.closest(selector) : null;\n      }\n  \n      function getLightboxEls() {\n          return {\n              modal: document.getElementById('media-lightbox'),\n              titleEl: document.getElementById('media-lightbox-title'),\n              stageEl: document.getElementById('media-lightbox-stage'),\n              actionsEl: document.getElementById('media-lightbox-actions')\n          };\n      }\n  \n      function extractDriveFileId(url) {\n          if (!url || url === '#') return '';\n          var m1 = String(url).match(/\\/file\\/d\\/([a-zA-Z0-9_-]+)/);\n          if (m1 && m1[1]) return m1[1];\n          var m2 = String(url).match(/[?&]id=([a-zA-Z0-9_-]+)/);\n          if (m2 && m2[1]) return m2[1];\n          return '';\n      }\n  \n      function inferMediaKind(rawKind, localPath) {\n          var k = (rawKind || '').toLowerCase();\n          if (k === 'videos' || k === 'video') return 'video';\n          if (k === 'voicemails' || k === 'audio') return 'audio';\n          if (k === 'images' || k === 'stickers' || k === 'image') return 'image';\n          if (k === 'documents' || k === 'document') return 'document';\n          var p = (localPath || '').toLowerCase();\n          if (/\\.(mp4|3gp|mkv|mov|webm)(?:$|[?#])/.test(p)) return 'video';\n          if (/\\.(opus|mp3|m4a|aac|ogg|wav)(?:$|[?#])/.test(p)) return 'audio';\n          if (/\\.(jpg|jpeg|png|gif|webp)(?:$|[?#])/.test(p)) return 'image';\n          return 'document';\n      }\n  \n      function clearChildren(el) {\n          if (!el) return;\n          while (el.firstChild) {\n              el.removeChild(el.firstChild);\n          }\n      }\n  \n      function addActionButton(label, href, openNewTab, isPrimary) {\n          var els = getLightboxEls();\n          if (!els.actionsEl) return;\n          var a = document.createElement('a');\n          a.className = isPrimary ? 'media-lightbox-btn' : 'media-lightbox-btn secondary';\n          a.textContent = label;\n          a.setAttribute('href', href);\n          if (openNewTab) {\n              a.setAttribute('target', '_blank');\n              a.setAttribute('rel', 'noopener noreferrer');\n          }\n          els.actionsEl.appendChild(a);\n      }\n  \n      var activeAlbumLinks = [];\n      var activeAlbumIndex = -1;\n  \n      function closeLightbox() {\n          var els = getLightboxEls();\n          activeAlbumLinks = [];\n          activeAlbumIndex = -1;\n          if (!els.modal) return;\n          els.modal.setAttribute('hidden', '');\n          clearChildren(els.stageEl);\n          clearChildren(els.actionsEl);\n      }\n  \n      function openLightbox(titleText) {\n          var els = getLightboxEls();\n          if (!els.modal || !els.stageEl || !els.actionsEl) return;\n          clearChildren(els.stageEl);\n          clearChildren(els.actionsEl);\n          if (els.titleEl) {\n              els.titleEl.textContent = titleText || 'Media Preview';\n          }\n          els.modal.removeAttribute('hidden');\n      }\n  \n      function openThumbLinkInLightbox(thumbLink, albumList, albumIdx) {\n          if (!thumbLink) return;\n          activeAlbumLinks = albumList || [];\n          activeAlbumIndex = typeof albumIdx === 'number' ? albumIdx : -1;\n          var thumbImg = thumbLink.querySelector('img.media-thumb-img');\n          var embeddedThumb = thumbImg\n              ? ((thumbImg.getAttribute('data-thumb-src') || thumbImg.getAttribute('src') || '').trim())\n              : '';\n          var localPath = thumbLink.getAttribute('data-local-path') || '';\n          var encodedLocal = encodeLocalPathSegments(localPath, false);\n          var rawHref = thumbLink.getAttribute('data-drive-href') || thumbLink.getAttribute('href') || '';\n          var baseTitle = (thumbImg && thumbImg.getAttribute('alt')) ||\n              (localPath ? localPath.split('/').pop() : 'Photo');\n          var title = (activeAlbumLinks.length > 1 && activeAlbumIndex >= 0)\n              ? ('Photo ' + (activeAlbumIndex + 1) + ' / ' + activeAlbumLinks.length + ' · ' + baseTitle)\n              : baseTitle;\n          if (!isLocalMode && !window.WADriveBridge) {\n              var fileId = extractDriveFileId(rawHref);\n              var driveImgSrc = fileId\n                  ? ('https://lh3.googleusercontent.com/d/' + encodeURIComponent(fileId))\n                  : '';\n              var driveViewHref = fileId\n                  ? ('https://drive.google.com/file/d/' + encodeURIComponent(fileId) + '/view')\n                  : rawHref;\n              renderImageLightbox(driveImgSrc, embeddedThumb, title, driveViewHref, true);\n          } else {\n              renderImageLightbox(encodedLocal, embeddedThumb, title, encodedLocal, false);\n          }\n          var els = getLightboxEls();\n          if (els.actionsEl && activeAlbumLinks.length > 1 && activeAlbumIndex >= 0) {\n              var prevBtn = document.createElement('button');\n              prevBtn.type = 'button';\n              prevBtn.className = 'media-lightbox-btn secondary';\n              prevBtn.textContent = 'Prev';\n              prevBtn.disabled = activeAlbumIndex <= 0;\n              prevBtn.addEventListener('click', function() {\n                  if (activeAlbumIndex > 0) openThumbLinkInLightbox(activeAlbumLinks[activeAlbumIndex - 1], activeAlbumLinks, activeAlbumIndex - 1);\n              });\n              var nextBtn = document.createElement('button');\n              nextBtn.type = 'button';\n              nextBtn.className = 'media-lightbox-btn secondary';\n              nextBtn.textContent = 'Next';\n              nextBtn.disabled = activeAlbumIndex >= activeAlbumLinks.length - 1;\n              nextBtn.addEventListener('click', function() {\n                  if (activeAlbumIndex < activeAlbumLinks.length - 1) openThumbLinkInLightbox(activeAlbumLinks[activeAlbumIndex + 1], activeAlbumLinks, activeAlbumIndex + 1);\n              });\n              els.actionsEl.insertBefore(nextBtn, els.actionsEl.firstChild);\n              els.actionsEl.insertBefore(prevBtn, els.actionsEl.firstChild);\n          }\n      }\n  \n      function renderImageLightbox(primarySrc, fallbackSrc, titleText, openHref, openNewTab) {\n          var els = getLightboxEls();\n          openLightbox(titleText);\n          if (!els.stageEl) return;\n          var resolvedPrimary = primarySrc || fallbackSrc;\n          if (resolvedPrimary) {\n              var img = document.createElement('img');\n              img.className = 'media-lightbox-img';\n              img.alt = titleText || 'Image preview';\n              if (fallbackSrc && fallbackSrc !== resolvedPrimary) {\n                  img.addEventListener('error', function() {\n                      if (img.getAttribute('data-lb-fallback') === '1') return;\n                      img.setAttribute('data-lb-fallback', '1');\n                      img.setAttribute('src', fallbackSrc);\n                  });\n              }\n              img.setAttribute('src', resolvedPrimary);\n              els.stageEl.appendChild(img);\n          } else {\n              var note = document.createElement('div');\n              note.className = 'media-lightbox-doc-note';\n              note.textContent = 'Image preview is not available yet.';\n              els.stageEl.appendChild(note);\n          }\n          if (openHref && openHref !== '#') {\n              addActionButton('Open Original', openHref, openNewTab, true);\n          }\n      }\n  \n      document.addEventListener('keydown', function(e) {\n          var els = getLightboxEls();\n          if (!els.modal || els.modal.hasAttribute('hidden')) return;\n          if (e.key === 'Escape') {\n              closeLightbox();\n          } else if (e.key === 'ArrowLeft' && activeAlbumLinks.length > 1 && activeAlbumIndex > 0) {\n              e.preventDefault();\n              openThumbLinkInLightbox(activeAlbumLinks[activeAlbumIndex - 1], activeAlbumLinks, activeAlbumIndex - 1);\n          } else if (e.key === 'ArrowRight' && activeAlbumLinks.length > 1 && activeAlbumIndex < activeAlbumLinks.length - 1) {\n              e.preventDefault();\n              openThumbLinkInLightbox(activeAlbumLinks[activeAlbumIndex + 1], activeAlbumLinks, activeAlbumIndex + 1);\n          }\n      });\n  \n      document.addEventListener('click', function(e) {\n          if (e.defaultPrevented) return;\n          var els = getLightboxEls();\n          if (!els.modal || !els.stageEl || !els.actionsEl) return;\n          var stageEl = els.stageEl;\n  \n          var lbCloser = lbClosest(e.target, '#media-lightbox [data-lightbox-close]');\n          if (lbCloser) {\n              e.preventDefault();\n              closeLightbox();\n              return;\n          }\n          var thumbLink = lbClosest(e.target, 'a.media-thumb-link');\n          if (thumbLink) {\n              e.preventDefault();\n              var strip = lbClosest(thumbLink, '.media-album-strip');\n              var albumLinks = strip ? Array.prototype.slice.call(strip.querySelectorAll('a.media-thumb-link')) : [];\n              var albumIdx = albumLinks.length > 1 ? albumLinks.indexOf(thumbLink) : -1;\n              openThumbLinkInLightbox(thumbLink, albumLinks, albumIdx);\n              return;\n          }\n  \n          var mediaBtn = lbClosest(e.target, 'a.media-btn');\n          if (!mediaBtn) {\n              var clickedVoiceCard = lbClosest(e.target, '.wa-voice-card');\n              if (clickedVoiceCard && !lbClosest(e.target, 'a.media-folder-btn')) {\n                  mediaBtn = clickedVoiceCard.querySelector('a.wa-voice-play-btn');\n              }\n          }\n          if (mediaBtn) {\n              e.preventDefault();\n              var card = lbClosest(mediaBtn, '.media-drive-card, .wa-voice-card');\n              var nameEl = card ? card.querySelector('.media-card-name') : null;\n              var localFilePath = mediaBtn.getAttribute('data-local-path') || '';\n              var encodedFileHref = encodeLocalPathSegments(localFilePath, false);\n              var btnHref = mediaBtn.getAttribute('data-drive-href') || mediaBtn.getAttribute('href') || '';\n              var fileTitle = (nameEl && nameEl.textContent) ||\n                  mediaBtn.getAttribute('data-media-title') ||\n                  (localFilePath ? localFilePath.split('/').pop() : 'File');\n              var kind = inferMediaKind(mediaBtn.getAttribute('data-media-kind'), localFilePath);\n              if (!isLocalMode && !window.WADriveBridge) {\n                  var btnFileId = extractDriveFileId(btnHref);\n                  if (btnFileId) {\n                      var driveViewUrl = 'https://drive.google.com/file/d/' + encodeURIComponent(btnFileId) + '/view';\n                      if (kind === 'video' || kind === 'audio') {\n                          openLightbox(fileTitle);\n                          var iframe = document.createElement('iframe');\n                          iframe.className = 'media-lightbox-iframe';\n                          iframe.setAttribute('src', 'https://drive.google.com/file/d/' + encodeURIComponent(btnFileId) + '/preview');\n                          iframe.setAttribute('allow', 'autoplay; fullscreen');\n                          stageEl.appendChild(iframe);\n                          addActionButton('Open Original', driveViewUrl, true, true);\n                          return;\n                      }\n                      window.open(driveViewUrl, '_blank', 'noopener,noreferrer');\n                      return;\n                  } else {\n                      openLightbox(fileTitle);\n                      var pendingNote = document.createElement('div');\n                      pendingNote.className = 'media-lightbox-doc-note';\n                      pendingNote.textContent = 'File is syncing to Google Drive...';\n                      stageEl.appendChild(pendingNote);\n                  }\n              } else {\n                  if (kind === 'image') {\n                      renderImageLightbox(encodedFileHref, '', fileTitle, encodedFileHref, false);\n                      return;\n                  }\n                  openLightbox(fileTitle);\n                  if (kind === 'video') {\n                      var video = document.createElement('video');\n                      video.className = 'media-lightbox-video';\n                      video.setAttribute('controls', '');\n                      video.setAttribute('playsinline', '');\n                      video.setAttribute('webkit-playsinline', '');\n                      video.setAttribute('src', encodedFileHref);\n                      stageEl.appendChild(video);\n                      if (encodedFileHref) {\n                          addActionButton('Open File', encodedFileHref, false, true);\n                      }\n                  } else if (kind === 'audio') {\n                      var audio = document.createElement('audio');\n                      audio.className = 'media-lightbox-audio';\n                      audio.setAttribute('controls', '');\n                      audio.setAttribute('src', encodedFileHref);\n                      stageEl.appendChild(audio);\n                      if (encodedFileHref) {\n                          addActionButton('Open File', encodedFileHref, false, true);\n                      }\n                  } else {\n                      var docNote = document.createElement('div');\n                      docNote.className = 'media-lightbox-doc-note';\n                      docNote.textContent = 'Tap Open File to open this document in the Files app.';\n                      stageEl.appendChild(docNote);\n                      if (encodedFileHref) {\n                          addActionButton('Open File', encodedFileHref, false, true);\n                      }\n                  }\n              }\n          }\n      });\n  })();\n  function formatLocalIsoDate(d) {\n      var y = d.getFullYear();\n      var m = d.getMonth() + 1;\n      var day = d.getDate();\n      return y + '-' + (m < 10 ? '0' + m : String(m)) + '-' + (day < 10 ? '0' + day : String(day));\n  }\n  function applyTodayBadgeCount(el, count) {\n      if (!el) return;\n      if (count > 0) {\n          el.textContent = count + ' today';\n          el.hidden = false;\n      } else {\n          el.textContent = '';\n          el.hidden = true;\n      }\n  }\n  window.__waRefreshTodayCounts = function() {\n      var todayIso = formatLocalIsoDate(new Date());\n      var mainScroll = document.getElementById('messages-scroll');\n      if (mainScroll) {\n          var countBadge = document.querySelector('.sticky-header .msg-count');\n          if (countBadge) {\n              var cards = mainScroll.querySelectorAll('article.message-card');\n              var todayCount = 0;\n              for (var i = 0; i < cards.length; i++) {\n                  var rawTs = cards[i].getAttribute('data-msg-ts');\n                  var parsedTs = rawTs ? Number(rawTs) : NaN;\n                  if (isFinite(parsedTs) && parsedTs > 0) {\n                      if (formatLocalIsoDate(new Date(parsedTs)) === todayIso) todayCount++;\n                  } else if ((cards[i].getAttribute('data-day-iso') || '') === todayIso) {\n                      todayCount++;\n                  }\n              }\n              applyTodayBadgeCount(countBadge, todayCount);\n          }\n      }\n      var indexView = document.getElementById('index-view');\n      if (indexView) {\n          var genDay = (indexView.getAttribute('data-generated-day') || '').trim();\n          var groupCards = indexView.querySelectorAll('a.group-card');\n          for (var j = 0; j < groupCards.length; j++) {\n              var card = groupCards[j];\n              var badge = card.querySelector('.badge');\n              if (!badge) continue;\n              var recentCsv = (card.getAttribute('data-recent-ts') || '').trim();\n              if (recentCsv) {\n                  var parts = recentCsv.split(',');\n                  var liveCount = 0;\n                  for (var k = 0; k < parts.length; k++) {\n                      var ts = Number(parts[k]);\n                      if (isFinite(ts) && ts > 0 && formatLocalIsoDate(new Date(ts)) === todayIso) liveCount++;\n                  }\n                  applyTodayBadgeCount(badge, liveCount);\n              } else {\n                  var lastDay = (card.getAttribute('data-last-day') || '').trim();\n                  if (genDay && genDay !== todayIso && lastDay !== todayIso) {\n                      applyTodayBadgeCount(badge, 0);\n                  } else {\n                      var parsedExisting = parseInt((badge.textContent || '').trim(), 10);\n                      applyTodayBadgeCount(badge, isFinite(parsedExisting) && parsedExisting > 0 ? parsedExisting : 0);\n                  }\n              }\n          }\n      }\n  };\n  if (!window.__waTodayVisBound) {\n      window.__waTodayVisBound = true;\n      document.addEventListener('visibilitychange', function() {\n          if (!document.hidden && typeof window.__waRefreshTodayCounts === 'function') window.__waRefreshTodayCounts();\n      });\n  }\n  window.__waInstallNoZoomGuard = function() {\n      if (window.__waNoZoomGuardInstalled) return;\n      window.__waNoZoomGuardInstalled = true;\n      var vp = document.querySelector('meta[name=viewport]');\n      var lockedVp = 'width=device-width, initial-scale=1.0, minimum-scale=1.0, maximum-scale=1.0, user-scalable=no, viewport-fit=cover';\n      if (vp) vp.setAttribute('content', lockedVp);\n      var lastTouchEndMs = 0;\n      function isInteractiveTarget(target) {\n          var el = target && target.nodeType === 1 ? target : (target ? target.parentElement : null);\n          return !!(el && typeof el.closest === 'function' && el.closest('a, button, input, textarea, select, label, [role=button], [data-jump-target]'));\n      }\n      function blockMultiTouchZoom(e) {\n          if (e.touches && e.touches.length > 1) {\n              if (e.cancelable) e.preventDefault();\n          }\n      }\n      function blockGestureZoom(e) {\n          if (e.cancelable) e.preventDefault();\n      }\n      document.addEventListener('touchstart', blockMultiTouchZoom, { passive: false, capture: true });\n      document.addEventListener('touchmove', blockMultiTouchZoom, { passive: false, capture: true });\n      document.addEventListener('touchend', function(e) {\n          if (e.touches && e.touches.length > 0) return;\n          var now = Date.now();\n          if (now - lastTouchEndMs <= 320 && !isInteractiveTarget(e.target)) {\n              if (e.cancelable) e.preventDefault();\n          }\n          lastTouchEndMs = now;\n      }, { passive: false, capture: true });\n      document.addEventListener('gesturestart', blockGestureZoom, { passive: false, capture: true });\n      document.addEventListener('gesturechange', blockGestureZoom, { passive: false, capture: true });\n      document.addEventListener('gestureend', blockGestureZoom, { passive: false, capture: true });\n      document.addEventListener('wheel', function(e) {\n          if (e.ctrlKey || e.metaKey) {\n              if (e.cancelable) e.preventDefault();\n          }\n      }, { passive: false, capture: true });\n      document.addEventListener('keydown', function(e) {\n          if ((e.ctrlKey || e.metaKey) && (e.key === '+' || e.key === '=' || e.key === '-' || e.key === '_' || e.key === '0' || e.code === 'NumpadAdd' || e.code === 'NumpadSubtract' || e.code === 'Numpad0')) {\n              if (e.cancelable) e.preventDefault();\n          }\n      }, { passive: false, capture: true });\n  };\n  window.__waInstallScrollGuard = function() {\n      if (window.__waScrollGuardInstalled) return;\n      window.__waScrollGuardInstalled = true;\n      var startY = 0;\n      var startX = 0;\n      function findActiveScroller(target) {\n          var el = target && target.nodeType === 1 ? target : (target ? target.parentElement : null);\n          if (el && typeof el.closest === 'function') {\n              return el.closest('#media-lightbox .media-lightbox-stage') || el.closest('#messages-scroll') || el.closest('#index-scroll') || el.closest('#wa-spa-root > .container:not(.index-shell):not(.chat-shell)');\n          }\n          return null;\n      }\n      function isFixedChromeTarget(target) {\n          var el = target && target.nodeType === 1 ? target : (target ? target.parentElement : null);\n          if (!el || typeof el.closest !== 'function' || el.closest('input, textarea, select')) return false;\n          return !!(el.closest('.top-chrome') || el.closest('header.index-header'));\n      }\n      document.addEventListener('touchstart', function(e) {\n          if (!e.touches || e.touches.length !== 1) return;\n          startY = e.touches[0].clientY;\n          startX = e.touches[0].clientX;\n      }, { passive: true });\n      document.addEventListener('touchmove', function(e) {\n          if (!e.touches || e.touches.length !== 1) return;\n          var dy = e.touches[0].clientY - startY;\n          var dx = e.touches[0].clientX - startX;\n          if (Math.abs(dx) > Math.abs(dy)) { var hEl = e.target && e.target.nodeType === 1 ? e.target : (e.target ? e.target.parentElement : null); var albumStrip = hEl && typeof hEl.closest === 'function' ? hEl.closest('.media-album-strip') : null; if (albumStrip) { var noHOverflow = albumStrip.scrollWidth <= albumStrip.clientWidth + 1; var atLeft = albumStrip.scrollLeft <= 0; var atRight = albumStrip.scrollLeft + albumStrip.clientWidth >= albumStrip.scrollWidth - 1; if (noHOverflow || (dx > 0 && atLeft) || (dx < 0 && atRight)) { if (e.cancelable) e.preventDefault(); } } return; }\n          if (isFixedChromeTarget(e.target)) { var tapEl = e.target && e.target.nodeType === 1 ? e.target : (e.target ? e.target.parentElement : null); var isInteractiveTap = !!(tapEl && typeof tapEl.closest === 'function' && tapEl.closest('a, button')); if (isInteractiveTap && Math.abs(dy) < 6 && Math.abs(dx) < 6) { return; } if (e.cancelable) e.preventDefault(); return; }\n          var scroller = findActiveScroller(e.target);\n          if (!scroller) { if (e.cancelable) e.preventDefault(); return; }\n          var noOverflow = scroller.scrollHeight <= scroller.clientHeight + 1;\n          var atTop = scroller.scrollTop <= 0;\n          var atBottom = scroller.scrollTop + scroller.clientHeight >= scroller.scrollHeight - 1;\n          if (noOverflow || (dy > 0 && atTop) || (dy < 0 && atBottom)) { if (e.cancelable) e.preventDefault(); }\n      }, { passive: false });\n  };\n  var activeMediaFilter = 'all';\n  function updateSearchToggleIndicator() {\n      var toggleBtn = document.getElementById('wa-search-toggle');\n      var searchInput = document.getElementById('wa-search-input');\n      var query = searchInput ? (searchInput.value || '').trim() : '';\n      var hasFilter = activeMediaFilter !== 'all' || query.length > 0;\n      if (toggleBtn) {\n          toggleBtn.classList.toggle('has-filter', hasFilter);\n      }\n  }\n  function setSearchDrawerOpen(open, focusInput) {\n      var drawer = document.getElementById('wa-filter-bar');\n      var toggleBtn = document.getElementById('wa-search-toggle');\n      var searchInput = document.getElementById('wa-search-input');\n      if (!drawer) return;\n      if (!open && searchInput && document.activeElement === searchInput) {\n          try { searchInput.blur(); } catch (e) {}\n      }\n      drawer.hidden = !open;\n      if (toggleBtn) {\n          toggleBtn.setAttribute('aria-expanded', open ? 'true' : 'false');\n          toggleBtn.classList.toggle('is-active', open);\n      }\n      if (!open) {\n          try {\n              if (window.scrollY !== 0 || window.scrollX !== 0) window.scrollTo(0, 0);\n              document.documentElement.scrollTop = 0;\n              document.body.scrollTop = 0;\n          } catch (e) {}\n      }\n      if (open && focusInput && searchInput) {\n          setTimeout(function() {\n              try { searchInput.focus(); } catch (e) {}\n          }, 30);\n      }\n  }\n  function applyMessageFilters() {\n      var mainEl = document.getElementById('messages-scroll') || document.querySelector('main.messages');\n      if (!mainEl) return;\n      var searchInput = document.getElementById('wa-search-input');\n      var clearBtn = document.getElementById('wa-search-clear');\n      var countEl = document.getElementById('wa-filter-count');\n      var emptyEl = document.getElementById('wa-filter-empty');\n      var query = searchInput ? (searchInput.value || '').trim().toLowerCase() : '';\n      if (clearBtn) {\n          clearBtn.hidden = query.length === 0;\n      }\n      updateSearchToggleIndicator();\n      var isFiltering = activeMediaFilter !== 'all' || query.length > 0;\n      var children = mainEl.children;\n      var currentDivider = null;\n      var visibleInDay = 0;\n      var totalCards = 0;\n      var totalVisible = 0;\n      for (var i = 0; i < children.length; i++) {\n          var node = children[i];\n          if (!node || !node.classList) continue;\n          if (node.classList.contains('date-divider')) {\n              if (currentDivider) {\n                  currentDivider.style.display = visibleInDay > 0 ? '' : 'none';\n              }\n              currentDivider = node;\n              visibleInDay = 0;\n          } else if (node.classList.contains('message-card')) {\n              totalCards++;\n              var matchesCat = true;\n              if (activeMediaFilter !== 'all') {\n                  var cats = (' ' + (node.getAttribute('data-msg-cats') || '') + ' ');\n                  matchesCat = cats.indexOf(' ' + activeMediaFilter + ' ') !== -1;\n              }\n              var matchesQuery = true;\n              if (query.length > 0) {\n                  var cardText = (node.textContent || node.innerText || '').toLowerCase();\n                  matchesQuery = cardText.indexOf(query) !== -1;\n              }\n              var showCard = matchesCat && matchesQuery;\n              node.style.display = showCard ? '' : 'none';\n              if (showCard) {\n                  visibleInDay++;\n                  totalVisible++;\n              }\n          }\n      }\n      if (currentDivider) {\n          currentDivider.style.display = visibleInDay > 0 ? '' : 'none';\n      }\n      if (countEl) {\n          if (isFiltering) {\n              countEl.textContent = totalVisible + (totalVisible === 1 ? ' match' : ' matches');\n              countEl.hidden = false;\n          } else {\n              countEl.textContent = '';\n              countEl.hidden = true;\n          }\n      }\n      if (emptyEl) {\n          emptyEl.hidden = !(totalCards > 0 && totalVisible === 0);\n      }\n  }\n  function resetMessageFilters() {\n      activeMediaFilter = 'all';\n      var searchInput = document.getElementById('wa-search-input');\n      if (searchInput) searchInput.value = '';\n      var chips = document.querySelectorAll('#wa-filter-bar .filter-chip');\n      for (var i = 0; i < chips.length; i++) {\n          var isAll = chips[i].getAttribute('data-filter') === 'all';\n          chips[i].classList.toggle('is-active', isAll);\n          chips[i].setAttribute('aria-pressed', isAll ? 'true' : 'false');\n      }\n      applyMessageFilters();\n  }\n  function closestEl(node, selector) {\n      if (!node) return null;\n      var el = node.nodeType === 1 ? node : node.parentElement;\n      return (el && typeof el.closest === 'function') ? el.closest(selector) : null;\n  }\n  function showWaToast(text) {\n      if (!text) return;\n      var toast = document.getElementById('wa-jump-toast');\n      if (!toast) {\n          toast = document.createElement('div');\n          toast.id = 'wa-jump-toast';\n          toast.className = 'wa-jump-toast';\n          toast.setAttribute('role', 'status');\n          toast.setAttribute('aria-live', 'polite');\n          document.body.appendChild(toast);\n      }\n      toast.textContent = text;\n      toast.classList.add('is-visible');\n      if (toast._waTimer) clearTimeout(toast._waTimer);\n      toast._waTimer = setTimeout(function() {\n          toast.classList.remove('is-visible');\n      }, 2800);\n  }\n  function jumpToMessageById(targetId) {\n      if (!targetId) return;\n      var targetEl = document.getElementById(targetId);\n      if (!targetEl) {\n          showWaToast('Original message was sent before this archive started.');\n          return;\n      }\n      var layoutChanged = false;\n      if (targetEl.style.display === 'none') {\n          resetMessageFilters();\n          layoutChanged = true;\n      }\n      var drawer = document.getElementById('wa-filter-bar');\n      if (drawer && !drawer.hidden) {\n          setSearchDrawerOpen(false, false);\n          layoutChanged = true;\n      }\n      function runScrollAndHighlight() {\n          var scroller = document.getElementById('messages-scroll');\n          if (scroller && scroller.scrollHeight > scroller.clientHeight + 4) {\n              var scrollerRect = scroller.getBoundingClientRect();\n              var targetRect = targetEl.getBoundingClientRect();\n              var maxScroll = Math.max(0, scroller.scrollHeight - scroller.clientHeight);\n              var desiredTop = scroller.scrollTop + (targetRect.top - scrollerRect.top) - Math.max(24, (scroller.clientHeight - targetEl.offsetHeight) / 2);\n              var nextTop = Math.max(0, Math.min(maxScroll, Math.round(desiredTop)));\n              var startTop = scroller.scrollTop;\n              if (typeof scroller.scrollTo === 'function') {\n                  try {\n                      scroller.scrollTo({ top: nextTop, behavior: 'smooth' });\n                  } catch (_err) {\n                      scroller.scrollTop = nextTop;\n                  }\n              } else {\n                  scroller.scrollTop = nextTop;\n              }\n              if (scroller._waJumpFallbackTimer) {\n                  clearTimeout(scroller._waJumpFallbackTimer);\n              }\n              scroller._waJumpFallbackTimer = setTimeout(function() {\n                  var curTop = scroller.scrollTop;\n                  if (Math.abs(curTop - nextTop) > 48 && Math.abs(curTop - startTop) < 8) {\n                      scroller.scrollTop = nextTop;\n                  }\n              }, 220);\n          } else if (typeof targetEl.scrollIntoView === 'function') {\n              try {\n                  targetEl.scrollIntoView({ behavior: 'smooth', block: 'center' });\n              } catch (_err) {\n                  targetEl.scrollIntoView(true);\n              }\n          }\n          targetEl.classList.remove('msg-jump-highlight');\n          void targetEl.offsetWidth;\n          targetEl.classList.add('msg-jump-highlight');\n          if (targetEl._waJumpTimer) {\n              clearTimeout(targetEl._waJumpTimer);\n          }\n          targetEl._waJumpTimer = setTimeout(function() {\n              targetEl.classList.remove('msg-jump-highlight');\n          }, 2400);\n      }\n      if (layoutChanged && typeof requestAnimationFrame === 'function') {\n          requestAnimationFrame(runScrollAndHighlight);\n      } else {\n          runScrollAndHighlight();\n      }\n  }\n  function toggleInlineVoicePlayback(voiceCard, mediaLink) {\n      if (!voiceCard || !mediaLink) return false;\n      if (!isLocalMode && !window.WADriveBridge) return false;\n      var localPath = mediaLink.getAttribute('data-local-path') || '';\n      var audioSrc = encodeLocalPathSegments(localPath, false);\n      if (!audioSrc) return false;\n      var iconEl = voiceCard.querySelector('.wa-voice-play-icon');\n      var bars = voiceCard.querySelectorAll('.wa-voice-bar');\n      function setBarProgress(ratio) {\n          if (!bars || !bars.length) return;\n          var activeCount = Math.max(1, Math.min(bars.length, Math.round(ratio * bars.length)));\n          for (var b = 0; b < bars.length; b++) {\n              bars[b].classList.toggle('played', b < activeCount);\n          }\n      }\n      if (voiceCard._waAudio) {\n          var existing = voiceCard._waAudio;\n          if (!existing.paused) {\n              existing.pause();\n              return true;\n          }\n          if (window.__waActiveVoiceAudio && window.__waActiveVoiceAudio !== existing) {\n              try { window.__waActiveVoiceAudio.pause(); } catch (_e) {}\n          }\n          window.__waActiveVoiceAudio = existing;\n          var p = existing.play();\n          if (p && typeof p.catch === 'function') {\n              p.catch(function() {});\n          }\n          return true;\n      }\n      try {\n          var audio = document.createElement('audio');\n          audio.preload = 'metadata';\n          audio.src = audioSrc;\n          voiceCard._waAudio = audio;\n          var playSvgHtml = '<svg viewBox=\"0 0 24 24\" width=\"16\" height=\"16\" aria-hidden=\"true\"><path d=\"M8 5v14l11-7z\" fill=\"currentColor\"/></svg>';\n          var pauseSvgHtml = '<svg viewBox=\"0 0 24 24\" width=\"16\" height=\"16\" aria-hidden=\"true\"><path d=\"M6 19h4V5H6v14zm8-14v14h4V5h-4z\" fill=\"currentColor\"/></svg>';\n          audio.addEventListener('play', function() {\n              voiceCard.classList.add('is-playing');\n              if (iconEl) iconEl.innerHTML = pauseSvgHtml;\n          });\n          audio.addEventListener('pause', function() {\n              voiceCard.classList.remove('is-playing');\n              if (iconEl) iconEl.innerHTML = playSvgHtml;\n          });\n          audio.addEventListener('ended', function() {\n              voiceCard.classList.remove('is-playing');\n              if (iconEl) iconEl.innerHTML = playSvgHtml;\n              setBarProgress(0.38);\n          });\n          audio.addEventListener('timeupdate', function() {\n              if (audio.duration && isFinite(audio.duration) && audio.duration > 0) {\n                  setBarProgress(audio.currentTime / audio.duration);\n              }\n          });\n          audio.addEventListener('error', function() {\n              voiceCard._waAudio = null;\n              voiceCard.classList.remove('is-playing');\n              if (iconEl) iconEl.innerHTML = playSvgHtml;\n              if (window.WADriveBridge && typeof window.WADriveBridge.openLocalMedia === 'function') {\n                  var panel = mediaLink.closest ? mediaLink.closest('[data-group-folder]') : null;\n                  var folder = (mediaLink.getAttribute('data-group-folder') || '') ||\n                      (panel ? panel.getAttribute('data-group-folder') : '');\n                  window.WADriveBridge.openLocalMedia(folder || '', localPath, mediaLink.href || '');\n              }\n          });\n          if (window.__waActiveVoiceAudio && window.__waActiveVoiceAudio !== audio) {\n              try { window.__waActiveVoiceAudio.pause(); } catch (_e) {}\n          }\n          window.__waActiveVoiceAudio = audio;\n          var playPromise = audio.play();\n          if (playPromise && typeof playPromise.catch === 'function') {\n              playPromise.catch(function() {\n                  voiceCard._waAudio = null;\n              });\n          }\n          return true;\n      } catch (_err) {\n          return false;\n      }\n  }\n  window.__waInitMessagesView = function() {\n      activeMediaFilter = 'all';\n      var toggleBtn = document.getElementById('wa-search-toggle');\n      var drawer = document.getElementById('wa-filter-bar');\n      var closeBtn = document.getElementById('wa-drawer-close');\n      var searchInput = document.getElementById('wa-search-input');\n      var clearBtn = document.getElementById('wa-search-clear');\n      var chips = document.querySelectorAll('#wa-filter-bar .filter-chip');\n      if (drawer) {\n          setSearchDrawerOpen(false, false);\n      }\n      if (toggleBtn && !toggleBtn._waBound) {\n          toggleBtn._waBound = true;\n          toggleBtn.addEventListener('click', function() {\n              var isHidden = !drawer || drawer.hidden;\n              setSearchDrawerOpen(isHidden, isHidden);\n          });\n      }\n      if (closeBtn && !closeBtn._waBound) {\n          closeBtn._waBound = true;\n          closeBtn.addEventListener('click', function() {\n              setSearchDrawerOpen(false, false);\n          });\n      }\n      if (searchInput && !searchInput._waBound) {\n          searchInput._waBound = true;\n          searchInput.addEventListener('input', applyMessageFilters);\n          searchInput.addEventListener('search', applyMessageFilters);\n      }\n      if (clearBtn && !clearBtn._waBound) {\n          clearBtn._waBound = true;\n          clearBtn.addEventListener('click', function(ev) {\n              if (ev && typeof ev.preventDefault === 'function') ev.preventDefault();\n              if (searchInput) searchInput.value = '';\n              applyMessageFilters();\n              var isCoarse = window.matchMedia && window.matchMedia('(pointer: coarse)').matches;\n              if (searchInput && !isCoarse) {\n                  try { searchInput.focus(); } catch (e) {}\n              } else {\n                  if (searchInput && document.activeElement === searchInput) {\n                      try { searchInput.blur(); } catch (e) {}\n                  }\n                  try {\n                      if (window.scrollY !== 0 || window.scrollX !== 0) window.scrollTo(0, 0);\n                  } catch (e) {}\n              }\n          });\n      }\n      for (var i = 0; i < chips.length; i++) {\n          if (chips[i]._waBound) continue;\n          chips[i]._waBound = true;\n          chips[i].addEventListener('click', function() {\n              activeMediaFilter = this.getAttribute('data-filter') || 'all';\n              for (var j = 0; j < chips.length; j++) {\n                  var active = chips[j] === this;\n                  chips[j].classList.toggle('is-active', active);\n                  chips[j].setAttribute('aria-pressed', active ? 'true' : 'false');\n              }\n              applyMessageFilters();\n          });\n      }\n      updateSearchToggleIndicator();\n      if (typeof hydrateDriveInlineImages === 'function') {\n          hydrateDriveInlineImages();\n      }\n      if (typeof window.__waRefreshTodayCounts === 'function') {\n          window.__waRefreshTodayCounts();\n      }\n      var __ms = document.getElementById('messages-scroll');\n      if (__ms) {\n          if (__ms.getAttribute('data-wa-newest-first') !== '1') {\n              __ms.setAttribute('data-wa-newest-first', '1');\n              var __list = __ms.querySelector('.messages-list, .chat-messages, #messages-list') || __ms;\n              var __kids = Array.prototype.slice.call(__list.children);\n              for (var __k = __kids.length - 1; __k >= 0; __k--) {\n                  var __grp = __kids[__k];\n                  if (__grp.classList && (__grp.classList.contains('day-group') || __grp.classList.contains('date-group'))) {\n                      var __msgs = Array.prototype.slice.call(__grp.querySelectorAll(':scope > .msg, :scope > .message, :scope > .msg-row'));\n                      for (var __m = __msgs.length - 1; __m >= 0; __m--) { __grp.appendChild(__msgs[__m]); }\n                  }\n                  __list.appendChild(__grp);\n              }\n          }\n          __ms.scrollTop = 0;\n          try { requestAnimationFrame(function() { __ms.scrollTop = 0; }); } catch (e) {}\n      }\n      if (!window.__waThemeInitDone) {\n          window.__waThemeInitDone = true;\n          var __applyTheme = function(mode) {\n              var m = (mode === 'dark' || mode === 'light') ? mode : 'auto';\n              var isDark = m === 'dark' || (m === 'auto' && window.matchMedia && window.matchMedia('(prefers-color-scheme: dark)').matches);\n              document.documentElement.setAttribute('data-theme', isDark ? 'dark' : 'light');\n              document.documentElement.setAttribute('data-theme-pref', m);\n              try { localStorage.setItem('wa_theme_mode', m); } catch (e) {}\n              var b = document.getElementById('wa-theme-btn');\n              if (b) b.textContent = m === 'auto' ? (isDark ? '🌓 Auto (Dark)' : '🌓 Auto (Light)') : (m === 'dark' ? '🌙 Dark' : '☀️ Light');\n          };\n          var __saved = 'auto';\n          try { __saved = localStorage.getItem('wa_theme_mode') || 'auto'; } catch (e) {}\n          __applyTheme(__saved);\n          if (window.matchMedia) {\n              try {\n                  window.matchMedia('(prefers-color-scheme: dark)').addEventListener('change', function() {\n                      if ((document.documentElement.getAttribute('data-theme-pref') || 'auto') === 'auto') __applyTheme('auto');\n                  });\n              } catch (e) {}\n          }\n      }\n      if (window.__waMessagesDocListenersBound) return;\n      window.__waMessagesDocListenersBound = true;\n      document.addEventListener('keydown', function(e) {\n          if (e.key === 'Escape') {\n              var d = document.getElementById('wa-filter-bar');\n              if (d && !d.hidden) {\n                  setSearchDrawerOpen(false, false);\n                  return;\n              }\n          }\n          if (e.key === 'Enter' || e.key === ' ') {\n              var jumpKeyEl = closestEl(e.target, '[data-jump-target]');\n              if (jumpKeyEl) {\n                  e.preventDefault();\n                  jumpToMessageById(jumpKeyEl.getAttribute('data-jump-target'));\n                  return;\n              }\n              var unarchKeyEl = closestEl(e.target, '[data-unarchived-jump]');\n              if (unarchKeyEl) {\n                  e.preventDefault();\n                  showWaToast('Original message was sent before this archive started.');\n              }\n          }\n      });\n      document.addEventListener('click', function(e) {\n          var jumpEl = closestEl(e.target, '[data-jump-target]');\n          var anchorEl = closestEl(e.target, 'a');\n          if (jumpEl && (!anchorEl || anchorEl === jumpEl)) {\n              e.preventDefault();\n              jumpToMessageById(jumpEl.getAttribute('data-jump-target'));\n              return;\n          }\n          var unarchEl = closestEl(e.target, '[data-unarchived-jump]');\n          if (unarchEl && !closestEl(e.target, 'a')) {\n              e.preventDefault();\n              showWaToast('Original message was sent before this archive started.');\n              return;\n          }\n          var backLink = closestEl(e.target, 'a.back-link');\n          if (backLink && window.WADriveBridge && typeof window.WADriveBridge.openLocalIndex === 'function') {\n              if (window.WADriveBridge.openLocalIndex()) {\n                  e.preventDefault();\n                  return;\n              }\n          }\n          var copyBtn = closestEl(e.target, 'button.wa-contact-cta-copy[data-copy-text]');\n          if (copyBtn) {\n              e.preventDefault();\n              var copyText = copyBtn.getAttribute('data-copy-text') || '';\n              if (copyText) {\n                  var finishCopy = function() {\n                      showWaToast('Copied ' + copyText);\n                      var labelSpan = copyBtn.querySelector('span');\n                      if (labelSpan) {\n                          var prevLabel = labelSpan.textContent;\n                          labelSpan.textContent = 'Copied';\n                          setTimeout(function() { labelSpan.textContent = prevLabel; }, 1600);\n                      }\n                  };\n                  if (navigator.clipboard && typeof navigator.clipboard.writeText === 'function') {\n                      navigator.clipboard.writeText(copyText).then(finishCopy, function() {\n                          var ta = document.createElement('textarea');\n                          ta.value = copyText;\n                          ta.style.position = 'fixed';\n                          ta.style.opacity = '0';\n                          document.body.appendChild(ta);\n                          ta.select();\n                          try { document.execCommand('copy'); } catch (_e) {}\n                          document.body.removeChild(ta);\n                          finishCopy();\n                      });\n                  } else {\n                      var ta = document.createElement('textarea');\n                      ta.value = copyText;\n                      ta.style.position = 'fixed';\n                      ta.style.opacity = '0';\n                      document.body.appendChild(ta);\n                      ta.select();\n                      try { document.execCommand('copy'); } catch (_e) {}\n                      document.body.removeChild(ta);\n                      finishCopy();\n                  }\n              }\n              return;\n          }\n          var waContactLink = closestEl(e.target, 'a[data-wa-uri]');\n          if (waContactLink && window.WADriveBridge && typeof window.WADriveBridge.openWhatsAppContact === 'function') {\n              var waUri = waContactLink.getAttribute('data-wa-uri') || '';\n              var waFallback = waContactLink.getAttribute('data-fallback-url') || waContactLink.getAttribute('href') || '';\n              if (window.WADriveBridge.openWhatsAppContact(waUri, waFallback)) {\n                  e.preventDefault();\n                  return;\n              }\n          }\n          var voiceCard = closestEl(e.target, '.wa-voice-card');\n          var mediaLink = closestEl(e.target, 'a[data-local-path]');\n          if (!mediaLink && voiceCard && !closestEl(e.target, 'a')) {\n              mediaLink = voiceCard.querySelector('a.wa-voice-play-btn[data-local-path]');\n          }\n          if (voiceCard && mediaLink && mediaLink.classList && mediaLink.classList.contains('wa-voice-play-btn')) {\n              if (toggleInlineVoicePlayback(voiceCard, mediaLink)) {\n                  e.preventDefault();\n                  return;\n              }\n          }\n          if (mediaLink) {\n              var panel = closestEl(mediaLink, '[data-group-folder]');\n              var folder = (mediaLink.getAttribute('data-group-folder') || '') ||\n                  (panel ? panel.getAttribute('data-group-folder') : '');\n              var localPath = mediaLink.getAttribute('data-local-path') || '';\n              if (window.WADriveBridge && typeof window.WADriveBridge.openLocalMedia === 'function') {\n                  if (window.WADriveBridge.openLocalMedia(folder || '', localPath, mediaLink.href || '')) {\n                      e.preventDefault();\n                      return;\n                  }\n              } else if (window.WADriveBridge && typeof window.WADriveBridge.onMediaLinkClick === 'function') {\n                  window.WADriveBridge.onMediaLinkClick(folder || '', localPath, mediaLink.href || '');\n              }\n          }\n      }, true);\n  };\n\n(function initWaSpaRouter() {\n  var initialView = window.__WA_INITIAL_VIEW || null;\n  var webAppBaseUrl = window.__WA_BASE_URL || '';\n  var viewCache = {};\n  var inFlightPrefetch = {};\n  var CLIENT_VIEW_TTL_MS = 120000;\n  var savedIndexScrollY = 0;\n  var activeNavSeq = 0;\n  var idlePrefetchTimer = null;\n  function cacheKeyFor(kind, folder) {\n    return kind === 'group' ? ('group:' + String(folder || '').trim().toLowerCase()) : '__index__';\n  }\n  if (initialView && initialView.ok) {\n    viewCache[cacheKeyFor(initialView.kind, initialView.groupFolder)] = {\n      payload: initialView,\n      fetchedAt: Date.now()\n    };\n  }\n  function setLoading(on) {\n    var bar = document.getElementById('wa-spa-progress');\n    var pill = document.getElementById('wa-spa-loading-pill');\n    var root = document.getElementById('wa-spa-root');\n    if (bar) {\n      bar.classList.remove('done');\n      if (on) bar.classList.add('active');\n      else { bar.classList.remove('active'); bar.classList.add('done'); }\n    }\n    if (pill) {\n      if (on) pill.classList.add('active');\n      else pill.classList.remove('active');\n    }\n    if (root) {\n      if (on) root.classList.add('wa-loading');\n      else root.classList.remove('wa-loading');\n    }\n  }\n  function applyViewPayload(payload, targetKind) {\n    if (!payload) return;\n    var tm = payload.themeMode ? String(payload.themeMode).trim().toLowerCase() : '';\n    if (tm === 'dark' || tm === 'light') {\n      document.documentElement.setAttribute('data-theme-mode', tm);\n    } else {\n      document.documentElement.removeAttribute('data-theme-mode');\n    }\n    var styleEl = document.getElementById('wa-spa-style');\n    var rootEl = document.getElementById('wa-spa-root');\n    if (styleEl && typeof payload.styleCss === 'string') {\n      styleEl.textContent = payload.styleCss;\n    }\n    if (rootEl && typeof payload.bodyHtml === 'string') {\n      rootEl.setAttribute('data-view-kind', payload.kind || targetKind || 'index');\n      rootEl.setAttribute('data-group-folder', payload.groupFolder || '');\n      rootEl.innerHTML = payload.bodyHtml;\n    }\n    if (payload.title) document.title = payload.title;\n    if (typeof applyLocalFileMode === 'function') {\n      try { applyLocalFileMode(); } catch (e) {}\n    }\n    if (typeof window.__waInitMessagesView === 'function' && (payload.kind || targetKind) === 'group') {\n      try { window.__waInitMessagesView(); } catch (e) {}\n    }\n    if (typeof window.__waRefreshTodayCounts === 'function') {\n      try { window.__waRefreshTodayCounts(); } catch (e) {}\n    }\n    if ((payload.kind || targetKind) === 'index') {\n      var idxScroll = document.getElementById('index-scroll');\n      if (idxScroll) idxScroll.scrollTop = savedIndexScrollY || 0;\n      else window.scrollTo(0, savedIndexScrollY || 0);\n      scheduleIdlePrefetchTopGroups();\n    } else {\n      var msgScroll = document.getElementById('messages-scroll');\n      if (msgScroll) msgScroll.scrollTop = 0;\n      else window.scrollTo(0, 0);\n    }\n  }\n  function fetchServerView(kind, folder, onDone, onFail) {\n    if (typeof google === 'undefined' || !google.script || !google.script.run) {\n      if (onFail) onFail(new Error('google.script.run unavailable'));\n      return;\n    }\n    var runner = google.script.run\n      .withSuccessHandler(function(res) {\n        if (res && res.ok) {\n          viewCache[cacheKeyFor(res.kind || kind, res.groupFolder || folder)] = {\n            payload: res,\n            fetchedAt: Date.now()\n          };\n        }\n        if (onDone) onDone(res);\n      })\n      .withFailureHandler(function(err) {\n        if (onFail) onFail(err);\n      });\n    if (kind === 'group') runner.getWebAppGroupView(folder);\n    else runner.getWebAppIndexView();\n  }\n  function prefetchGroup(folder) {\n    if (!folder) return;\n    var k = cacheKeyFor('group', folder);\n    var existing = viewCache[k];\n    if (existing && (Date.now() - existing.fetchedAt) < CLIENT_VIEW_TTL_MS) return;\n    if (inFlightPrefetch[k]) return;\n    inFlightPrefetch[k] = true;\n    fetchServerView(\n      'group',\n      folder,\n      function() { delete inFlightPrefetch[k]; },\n      function() { delete inFlightPrefetch[k]; }\n    );\n  }\n  function navigateToView(kind, folder, pushHistory) {\n    var rootEl = document.getElementById('wa-spa-root');\n    var currentKind = rootEl ? rootEl.getAttribute('data-view-kind') : '';\n    if (currentKind === 'index' && kind === 'group') {\n      var idxSc = document.getElementById('index-scroll');\n      savedIndexScrollY = idxSc ? idxSc.scrollTop : (window.scrollY || document.documentElement.scrollTop || 0);\n    }\n    if (pushHistory && typeof google !== 'undefined' && google.script && google.script.history && typeof google.script.history.push === 'function') {\n      try {\n        if (kind === 'group' && folder) {\n          google.script.history.push({ kind: 'group', group: folder }, { group: folder });\n        } else {\n          google.script.history.push({ kind: 'index' }, {});\n        }\n      } catch (e) {}\n    }\n    var k = cacheKeyFor(kind, folder);\n    var cached = viewCache[k];\n    var seq = ++activeNavSeq;\n    if (cached && cached.payload) {\n      applyViewPayload(cached.payload, kind);\n      setLoading(false);\n      var effectiveTtl = (kind === 'index') ? 10000 : CLIENT_VIEW_TTL_MS;\n      if ((Date.now() - cached.fetchedAt) < effectiveTtl) return;\n      fetchServerView(kind, folder, function(fresh) {\n        if (fresh && fresh.ok && seq === activeNavSeq && fresh.lastUpdatedMs !== cached.payload.lastUpdatedMs) {\n          applyViewPayload(fresh, kind);\n        }\n      });\n      return;\n    }\n    setLoading(true);\n    fetchServerView(kind, folder, function(res) {\n      if (seq !== activeNavSeq) return;\n      setLoading(false);\n      if (res) applyViewPayload(res, kind);\n    }, function() {\n      if (seq !== activeNavSeq) return;\n      setLoading(false);\n      if (webAppBaseUrl) {\n        window.location.href = (kind === 'group' && folder)\n          ? (webAppBaseUrl + '?group=' + encodeURIComponent(folder))\n          : webAppBaseUrl;\n      }\n    });\n  }\n  function folderFromCard(card) {\n    if (!card) return '';\n    var gf = (card.getAttribute('data-group-folder') || '').trim();\n    if (gf) return gf;\n    var dp = (card.getAttribute('data-drive-path') || '').trim();\n    return dp.replace(/\\/messages\\.html$/i, '').replace(/^\\/+|\\/+$/g, '');\n  }\n  function scheduleIdlePrefetchTopGroups() {\n    if (idlePrefetchTimer) { clearTimeout(idlePrefetchTimer); idlePrefetchTimer = null; }\n    var rootEl = document.getElementById('wa-spa-root');\n    if (!rootEl || rootEl.getAttribute('data-view-kind') !== 'index') return;\n    idlePrefetchTimer = setTimeout(function() {\n      var cards = document.querySelectorAll('#index-view a.group-card');\n      var maxWarm = Math.min(cards.length, 3);\n      for (var w = 0; w < maxWarm; w++) {\n        (function(folder, delayMs) {\n          if (!folder) return;\n          setTimeout(function() { prefetchGroup(folder); }, delayMs);\n        })(folderFromCard(cards[w]), w * 320);\n      }\n    }, 450);\n  }\n  document.addEventListener('pointerdown', function(e) {\n    var card = e.target && e.target.closest ? e.target.closest('a.group-card') : null;\n    if (card) prefetchGroup(folderFromCard(card));\n  }, true);\n  document.addEventListener('pointerenter', function(e) {\n    var card = e.target && e.target.closest ? e.target.closest('a.group-card') : null;\n    if (card) prefetchGroup(folderFromCard(card));\n  }, true);\n  scheduleIdlePrefetchTopGroups();\n  document.addEventListener('click', function(e) {\n    if (e.defaultPrevented || e.button !== 0 || e.metaKey || e.ctrlKey || e.shiftKey || e.altKey) return;\n    var backLink = e.target && e.target.closest ? e.target.closest('a.back-link') : null;\n    if (backLink) {\n      e.preventDefault();\n      navigateToView('index', '', true);\n      return;\n    }\n    var card = e.target && e.target.closest ? e.target.closest('a.group-card') : null;\n    if (card) {\n      var gf = folderFromCard(card);\n      if (gf) {\n        e.preventDefault();\n        navigateToView('group', gf, true);\n      }\n    }\n  }, false);\n  if (typeof window.__waInitMessagesView === 'function' && document.getElementById('messages-scroll')) {\n    try { window.__waInitMessagesView(); } catch (e) {}\n  }\n  if (typeof window.__waRefreshTodayCounts === 'function') {\n    try { window.__waRefreshTodayCounts(); } catch (e) {}\n  }\n  if (typeof window.__waInstallNoZoomGuard === 'function') {\n    try { window.__waInstallNoZoomGuard(); } catch (e) {}\n  }\n  if (typeof window.__waInstallScrollGuard === 'function') {\n    try { window.__waInstallScrollGuard(); } catch (e) {}\n  }\n  var __initRoot = document.getElementById('wa-spa-root');\n  if (__initRoot && !__initRoot.innerHTML.trim()) {\n    try { navigateToView('index', '', false); } catch (e) {}\n  }\n  if (typeof google !== 'undefined' && google.script && google.script.history && typeof google.script.history.setChangeHandler === 'function') {\n    try {\n      google.script.history.setChangeHandler(function(e) {\n        var state = e && e.state ? e.state : null;\n        var params = e && e.location && e.location.parameter ? e.location.parameter : {};\n        var targetGroup = (state && state.group) || params.group || '';\n        if (targetGroup) navigateToView('group', targetGroup, false);\n        else navigateToView('index', '', false);\n      });\n    } catch (e) {}\n  }\n})();\n"
  );
}

function findGroupSubfolder_(rootFolder, requestedGroup) {
  var direct = rootFolder.getFoldersByName(requestedGroup);
  while (direct.hasNext()) {
    var d = direct.next();
    if (!d.isTrashed()) {
      return d;
    }
  }
  var targetLower = normalizeDriveMatchKey_(requestedGroup);
  var all = rootFolder.getFolders();
  while (all.hasNext()) {
    var f = all.next();
    if (!f.isTrashed() && normalizeDriveMatchKey_(f.getName()) === targetLower) {
      return f;
    }
  }
  return null;
}

function findNonTrashedFileByName_(folder, fileName) {
  var files = folder.getFilesByName(fileName);
  var best = null;
  var bestTs = -1;
  while (files.hasNext()) {
    var f = files.next();
    if (!f.isTrashed()) {
      var ts = 0;
      try { ts = f.getLastUpdated().getTime(); } catch (_t) {}
      if (!best || ts > bestTs) {
        best = f;
        bestTs = ts;
      }
    }
  }
  return best;
}

function stripIncognitoCardsForWebApp_(html) {
  if (!html || !/data-incognito\s*=\s*(?:"(?:true|1)"|'(?:true|1)')/i.test(html)) {
    return html;
  }
  return String(html).replace(
    /<a\b[^>]*\bclass\s*=\s*(?:"[^"]*\bgroup-card\b[^"]*"|'[^']*\bgroup-card\b[^']*')[^>]*\bdata-incognito\s*=\s*(?:"(?:true|1)"|'(?:true|1)')[^>]*>[\s\S]*?<\/a>/gi,
    ''
  );
}

function rewriteIndexCardsForWebApp_(html, baseUrl) {
  if (!html) {
    return html;
  }
  var visibleHtml = stripIncognitoCardsForWebApp_(html);
  var cardRegex = /<a\b[^>]*\bclass\s*=\s*(?:"[^"]*\bgroup-card\b[^"]*"|'[^']*\bgroup-card\b[^']*')[^>]*>/gi;
  return visibleHtml.replace(cardRegex, function (tag) {
    var folderMatch = tag.match(/\bdata-group-folder\s*=\s*(?:"([^"]*)"|'([^']*)')/i);
    var groupFolder = '';
    if (folderMatch) {
      groupFolder = decodeHtmlEntities_(folderMatch[1] !== undefined ? folderMatch[1] : folderMatch[2]).trim();
    } else {
      var driveMatch = tag.match(/\bdata-drive-path\s*=\s*(?:"([^"]*)"|'([^']*)')/i);
      if (driveMatch) {
        var dp = decodeHtmlEntities_(driveMatch[1] !== undefined ? driveMatch[1] : driveMatch[2]).trim();
        groupFolder = dp.replace(/\/messages\.html$/i, '').replace(/^\/+|\/+$/g, '');
      }
    }
    if (!groupFolder) {
      return tag;
    }
    var targetHref = baseUrl ? escapeHtmlAttr_(baseUrl + '?group=' + encodeURIComponent(groupFolder)) : '#';
    var newTag = tag.replace(/\s*\btarget\s*=\s*(?:"[^"]*"|'[^']*')/gi, '');
    if (/\bhref\s*=\s*(?:"[^"]*"|'[^']*')/i.test(newTag)) {
      newTag = newTag.replace(/\bhref\s*=\s*(?:"[^"]*"|'[^']*')/i, 'href="' + targetHref + '"');
    } else {
      newTag = newTag.replace(/^<a\b/i, '<a href="' + targetHref + '"');
    }
    return newTag;
  });
}

function rewriteBackLinksForWebApp_(html, baseUrl) {
  if (!html) {
    return html;
  }
  var backRegex = /<a\b[^>]*\bclass\s*=\s*(?:"[^"]*\bback-link\b[^"]*"|'[^']*\bback-link\b[^']*')[^>]*>/gi;
  var safeHref = baseUrl ? escapeHtmlAttr_(baseUrl) : '#';
  return html.replace(backRegex, function (tag) {
    var newTag = tag.replace(/\s*\btarget\s*=\s*(?:"[^"]*"|'[^']*')/gi, '');
    if (/\bhref\s*=\s*(?:"[^"]*"|'[^']*')/i.test(newTag)) {
      newTag = newTag.replace(/\bhref\s*=\s*(?:"[^"]*"|'[^']*')/i, 'href="' + safeHref + '"');
    } else {
      newTag = newTag.replace(/^<a\b/i, '<a href="' + safeHref + '"');
    }
    return newTag;
  });
}

function sanitizeRenderedHeaderPhones_(html) {
  if (!html) {
    return html;
  }
  var phoneStripRegex = /(?:~?\s*\+\d{1,3}[\s\-()]*(?:\d[\s\-()]*){6,13}|\b~?05\d[\s\-.()]*\d{3}[\s\-.()]*\d{4}\b)/g;
  var out = html.replace(/(<(?:span|div)\b[^>]*\bclass\s*=\s*"(?:sender|quote-sender)"[^>]*>)([\s\S]*?)(<\/(?:span|div)>)/gi, function (full, openTag, inner, closeTag) {
    var stripped = String(inner || '').replace(phoneStripRegex, ' ').replace(/\s+/g, ' ').replace(/^[\s·•\-:,]+|[\s·•\-:,]+$/g, '');
    if (stripped && /[A-Za-z\u0590-\u05FF]/.test(stripped)) {
      return openTag + stripped + closeTag;
    }
    return full;
  });
  var quoteDelimPhoneRegex = /\s*(?:&#183;|&middot;|·|•)\s*~?(?:\+\d{1,3}[\s\-()]*(?:\d[\s\-()]*){6,13}|05\d[\s\-.()]*\d{3}[\s\-.()]*\d{4})\s*(?=(?:&#183;|&middot;|·|•|<br|$))/gi;
  out = out.replace(/(<div\b[^>]*\bclass\s*=\s*"quote-text"[^>]*>)([\s\S]*?)(<\/div>)/gi, function (full, openTag, inner, closeTag) {
    var cleaned = String(inner || '').replace(quoteDelimPhoneRegex, '').trim();
    return cleaned ? (openTag + cleaned + closeTag) : full;
  });
  // Filter out E2EE waiting-for-message placeholder cards from legacy messages.html files
  out = out.replace(/<article\b[^>]*\bclass\s*=\s*"[^"]*\bmessage-card\b[^"]*"[^>]*>[\s\S]*?<\/article>/gi, function (articleHtml) {
    if (/(?:Waiting for this message\.\s*This may take a while\.|ממתין להודעה זו|מחכה להודעה זו)/i.test(articleHtml)) {
      return '';
    }
    return articleHtml;
  });
  // Upgrade legacy static .wa-contact-card elements lacking action buttons with a Copy Name button
  out = out.replace(/<div\s+class="wa-contact-card">([\s\S]*?<span\s+class="wa-contact-title"[^>]*>([\s\S]*?)<\/span>[\s\S]*?)<\/div>\s*<\/div>/gi, function (full, innerTop, rawTitle) {
    var cleanTitle = escapeHtmlAttr_(decodeHtmlEntities_(String(rawTitle || '').trim()) || 'Contact');
    var copySvg = '<svg viewBox="0 0 24 24" width="15" height="15" aria-hidden="true"><path d="M16 1H4c-1.1 0-2 .9-2 2v14h2V3h12V1zm3 4H8c-1.1 0-2 .9-2 2v14c0 1.1.9 2 2 2h11c1.1 0 2-.9 2-2V7c0-1.1-.9-2-2-2zm0 16H8V7h11v14z" fill="currentColor"/></svg>';
    return '<div class="wa-contact-card wa-contact-has-actions">' + innerTop + '</div>' +
      '<div class="wa-contact-actions"><button type="button" class="wa-contact-cta wa-contact-cta-copy" data-copy-text="' + cleanTitle + '" aria-label="Copy contact name ' + cleanTitle + '">' + copySvg + '<span>Copy Name</span></button></div></div>';
  });
  return out;
}

function rememberAutoDetectedRootFolderId_(folder) {
  if (!folder) return;
  try {
    var props = PropertiesService.getScriptProperties();
    if (props) {
      props.setProperty(ROOT_FOLDER_ID_PROP_KEY, folder.getId());
    }
  } catch (e) {}
}

function findWADriveSyncRootFolder_(createIfMissing) {
  var configuredId = getConfiguredRootFolderId_();
  if (configuredId) {
    try {
      var explicitFolder = DriveApp.getFolderById(configuredId);
      if (explicitFolder && !explicitFolder.isTrashed()) {
        return explicitFolder;
      }
    } catch (e) {
      Logger.log('WADriveSync_Linker: Invalid ROOT_WA_FOLDER_ID: ' + e);
    }
  }

  // Fast O(1) lookup via previously auto-detected root folder ID saved in Script Properties
  try {
    var props = PropertiesService.getScriptProperties();
    var cachedRootId = props ? String(props.getProperty(ROOT_FOLDER_ID_PROP_KEY) || '').trim() : '';
    if (cachedRootId) {
      var cachedFolder = DriveApp.getFolderById(cachedRootId);
      if (cachedFolder && !cachedFolder.isTrashed()) {
        return cachedFolder;
      }
    }
  } catch (e) {}

  function isWADriveSyncIndexFile_(file) {
    if (!file) return false;
    try {
      var snippet = file.getBlob().getDataAsString('UTF-8').slice(0, 4096);
      return snippet.indexOf('WADriveSync Archive') !== -1 ||
        snippet.indexOf('index-view-shell') !== -1 ||
        snippet.indexOf('data-drive-path=') !== -1;
    } catch (e) {
      return false;
    }
  }

  var bestFolder = null;
  var bestScore = -1;
  var bestUpdatedMs = -1;
  var inspectedFolderIds = {};
  function considerRootCandidate_(folder, idxFile, preferNamedBonus) {
    if (!folder || folder.isTrashed() || !idxFile || idxFile.isTrashed()) return;
    var fId = folder.getId();
    if (inspectedFolderIds[fId]) return;
    inspectedFolderIds[fId] = true;
    if (!isWADriveSyncIndexFile_(idxFile)) return;
    var modMs = 0;
    try { modMs = idxFile.getLastUpdated().getTime(); } catch (_m) {}
    var score = (hasChildSubfolders_(folder) ? 2 : 1) + (preferNamedBonus ? 1 : 0);
    if (!bestFolder || modMs > bestUpdatedMs || (modMs === bestUpdatedMs && score > bestScore)) {
      bestFolder = folder;
      bestScore = score;
      bestUpdatedMs = modMs;
    }
  }

  var namedFolders = DriveApp.getFoldersByName('WADriveSync');
  var firstNamedWaFolder = null;
  while (namedFolders.hasNext()) {
    var candidate = namedFolders.next();
    if (candidate.isTrashed()) continue;
    if (!firstNamedWaFolder) firstNamedWaFolder = candidate;
    var candIdx = findNonTrashedFileByName_(candidate, 'index.html');
    if (candIdx) {
      considerRootCandidate_(candidate, candIdx, true);
    }
  }

  var indexFiles = DriveApp.getFilesByName('index.html');
  while (indexFiles.hasNext()) {
    var indexFile = indexFiles.next();
    if (indexFile.isTrashed()) continue;
    var parents = indexFile.getParents();
    while (parents.hasNext()) {
      var p = parents.next();
      if (!p.isTrashed()) {
        var isNamedWa = String(p.getName() || '').trim().toLowerCase() === 'wadrivesync';
        considerRootCandidate_(p, indexFile, isNamedWa);
      }
    }
  }

  if (bestFolder) {
    rememberAutoDetectedRootFolderId_(bestFolder);
    return bestFolder;
  }

  if (firstNamedWaFolder) {
    rememberAutoDetectedRootFolderId_(firstNamedWaFolder);
    return firstNamedWaFolder;
  }

  if (createIfMissing === true) {
    try {
      var rootDrive = DriveApp.getRootFolder();
      var existingRootNamed = rootDrive.getFoldersByName('WADriveSync');
      while (existingRootNamed.hasNext()) {
        var existingRootWa = existingRootNamed.next();
        if (!existingRootWa.isTrashed()) {
          rememberAutoDetectedRootFolderId_(existingRootWa);
          return existingRootWa;
        }
      }
      var createdFolder = rootDrive.createFolder('WADriveSync');
      rememberAutoDetectedRootFolderId_(createdFolder);
      return createdFolder;
    } catch (e) {
      Logger.log('WADriveSync_Linker: Failed auto-creating WADriveSync root folder: ' + e);
    }
  }
  return null;
}

function hasChildSubfolders_(folder) {
  return folder.getFolders().hasNext();
}

function indexFolderTree_(folder, currentRelPath, pathToUrl, htmlFiles) {
  indexFolderTreeWithIds_(folder, currentRelPath, pathToUrl, null, htmlFiles, {}, {});
}

function indexFolderTreeWithIds_(folder, currentRelPath, pathToUrl, pathToId, htmlFiles, seenFolderIds, seenFileIds) {
  seenFolderIds = seenFolderIds || {};
  seenFileIds = seenFileIds || {};
  var files = folder.getFiles();
  while (files.hasNext()) {
    var file = files.next();
    if (file.isTrashed()) {
      continue;
    }
    var fileId = file.getId();
    var fileName = file.getName();
    if (isIgnoredArchiveFileName_(fileName)) {
      continue;
    }
    var relPath = currentRelPath + '/' + fileName;
    var viewUrl = 'https://drive.google.com/file/d/' + fileId + '/view';
    if (!pathToUrl[relPath]) {
      pathToUrl[relPath] = viewUrl;
    }
    if (pathToId && !pathToId[relPath]) {
      pathToId[relPath] = fileId;
    }

    if (fileName === 'messages.html' && currentRelPath.indexOf('/') === -1 && !seenFileIds[fileId]) {
      seenFileIds[fileId] = true;
      htmlFiles.push(file);
    }
  }

  var subFolders = folder.getFolders();
  while (subFolders.hasNext()) {
    var sub = subFolders.next();
    if (sub.isTrashed()) {
      continue;
    }
    var subId = sub.getId();
    if (seenFolderIds[subId]) {
      continue;
    }
    seenFolderIds[subId] = true;
    var subName = sub.getName();
    if (isIgnoredArchiveFolderName_(subName)) {
      continue;
    }
    var subRelPath = currentRelPath + '/' + subName;
    if (!pathToUrl[subRelPath]) {
      pathToUrl[subRelPath] = 'https://drive.google.com/drive/folders/' + subId;
    }
    indexFolderTreeWithIds_(sub, subRelPath, pathToUrl, pathToId, htmlFiles, seenFolderIds, seenFileIds);
  }
}

function rewriteHtmlFileLinks_(htmlFile, pathToUrl, lookupIndex) {
  var original = executeDriveApiWithBackoff_(function () {
    return htmlFile.getBlob().getDataAsString('UTF-8');
  });
  var idx = lookupIndex || buildDriveUrlLookupIndex_(pathToUrl);
  var rewritten = rewriteHtmlStringLinks_(original, pathToUrl, false, idx);
  if (rewritten !== original) {
    executeDriveApiWithBackoff_(function () {
      var updatedViaDriveApi = false;
      if (hasDriveAdvancedService_() && Drive.Files && typeof Drive.Files.update === 'function') {
        try {
          var htmlBlob = Utilities.newBlob(rewritten, 'text/html', htmlFile.getName());
          Drive.Files.update({ mimeType: 'text/html' }, htmlFile.getId(), htmlBlob);
          updatedViaDriveApi = true;
        } catch (_updErr) {
          updatedViaDriveApi = false;
        }
      }
      if (!updatedViaDriveApi) {
        htmlFile.setContent(rewritten);
      }
    });
    return true;
  }
  return false;
}

function hydrateLinkedAnchorImgSrcs_(html) {
  if (!html || !/<img\b/i.test(html)) {
    return html;
  }
  var anchorImgRegex = /(<a\b[^>]*\bclass\s*=\s*(?:"[^"]*\bmedia-thumb-link\b[^"]*"|'[^']*\bmedia-thumb-link\b[^']*')[^>]*>)([\s\S]*?)(<\/a>)/gi;
  return String(html).replace(anchorImgRegex, function (full, openAnchor, innerHtml, closeAnchor) {
    var hrefMatch = openAnchor.match(/\bhref\s*=\s*(?:"([^"]*)"|'([^']*)')/i);
    var hrefVal = hrefMatch ? decodeHtmlEntities_(hrefMatch[1] !== undefined ? hrefMatch[1] : hrefMatch[2]).trim() : '';
    var fileId = extractDriveIdFromUrl_(hrefVal);
    if (!fileId) return full;
    var driveThumbUrl = escapeHtmlAttr_('https://lh3.googleusercontent.com/d/' + encodeURIComponent(fileId) + '=w1000');
    var updatedInner = innerHtml.replace(/<img\b[^>]*>/gi, function (imgTag) {
      var srcMatch = imgTag.match(/\bsrc\s*=\s*(?:"([^"]*)"|'([^']*)')/i);
      var curSrc = srcMatch ? (srcMatch[1] !== undefined ? srcMatch[1] : srcMatch[2]).trim() : '';
      if (curSrc && (curSrc.indexOf('data:') === 0 || curSrc.indexOf('https://') === 0 || curSrc.indexOf('http://') === 0)) {
        return imgTag;
      }
      if (srcMatch) {
        return imgTag.replace(/\bsrc\s*=\s*(?:"[^"]*"|'[^']*')/i, 'src="' + driveThumbUrl + '"');
      }
      return imgTag.replace(/^<img\b/i, '<img src="' + driveThumbUrl + '"');
    });
    return openAnchor + updatedInner + closeAnchor;
  });
}

function rewriteHtmlStringLinks_(original, pathToUrl, onlyPlaceholderHref, lookupIndex) {
  if (!original || !original.match(/data-drive-path\s*=/i)) {
    return original;
  }
  var idx = lookupIndex || buildDriveUrlLookupIndex_(pathToUrl);
  var tagRegex = /<a\b[^>]*\bdata-drive-path\s*=\s*(?:"([^"]*)"|'([^']*)')[^>]*>/gi;
  var updated = original.replace(tagRegex, function (tag, dqPath, sqPath) {
    // Never rewrite in-page quote-jump anchors or reply references
    if (/\bdata-jump-target\s*=/i.test(tag) || /\bclass\s*=\s*(?:"[^"]*\bquote-box\b[^"]*"|'[^']*\bquote-box\b[^']*')/i.test(tag)) {
      return tag;
    }
    var rawPath = dqPath !== undefined ? dqPath : sqPath;
    if (!rawPath) {
      return tag;
    }
    var drivePath = decodeHtmlEntities_(rawPath).trim();
    if (onlyPlaceholderHref) {
      var hrefMatch = tag.match(/\bhref\s*=\s*(?:"([^"]*)"|'([^']*)')/i);
      var existingHref = hrefMatch ? (hrefMatch[1] !== undefined ? hrefMatch[1] : hrefMatch[2]).trim() : '';
      if (existingHref && existingHref.indexOf('https://drive.google.com/') === 0) {
        return tag;
      }
      if (onlyPlaceholderHref && existingHref !== '#' && existingHref !== '') {
        return tag;
      }
    }

    var targetUrl = lookupDriveUrl_(drivePath, pathToUrl, idx);
    if (!targetUrl) {
      return tag;
    }

    var escapedUrl = escapeHtmlAttr_(targetUrl);
    var curHrefMatch = tag.match(/\bhref\s*=\s*(?:"([^"]*)"|'([^']*)')/i);
    var curHrefVal = curHrefMatch ? (curHrefMatch[1] !== undefined ? curHrefMatch[1] : curHrefMatch[2]) : '';
    var hasTarget = /\btarget\s*=/i.test(tag);
    var hasRel = /\brel\s*=/i.test(tag);
    // Strict idempotency fast-path: if href already matches targetUrl and target/rel exist, skip mutation completely
    if (curHrefMatch && curHrefVal === escapedUrl && hasTarget && hasRel) {
      return tag;
    }

    var newTag = tag;
    if (curHrefMatch) {
      newTag = newTag.replace(/\bhref\s*=\s*(?:"[^"]*"|'[^']*')/i, 'href="' + escapedUrl + '"');
    } else {
      newTag = newTag.replace(/^<a\b/i, '<a href="' + escapedUrl + '"');
    }

    if (!hasTarget) {
      newTag = newTag.replace(/>$/, ' target="_top">');
    }
    if (!hasRel) {
      newTag = newTag.replace(/>$/, ' rel="noopener">');
    }
    return newTag;
  });
  return rewriteInlineImgDriveSrcs_(updated, pathToUrl, idx);
}

function extractDriveIdFromUrl_(url) {
  if (!url) return '';
  var m1 = String(url).match(/\/file\/d\/([a-zA-Z0-9_-]+)/);
  if (m1 && m1[1]) return m1[1];
  var m2 = String(url).match(/[?&]id=([a-zA-Z0-9_-]+)/);
  if (m2 && m2[1]) return m2[1];
  return '';
}

function rewriteInlineImgDriveSrcs_(html, pathToUrl, lookupIndex) {
  if (!html || !/<img\b[^>]*\bdata-drive-path\s*=/i.test(html)) {
    return html;
  }
  var idx = lookupIndex || buildDriveUrlLookupIndex_(pathToUrl);
  var imgRegex = /<img\b[^>]*\bdata-drive-path\s*=\s*(?:"([^"]*)"|'([^']*)')[^>]*>/gi;
  return html.replace(imgRegex, function (tag, dqPath, sqPath) {
    var srcMatch = tag.match(/\bsrc\s*=\s*(?:"([^"]*)"|'([^']*)')/i);
    var curSrc = srcMatch ? (srcMatch[1] !== undefined ? srcMatch[1] : srcMatch[2]).trim() : '';
    if (curSrc && curSrc.indexOf('data:') === 0) {
      return tag;
    }
    var rawPath = dqPath !== undefined ? dqPath : sqPath;
    if (!rawPath) return tag;
    var drivePath = decodeHtmlEntities_(rawPath).trim();
    var targetUrl = lookupDriveUrl_(drivePath, pathToUrl, idx);
    var fileId = extractDriveIdFromUrl_(targetUrl);
    if (!fileId) return tag;
    var driveThumbUrl = escapeHtmlAttr_('https://lh3.googleusercontent.com/d/' + encodeURIComponent(fileId) + '=w1000');
    if (srcMatch && curSrc === driveThumbUrl) {
      return tag;
    }
    if (srcMatch) {
      return tag.replace(/\bsrc\s*=\s*(?:"[^"]*"|'[^']*')/i, 'src="' + driveThumbUrl + '"');
    }
    return tag.replace(/^<img\b/i, '<img src="' + driveThumbUrl + '"');
  });
}

function normalizeDriveMatchKey_(text) {
  var s = String(text || '')
    .replace(/[\u200E\u200F\u202A-\u202E\u2066-\u2069\uFEFF]/g, '')
    .replace(/^\/+|\/+$/g, '')
    .replace(/\s+/g, ' ')
    .trim();
  if (typeof s.normalize === 'function') {
    try { s = s.normalize('NFC'); } catch (e) {}
  }
  return s.toLowerCase();
}

function normalizeDriveLooseGroupKey_(text) {
  return normalizeDriveMatchKey_(text)
    .replace(/[_"'״׳\-–—]+/g, ' ')
    .replace(/\s+/g, ' ')
    .trim();
}

/**
 * Pre-computes O(1) hash maps (exact, normalized, and loose group-scoped subpath) once per sync
 * so rewriting thousands of links across large archives avoids O(N * M) nested scans.
 */
function buildDriveUrlLookupIndex_(pathToUrl) {
  var normalizedMap = {};
  var looseScopedMap = {};
  if (pathToUrl) {
    var keys = Object.keys(pathToUrl);
    for (var i = 0; i < keys.length; i++) {
      var rawKey = keys[i];
      var url = pathToUrl[rawKey];
      var normKey = normalizeDriveMatchKey_(rawKey);
      if (normKey && !Object.prototype.hasOwnProperty.call(normalizedMap, normKey)) {
        normalizedMap[normKey] = url;
      }
      var slashIdx = normKey.indexOf('/');
      if (slashIdx > 0) {
        var looseKey = normalizeDriveLooseGroupKey_(normKey.substring(0, slashIdx)) + normKey.substring(slashIdx);
        if (looseKey && !Object.prototype.hasOwnProperty.call(looseScopedMap, looseKey)) {
          looseScopedMap[looseKey] = url;
        }
      }
    }
  }
  return {
    raw: pathToUrl || {},
    normalized: normalizedMap,
    looseScoped: looseScopedMap
  };
}

function lookupDriveUrl_(drivePath, pathToUrl, lookupIndex) {
  if (pathToUrl && Object.prototype.hasOwnProperty.call(pathToUrl, drivePath)) {
    return pathToUrl[drivePath];
  }
  var normalized = drivePath.replace(/^\/+|\/+$/g, '');
  if (pathToUrl && Object.prototype.hasOwnProperty.call(pathToUrl, normalized)) {
    return pathToUrl[normalized];
  }
  var lower = normalizeDriveMatchKey_(normalized);
  if (lookupIndex) {
    if (Object.prototype.hasOwnProperty.call(lookupIndex.normalized, lower)) {
      return lookupIndex.normalized[lower];
    }
    var slashIdxFast = lower.indexOf('/');
    if (slashIdxFast > 0) {
      var looseLookupKey = normalizeDriveLooseGroupKey_(lower.substring(0, slashIdxFast)) + lower.substring(slashIdxFast);
      if (Object.prototype.hasOwnProperty.call(lookupIndex.looseScoped, looseLookupKey)) {
        return lookupIndex.looseScoped[looseLookupKey];
      }
    }
    return null;
  }
  if (!pathToUrl) return null;
  var keys = Object.keys(pathToUrl);
  for (var i = 0; i < keys.length; i++) {
    if (normalizeDriveMatchKey_(keys[i]) === lower) {
      return pathToUrl[keys[i]];
    }
  }
  // Safe group-scoped fallback: allow punctuation/underscore differences in the group folder name
  // while NEVER mis-linking /messages.html or media across unrelated groups.
  var slashIdx = lower.indexOf('/');
  if (slashIdx > 0) {
    var reqGroupLoose = normalizeDriveLooseGroupKey_(lower.substring(0, slashIdx));
    var reqSub = lower.substring(slashIdx);
    for (var j = 0; j < keys.length; j++) {
      var keyLower = normalizeDriveMatchKey_(keys[j]);
      var keySlash = keyLower.indexOf('/');
      if (keySlash > 0 &&
          keyLower.substring(keySlash) === reqSub &&
          normalizeDriveLooseGroupKey_(keyLower.substring(0, keySlash)) === reqGroupLoose) {
        return pathToUrl[keys[j]];
      }
    }
  }
  return null;
}

function decodeHtmlEntities_(text) {
  if (!text) {
    return '';
  }
  return text
    .replace(/&amp;/g, '&')
    .replace(/&quot;/g, '"')
    .replace(/&#39;/g, "'")
    .replace(/&lt;/g, '<')
    .replace(/&gt;/g, '>');
}

function escapeHtmlAttr_(text) {
  return String(text)
    .replace(/&/g, '&amp;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&#39;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;');
}