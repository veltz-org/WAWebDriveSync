package com.veltz_org.wadrivesync.sync

import android.content.Context
import com.veltz_org.wadrivesync.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Single Source of Truth loader & deployment verifier for the bundled Google Apps Script
 * located at `app/src/main/assets/WADriveSync_Linker.gs`.
 *
 * Every UI surface (Setup Wizard, Settings, Copy Script button) reads the exact same
 * canonical `.gs` asset so deployed scripts never drift from the app.
 */
object DriveLinkerScript {

    const val FILE_NAME = "WADriveSync_Linker.gs"
    const val GAS_RUNTIME_FILE_NAME = "_wa_gas_runtime.json"
    const val CANONICAL_SCRIPT_VERSION = "1.0.169"
    const val MIN_COMPAT_SCRIPT_VERSION = "1.0.139"
    const val SCRIPT_PROTOCOL_VERSION = 2
    const val APPS_SCRIPT_START_URL = "https://script.google.com/home/start"
    const val APPS_SCRIPT_TEMPLATE_COPY_URL = ""

    data class AppsScriptUpdateCheckDecision(
        val updateAvailable: Boolean,
        val statusLabel: String,
        val deployedVersion: String? = null
    )

    fun bundledRuntimeSignature(
        appVersion: String = BuildConfig.VERSION_NAME,
        bundledScriptVersion: String = CANONICAL_SCRIPT_VERSION
    ): String = "${appVersion.trim()}|${bundledScriptVersion.trim()}|p$SCRIPT_PROTOCOL_VERSION"

    /**
     * Pure, deterministic evaluator for the automatic-detect / manual-apply Apps Script update flow.
     * Returns "Update available" only when a connected deployment or synced Drive runtime is behind
     * the bundled version and has not yet been acknowledged/completed by the user.
     */
    fun evaluateAppsScriptUpdateStatus(
        webAppUrl: String,
        deployedVersion: String?,
        verificationStatus: ScriptVerificationStatus?,
        lastSyncedRuntimeVersion: String?,
        acknowledgedSignature: String?,
        currentAppVersion: String = BuildConfig.VERSION_NAME,
        bundledScriptVersion: String = CANONICAL_SCRIPT_VERSION
    ): AppsScriptUpdateCheckDecision {
        if (webAppUrl.isBlank()) {
            return AppsScriptUpdateCheckDecision(
                updateAvailable = false,
                statusLabel = "Not connected",
                deployedVersion = null
            )
        }
        val currentSig = bundledRuntimeSignature(currentAppVersion, bundledScriptVersion)
        if (!acknowledgedSignature.isNullOrBlank() && acknowledgedSignature == currentSig) {
            return AppsScriptUpdateCheckDecision(
                updateAvailable = false,
                statusLabel = "Up to date",
                deployedVersion = deployedVersion
            )
        }
        val scriptBehind = verificationStatus == ScriptVerificationStatus.OUTDATED ||
            (!deployedVersion.isNullOrBlank() && compareScriptVersions(deployedVersion, bundledScriptVersion) < 0)
        val runtimeBehind = !lastSyncedRuntimeVersion.isNullOrBlank() &&
            compareScriptVersions(lastSyncedRuntimeVersion, currentAppVersion) < 0
        return if (scriptBehind || runtimeBehind) {
            AppsScriptUpdateCheckDecision(
                updateAvailable = true,
                statusLabel = "Update available",
                deployedVersion = deployedVersion
            )
        } else {
            AppsScriptUpdateCheckDecision(
                updateAvailable = false,
                statusLabel = "Up to date",
                deployedVersion = deployedVersion
            )
        }
    }

    /**
     * Builds a privacy-safe .../copy shortcut URL for creating a fresh Apps Script copy.
     * Uses the user's own detected scriptId when available (never hardcoding any personal ID in source),
     * or falls back cleanly to APPS_SCRIPT_START_URL.
     */
    fun buildFreshCopyShortcutUrl(scriptId: String? = null): String {
        val cleanId = scriptId?.trim().orEmpty()
        if (cleanId.isNotEmpty() && Regex("^[A-Za-z0-9_-]{16,}$").matches(cleanId)) {
            return "https://script.google.com/d/$cleanId/copy"
        }
        if (APPS_SCRIPT_TEMPLATE_COPY_URL.isNotBlank()) {
            return APPS_SCRIPT_TEMPLATE_COPY_URL
        }
        return APPS_SCRIPT_START_URL
    }

    fun buildGasRuntimeJson(): String {
        val extraCss = """
            html.in-gas-frame *,html.in-gas-frame *::before,html.in-gas-frame *::after{border:none !important;outline:none !important;}
            #wa-theme-btn,html.in-gas-frame #wa-theme-btn,#wa-spa-loading-pill,html.in-gas-frame #wa-spa-loading-pill{display:none !important;visibility:hidden !important;opacity:0 !important;pointer-events:none !important;}
            html.in-gas-frame,html.in-gas-frame body,html.in-gas-frame #wa-spa-root,html.in-gas-frame #index-scroll,html.in-gas-frame #messages-scroll,html.in-gas-frame main.messages{background-color:var(--bg) !important;background-image:none !important;color:var(--text) !important;}
            html.in-gas-frame .top-chrome,html.in-gas-frame header.index-header,html.in-gas-frame .sticky-header{background:var(--bg) !important;color:var(--text) !important;box-shadow:none !important;}
            html.in-gas-frame #messages-scroll{padding:12px 14px 28px 14px !important;gap:7px !important;}
            html.in-gas-frame .sticky-header{min-height:54px !important;padding:6px 4px !important;backdrop-filter:none !important;-webkit-backdrop-filter:none !important;}
            html.in-gas-frame .sticky-header h1{font-size:1.05rem !important;font-weight:700 !important;letter-spacing:-.01em !important;}
            html.in-gas-frame .group-card{border-radius:16px !important;background:var(--card) !important;color:var(--text) !important;box-shadow:none !important;content-visibility:auto;contain-intrinsic-size:auto 74px;transition:transform .14s ease,background-color .16s ease !important;}
            html.in-gas-frame .group-card:active{transform:scale(.992) !important;}
            html.in-gas-frame .group-card .badge{background:var(--badge-bg) !important;color:var(--badge-text) !important;}
            html.in-gas-frame .message-card{display:flex !important;flex-direction:column !important;max-width:82% !important;border-radius:4px 16px 16px 16px !important;padding:8px 12px 6px 12px !important;font-size:.93rem !important;line-height:1.42 !important;background:var(--card) !important;color:var(--text) !important;box-shadow:none !important;content-visibility:auto;contain-intrinsic-size:auto 76px;}
            html.in-gas-frame .message-card.self{border-radius:16px 4px 16px 16px !important;background:var(--self-card) !important;color:var(--text) !important;box-shadow:none !important;}
            html.in-gas-frame .message-header{display:contents !important;}
            html.in-gas-frame .message-card .sender{order:0 !important;font-size:.80rem !important;font-weight:700 !important;margin-bottom:2px !important;}
            html.in-gas-frame .message-card.self .sender{display:none !important;}
            html.in-gas-frame .message-card .message-meta{order:99 !important;align-self:flex-end !important;margin-top:3px !important;display:inline-flex !important;align-items:center !important;gap:5px !important;}
            html.in-gas-frame .message-card .timestamp{font-size:.68rem !important;opacity:.70 !important;}
            html.in-gas-frame .wa-quote-box,html.in-gas-frame .quote-box,html.in-gas-frame .reply-quote{border-radius:10px !important;padding:7px 10px !important;margin-bottom:6px !important;background:var(--surface-subtle) !important;box-shadow:inset 3.5px 0 0 var(--accent) !important;}
            html.in-gas-frame .reactions-row{margin-top:5px !important;gap:5px !important;}
            html.in-gas-frame .reaction-pill{border-radius:999px !important;padding:2px 8px !important;font-size:.78rem !important;background:var(--surface-subtle) !important;color:var(--text) !important;box-shadow:none !important;}
            html.in-gas-frame .media-thumb-img{border-radius:12px !important;}
            html.in-gas-frame .wa-voice-play-btn{background:var(--accent-btn) !important;color:var(--accent-btn-text,#ffffff) !important;border-radius:50% !important;}
            html.in-gas-frame .date-divider{margin:8px 0 4px 0 !important;}
            html.in-gas-frame .date-divider span{border-radius:999px !important;font-size:.72rem !important;font-weight:600 !important;padding:4px 13px !important;letter-spacing:.01em !important;background:var(--card) !important;color:var(--muted) !important;box-shadow:none !important;}
            html.in-gas-frame .sticky-header .back-link,html.in-gas-frame .header-actions button,html.in-gas-frame .filter-chip,html.in-gas-frame .filter-close-btn,html.in-gas-frame .filter-clear-btn{border-radius:999px !important;}
            html.in-gas-frame .filter-toolbar{padding:10px 10px 8px 10px !important;border-radius:16px !important;background:var(--card) !important;box-shadow:none !important;}
            html.in-gas-frame .filter-search-input{min-height:42px !important;padding:9px 40px 9px 14px !important;border-radius:999px !important;font-size:15px !important;background:var(--surface-subtle) !important;color:var(--text) !important;}
            html.in-gas-frame .filter-chips-row{display:flex !important;flex-wrap:nowrap !important;overflow-x:auto !important;gap:6px !important;scrollbar-width:none !important;padding-bottom:2px !important;}
            html.in-gas-frame .filter-chips-row::-webkit-scrollbar{display:none !important;}
            html.in-gas-frame .filter-chip{flex:0 0 auto !important;white-space:nowrap !important;padding:6px 12px !important;font-size:.78rem !important;}
            html.in-gas-frame .filter-chip.is-active{background:var(--accent-btn) !important;color:var(--accent-btn-text,#ffffff) !important;}
            html.in-gas-frame .wa-idx-search-wrap{position:relative;display:flex;align-items:center;margin-top:10px;}
            html.in-gas-frame .wa-idx-search-input{width:100%;min-height:40px;padding:8px 38px 8px 14px;border-radius:999px;font-size:15px;background:var(--surface-subtle) !important;color:var(--text) !important;}
            html.in-gas-frame .wa-idx-search-clear{position:absolute;right:6px;width:26px;height:26px;border-radius:50%;background:var(--accent-soft,rgba(148,163,184,.22));color:var(--text);cursor:pointer;font-size:14px;display:inline-flex;align-items:center;justify-content:center;}
            html.in-gas-frame .wa-idx-search-clear[hidden]{display:none !important;}
            html.in-gas-frame .wa-search-nav{display:inline-flex;align-items:center;gap:4px;margin-left:auto;}
            html.in-gas-frame .wa-search-nav-btn{width:28px;height:28px;border-radius:50%;background:var(--surface-subtle);color:var(--text);font-size:13px;font-weight:700;cursor:pointer;display:inline-flex;align-items:center;justify-content:center;}
            html.in-gas-frame .wa-search-active-match{box-shadow:0 0 0 2px var(--accent) !important;}
            html.in-gas-frame a.group-card[data-incognito="true"]{display:none !important;}
            @media (min-width:820px){
              html.in-gas-frame .container.index-shell,html.in-gas-frame .container.chat-shell{max-width:940px !important;width:100% !important;margin:0 auto !important;padding:0 28px !important;}
              html.in-gas-frame header.index-header{padding:20px 0 12px 0 !important;}
              html.in-gas-frame .sticky-header{min-height:60px !important;padding:10px 4px !important;}
              html.in-gas-frame .sticky-header h1{font-size:1.22rem !important;}
              html.in-gas-frame #index-scroll{padding:12px 2px 36px 2px !important;}
              html.in-gas-frame #messages-scroll{padding:16px 4px 40px 4px !important;gap:9px !important;}
              html.in-gas-frame .message-card{max-width:min(68%,580px) !important;padding:11px 15px 9px 15px !important;font-size:.95rem !important;}
              html.in-gas-frame .media-thumb-img{max-height:360px !important;max-width:420px !important;object-fit:cover !important;}
              html.in-gas-frame .wa-idx-search-wrap{max-width:460px !important;}
              html.in-gas-frame .group-list::-webkit-scrollbar,html.in-gas-frame .messages::-webkit-scrollbar{width:6px;height:6px;}
              html.in-gas-frame .group-list::-webkit-scrollbar-track,html.in-gas-frame .messages::-webkit-scrollbar-track{background:transparent;}
              html.in-gas-frame .group-list::-webkit-scrollbar-thumb,html.in-gas-frame .messages::-webkit-scrollbar-thumb{background:rgba(148,163,184,.28);border-radius:999px;}
            }
            @media (min-width:960px){
              html.in-gas-frame #index-scroll{display:grid !important;grid-template-columns:repeat(2,minmax(0,1fr)) !important;gap:12px !important;align-content:start !important;}
              html.in-gas-frame #index-scroll .group-card{margin:0 !important;height:100% !important;}
            }
            @media (hover:hover){
              html.in-gas-frame .group-card:hover{transform:translateY(-1px) !important;filter:brightness(1.06) !important;}
              html.in-gas-frame .sticky-header .back-link:hover,html.in-gas-frame .header-actions button:hover,html.in-gas-frame .filter-chip:hover{filter:brightness(1.10) !important;}
            }
        """.trimIndent().replace("\n", "")
        // Option A zero-touch runtime bundle delivered via Google Drive (_wa_gas_runtime.json) on every sync:
        // auto-updates styling (100% zero outlines + redesigned WhatsApp-mixed messages UI), removes the floating
        // theme button, provides effortless search on both index & chats (live chat-list search + Prev/Next match
        // navigation + keyboard shortcuts), newest-at-top scroll anchor, live today-badge recount, and Incognito hiding.
        val extraJs = """
            (function(){function run(){try{var tb=document.getElementById('wa-theme-btn');if(tb)tb.remove();var lp=document.getElementById('wa-spa-loading-pill');if(lp)lp.remove();var s=document.getElementById('messages-scroll');if(s&&s.scrollTop>0&&!s._waInitTop){s._waInitTop=1;s.scrollTop=0;}var n=new Date();var t=n.getFullYear()+'-'+String(n.getMonth()+1).padStart(2,'0')+'-'+String(n.getDate()).padStart(2,'0');if(typeof window.__waRefreshTodayCounts==='function'){window.__waRefreshTodayCounts();}else{if(s){var g=s.getAttribute('data-generated-day');if(g&&g!==t){var cnt=document.querySelectorAll('.message-card[data-day-iso="'+t+'"]').length;var b=document.querySelector('.sticky-header .msg-count');if(b){if(cnt>0){b.textContent=cnt+' today';b.hidden=false;}else{b.hidden=true;}}}}var iv=document.getElementById('index-view');if(iv){var ig=iv.getAttribute('data-generated-day');if(ig&&ig!==t){var gc=iv.querySelectorAll('a.group-card');for(var j=0;j<gc.length;j++){var ld=gc[j].getAttribute('data-last-day')||'';var gb=gc[j].querySelector('.badge');if(gb&&ld!==t){gb.textContent='';gb.hidden=true;}}}}}var inc=document.querySelectorAll('a.group-card[data-incognito="true"]');for(var i=0;i<inc.length;i++){inc[i].remove();}var r=document.documentElement;if(r&&!r.getAttribute('data-theme-mode')&&window.matchMedia){var d=window.matchMedia('(prefers-color-scheme: dark)').matches;r.setAttribute('data-theme-mode',d?'dark':'light');}var hdr=document.querySelector('#index-view header.index-header');if(hdr&&!document.getElementById('wa-idx-search')){var w=document.createElement('div');w.className='wa-idx-search-wrap';w.innerHTML='<input id="wa-idx-search" class="wa-idx-search-input" type="search" placeholder="Search chats..." aria-label="Search chats"><button type="button" id="wa-idx-clear" class="wa-idx-search-clear" hidden aria-label="Clear">&times;</button>';hdr.appendChild(w);var inp=document.getElementById('wa-idx-search');var clr=document.getElementById('wa-idx-clear');var flt=function(){var q=(inp.value||'').trim().toLowerCase();clr.hidden=!q;var cards=document.querySelectorAll('#index-scroll a.group-card');for(var k=0;k<cards.length;k++){var txt=(cards[k].textContent||'').toLowerCase();cards[k].style.display=(!q||txt.indexOf(q)!==-1)?'':'none';}};inp.addEventListener('input',flt);clr.addEventListener('click',function(){inp.value='';flt();inp.focus();});}var bar=document.getElementById('wa-filter-bar');var sinp=document.getElementById('wa-search-input');if(bar&&sinp&&!bar._waNavBound){bar._waNavBound=1;var chipsRow=bar.querySelector('.filter-chips-row');if(chipsRow&&!document.getElementById('wa-search-nav')){var nav=document.createElement('span');nav.id='wa-search-nav';nav.className='wa-search-nav';nav.hidden=true;nav.innerHTML='<button type="button" class="wa-search-nav-btn" id="wa-match-prev" title="Previous match">&#8593;</button><button type="button" class="wa-search-nav-btn" id="wa-match-next" title="Next match">&#8595;</button>';chipsRow.appendChild(nav);var curIdx=0;var getVis=function(){var arr=[];var all=document.querySelectorAll('#messages-scroll article.message-card');for(var m=0;m<all.length;m++){if(all[m].style.display!=='none')arr.push(all[m]);}return arr;};var jump=function(delta){var vis=getVis();var q=(sinp.value||'').trim();nav.hidden=!(q&&vis.length>1);if(!vis.length)return;curIdx=(curIdx+delta+vis.length)%vis.length;var prev=document.querySelectorAll('.wa-search-active-match');for(var p=0;p<prev.length;p++)prev[p].classList.remove('wa-search-active-match');var el=vis[curIdx];el.classList.add('wa-search-active-match');try{el.scrollIntoView({behavior:'smooth',block:'center'});}catch(_e){el.scrollIntoView(true);}};sinp.addEventListener('input',function(){curIdx=-1;setTimeout(function(){var vis=getVis();nav.hidden=!((sinp.value||'').trim()&&vis.length>1);},30);});sinp.addEventListener('keydown',function(ev){if(ev.key==='Enter'){ev.preventDefault();jump(ev.shiftKey?-1:1);}else if(ev.key==='Escape'){var db=document.getElementById('wa-drawer-close');if(db)db.click();}});document.getElementById('wa-match-prev').addEventListener('click',function(){jump(-1);});document.getElementById('wa-match-next').addEventListener('click',function(){jump(1);});}}}catch(_e){}}run();if(!window.__waRtObs){window.__waRtObs=1;var root=document.getElementById('wa-spa-root');if(root&&typeof MutationObserver==='function'){new MutationObserver(function(){if(window.__waRtT)return;window.__waRtT=setTimeout(function(){window.__waRtT=0;run();},180);}).observe(root,{childList:true});}document.addEventListener('keydown',function(e){if((e.key==='/'||(e.ctrlKey&&e.key.toLowerCase()==='f'))&&!e.altKey){var ae=document.activeElement;if(e.key==='/'&&ae&&(ae.tagName==='INPUT'||ae.tagName==='TEXTAREA'))return;var idxInp=document.getElementById('wa-idx-search');if(idxInp){e.preventDefault();idxInp.focus();return;}var tog=document.getElementById('wa-search-toggle');var b=document.getElementById('wa-filter-bar');var si=document.getElementById('wa-search-input');if(b&&si){e.preventDefault();if(b.hidden&&tog)tog.click();else si.focus();}}});}})();
        """.trimIndent().replace("\n", "")
        val payload = JSONObject().apply {
            put("version", BuildConfig.VERSION_NAME)
            put("appId", BuildConfig.APPLICATION_ID)
            put("scriptVersion", CANONICAL_SCRIPT_VERSION)
            put("schemaVersion", SCRIPT_PROTOCOL_VERSION)
            put("autoUpdateMode", "drive_runtime")
            put("updatedAtMs", System.currentTimeMillis())
            put("extraCss", extraCss)
            put("extraJs", extraJs)
        }
        return payload.toString()
    }

    /**
     * Builds a ready-to-share one-time computer setup message so brand-new users never have to
     * open Google Apps Script on their phone. Once deployed once on desktop, all future viewer
     * updates flow automatically via Drive (_wa_gas_runtime.json).
     */
    fun buildComputerSetupShareText(context: Context? = null): String {
        val script = runCatching { loadCanonicalScript(context) }.getOrDefault("")
        return buildString {
            appendLine("WADriveSync — One-Time Computer Setup (Auto-Updates Forever via Drive)")
            appendLine()
            appendLine("You never need to open Google Apps Script on your phone:")
            appendLine("1. On a computer, open: $APPS_SCRIPT_START_URL")
            appendLine("2. Create a New Project, select all in Code.gs, paste the bootloader script below, and Save.")
            appendLine("3. Click Deploy → New deployment → Web app → Execute as: Me → Who has access: Anyone → Deploy.")
            appendLine("4. Copy the /exec link and paste it once in WADriveSync on your phone. Every future update syncs automatically via Google Drive.")
            if (script.isNotBlank()) {
                appendLine()
                appendLine("--- BEGIN $FILE_NAME (v$CANONICAL_SCRIPT_VERSION) ---")
                appendLine(script)
                append("--- END $FILE_NAME ---")
            }
        }
    }

    /**
     * Compares two dotted semantic versions (e.g. "1.0.121" vs "1.0.122", with optional "v" prefix).
     * Returns negative if [a] < [b], 0 if equal, positive if [a] > [b].
     */
    fun compareScriptVersions(a: String?, b: String?): Int {
        fun parseParts(raw: String?): List<Int> {
            val clean = raw?.trim()?.removePrefix("v")?.removePrefix("V")?.trim().orEmpty()
            if (clean.isEmpty()) return emptyList()
            return clean.split('.').map { seg ->
                seg.takeWhile { it.isDigit() }.toIntOrNull() ?: 0
            }
        }
        val pa = parseParts(a)
        val pb = parseParts(b)
        val maxLen = maxOf(pa.size, pb.size)
        if (maxLen == 0) return 0
        for (i in 0 until maxLen) {
            val va = pa.getOrElse(i) { 0 }
            val vb = pb.getOrElse(i) { 0 }
            if (va != vb) return va.compareTo(vb)
        }
        return 0
    }

    // Empty by default — users paste their own Google Apps Script Web App (/exec) URL in Setup or Settings.
    const val DEFAULT_WEB_APP_URL = ""

    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

    @Volatile
    private var cachedCanonicalScript: String? = null

    @Volatile
    private var appContextRef: Context? = null

    fun init(context: Context) {
        appContextRef = context.applicationContext
        runCatching { loadCanonicalScript(appContextRef) }
    }

    val CANONICAL_SCRIPT_SHA256: String by lazy {
        computeScriptSha256(SCRIPT_CONTENT)
    }

    fun computeCanonicalSha256(context: Context? = null): String {
        val src = runCatching { loadCanonicalScript(context ?: appContextRef) }.getOrDefault("")
        return if (src.isBlank()) "" else computeScriptSha256(src)
    }

    fun computeScriptSha256(source: String): String {
        val normalized = source.replace("\r\n", "\n").trim()
        val digest = MessageDigest.getInstance("SHA-256").digest(normalized.toByteArray(StandardCharsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun isCanonicalScriptMatch(candidateSource: String?): Boolean {
        if (candidateSource.isNullOrBlank()) return false
        return computeScriptSha256(candidateSource) == CANONICAL_SCRIPT_SHA256
    }

    private val pingHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    enum class ScriptVerificationStatus {
        VERIFIED,
        OUTDATED,
        MISSING_FOLDER,
        PERMISSION_ERROR,
        INVALID_URL,
        NETWORK_ERROR
    }

    data class ScriptVerificationResult(
        val status: ScriptVerificationStatus,
        val message: String,
        val deployedVersion: String? = null,
        val expectedVersion: String = CANONICAL_SCRIPT_VERSION,
        val rootFolderName: String? = null,
        val groupCount: Int = 0,
        val indexFound: Boolean = false,
        val fastApiEnabled: Boolean = false,
        val scriptId: String? = null,
        val editorUrl: String? = null,
        val triggerInstalled: Boolean = false,
        val scriptFileInDrive: Boolean = false,
        val driveScriptVersion: String? = null,
        val autoUpdated: Boolean = false,
        val updateAvailable: Boolean = false
    ) {
        val isSuccess: Boolean get() = status == ScriptVerificationStatus.VERIFIED
    }

    /**
     * Loads the exact byte-for-byte canonical Google Apps Script from `app/src/main/assets/WADriveSync_Linker.gs`.
     */
    fun loadCanonicalScript(context: Context? = null): String {
        val ctx = context?.applicationContext ?: appContextRef
        if (context != null && appContextRef == null) {
            appContextRef = context.applicationContext
        }
        cachedCanonicalScript?.let { return it }
        synchronized(this) {
            cachedCanonicalScript?.let { return it }
            val loaded = loadFromAndroidAssets(ctx)
                ?: loadFromClasspathResource()
                ?: loadFromRepoAssetFile()
                ?: error("Canonical Apps Script asset '$FILE_NAME' not found.")
            cachedCanonicalScript = loaded
            return loaded
        }
    }

    val SCRIPT_CONTENT: String
        get() = loadCanonicalScript(null)

    private fun loadFromAndroidAssets(context: Context?): String? {
        if (context == null) return null
        return runCatching {
            context.applicationContext.assets.open(FILE_NAME).use { input ->
                input.readBytes().toString(StandardCharsets.UTF_8)
            }
        }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    private fun loadFromClasspathResource(): String? {
        val stream = DriveLinkerScript::class.java.classLoader?.getResourceAsStream(FILE_NAME)
            ?: Thread.currentThread().contextClassLoader?.getResourceAsStream(FILE_NAME)
            ?: return null
        return runCatching {
            stream.use { it.readBytes().toString(StandardCharsets.UTF_8) }
        }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    private fun loadFromRepoAssetFile(): String? {
        val candidates = listOf(
            File("app/src/main/assets/$FILE_NAME"),
            File("src/main/assets/$FILE_NAME")
        )
        for (file in candidates) {
            if (file.exists() && file.isFile) {
                return runCatching { file.readText(StandardCharsets.UTF_8) }.getOrNull()
                    ?.takeIf { it.isNotBlank() }
            }
        }
        return null
    }

    fun buildGroupViewerUrl(baseWebAppUrl: String, groupFolderName: String): String {
        val base = baseWebAppUrl.trim().substringBefore('?').trimEnd('/')
        val cleanGroup = groupFolderName.trim('/')
        if (base.isBlank()) return ""
        if (cleanGroup.isBlank()) return base
        val encoded = URLEncoder.encode(cleanGroup, StandardCharsets.UTF_8.name())
            .replace("+", "%20")
        return "$base?group=$encoded"
    }

    fun buildPingUrl(webAppUrl: String): String {
        val base = webAppUrl.trim().substringBefore('?').substringBefore('#').trimEnd('/')
        if (base.isBlank()) return ""
        return "$base?action=ping&refresh=1"
    }

    fun buildActionUrl(
        webAppUrl: String,
        action: String,
        expectedVersion: String = CANONICAL_SCRIPT_VERSION,
        targetGroups: Collection<String> = emptyList()
    ): String {
        val base = webAppUrl.trim().substringBefore('?').substringBefore('#').trimEnd('/')
        val cleanAction = action.trim().lowercase()
        if (base.isBlank() || cleanAction.isBlank()) return ""
        val encVer = URLEncoder.encode(expectedVersion, StandardCharsets.UTF_8.name())
        val groupsSuffix = targetGroups
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .takeIf { it.isNotEmpty() }
            ?.joinToString(",")
            ?.let { "&groups=" + URLEncoder.encode(it, StandardCharsets.UTF_8.name()) }
            .orEmpty()
        return "$base?action=$cleanAction&expectedVersion=$encVer$groupsSuffix&refresh=1"
    }

    /**
     * Validates that the user pasted a deployed Google Apps Script Web App `/exec` URL.
     * Returns a clear, actionable error message if invalid, or `null` if valid.
     */
    fun validateWebAppUrlFormat(rawUrl: String): String? {
        val trimmed = rawUrl.trim()
        if (trimmed.isBlank()) {
            return "Paste your deployed Web App URL (ending in /exec) first."
        }
        if (trimmed.contains(" ") || !trimmed.startsWith("https://", ignoreCase = true)) {
            return "Invalid URL. It must start with https:// and contain no spaces."
        }
        val cleanNoQuery = trimmed.substringBefore('?').substringBefore('#').trimEnd('/')
        if (cleanNoQuery.contains("script.google.com/home", ignoreCase = true) ||
            cleanNoQuery.endsWith("/edit", ignoreCase = true)
        ) {
            return "You pasted the Apps Script editor link. Click Deploy > New deployment > Web app, then copy the URL ending in /exec."
        }
        if (cleanNoQuery.endsWith("/dev", ignoreCase = true)) {
            return "You pasted a /dev test URL. Deploy as a Web app and copy the production URL ending in /exec."
        }
        val lowerNoQuery = cleanNoQuery.lowercase()
        val isStandardExec = lowerNoQuery.contains("script.google.com/macros/s/")
        val isWorkspaceExec = lowerNoQuery.contains("script.google.com/a/macros/") && lowerNoQuery.contains("/s/")
        if ((!isStandardExec && !isWorkspaceExec) ||
            !lowerNoQuery.endsWith("/exec")
        ) {
            return "Expected a Google Apps Script Web App URL like https://script.google.com/macros/s/.../exec."
        }
        return null
    }

    /**
     * Parses the HTTP response from `?action=ping&refresh=1` into an actionable [ScriptVerificationResult].
     */
    fun parsePingResponse(
        url: String,
        httpCode: Int,
        responseBody: String?,
        finalUrl: String? = null,
        expectedVersion: String = CANONICAL_SCRIPT_VERSION
    ): ScriptVerificationResult {
        validateWebAppUrlFormat(url)?.let { formatErr ->
            return ScriptVerificationResult(
                status = ScriptVerificationStatus.INVALID_URL,
                message = formatErr,
                expectedVersion = expectedVersion
            )
        }

        val body = responseBody.orEmpty().trim()
        val finalLower = finalUrl.orEmpty().lowercase()
        val bodyLower = body.lowercase()

        val isLoginRedirect = finalLower.contains("accounts.google.com") ||
            bodyLower.contains("accounts.google.com/servicelogin") ||
            bodyLower.contains("<title>sign in") ||
            bodyLower.contains("google accounts")
        if (isLoginRedirect || httpCode == 401 || httpCode == 403) {
            return ScriptVerificationResult(
                status = ScriptVerificationStatus.PERMISSION_ERROR,
                message = "Deployment access is restricted. In Apps Script click Deploy > Manage deployments > Edit > set 'Who has access' to 'Anyone' and re-deploy.",
                expectedVersion = expectedVersion
            )
        }

        if (httpCode == 404) {
            return ScriptVerificationResult(
                status = ScriptVerificationStatus.INVALID_URL,
                message = "Web App URL not found (HTTP 404). Double-check the /exec URL from Deploy > Manage deployments.",
                expectedVersion = expectedVersion
            )
        }

        if (httpCode !in 200..299) {
            return ScriptVerificationResult(
                status = ScriptVerificationStatus.NETWORK_ERROR,
                message = "Apps Script returned HTTP $httpCode. Verify the deployment is active and try again.",
                expectedVersion = expectedVersion
            )
        }

        if (body.isBlank() || !body.startsWith("{")) {
            if (bodyLower.contains("script function not found: doget")) {
                return ScriptVerificationResult(
                    status = ScriptVerificationStatus.OUTDATED,
                    message = "Your Apps Script project is missing doGet(). Tap 'Copy Script to Clipboard', paste the full script into Code.gs, and deploy a New version.",
                    expectedVersion = expectedVersion
                )
            }
            if (bodyLower.contains("wadrivesync") || bodyLower.contains("<html")) {
                return ScriptVerificationResult(
                    status = ScriptVerificationStatus.OUTDATED,
                    message = "Deployed script did not respond to ?action=ping (outdated script). Tap 'Copy Script to Clipboard', replace Code.gs, and Deploy > Manage deployments > New version.",
                    expectedVersion = expectedVersion
                )
            }
            return ScriptVerificationResult(
                status = ScriptVerificationStatus.NETWORK_ERROR,
                message = "Unexpected response from Web App URL. Confirm it is a deployed WADriveSync Apps Script.",
                expectedVersion = expectedVersion
            )
        }

        val json = runCatching { JSONObject(body) }.getOrNull()
            ?: return ScriptVerificationResult(
                status = ScriptVerificationStatus.NETWORK_ERROR,
                message = "Could not parse Apps Script JSON response.",
                expectedVersion = expectedVersion
            )

        val ok = json.optBoolean("ok", false)
        val deployedVersion = json.optString("scriptVersion", "").trim().takeIf { it.isNotBlank() }
        val protocolVersion = json.optInt("protocolVersion", 0)
        val minCompatAppVersion = json.optString("minCompatAppVersion", "").trim().takeIf { it.isNotBlank() }
        val rootFound = json.optBoolean("rootFound", false)
        val rootName = json.optString("rootName", "").trim().takeIf { it.isNotBlank() }
        val indexFound = json.optBoolean("indexFound", false)
        val groupCount = json.optInt("groupCount", 0).coerceAtLeast(0)
        val fastApi = json.optBoolean("fastApi", false)
        val scriptId = json.optString("scriptId", "").trim().takeIf { it.isNotBlank() }
        val editorUrl = json.optString("editorUrl", "").trim().takeIf { it.isNotBlank() }
        val triggerInstalled = json.optBoolean("triggerInstalled", false)
        val scriptFileInDrive = json.optBoolean("scriptFileInDrive", false)
        val driveScriptVersion = json.optString("driveScriptVersion", "").trim().takeIf { it.isNotBlank() }
        val autoUpdated = json.optBoolean("autoUpdated", false)
        val scriptError = json.optString("error", "").trim().takeIf { it.isNotBlank() }

        if (!ok) {
            return ScriptVerificationResult(
                status = ScriptVerificationStatus.NETWORK_ERROR,
                message = scriptError ?: "Apps Script reported an error. Run syncDriveLinks once in the editor to check permissions.",
                deployedVersion = deployedVersion,
                expectedVersion = expectedVersion,
                scriptId = scriptId,
                editorUrl = editorUrl,
                triggerInstalled = triggerInstalled,
                scriptFileInDrive = scriptFileInDrive,
                driveScriptVersion = driveScriptVersion,
                autoUpdated = autoUpdated
            )
        }

        val versionComparison = if (deployedVersion != null) {
            compareScriptVersions(deployedVersion, expectedVersion)
        } else {
            -1
        }
        val meetsMinScriptVersion = deployedVersion != null &&
            compareScriptVersions(deployedVersion, MIN_COMPAT_SCRIPT_VERSION) >= 0
        val protocolCompatible = protocolVersion == 0 || protocolVersion >= SCRIPT_PROTOCOL_VERSION
        val appCompatibleWithScript = minCompatAppVersion == null ||
            compareScriptVersions(BuildConfig.VERSION_NAME, minCompatAppVersion) >= 0

        if (!meetsMinScriptVersion || !protocolCompatible || !appCompatibleWithScript) {
            val foundLabel = deployedVersion ?: "legacy (unversioned)"
            val reason = if (!appCompatibleWithScript) {
                "Script v$foundLabel requires app v$minCompatAppVersion or newer."
            } else {
                "Outdated script v$foundLabel — update to v$expectedVersion required (UI/theme & fast viewer updates). Tap 'Copy v$expectedVersion & Open Editor', replace Code.gs at script.google.com, then Deploy > Manage deployments > Edit > New version."
            }
            return ScriptVerificationResult(
                status = ScriptVerificationStatus.OUTDATED,
                message = reason,
                deployedVersion = deployedVersion,
                expectedVersion = expectedVersion,
                rootFolderName = rootName,
                groupCount = groupCount,
                indexFound = indexFound,
                fastApiEnabled = fastApi,
                scriptId = scriptId,
                editorUrl = editorUrl,
                triggerInstalled = triggerInstalled,
                scriptFileInDrive = scriptFileInDrive,
                driveScriptVersion = driveScriptVersion,
                autoUpdated = autoUpdated,
                updateAvailable = true
            )
        }

        if (!rootFound) {
            return ScriptVerificationResult(
                status = ScriptVerificationStatus.MISSING_FOLDER,
                message = "Script v$deployedVersion is live, but could not find your WADriveSync Drive folder containing index.html. Sync once from the app (or set ROOT_WA_FOLDER_ID in Code.gs) and test again.",
                deployedVersion = deployedVersion,
                expectedVersion = expectedVersion,
                rootFolderName = null,
                groupCount = 0,
                indexFound = false,
                fastApiEnabled = fastApi,
                scriptId = scriptId,
                editorUrl = editorUrl,
                triggerInstalled = triggerInstalled,
                scriptFileInDrive = scriptFileInDrive,
                driveScriptVersion = driveScriptVersion,
                autoUpdated = autoUpdated,
                updateAvailable = versionComparison < 0
            )
        }

        val folderLabel = rootName ?: "WADriveSync"
        val apiLabel = if (fastApi) "Drive API fast mode" else "DriveApp mode"
        val triggerLabel = if (triggerInstalled) " · 1-min trigger active" else ""
        val updatePrefix = if (autoUpdated) "Auto-updated & Verified" else "Verified"
        val compatSuffix = when {
            versionComparison < 0 -> " · Auto-updating via Drive runtime"
            versionComparison > 0 -> " (newer, backward-compatible with v$expectedVersion)"
            else -> " · Auto-updating via Drive runtime"
        }
        return ScriptVerificationResult(
            status = ScriptVerificationStatus.VERIFIED,
            message = "$updatePrefix v$deployedVersion$compatSuffix · Connected to \"$folderLabel\" ($groupCount chats, $apiLabel$triggerLabel).",
            deployedVersion = deployedVersion,
            expectedVersion = expectedVersion,
            rootFolderName = folderLabel,
            groupCount = groupCount,
            indexFound = indexFound,
            fastApiEnabled = fastApi,
            scriptId = scriptId,
            editorUrl = editorUrl,
            triggerInstalled = triggerInstalled,
            scriptFileInDrive = scriptFileInDrive,
            driveScriptVersion = driveScriptVersion,
            autoUpdated = autoUpdated,
            updateAvailable = false
        )
    }

    /**
     * Pings the deployed Google Apps Script Web App (`?action=ping&refresh=1`), following
     * Google's 302 redirect to `script.googleusercontent.com` safely.
     */
    suspend fun verifyDeployment(webAppUrl: String): ScriptVerificationResult = withContext(Dispatchers.IO) {
        validateWebAppUrlFormat(webAppUrl)?.let { formatErr ->
            return@withContext ScriptVerificationResult(
                status = ScriptVerificationStatus.INVALID_URL,
                message = formatErr
            )
        }
        val pingUrl = buildPingUrl(webAppUrl)
        runCatching {
            var currentUrl = pingUrl
            var redirects = 0
            val userAgent = "WADriveSync/${BuildConfig.VERSION_NAME} (Android)"
            while (redirects <= 8) {
                val request = Request.Builder()
                    .url(currentUrl)
                    .get()
                    .header("User-Agent", userAgent)
                    .header("Accept", "application/json, text/plain, */*")
                    .build()
                pingHttpClient.newCall(request).execute().use { response ->
                    val code = response.code
                    if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                        val location = response.header("Location")?.trim()
                            ?: return@runCatching ScriptVerificationResult(
                                status = ScriptVerificationStatus.NETWORK_ERROR,
                                message = "Redirect from Apps Script had no Location header."
                            )
                        val nextUrl = URL(URL(currentUrl), location).toString()
                        if (nextUrl.lowercase().contains("accounts.google.com")) {
                            return@runCatching parsePingResponse(
                                url = webAppUrl,
                                httpCode = 401,
                                responseBody = null,
                                finalUrl = nextUrl
                            )
                        }
                        currentUrl = nextUrl
                        redirects++
                    } else {
                        val body = response.body?.string()
                        return@runCatching parsePingResponse(
                            url = webAppUrl,
                            httpCode = code,
                            responseBody = body,
                            finalUrl = currentUrl
                        )
                    }
                }
            }
            ScriptVerificationResult(
                status = ScriptVerificationStatus.NETWORK_ERROR,
                message = "Too many redirects while contacting Apps Script."
            )
        }.getOrElse { err ->
            ScriptVerificationResult(
                status = ScriptVerificationStatus.NETWORK_ERROR,
                message = "Could not reach Apps Script (${err.message ?: "network error"}). Check your internet connection and try again."
            )
        }
    }

    /**
     * Read-only deployment version & health check against [webAppUrl].
     * Never writes or uploads `.gs` files to Google Drive (and never triggers legacy `action=auto_update`
     * which caused older deployed scripts to create plain-text `WADriveSync_Linker.gs` files in Drive).
     */
    @Suppress("UNUSED_PARAMETER")
    suspend fun checkAndAutoUpdateDeployment(
        context: Context?,
        webAppUrl: String,
        forceUpdate: Boolean = false
    ): ScriptVerificationResult = verifyDeployment(webAppUrl)

    /**
     * Remotely invokes a control action on the deployed Google Apps Script (`install_trigger` or `run_sync`).
     */
    suspend fun triggerRemoteAction(
        webAppUrl: String,
        action: String,
        targetGroups: Collection<String> = emptyList()
    ): ScriptVerificationResult = withContext(Dispatchers.IO) {
        validateWebAppUrlFormat(webAppUrl)?.let { formatErr ->
            return@withContext ScriptVerificationResult(
                status = ScriptVerificationStatus.INVALID_URL,
                message = formatErr
            )
        }
        val actionUrl = buildActionUrl(webAppUrl, action, CANONICAL_SCRIPT_VERSION, targetGroups)
        val res = executeAppsScriptRequest(
            webAppUrl = webAppUrl,
            targetUrl = actionUrl,
            postJsonBody = null
        )
        res ?: verifyDeployment(webAppUrl)
    }

    /**
     * Automatically verifies the Apps Script deployment, installs the 1-minute trigger if missing,
     * and triggers an immediate `syncDriveLinks` run so Drive links are populated right away.
     */
    suspend fun ensureSetupAndRunSync(webAppUrl: String): ScriptVerificationResult = withContext(Dispatchers.IO) {
        val ping = verifyDeployment(webAppUrl)
        val reachable = ping.status == ScriptVerificationStatus.VERIFIED ||
            ping.status == ScriptVerificationStatus.MISSING_FOLDER ||
            ping.status == ScriptVerificationStatus.OUTDATED
        if (!reachable) return@withContext ping

        var triggerNow = ping.triggerInstalled
        if (ping.status == ScriptVerificationStatus.OUTDATED) {
            runCatching { triggerRemoteAction(webAppUrl, "auto_update") }
        }
        if (!triggerNow) {
            val trigRes = triggerRemoteAction(webAppUrl, "install_trigger")
            triggerNow = trigRes.triggerInstalled || trigRes.isSuccess
        }
        val syncRes = triggerRemoteAction(webAppUrl, "run_sync")
        val finalTrigger = triggerNow || syncRes.triggerInstalled
        val summaryMsg = buildString {
            append(ping.message.trimEnd('.'))
            if (finalTrigger) append(". 1-minute trigger active")
            if (syncRes.isSuccess) append(", Drive links synced")
            append(".")
        }
        ping.copy(
            triggerInstalled = finalTrigger,
            message = summaryMsg
        )
    }

    /**
     * Fire-and-forget post-upload hook called after Android finishes writing HTML/media to Drive.
     * Ensures the 1-minute trigger is installed and runs `syncDriveLinks` for the synced groups.
     */
    suspend fun triggerPostSyncLinkerIfConfigured(
        webAppUrl: String,
        targetGroups: Collection<String> = emptyList()
    ): ScriptVerificationResult? = withContext(Dispatchers.IO) {
        val trimmed = webAppUrl.trim()
        if (trimmed.isBlank() || validateWebAppUrlFormat(trimmed) != null) return@withContext null
        val syncRes = triggerRemoteAction(trimmed, "run_sync", targetGroups)
        if (!syncRes.triggerInstalled && syncRes.isSuccess) {
            triggerRemoteAction(trimmed, "install_trigger")
        }
        syncRes
    }

    private fun executeAppsScriptRequest(
        webAppUrl: String,
        targetUrl: String,
        postJsonBody: String?
    ): ScriptVerificationResult? {
        return runCatching {
            var currentUrl = targetUrl
            var currentMethodIsPost = postJsonBody != null
            var redirects = 0
            val userAgent = "WADriveSync/${BuildConfig.VERSION_NAME} (Android)"
            while (redirects <= 8) {
                val reqBuilder = Request.Builder()
                    .url(currentUrl)
                    .header("User-Agent", userAgent)
                    .header("Accept", "application/json, text/plain, */*")
                if (currentMethodIsPost && postJsonBody != null) {
                    reqBuilder.post(postJsonBody.toRequestBody(JSON_MEDIA_TYPE))
                } else {
                    reqBuilder.get()
                }
                pingHttpClient.newCall(reqBuilder.build()).execute().use { response ->
                    val code = response.code
                    if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                        val location = response.header("Location")?.trim() ?: return@runCatching null
                        val nextUrl = URL(URL(currentUrl), location).toString()
                        if (nextUrl.lowercase().contains("accounts.google.com")) {
                            return@runCatching parsePingResponse(
                                url = webAppUrl,
                                httpCode = 401,
                                responseBody = null,
                                finalUrl = nextUrl
                            )
                        }
                        currentUrl = nextUrl
                        // Google Apps Script 302 redirects to script.googleusercontent.com echo response via GET
                        if (code == 301 || code == 302 || code == 303) {
                            currentMethodIsPost = false
                        }
                        redirects++
                    } else {
                        val body = response.body?.string()
                        if (!body.isNullOrBlank() && body.trim().startsWith("{")) {
                            val json = runCatching { JSONObject(body.trim()) }.getOrNull()
                            val act = json?.optString("action", "").orEmpty()
                            if (act == "install_trigger" && json?.optBoolean("ok") == true) {
                                val ver = json.optString("scriptVersion", CANONICAL_SCRIPT_VERSION)
                                return@runCatching ScriptVerificationResult(
                                    status = ScriptVerificationStatus.VERIFIED,
                                    message = "1-minute auto-link trigger installed on script v$ver.",
                                    deployedVersion = ver,
                                    triggerInstalled = json.optBoolean("triggerInstalled", true),
                                    scriptId = json.optString("scriptId", "").takeIf { it.isNotBlank() },
                                    editorUrl = json.optString("editorUrl", "").takeIf { it.isNotBlank() }
                                )
                            }
                            if (act == "run_sync" && json?.optBoolean("ok") == true) {
                                val ver = json.optString("scriptVersion", CANONICAL_SCRIPT_VERSION)
                                return@runCatching ScriptVerificationResult(
                                    status = ScriptVerificationStatus.VERIFIED,
                                    message = "Drive Linker sync completed on script v$ver.",
                                    deployedVersion = ver,
                                    triggerInstalled = json.optBoolean("triggerInstalled", false),
                                    scriptId = json.optString("scriptId", "").takeIf { it.isNotBlank() },
                                    editorUrl = json.optString("editorUrl", "").takeIf { it.isNotBlank() }
                                )
                            }
                        }
                        return@runCatching parsePingResponse(
                            url = webAppUrl,
                            httpCode = code,
                            responseBody = body,
                            finalUrl = currentUrl
                        )
                    }
                }
            }
            null
        }.getOrNull()
    }
}
