package dev.pocket.agent;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Base64;
import android.view.MotionEvent;
import android.view.ViewGroup;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Isolated browser instance for a single bot.
 * Features:
 * - Multi-profile cookie and session isolation per bot (via AndroidX WebKit).
 * - Tabs, so a bot can look something up without losing the page it was filling in.
 * - Background execution in app memory without OS accessibility or ADB.
 * - DOM distillation and Set-of-Marks indexing (browser-use / OpenBUA compatible).
 * - Off-screen vision screenshots in memory.
 * - In-memory synthetic touch and DOM-level actions.
 * - Human-in-the-loop handoff for logins, CAPTCHAs, and 2FA.
 */
public class BotBrowserInstance {
    private final String botId;
    private final Context context;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    /** The logins the owner typed, kept in the app's private storage. */
    private final BotCredentials credentials;

    public static final String DEFAULT_HOME_URL = "https://www.google.com";
    private static volatile String cachedCursorScript = null;

    private String getCursorScript() {
        String cached = cachedCursorScript;
        if (cached != null) return cached;
        try (java.io.InputStream in = context.getAssets().open("openbua-cursor.js")) {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
            cached = out.toString("UTF-8");
            cachedCursorScript = cached;
            return cached;
        } catch (Throwable ignored) {
            return "";
        }
    }

    private void injectCursor(WebView view) {
        if (view == null) return;
        String script = getCursorScript();
        if (!script.isEmpty()) {
            view.evaluateJavascript(script, null);
        }
    }

    /**
     * The script that watches for a login and asks for a known one back.
     *
     * The WebView has no password store of its own, so a login the owner typed is reported to the
     * app and kept there, and a page that asks is given the login it had last time.
     */
    private static final String CREDENTIAL_SCRIPT =
            "(function(){try{" +
            "if(!window.__pockoCredentials){window.__pockoCredentials=true;" +
            "document.addEventListener('submit',function(event){try{" +
            "var form=event.target;if(!form||!form.querySelector)return;" +
            "var password=form.querySelector('input[type=\"password\"]');if(!password||!password.value)return;" +
            "var user=form.querySelector('input[type=\"email\"],input[type=\"text\"],input:not([type])');" +
            "window.PocketBotBridge.onCredentials(location.hostname,user?user.value:'',password.value);" +
            "}catch(e){}},true);}" +
            "try{var password=document.querySelector('input[type=\"password\"]');" +
            "if(password)window.PocketBotBridge.requestCredentials(location.hostname);}catch(e){}" +
            "}catch(e){}})();";

    /** Writes the browser's cookies to disk, so a session survives a restart. */
    static void flushCookies() {
        try {
            android.webkit.CookieManager.getInstance().flush();
        } catch (Throwable ignored) {
            // A browser that cannot write its cookies now writes them later.
        }
    }

    /** One tab of this browser: a page of its own, with its own state. */
    public static class Tab {
        public final WebView webView;
        public volatile String url = "about:blank";
        public volatile String title = "";
        public volatile int progress = 0;
        public volatile boolean loading = false;
        public volatile boolean pageFinishedAfterNav = false;
        public volatile String lastError = "";
        public volatile boolean canGoBack = false;
        public volatile boolean canGoForward = false;
        public final AtomicLong navigationCount = new AtomicLong(0);
        volatile CompletableFuture<String> pendingDomFuture = null;
        final java.util.concurrent.ConcurrentHashMap<String, CompletableFuture<String>> pendingBridgeCalls =
            new java.util.concurrent.ConcurrentHashMap<>();

        Tab(WebView webView) {
            this.webView = webView;
        }
    }

    private final List<Tab> tabs = new ArrayList<>();
    private volatile int activeIndex = 0;

    // Human intervention state
    private volatile boolean waitingForHuman = false;
    private volatile String humanRequestReason = "";
    private volatile CompletableFuture<String> humanHandbackFuture = null;

    public interface BrowserListener {
        void onPageChanged(int tabIndex, String url, String title, boolean loading, int progress);
        void onTabsChanged(String botId, int activeIndex, int tabCount);
        void onHumanInterventionRequested(String botId, String reason);
        void onHumanInterventionResolved(String botId);
    }

    private volatile BrowserListener listener;

    public void setListener(BrowserListener listener) {
        this.listener = listener;
    }

    @SuppressLint("SetJavaScriptEnabled")
    public BotBrowserInstance(Context context, String botId) {
        this.context = context;
        this.botId = botId;
        this.credentials = new BotCredentials(context);
        createTab(DEFAULT_HOME_URL);
    }

    /** A tab of its own, with the same isolation and the same settings as the first one. */
    @SuppressLint("SetJavaScriptEnabled")
    private Tab createTab(String startUrl) {
        final Tab tab = new Tab(new WebView(context));
        WebView webView = tab.webView;

        // 1. Isolate cookies, localStorage, IndexedDB and cache per bot
        String profileName = "bot_" + botId.replaceAll("[^a-zA-Z0-9_]", "_");
        if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
            try {
                WebViewCompat.setProfile(webView, profileName);
            } catch (Exception e) {
                android.util.Log.w("BotBrowser", "Multi-profile setup failed for " + botId + ": " + e.getMessage());
            }
        }

        // 2. Configure modern Chromium WebSettings
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setBuiltInZoomControls(true);
        settings.setDisplayZoomControls(false);
        settings.setLoadWithOverviewMode(true);
        settings.setUseWideViewPort(true);
        settings.setSupportMultipleWindows(false);
        settings.setGeolocationEnabled(true);

        // Standard modern Android Chrome mobile user agent
        String customUa = "Mozilla/5.0 (Linux; Android 14; Mobile; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Mobile Safari/537.36";
        settings.setUserAgentString(customUa);

        // 3. Attach JavaScript Gateway Interface
        webView.addJavascriptInterface(new BotJsBridge(tab), "PocketBotBridge");

        // 4. WebViewClient for navigation lifecycle
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                super.onPageStarted(view, url, favicon);
                tab.loading = true;
                tab.pageFinishedAfterNav = false;
                tab.progress = 0;
                tab.url = url != null ? url : "about:blank";
                tab.lastError = "";
                tab.canGoBack = view.canGoBack();
                tab.canGoForward = view.canGoForward();
                notifyPageChanged(tab);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                tab.loading = false;
                tab.progress = 100;
                tab.pageFinishedAfterNav = true;
                if (url != null) tab.url = url;
                String title = view.getTitle();
                if (title != null && !title.isEmpty()) tab.title = title;
                tab.canGoBack = view.canGoBack();
                tab.canGoForward = view.canGoForward();
                // The session of this page is written to disk now, so a restart does not lose it.
                flushCookies();
                view.evaluateJavascript(CREDENTIAL_SCRIPT, null);
                injectCursor(view);
                notifyPageChanged(tab);
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                super.onReceivedError(view, request, error);
                if (request != null && request.isForMainFrame()) {
                    tab.lastError = error != null ? error.getDescription().toString() : "Page load error";
                    notifyPageChanged(tab);
                }
            }
        });

        // 5. WebChromeClient for title and progress
        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView view, int newProgress) {
                super.onProgressChanged(view, newProgress);
                tab.progress = newProgress;
                if (newProgress >= 100) tab.loading = false;
                notifyPageChanged(tab);
            }

            @Override
            public void onReceivedTitle(WebView view, String title) {
                super.onReceivedTitle(view, title);
                if (title != null && !title.isEmpty()) {
                    tab.title = title;
                    notifyPageChanged(tab);
                }
            }
        });

        tabs.add(tab);
        if (startUrl != null && !startUrl.isEmpty()) {
            tab.url = startUrl;
            tab.loading = true;
            tab.progress = 0;
            mainHandler.post(() -> {
                tab.navigationCount.incrementAndGet();
                webView.loadUrl(startUrl);
            });
        }
        return tab;
    }

    public String getBotId() {
        return botId;
    }

    /** The tab that is in front. */
    public Tab getActiveTab() {
        List<Tab> all = tabs;
        if (all.isEmpty()) return null;
        int index = Math.max(0, Math.min(activeIndex, all.size() - 1));
        return all.get(index);
    }

    /** Every tab of this browser, in the order they were opened. */
    public List<Tab> getTabs() {
        return new ArrayList<>(tabs);
    }

    public int getTabCount() {
        return tabs.size();
    }

    public int getActiveIndex() {
        return activeIndex;
    }

    public WebView getWebView() {
        Tab active = getActiveTab();
        return active == null ? null : active.webView;
    }

    public String getCurrentUrl() {
        Tab active = getActiveTab();
        return active == null ? "" : active.url;
    }

    public String getCurrentTitle() {
        Tab active = getActiveTab();
        return active == null ? "" : active.title;
    }

    public int getLoadProgress() {
        Tab active = getActiveTab();
        return active == null ? 0 : active.progress;
    }

    public boolean isLoading() {
        Tab active = getActiveTab();
        return active != null && active.loading;
    }

    public boolean hasPageFinished() {
        Tab active = getActiveTab();
        return active != null && active.pageFinishedAfterNav && !active.loading && active.progress >= 95;
    }

    public String getLastError() {
        Tab active = getActiveTab();
        return active == null ? "" : active.lastError;
    }

    public boolean isWaitingForHuman() {
        return waitingForHuman;
    }

    public String getHumanRequestReason() {
        return humanRequestReason;
    }

    private int indexOf(Tab tab) {
        List<Tab> all = tabs;
        for (int i = 0; i < all.size(); i++) if (all.get(i) == tab) return i;
        return -1;
    }

    private void notifyPageChanged(Tab tab) {
        BrowserListener l = listener;
        if (l == null) return;
        int index = indexOf(tab);
        mainHandler.post(() -> l.onPageChanged(index, tab.url, tab.title, tab.loading, tab.progress));
    }

    private void notifyTabsChanged() {
        BrowserListener l = listener;
        if (l == null) return;
        mainHandler.post(() -> l.onTabsChanged(botId, activeIndex, tabs.size()));
    }

    public static String resolveInputUrl(String input) {
        if (input == null || input.trim().isEmpty()) {
            return DEFAULT_HOME_URL;
        }
        String trimmed = input.trim();

        if (trimmed.startsWith("http://") || trimmed.startsWith("https://") || trimmed.startsWith("about:") || trimmed.startsWith("file:")) {
            return trimmed;
        }

        boolean hasSpace = trimmed.contains(" ");
        boolean isLocalhost = trimmed.startsWith("localhost") || trimmed.startsWith("127.0.0.1");
        boolean hasDotDomain = trimmed.matches("^[a-zA-Z0-9-]+(\\.[a-zA-Z0-9-]+)+(:[0-9]+)?(/.*)?$");

        if (!hasSpace && (isLocalhost || hasDotDomain)) {
            return "https://" + trimmed;
        }

        try {
            return "https://www.google.com/search?q=" + java.net.URLEncoder.encode(trimmed, "UTF-8");
        } catch (Exception e) {
            return "https://www.google.com/search?q=" + trimmed.replace(" ", "+");
        }
    }

    public void navigate(String url) {
        final String target = resolveInputUrl(url);
        Tab current = getActiveTab();
        if (current != null) {
            current.loading = true;
            current.pageFinishedAfterNav = false;
            current.progress = 0;
            current.lastError = "";
        }
        mainHandler.post(() -> {
            Tab active = getActiveTab();
            if (active == null) return;
            active.webView.stopLoading();
            active.loading = true;
            active.pageFinishedAfterNav = false;
            active.progress = 0;
            active.url = target;
            active.navigationCount.incrementAndGet();
            active.webView.loadUrl(target);
        });
    }

    /**
     * How many pages this browser has been asked for.
     *
     * A caller that waits for a load to finish has to know the load began. A WebView that has not
     * been asked for anything reports neither loading nor progress, so a wait on those alone calls
     * the page settled before it has started.
     */
    public long navigationCount() { return navigationCountOf(getActiveTab()); }

    /** How many pages one tab has been asked for. */
    public long navigationCountOf(Tab tab) { return tab == null ? 0 : tab.navigationCount.get(); }

    /**
     * Opens a tab of its own.
     *
     * The page in front is left as it is, so a form that is half filled in survives a lookup.
     */
    public Tab openTab(String url) {
        final String target = resolveInputUrl(url);
        // A tab is made on the main thread. A caller that is already on it gets the tab at once.
        if (Looper.myLooper() == Looper.getMainLooper()) {
            Tab tab = createTab(target);
            activeIndex = indexOf(tab);
            notifyTabsChanged();
            return tab;
        }
        Tab[] created = new Tab[1];
        mainHandler.post(() -> {
            Tab tab = createTab(target);
            created[0] = tab;
            activeIndex = indexOf(tab);
            notifyTabsChanged();
        });
        // The tab is made on the main thread, so a caller that needs it waits for the thread to be
        // free and reads it back.
        long deadline = System.currentTimeMillis() + 3000;
        while (created[0] == null && System.currentTimeMillis() < deadline) {
            try {
                Thread.sleep(10);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        return created[0];
    }

    /** Brings a tab to the front. */
    public boolean switchTab(int index) {
        if (index < 0 || index >= tabs.size()) return false;
        activeIndex = index;
        notifyTabsChanged();
        return true;
    }

    /**
     * Closes a tab.
     *
     * The last tab is never closed: a browser without a page has nothing to show.
     */
    public boolean closeTab(int index) {
        if (index < 0 || index >= tabs.size() || tabs.size() <= 1) return false;
        Tab tab = tabs.remove(index);
        if (index < activeIndex) activeIndex--;
        else if (index == activeIndex) activeIndex = Math.min(activeIndex, tabs.size() - 1);
        final Tab closed = tab;
        mainHandler.post(() -> {
            if (closed.webView.getParent() != null) {
                ((ViewGroup) closed.webView.getParent()).removeView(closed.webView);
            }
            closed.webView.destroy();
        });
        notifyTabsChanged();
        return true;
    }

    /** Every tab of this browser, as the bot is told about them. */
    public JSONArray tabSummaries() {
        JSONArray list = new JSONArray();
        List<Tab> all = tabs;
        for (int i = 0; i < all.size(); i++) {
            Tab tab = all.get(i);
            try {
                JSONObject entry = new JSONObject();
                entry.put("index", i);
                entry.put("url", tab.url);
                entry.put("title", tab.title);
                entry.put("active", i == activeIndex);
                entry.put("loading", tab.loading);
                list.put(entry);
            } catch (Exception ignored) {
            }
        }
        return list;
    }

    public void goBack() {
        mainHandler.post(() -> {
            Tab active = getActiveTab();
            if (active != null && active.webView.canGoBack()) active.webView.goBack();
        });
    }

    public void goForward() {
        mainHandler.post(() -> {
            Tab active = getActiveTab();
            if (active != null && active.webView.canGoForward()) active.webView.goForward();
        });
    }

    public void reload() {
        mainHandler.post(() -> {
            Tab active = getActiveTab();
            if (active != null) active.webView.reload();
        });
    }

    public boolean canGoBack() {
        Tab active = getActiveTab();
        return active != null && active.canGoBack;
    }

    public boolean canGoForward() {
        Tab active = getActiveTab();
        return active != null && active.canGoForward;
    }

    // --- JavaScript Bridge Gateway ---
    private class BotJsBridge {
        private final Tab tab;

        BotJsBridge(Tab tab) {
            this.tab = tab;
        }

        @JavascriptInterface
        public void onDomReady(String json) {
            CompletableFuture<String> future = tab.pendingDomFuture;
            if (future != null && !future.isDone()) {
                future.complete(json);
            }
        }

        @JavascriptInterface
        public void onBridgeResult(String reqId, String json) {
            if (reqId == null) return;
            CompletableFuture<String> future = tab.pendingBridgeCalls.remove(reqId);
            if (future != null && !future.isDone()) {
                future.complete(json);
            }
        }

        /** A login the owner typed on a page. It is kept in the app's private storage. */
        @JavascriptInterface
        public void onCredentials(String host, String username, String password) {
            if (host == null || host.isEmpty()) return;
            credentials.remember(host, username, password);
        }

        /** The page asks for the login of the site it is on. */
        @JavascriptInterface
        public void requestCredentials(String host) {
            BotCredentials.Entry entry = credentials.find(host);
            if (entry == null) return;
            String username = org.json.JSONObject.quote(entry.username);
            String password = org.json.JSONObject.quote(entry.password);
            String fill = "(function(){try{" +
                    "var password=document.querySelector('input[type=\"password\"]');if(!password)return;" +
                    "var user=document.querySelector('input[type=\"email\"],input[type=\"text\"],input:not([type])');" +
                    "if(user){var set=Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype,'value').set;" +
                    "set.call(user," + username + ");user.dispatchEvent(new Event('input',{bubbles:true}));}" +
                    "var set2=Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype,'value').set;" +
                    "set2.call(password," + password + ");password.dispatchEvent(new Event('input',{bubbles:true}));" +
                    "}catch(e){}})();";
            mainHandler.post(() -> tab.webView.evaluateJavascript(fill, null));
        }
    }

    private CompletableFuture<String> evalBridgeAsync(Tab tab, String scriptBody, long timeoutMs, String fallbackJson) {
        final String reqId = "r" + System.nanoTime();
        CompletableFuture<String> future = new CompletableFuture<>();
        tab.pendingBridgeCalls.put(reqId, future);
        String wrapped = "(function(){var __reqId=" + org.json.JSONObject.quote(reqId) + ";" +
            "var __done=function(val){try{window.PocketBotBridge.onBridgeResult(__reqId,typeof val==='string'?val:JSON.stringify(val));}catch(e){}};" +
            "(async function(){" + scriptBody + "})().then(__done,function(err){__done({ok:false,error:String((err&&err.message)||err)});});" +
            "})();";
        mainHandler.post(() -> {
            injectCursor(tab.webView);
            tab.webView.evaluateJavascript(wrapped, null);
        });
        mainHandler.postDelayed(() -> {
            CompletableFuture<String> pending = tab.pendingBridgeCalls.remove(reqId);
            if (pending != null && !pending.isDone()) {
                pending.complete(fallbackJson);
            }
        }, timeoutMs);
        return future;
    }

    // --- OBSERVE: OpenBUA-style compact interactive DOM + visible text + scroll state ---
    public CompletableFuture<String> extractInteractiveDom() {
        return extractInteractiveDom(null, 0, 40, true);
    }

    public CompletableFuture<String> extractInteractiveDom(String query, int offset, int limit, boolean includeText) {
        final Tab active = getActiveTab();
        if (active == null) {
            CompletableFuture<String> empty = new CompletableFuture<>();
            empty.complete("{\"url\":\"\",\"title\":\"\",\"elements\":[]}");
            return empty;
        }
        int safeOffset = Math.max(0, offset);
        int safeLimit = Math.max(1, Math.min(100, limit <= 0 ? 40 : limit));
        String safeQuery = org.json.JSONObject.quote(query == null ? "" : query.trim());

        String domIndexerJs =
            "const query = (" + safeQuery + ").toLowerCase();" +
            "const offset = " + safeOffset + ";" +
            "const limit = " + safeLimit + ";" +
            "const includeText = " + (includeText ? "true" : "false") + ";" +
            "const INTERACTIVE = 'a[href],button,input:not([type=\"hidden\"]),select,textarea,[contenteditable=\"true\"],[contenteditable=\"\"],[role=\"button\"],[role=\"link\"],[role=\"textbox\"],[role=\"searchbox\"],[role=\"combobox\"],[role=\"listbox\"],[role=\"option\"],[role=\"checkbox\"],[role=\"radio\"],[role=\"switch\"],[role=\"tab\"],[role=\"menuitem\"],summary,[onclick],[tabindex=\"0\"]';" +
            "const POPUP_SEL = '[role=\"dialog\"],[role=\"alertdialog\"],[role=\"menu\"],[role=\"listbox\"],dialog[open]';" +
            "const REGION_SEL = 'dialog[open],[role=\"dialog\"],[role=\"alertdialog\"],[role=\"menu\"],nav,[role=\"navigation\"],header,[role=\"banner\"],footer,[role=\"contentinfo\"],aside,[role=\"complementary\"],main,[role=\"main\"],form';" +
            "const clean = (s, n) => String(s || '').replace(/[\\s\\u00a0]+/g, ' ').trim().slice(0, n || 100);" +
            "const isVisible = (el) => {" +
            "  if (!el || el.nodeType !== 1) return false;" +
            "  const style = window.getComputedStyle(el);" +
            "  if (!style || style.display === 'none' || style.visibility === 'hidden' || parseFloat(style.opacity || '1') === 0) return false;" +
            "  const rect = el.getBoundingClientRect();" +
            "  return rect.width > 2 && rect.height > 2;" +
            "};" +
            "const collectRoots = () => {" +
            "  const out = [];" +
            "  const seen = new Set();" +
            "  const walk = (root) => {" +
            "    if (!root || seen.has(root)) return;" +
            "    seen.add(root);" +
            "    try {" +
            "      const list = root.querySelectorAll(INTERACTIVE);" +
            "      for (let i = 0; i < list.length; i++) out.push(list[i]);" +
            "      const all = root.querySelectorAll('*');" +
            "      for (let i = 0; i < all.length && seen.size < 24; i++) {" +
            "        if (all[i].shadowRoot) walk(all[i].shadowRoot);" +
            "      }" +
            "    } catch (e) {}" +
            "  };" +
            "  walk(document);" +
            "  return out;" +
            "};" +
            "const labelOf = (el) => {" +
            "  const aria = el.getAttribute && el.getAttribute('aria-label');" +
            "  if (aria && aria.trim()) return clean(aria, 100);" +
            "  if (el.id) { try { const lbl = document.querySelector('label[for=\"' + CSS.escape(el.id) + '\"]'); if (lbl && lbl.innerText) return clean(lbl.innerText, 100); } catch(e) {} }" +
            "  if (el.labels && el.labels.length) { const t = Array.from(el.labels).map(l => l.innerText || l.textContent || '').join(' '); if (t.trim()) return clean(t, 100); }" +
            "  const tag = (el.tagName || '').toLowerCase();" +
            "  if (tag === 'input' || tag === 'textarea' || tag === 'select') {" +
            "    return clean(el.placeholder || el.getAttribute('title') || el.name || el.type || tag, 100);" +
            "  }" +
            "  return clean(el.innerText || el.textContent || el.getAttribute('title') || el.alt || el.placeholder || '', 100);" +
            "};" +
            "let maxExisting = Number(window.__pockoIdxCounter || 0);" +
            "const existingNodes = document.querySelectorAll('[data-bot-idx]');" +
            "for (let i = 0; i < existingNodes.length; i++) { const n = Number(existingNodes[i].getAttribute('data-bot-idx') || 0); if (n > maxExisting) maxExisting = n; }" +
            "const assignId = (el) => {" +
            "  const prev = Number(el.getAttribute('data-bot-idx') || 0);" +
            "  if (prev > 0) return prev;" +
            "  maxExisting += 1;" +
            "  el.setAttribute('data-bot-idx', String(maxExisting));" +
            "  return maxExisting;" +
            "};" +
            "const winH = window.innerHeight || document.documentElement.clientHeight || 1920;" +
            "const winW = window.innerWidth || document.documentElement.clientWidth || 1080;" +
            "const candidates = collectRoots();" +
            "const seenEl = new Set();" +
            "const allItems = [];" +
            "for (let i = 0; i < candidates.length; i++) {" +
            "  const el = candidates[i];" +
            "  if (seenEl.has(el)) continue;" +
            "  seenEl.add(el);" +
            "  if (el.closest && el.closest('#openbua-cursor-root')) continue;" +
            "  if (!isVisible(el)) continue;" +
            "  const rect = el.getBoundingClientRect();" +
            "  if (!query && (rect.bottom < -300 || rect.top > winH + 1200)) continue;" +
            "  const tag = (el.tagName || '').toLowerCase();" +
            "  const role = (el.getAttribute('role') || (el.isContentEditable ? 'textbox' : tag)).toLowerCase();" +
            "  const type = (el.type || el.getAttribute('type') || '').toLowerCase();" +
            "  const label = labelOf(el);" +
            "  let value = '';" +
            "  if (type === 'password') { value = el.value ? '[redacted]' : ''; }" +
            "  else if (tag === 'input' || tag === 'textarea') { value = clean(el.value || '', 80); }" +
            "  else if (tag === 'select') { const opt = el.options && el.selectedIndex >= 0 ? el.options[el.selectedIndex] : null; value = clean(opt ? (opt.label || opt.textContent || opt.value) : el.value, 80); }" +
            "  else if (el.isContentEditable) { value = clean(el.innerText || '', 80); }" +
            "  const popupEl = el.closest ? el.closest(POPUP_SEL) : null;" +
            "  const regionEl = el.closest ? el.closest(REGION_SEL) : null;" +
            "  const region = regionEl ? (regionEl.getAttribute('role') || regionEl.tagName.toLowerCase()) : '';" +
            "  const popup = popupEl ? (popupEl.getAttribute('role') || popupEl.tagName.toLowerCase()) : '';" +
            "  const inViewport = rect.bottom > 0 && rect.right > 0 && rect.top < winH && rect.left < winW;" +
            "  const disabled = !!(el.disabled || el.getAttribute('aria-disabled') === 'true');" +
            "  const checked = (type === 'checkbox' || type === 'radio' || role === 'checkbox' || role === 'radio' || role === 'switch') ? (el.checked === true || el.getAttribute('aria-checked') === 'true') : null;" +
            "  const expanded = el.getAttribute('aria-expanded');" +
            "  const selected = el.getAttribute('aria-selected');" +
            "  const href = tag === 'a' && el.href ? String(el.href).slice(0, 140) : '';" +
            "  if (!label && !value && !href && role !== 'textbox' && role !== 'input' && role !== 'textarea' && role !== 'select') continue;" +
            "  const id = assignId(el);" +
            "  const item = { id, tag, role, label, text: label, inViewport, x: Math.round(rect.left + rect.width / 2), y: Math.round(rect.top + rect.height / 2) };" +
            "  if (type && type !== 'submit' && type !== 'button') item.type = type;" +
            "  if (value) item.value = value;" +
            "  if (region) item.region = region;" +
            "  if (popup) item.popup = popup;" +
            "  if (disabled) item.disabled = true;" +
            "  if (checked !== null) item.checked = checked;" +
            "  if (expanded === 'true' || expanded === 'false') item.expanded = expanded === 'true';" +
            "  if (selected === 'true') item.selected = true;" +
            "  if (href) item.href = href;" +
            "  item._prio = (popup ? 0 : inViewport ? 1 : 2);" +
            "  allItems.push(item);" +
            "}" +
            "window.__pockoIdxCounter = maxExisting;" +
            "allItems.sort((a, b) => a._prio - b._prio || a.y - b.y || a.x - b.x);" +
            "let filtered = allItems;" +
            "if (query) {" +
            "  filtered = allItems.filter(it => (it.label + ' ' + (it.value || '') + ' ' + it.role + ' ' + (it.region || '') + ' ' + (it.href || '')).toLowerCase().includes(query));" +
            "}" +
            "const total = filtered.length;" +
            "const slice = filtered.slice(offset, offset + limit).map(({ _prio, ...rest }) => rest);" +
            "const nextOffset = offset + slice.length < total ? offset + slice.length : null;" +
            "const se = document.scrollingElement || document.documentElement || document.body;" +
            "const scrollTop = Math.round(se ? se.scrollTop : window.scrollY || 0);" +
            "const scrollMax = Math.max(0, Math.round((se ? se.scrollHeight : 0) - winH));" +
            "const scrollPercent = scrollMax > 0 ? Math.min(100, Math.round((scrollTop / scrollMax) * 100)) : 100;" +
            "let pageText = '';" +
            "if (includeText) {" +
            "  const root = document.querySelector('[role=\"dialog\"],[role=\"alertdialog\"],dialog[open]') || document.querySelector('main,[role=\"main\"],article') || document.body;" +
            "  if (root) {" +
            "    const curEl = document.getElementById('openbua-cursor-root'); const prevVis = curEl ? curEl.style.display : ''; if (curEl) curEl.style.display = 'none';" +
            "    const raw = (root.innerText || '').replace(/[ \\t]+/g, ' ').replace(/\\n{3,}/g, '\\n\\n').trim();" +
            "    if (curEl) curEl.style.display = prevVis;" +
            "    if (query) {" +
            "      const lines = raw.split('\\n').map(l => l.trim()).filter(l => l && l.toLowerCase().includes(query));" +
            "      pageText = lines.slice(0, 15).join('\\n').slice(0, 1400);" +
            "    } else {" +
            "      pageText = raw.slice(0, 1600);" +
            "    }" +
            "  }" +
            "}" +
            "try { if (window.__openbuaCursor) window.__openbuaCursor.scan(); } catch(e) {}" +
            "return { url: location.href, title: document.title || '', totalElements: total, offset, nextOffset, query: query || undefined, scroll: { top: scrollTop, max: scrollMax, percent: scrollPercent, atTop: scrollTop <= 4, atBottom: scrollMax <= 4 || scrollTop >= scrollMax - 8 }, elements: slice, pageText };";

        String fallback = "{\"url\":" + org.json.JSONObject.quote(active.url) + ",\"title\":" + org.json.JSONObject.quote(active.title) + ",\"elements\":[]}";
        return evalBridgeAsync(active, domIndexerJs, 6000, fallback);
    }

    // --- ACT: Click element by bot index, visible label text, or CSS selector ---
    public CompletableFuture<Boolean> clickElementById(int id) {
        return clickElement(id, null, null).thenApply(res -> res.optBoolean("ok", false));
    }

    public CompletableFuture<JSONObject> clickElement(Integer id, String text, String selector) {
        CompletableFuture<JSONObject> future = new CompletableFuture<>();
        String safeText = org.json.JSONObject.quote(text == null ? "" : text.trim());
        String safeSel = org.json.JSONObject.quote(selector == null ? "" : selector.trim());
        String js = String.format(
            "(function() {" +
            "  try {" +
            "    const targetId = %d;" +
            "    const targetText = (%s).toLowerCase();" +
            "    const targetSel = %s;" +
            "    const isVis = (el) => { if (!el) return false; const st = getComputedStyle(el); if (st.display==='none'||st.visibility==='hidden'||parseFloat(st.opacity||'1')===0) return false; const r = el.getBoundingClientRect(); return r.width>2 && r.height>2; };" +
            "    const findDeep = (pred) => {" +
            "      const seen = new Set(); let found = null;" +
            "      const walk = (root) => {" +
            "        if (!root || seen.has(root) || found) return; seen.add(root);" +
            "        if (targetId > 0) { const hit = root.querySelector('[data-bot-idx=\"' + targetId + '\"]'); if (hit) { found = hit; return; } }" +
            "        else if (targetSel) { try { const hit = root.querySelector(targetSel); if (hit && isVis(hit)) { found = hit; return; } } catch(e) {} }" +
            "        const all = root.querySelectorAll('*');" +
            "        for (let i = 0; i < all.length && !found; i++) { if (all[i].shadowRoot) walk(all[i].shadowRoot); }" +
            "      };" +
            "      walk(document); return found;" +
            "    };" +
            "    let el = (targetId > 0 || targetSel) ? findDeep() : null;" +
            "    if (!el && targetText) {" +
            "      const scope = document.querySelector('[role=\"dialog\"],[role=\"alertdialog\"],dialog[open]') || document;" +
            "      const nodes = Array.from(scope.querySelectorAll('a,button,input,select,textarea,[role=\"button\"],[role=\"link\"],[role=\"menuitem\"],[role=\"option\"],[role=\"tab\"],[onclick],label,summary')).filter(isVis);" +
            "      const textOf = (n) => (n.getAttribute('aria-label') || n.innerText || n.textContent || n.value || n.placeholder || n.title || '').replace(/\\s+/g,' ').trim().toLowerCase();" +
            "      el = nodes.find(n => textOf(n) === targetText) || nodes.find(n => textOf(n).includes(targetText));" +
            "      if (!el && scope !== document) {" +
            "        const all = Array.from(document.querySelectorAll('a,button,input,select,textarea,[role=\"button\"],[role=\"link\"],[role=\"menuitem\"],[role=\"option\"],[role=\"tab\"],[onclick],label,summary')).filter(isVis);" +
            "        el = all.find(n => textOf(n) === targetText) || all.find(n => textOf(n).includes(targetText));" +
            "      }" +
            "    }" +
            "    if (!el) return JSON.stringify({ ok: false, error: 'Element not found on page.' });" +
            "    if (el.disabled || el.getAttribute('aria-disabled') === 'true') return JSON.stringify({ ok: false, error: 'Element is disabled.' });" +
            "    el.scrollIntoView({ block: 'center', inline: 'center' });" +
            "    if (el.focus) el.focus();" +
            "    const r = el.getBoundingClientRect();" +
            "    const cx = r.left + r.width / 2, cy = r.top + r.height / 2;" +
            "    const lbl = (el.getAttribute('aria-label')||el.innerText||el.value||'').replace(/\\s+/g,' ').trim().slice(0,80);" +
            "    try { if (window.__openbuaCursor) window.__openbuaCursor.clickAt(cx, cy, lbl.slice(0, 28)); } catch(e) {}" +
            "    for (const ev of ['pointerdown','mousedown','pointerup','mouseup']) {" +
            "      try { el.dispatchEvent(new MouseEvent(ev, { bubbles: true, cancelable: true, clientX: cx, clientY: cy })); } catch(e) {}" +
            "    }" +
            "    el.click();" +
            "    return JSON.stringify({ ok: true, tag: (el.tagName||'').toLowerCase(), label: lbl });" +
            "  } catch (err) {" +
            "    return JSON.stringify({ ok: false, error: String((err && err.message) || err) });" +
            "  }" +
            "})();", id == null ? 0 : id, safeText, safeSel);

        mainHandler.post(() -> {
            Tab active = getActiveTab();
            if (active == null) {
                future.complete(answer(false, "The browser has no page open."));
                return;
            }
            injectCursor(active.webView);
            active.webView.evaluateJavascript(js, result -> future.complete(readAnswer(result)));
        });
        return future;
    }

    // --- ACT: Input text by bot index (with optional Enter/submit) ---
    public CompletableFuture<JSONObject> inputTextById(int id, String text, boolean clear) {
        return inputTextById(id, text, clear, false);
    }

    public CompletableFuture<JSONObject> inputTextById(int id, String text, boolean clear, boolean submit) {
        CompletableFuture<JSONObject> future = new CompletableFuture<>();
        String safeText = org.json.JSONObject.quote(text != null ? text : "");
        String js = String.format(
            "(function() {" +
            "  try {" +
            "    const findById = (root, tid) => {" +
            "      let hit = root.querySelector('[data-bot-idx=\"' + tid + '\"]');" +
            "      if (hit) return hit;" +
            "      const all = root.querySelectorAll('*');" +
            "      for (let i = 0; i < all.length; i++) { if (all[i].shadowRoot) { hit = findById(all[i].shadowRoot, tid); if (hit) return hit; } }" +
            "      return null;" +
            "    };" +
            "    const el = findById(document, %d);" +
            "    if (!el) return JSON.stringify({ ok: false, error: 'No element with that ID is on the page.' });" +
            "    if (el.disabled || el.readOnly) return JSON.stringify({ ok: false, error: 'That field cannot be typed into.' });" +
            "    const tag = (el.tagName || '').toLowerCase();" +
            "    if (tag === 'select') {" +
            "      const wanted = %s;" +
            "      const options = Array.from(el.options || []);" +
            "      const match = options.find(o => o.value === wanted)" +
            "                 || options.find(o => (o.label || o.textContent || '').trim() === wanted.trim())" +
            "                 || options.find(o => (o.label || o.textContent || '').trim().toLowerCase().includes(wanted.trim().toLowerCase()));" +
            "      if (!match) return JSON.stringify({ ok: false, error: 'That dropdown has no option called ' + wanted," +
            "                                                          options: options.slice(0, 30).map(o => o.value) });" +
            "      el.value = match.value;" +
            "      el.dispatchEvent(new Event('input', { bubbles: true }));" +
            "      el.dispatchEvent(new Event('change', { bubbles: true }));" +
            "      return JSON.stringify({ ok: true, value: el.value });" +
            "    }" +
            "    el.scrollIntoView({ block: 'center', inline: 'center' });" +
            "    el.focus();" +
            "    try { const br = el.getBoundingClientRect(); if (window.__openbuaCursor) window.__openbuaCursor.typeAt(br.left + br.width / 2, br.top + br.height / 2, (el.placeholder || el.getAttribute('aria-label') || '').slice(0, 24)); } catch(e) {}" +
            "    const value = %s ? %s : (el.value || el.textContent || '') + %s;" +
            "    if (el.isContentEditable) {" +
            "      el.textContent = value;" +
            "    } else {" +
            "      let setter = null;" +
            "      let proto = Object.getPrototypeOf(el);" +
            "      while (proto && !setter) {" +
            "        const desc = Object.getOwnPropertyDescriptor(proto, 'value');" +
            "        if (desc && desc.set) setter = desc.set;" +
            "        else proto = Object.getPrototypeOf(proto);" +
            "      }" +
            "      if (setter) { setter.call(el, value); } else { el.value = value; }" +
            "    }" +
            "    el.dispatchEvent(new Event('input', { bubbles: true }));" +
            "    el.dispatchEvent(new Event('change', { bubbles: true }));" +
            "    if (%s) {" +
            "      const opts = { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true, cancelable: true };" +
            "      el.dispatchEvent(new KeyboardEvent('keydown', opts));" +
            "      el.dispatchEvent(new KeyboardEvent('keypress', opts));" +
            "      el.dispatchEvent(new KeyboardEvent('keyup', opts));" +
            "      if (el.form && typeof el.form.requestSubmit === 'function') { try { el.form.requestSubmit(); } catch(e) {} }" +
            "    }" +
            "    return JSON.stringify({ ok: true, submitted: %s, value: el.type === 'password' ? '[redacted]' : (el.value === undefined ? (el.textContent || '') : el.value) });" +
            "  } catch (err) {" +
            "    return JSON.stringify({ ok: false, error: String((err && err.message) || err) });" +
            "  }" +
            "})();", id, safeText, clear ? "true" : "false", safeText, safeText, submit ? "true" : "false", submit ? "true" : "false");

        mainHandler.post(() -> {
            Tab active = getActiveTab();
            if (active == null) {
                future.complete(answer(false, "The browser has no page open."));
                return;
            }
            injectCursor(active.webView);
            active.webView.evaluateJavascript(js, result -> future.complete(readAnswer(result)));
        });
        return future;
    }

    // --- ACT: Press keyboard key on active element ---
    public CompletableFuture<JSONObject> pressKey(String key) {
        CompletableFuture<JSONObject> future = new CompletableFuture<>();
        String safeKey = org.json.JSONObject.quote(key == null ? "Enter" : key.trim());
        String js = "(function(){" +
            "try{" +
            "const k=" + safeKey + ";" +
            "const codeMap={Enter:13,Escape:27,Tab:9,Backspace:8,ArrowDown:40,ArrowUp:38,ArrowLeft:37,ArrowRight:39,' ':32};" +
            "const kc=codeMap[k]||0;" +
            "const el=document.activeElement||document.body;" +
            "const o={key:k,code:k,keyCode:kc,which:kc,bubbles:true,cancelable:true};" +
            "el.dispatchEvent(new KeyboardEvent('keydown',o));" +
            "el.dispatchEvent(new KeyboardEvent('keypress',o));" +
            "el.dispatchEvent(new KeyboardEvent('keyup',o));" +
            "if(k==='Enter'&&el.form&&typeof el.form.requestSubmit==='function'){try{el.form.requestSubmit();}catch(e){}}" +
            "return JSON.stringify({ok:true,key:k});" +
            "}catch(e){return JSON.stringify({ok:false,error:String(e)});}" +
            "})();";
        mainHandler.post(() -> {
            Tab active = getActiveTab();
            if (active == null) {
                future.complete(answer(false, "The browser has no page open."));
                return;
            }
            injectCursor(active.webView);
            active.webView.evaluateJavascript(js, result -> future.complete(readAnswer(result)));
        });
        return future;
    }

    // --- ACT: Smart OpenBUA scroll (auto-resolves modal/feed/page scrollable container) ---
    public CompletableFuture<JSONObject> scrollSmart(String direction, String selector, int amount) {
        CompletableFuture<JSONObject> future = new CompletableFuture<>();
        String dir = direction == null ? "down" : direction.trim().toLowerCase();
        String safeDir = org.json.JSONObject.quote(dir);
        String safeSel = org.json.JSONObject.quote(selector == null ? "" : selector.trim());
        String js = "(function(){" +
            "try{" +
            "const dir=" + safeDir + ";const sel=" + safeSel + ";const amt=" + amount + ";" +
            "const canScroll=(el)=>el&&(el.scrollHeight-el.clientHeight>12)&&/(auto|scroll|overlay)/.test(getComputedStyle(el).overflowY);" +
            "let box=sel?document.querySelector(sel):null;" +
            "if(!box){" +
            "  const modal=document.querySelector('[role=\"dialog\"],[role=\"alertdialog\"],dialog[open]');" +
            "  if(modal){if(canScroll(modal))box=modal;else{const kids=modal.querySelectorAll('*');for(let i=0;i<kids.length;i++){if(canScroll(kids[i])){box=kids[i];break;}}}}" +
            "}" +
            "if(!box)box=document.scrollingElement||document.documentElement||document.body;" +
            "const vh=box===document.scrollingElement||box===document.documentElement||box===document.body?(window.innerHeight||800):(box.clientHeight||600);" +
            "const step=amt>0?amt:Math.round(vh*0.75);" +
            "const before=Math.round(box.scrollTop);" +
            "const max=Math.max(0,Math.round(box.scrollHeight-vh));" +
            "if(dir==='top')box.scrollTop=0;" +
            "else if(dir==='bottom')box.scrollTop=max;" +
            "else if(dir==='up')box.scrollTop=Math.max(0,before-step);" +
            "else box.scrollTop=Math.min(max,before+step);" +
            "const after=Math.round(box.scrollTop);" +
            "const percent=max>0?Math.min(100,Math.round((after/max)*100)):100;" +
            "try{if(window.__openbuaCursor)window.__openbuaCursor.scroll(dir);}catch(e){}" +
            "return JSON.stringify({ok:true,direction:dir,movedPx:after-before,beforeTop:before,afterTop:after,maxScroll:max,percent,atTop:after<=4,atBottom:max<=4||after>=max-8});" +
            "}catch(e){return JSON.stringify({ok:false,error:String(e)});}" +
            "})();";
        mainHandler.post(() -> {
            Tab active = getActiveTab();
            if (active == null) {
                future.complete(answer(false, "The browser has no page open."));
                return;
            }
            injectCursor(active.webView);
            active.webView.evaluateJavascript(js, result -> future.complete(readAnswer(result)));
        });
        return future;
    }

    // --- ACT: OpenBUA Instant Event-Driven Step Sequence (zero LLM round-trip lag) ---
    public CompletableFuture<JSONObject> runSteps(JSONArray steps, boolean stopOnError) {
        final Tab active = getActiveTab();
        if (active == null) {
            CompletableFuture<JSONObject> empty = new CompletableFuture<>();
            empty.complete(answer(false, "The browser has no page open."));
            return empty;
        }
        String stepsJson = steps == null ? "[]" : steps.toString();
        String script =
            "const steps = " + stepsJson + ";" +
            "const stopOnError = " + (stopOnError ? "true" : "false") + ";" +
            "const tStart = Date.now();" +
            "const isVis = (el) => { if (!el || el.nodeType !== 1) return false; const st = getComputedStyle(el); if (st.display==='none'||st.visibility==='hidden'||parseFloat(st.opacity||'1')===0) return false; const r = el.getBoundingClientRect(); return r.width>2 && r.height>2; };" +
            "const textOf = (n) => (n.getAttribute && n.getAttribute('aria-label') || n.innerText || n.textContent || n.value || n.placeholder || n.title || '').replace(/\\s+/g,' ').trim().toLowerCase();" +
            "const findDeepId = (root, tid) => { let h = root.querySelector('[data-bot-idx=\"'+tid+'\"]'); if (h) return h; const all = root.querySelectorAll('*'); for (let i=0;i<all.length;i++) if (all[i].shadowRoot) { h = findDeepId(all[i].shadowRoot, tid); if (h) return h; } return null; };" +
            "const findTarget = (s) => {" +
            "  if (s.id > 0) { const el = findDeepId(document, s.id); return el && isVis(el) ? el : el; }" +
            "  if (s.selector) { try { const el = document.querySelector(s.selector); if (el && isVis(el)) return el; } catch(e) {} }" +
            "  if (s.text) {" +
            "    const q = String(s.text).trim().toLowerCase();" +
            "    const scope = document.querySelector('[role=\"dialog\"],[role=\"alertdialog\"],dialog[open]') || document;" +
            "    const sel = 'a,button,input,select,textarea,[contenteditable],[role=\"button\"],[role=\"link\"],[role=\"textbox\"],[role=\"menuitem\"],[role=\"option\"],[role=\"tab\"],[onclick],label,summary';" +
            "    const pick = (root) => { const list = Array.from(root.querySelectorAll(sel)).filter(isVis); return list.find(n => textOf(n) === q) || list.find(n => textOf(n).includes(q)); };" +
            "    return pick(scope) || (scope !== document ? pick(document) : null);" +
            "  }" +
            "  return null;" +
            "};" +
            "const waitFor = (fn, maxMs) => new Promise((resolve) => {" +
            "  const hit = fn(); if (hit) return resolve(hit);" +
            "  let done = false; let obs = null; let iv = null; let to = null;" +
            "  const finish = (v) => { if (done) return; done = true; try{obs&&obs.disconnect();}catch(e){} clearInterval(iv); clearTimeout(to); resolve(v); };" +
            "  const check = () => { const v = fn(); if (v) finish(v); };" +
            "  try { obs = new MutationObserver(check); obs.observe(document.documentElement || document, { childList: true, subtree: true, attributes: true }); } catch(e) {}" +
            "  iv = setInterval(check, 50);" +
            "  to = setTimeout(() => finish(fn()), Math.max(100, Math.min(5000, maxMs || 1500)));" +
            "});" +
            "const results = []; let completed = 0;" +
            "for (let i = 0; i < Math.min(steps.length, 12); i++) {" +
            "  const s = steps[i] || {}; const op = String(s.op || '').toLowerCase(); const st0 = Date.now();" +
            "  const maxWait = Math.max(100, Math.min(5000, Number(s.waitForMs || s.wait_for_ms || 1500)));" +
            "  try {" +
            "    if (op === 'wait_for') {" +
            "      const gone = !!s.gone;" +
            "      const q = String(s.text || '').trim().toLowerCase();" +
            "      const ok = await waitFor(() => {" +
            "        const present = s.selector ? !!(document.querySelector(s.selector) && isVis(document.querySelector(s.selector))) : (q ? (document.body && (document.body.innerText || '').toLowerCase().includes(q)) : true);" +
            "        return gone ? !present : present;" +
            "      }, maxWait);" +
            "      if (!ok) throw new Error('Timed out waiting for ' + (s.text || s.selector || 'condition'));" +
            "      results.push({ index: i, op, ok: true, elapsedMs: Date.now() - st0, message: 'Condition ready' }); completed++;" +
            "    } else if (op === 'scroll') {" +
            "      const dir = String(s.direction || 'down').toLowerCase();" +
            "      const box = (s.selector && document.querySelector(s.selector)) || document.scrollingElement || document.documentElement || document.body;" +
            "      const vh = window.innerHeight || 800; const step = Number(s.amount) > 0 ? Number(s.amount) : Math.round(vh * 0.75);" +
            "      const max = Math.max(0, box.scrollHeight - vh);" +
            "      if (dir === 'top') box.scrollTop = 0; else if (dir === 'bottom') box.scrollTop = max; else if (dir === 'up') box.scrollTop = Math.max(0, box.scrollTop - step); else box.scrollTop = Math.min(max, box.scrollTop + step);" +
            "      try { if (window.__openbuaCursor) window.__openbuaCursor.scroll(dir); } catch(e) {}" +
            "      results.push({ index: i, op, ok: true, elapsedMs: Date.now() - st0, message: 'Scrolled ' + dir }); completed++;" +
            "    } else if (op === 'key') {" +
            "      const k = String(s.key || 'Enter'); const el = document.activeElement || document.body;" +
            "      const kc = ({Enter:13,Escape:27,Tab:9,Backspace:8,ArrowDown:40,ArrowUp:38})[k] || 0;" +
            "      const o = { key: k, code: k, keyCode: kc, which: kc, bubbles: true, cancelable: true };" +
            "      el.dispatchEvent(new KeyboardEvent('keydown', o)); el.dispatchEvent(new KeyboardEvent('keypress', o)); el.dispatchEvent(new KeyboardEvent('keyup', o));" +
            "      if (k === 'Enter' && el.form && el.form.requestSubmit) { try { el.form.requestSubmit(); } catch(e) {} }" +
            "      results.push({ index: i, op, ok: true, elapsedMs: Date.now() - st0, message: 'Pressed ' + k }); completed++;" +
            "    } else if (op === 'click') {" +
            "      const el = await waitFor(() => { const t = findTarget(s); return t && !t.disabled && t.getAttribute('aria-disabled') !== 'true' ? t : null; }, maxWait);" +
            "      if (!el) throw new Error('Target not found: ' + (s.id || s.text || s.selector || 'unknown'));" +
            "      el.scrollIntoView({ block: 'center', inline: 'center' }); if (el.focus) el.focus();" +
            "      const r = el.getBoundingClientRect(); const cx = r.left + r.width/2, cy = r.top + r.height/2;" +
            "      try { if (window.__openbuaCursor) window.__openbuaCursor.clickAt(cx, cy, textOf(el).slice(0, 26)); } catch(e) {}" +
            "      for (const ev of ['pointerdown','mousedown','pointerup','mouseup']) { try { el.dispatchEvent(new MouseEvent(ev, { bubbles: true, cancelable: true, clientX: cx, clientY: cy })); } catch(e) {} }" +
            "      el.click();" +
            "      results.push({ index: i, op, ok: true, elapsedMs: Date.now() - st0, message: 'Clicked ' + (textOf(el) || el.tagName).slice(0, 60) }); completed++;" +
            "    } else if (op === 'type' || op === 'fill') {" +
            "      const el = await waitFor(() => { const t = findTarget(s); return t && !t.disabled && !t.readOnly ? t : null; }, maxWait);" +
            "      if (!el) throw new Error('Input not found: ' + (s.id || s.text || s.selector || 'unknown'));" +
            "      const valStr = String(s.value !== undefined ? s.value : (s.text_value !== undefined ? s.text_value : (s.id || s.selector ? (s.text || '') : '')));" +
            "      const clear = s.clear !== undefined ? !!s.clear : (op === 'fill');" +
            "      el.scrollIntoView({ block: 'center', inline: 'center' }); el.focus();" +
            "      try { const br = el.getBoundingClientRect(); if (window.__openbuaCursor) window.__openbuaCursor.typeAt(br.left + br.width/2, br.top + br.height/2, (el.placeholder || '').slice(0, 24)); } catch(e) {}" +
            "      const tag = (el.tagName || '').toLowerCase();" +
            "      if (tag === 'select') {" +
            "        const opts = Array.from(el.options || []); const m = opts.find(o => o.value === valStr || (o.label||o.textContent||'').trim().toLowerCase() === valStr.trim().toLowerCase());" +
            "        if (!m) throw new Error('Option not found: ' + valStr);" +
            "        el.value = m.value;" +
            "      } else if (el.isContentEditable) {" +
            "        el.textContent = clear ? valStr : (el.textContent || '') + valStr;" +
            "      } else {" +
            "        const nextVal = clear ? valStr : (el.value || '') + valStr;" +
            "        let setter = null, proto = Object.getPrototypeOf(el);" +
            "        while (proto && !setter) { const d = Object.getOwnPropertyDescriptor(proto, 'value'); if (d && d.set) setter = d.set; else proto = Object.getPrototypeOf(proto); }" +
            "        if (setter) setter.call(el, nextVal); else el.value = nextVal;" +
            "      }" +
            "      el.dispatchEvent(new Event('input', { bubbles: true })); el.dispatchEvent(new Event('change', { bubbles: true }));" +
            "      if (s.enter || s.submit) {" +
            "        const o = { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true, cancelable: true };" +
            "        el.dispatchEvent(new KeyboardEvent('keydown', o)); el.dispatchEvent(new KeyboardEvent('keypress', o)); el.dispatchEvent(new KeyboardEvent('keyup', o));" +
            "        if (el.form && el.form.requestSubmit) { try { el.form.requestSubmit(); } catch(e) {} }" +
            "      }" +
            "      results.push({ index: i, op, ok: true, elapsedMs: Date.now() - st0, message: 'Entered ' + valStr.length + ' chars' + ((s.enter||s.submit)?' + Enter':'') }); completed++;" +
            "    } else {" +
            "      throw new Error('Unknown step op: ' + op);" +
            "    }" +
            "    if (i + 1 < steps.length) await new Promise(r => setTimeout(r, 60));" +
            "  } catch (err) {" +
            "    results.push({ index: i, op, ok: false, elapsedMs: Date.now() - st0, message: String((err && err.message) || err) });" +
            "    if (stopOnError) break;" +
            "  }" +
            "}" +
            "return { ok: completed === results.length && results.every(r => r.ok), completed, total: Math.min(steps.length, 12), totalElapsedMs: Date.now() - tStart, steps: results };";

        return evalBridgeAsync(active, script, 22000, "{\"ok\":false,\"error\":\"Step sequence timed out\",\"steps\":[]}")
            .thenApply(raw -> {
                try { return new JSONObject(raw); }
                catch (Exception e) { return answer(false, "Invalid step response"); }
            });
    }

    /** The answer of a page, with the reason when there is one. */
    private static JSONObject answer(boolean ok, String message) {
        try {
            JSONObject json = new JSONObject();
            json.put("ok", ok);
            if (message != null) json.put("error", message);
            return json;
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    /**
     * Reads the answer of a script that answers with a JSON string.
     *
     * A script that answers with a string arrives here quoted, so the string is read first and
     * the JSON inside it after that.
     */
    private static JSONObject readAnswer(String raw) {
        if (raw == null || raw.isEmpty() || "null".equals(raw)) {
            return answer(false, "The page did not answer.");
        }
        try {
            String text = raw.trim();
            if (text.startsWith("\"")) {
                Object value = new org.json.JSONTokener(text).nextValue();
                text = value == null ? "" : String.valueOf(value);
            }
            return new JSONObject(text);
        } catch (Exception e) {
            return answer(false, "The page did not answer.");
        }
    }

    // --- ACT: Tap coordinates directly on WebView memory buffer ---
    public void tapCoordinates(float x, float y) {
        mainHandler.post(() -> {
            Tab active = getActiveTab();
            if (active == null) return;
            long downTime = SystemClock.uptimeMillis();
            MotionEvent down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 0);
            MotionEvent up = MotionEvent.obtain(downTime, downTime + 50, MotionEvent.ACTION_UP, x, y, 0);
            active.webView.dispatchTouchEvent(down);
            active.webView.dispatchTouchEvent(up);
            down.recycle();
            up.recycle();
            injectCursor(active.webView);
            active.webView.evaluateJavascript(
                "try{var d=window.devicePixelRatio||1;if(window.__openbuaCursor)window.__openbuaCursor.clickAt(" + x + "/d," + y + "/d,'Tap');}catch(e){}",
                null
            );
        });
    }

    // --- ACT: Scroll page or element ---
    public void scroll(int dx, int dy) {
        mainHandler.post(() -> {
            Tab active = getActiveTab();
            if (active == null) return;
            active.webView.evaluateJavascript(String.format("window.scrollBy(%d, %d);", dx, dy), null);
        });
    }

    // --- VISION: Capture lightweight scaled off-screen snapshot from WebView buffer ---
    public CompletableFuture<String> captureScreenshotBase64(int targetWidth, int targetHeight) {
        return captureScreenshotBase64(targetWidth, targetHeight, 70);
    }

    public CompletableFuture<String> captureScreenshotBase64(int maxWidth, int maxHeight, int quality) {
        CompletableFuture<String> future = new CompletableFuture<>();
        mainHandler.post(() -> {
            try {
                Tab active = getActiveTab();
                if (active == null) {
                    future.completeExceptionally(new IllegalStateException("The browser has no page open."));
                    return;
                }
                int srcW = active.webView.getWidth() > 0 ? active.webView.getWidth() : 1080;
                int srcH = active.webView.getHeight() > 0 ? active.webView.getHeight() : 1920;
                int capW = maxWidth > 0 ? Math.min(srcW, maxWidth) : srcW;
                int capH = maxHeight > 0 ? Math.min(srcH, maxHeight) : srcH;
                float scale = Math.min(1f, Math.min((float) capW / srcW, (float) capH / srcH));
                int outW = Math.max(1, Math.round(srcW * scale));
                int outH = Math.max(1, Math.round(srcH * scale));

                Bitmap bitmap = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888);
                Canvas canvas = new Canvas(bitmap);
                if (scale < 0.999f) canvas.scale(scale, scale);
                active.webView.draw(canvas);

                ByteArrayOutputStream stream = new ByteArrayOutputStream();
                int safeQ = Math.max(40, Math.min(90, quality));
                bitmap.compress(Bitmap.CompressFormat.JPEG, safeQ, stream);
                byte[] bytes = stream.toByteArray();
                bitmap.recycle();
                future.complete(Base64.encodeToString(bytes, Base64.NO_WRAP));
            } catch (Throwable t) {
                future.completeExceptionally(t);
            }
        });
        return future;
    }

    // --- HUMAN HANDOFF ---
    public CompletableFuture<String> requestHumanIntervention(String reason) {
        this.waitingForHuman = true;
        this.humanRequestReason = reason != null ? reason : "Please complete this step in the browser and hand back to the bot.";
        this.humanHandbackFuture = new CompletableFuture<>();

        BrowserListener l = listener;
        if (l != null) {
            mainHandler.post(() -> l.onHumanInterventionRequested(botId, humanRequestReason));
        }

        return this.humanHandbackFuture;
    }

    public void completeHumanIntervention(String userNotes) {
        this.waitingForHuman = false;
        CompletableFuture<String> future = this.humanHandbackFuture;
        this.humanHandbackFuture = null;
        if (future != null && !future.isDone()) {
            future.complete(userNotes != null ? userNotes : "Human handoff completed");
        }

        BrowserListener l = listener;
        if (l != null) {
            mainHandler.post(() -> l.onHumanInterventionResolved(botId));
        }
    }

    public void destroy() {
        mainHandler.post(() -> {
            for (Tab tab : new ArrayList<>(tabs)) {
                if (tab.webView.getParent() != null) {
                    ((ViewGroup) tab.webView.getParent()).removeView(tab.webView);
                }
                tab.webView.destroy();
            }
            tabs.clear();
        });
    }
}
