package dev.pocket.agent;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;

/**
 * Loopback HTTP server on 127.0.0.1:18890 exposing browser automation tools
 * directly to local backend bots without requiring OS accessibility or ADB.
 */
public class BotBrowserServer extends Thread {
    private static final String TAG = "BotBrowserServer";
    public static final int DEFAULT_PORT = 18890;

    private static volatile BotBrowserServer activeServer;

    public static synchronized void startServer(Context context) {
        if (activeServer != null && activeServer.isAlive()) return;
        try {
            activeServer = new BotBrowserServer(context, DEFAULT_PORT);
            activeServer.start();
            Log.i(TAG, "BotBrowserServer started on port " + DEFAULT_PORT);
        } catch (Exception e) {
            Log.e(TAG, "Failed to start BotBrowserServer", e);
        }
    }

    public static synchronized void stopServer() {
        if (activeServer != null) {
            activeServer.shutdown();
            activeServer = null;
        }
    }

    private final Context context;
    private final int port;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService workers = Executors.newCachedThreadPool();
    private volatile ServerSocket serverSocket;
    private volatile boolean running = true;

    public BotBrowserServer(Context context, int port) {
        super("bot-browser-server");
        this.context = context.getApplicationContext();
        this.port = port;
    }

    private String getExpectedToken() {
        try {
            File tokenFile = new File(context.getFilesDir(), "state/token.json");
            if (tokenFile.exists()) {
                return (String) new JSONTokener(Io.text(tokenFile)).nextValue();
            }
        } catch (Exception ignored) {}
        return "";
    }

    @Override
    public void run() {
        try {
            serverSocket = new ServerSocket();
            serverSocket.setReuseAddress(true);
            serverSocket.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 32);

            while (running && !serverSocket.isClosed()) {
                try {
                    Socket client = serverSocket.accept();
                    client.setSoTimeout(310000); // Allow long-poll for human handoff
                    workers.execute(() -> handleClient(client));
                } catch (SocketException e) {
                    if (!running) break;
                } catch (Exception e) {
                    Log.w(TAG, "Error accepting client", e);
                }
            }
        } catch (Exception e) {
            if (running) Log.e(TAG, "Server socket failed", e);
        } finally {
            shutdown();
        }
    }

    private void handleClient(Socket socket) {
        try (InputStream in = new BufferedInputStream(socket.getInputStream());
             OutputStream out = new BufferedOutputStream(socket.getOutputStream())) {

            ByteArrayOutputStream lineBuf = new ByteArrayOutputStream();
            String requestLine = null;
            Map<String, String> headers = new HashMap<>();

            int b;
            while ((b = in.read()) != -1) {
                if (b == '\n') {
                    String line = lineBuf.toString(StandardCharsets.UTF_8.name()).trim();
                    lineBuf.reset();
                    if (line.isEmpty()) break; // End of headers
                    if (requestLine == null) {
                        requestLine = line;
                    } else {
                        int colon = line.indexOf(':');
                        if (colon > 0) {
                            headers.put(line.substring(0, colon).trim().toLowerCase(Locale.ROOT),
                                        line.substring(colon + 1).trim());
                        }
                    }
                } else if (b != '\r') {
                    lineBuf.write(b);
                }
            }

            if (requestLine == null) return;
            String[] parts = requestLine.split(" ");
            if (parts.length < 2) return;

            String method = parts[0].toUpperCase(Locale.ROOT);
            String rawPath = parts[1];
            String path = rawPath.contains("?") ? rawPath.substring(0, rawPath.indexOf("?")) : rawPath;

            // Ping does not require token
            if (path.equals("/ping") && method.equals("GET")) {
                JSONObject res = new JSONObject();
                res.put("success", true);
                res.put("service", "pocket-bot-browser");
                res.put("activeBots", new JSONArray(BotBrowserManager.get().getActiveBotIds()));
                sendJson(out, 200, res);
                return;
            }

            // Auth check
            String expected = getExpectedToken();
            String authHeader = headers.get("authorization");
            String customToken = headers.get("x-bot-token");
            String suppliedToken = "";
            if (authHeader != null && authHeader.startsWith("Bearer ")) {
                suppliedToken = authHeader.substring(7).trim();
            } else if (customToken != null) {
                suppliedToken = customToken.trim();
            }

            if (!expected.isEmpty() && !expected.equals(suppliedToken)) {
                sendJson(out, 403, new JSONObject().put("error", "Unauthorized: Invalid bot token"));
                return;
            }

            // Read request body if present
            byte[] bodyBytes = new byte[0];
            String clHeader = headers.get("content-length");
            if (clHeader != null) {
                try {
                    int length = Integer.parseInt(clHeader);
                    if (length > 0 && length < 10 * 1024 * 1024) {
                        bodyBytes = new byte[length];
                        int totalRead = 0;
                        while (totalRead < length) {
                            int read = in.read(bodyBytes, totalRead, length - totalRead);
                            if (read == -1) break;
                            totalRead += read;
                        }
                    }
                } catch (NumberFormatException ignored) {}
            }

            JSONObject body = new JSONObject();
            if (bodyBytes.length > 0) {
                try {
                    body = new JSONObject(new String(bodyBytes, StandardCharsets.UTF_8));
                } catch (Exception ignored) {}
            }

            // Route matching: /browser/:botId/...
            if (path.startsWith("/browser/")) {
                handleBrowserRoute(out, method, path, body);
            } else {
                sendJson(out, 404, new JSONObject().put("error", "Not found: " + path));
            }

        } catch (Exception e) {
            Log.w(TAG, "Request handling failed", e);
        } finally {
            try { socket.close(); } catch (Exception ignored) {}
        }
    }

    private void handleBrowserRoute(OutputStream out, String method, String path, JSONObject body) throws Exception {
        // Path pattern: /browser/{botId}/{action}
        String[] tokens = path.split("/");
        if (tokens.length < 4) {
            sendJson(out, 400, new JSONObject().put("error", "Invalid route structure"));
            return;
        }

        String botId = tokens[2];
        String action = tokens[3];

        BotBrowserInstance browser = BotBrowserManager.get().getOrCreate(context, botId);
        if (browser == null) {
            sendJson(out, 500, new JSONObject().put("error", "Failed to create or access browser for bot " + botId));
            return;
        }

        switch (action) {
            case "state": {
                JSONObject res = new JSONObject();
                res.put("botId", botId);
                res.put("url", browser.getCurrentUrl());
                res.put("title", browser.getCurrentTitle());
                res.put("isLoading", browser.isLoading());
                res.put("progress", browser.getLoadProgress());
                res.put("waitingForHuman", browser.isWaitingForHuman());
                res.put("humanRequestReason", browser.getHumanRequestReason());
                res.put("canGoBack", browser.canGoBack());
                res.put("canGoForward", browser.canGoForward());
                res.put("lastError", browser.getLastError());
                res.put("activeTab", browser.getActiveIndex());
                res.put("tabCount", browser.getTabCount());
                res.put("tabs", browser.tabSummaries());
                sendJson(out, 200, res);
                break;
            }

            case "tabs": {
                JSONObject res = new JSONObject();
                res.put("activeTab", browser.getActiveIndex());
                res.put("tabCount", browser.getTabCount());
                res.put("tabs", browser.tabSummaries());
                sendJson(out, 200, res);
                break;
            }

            case "newtab": {
                String url = body.optString("url", "");
                BotBrowserInstance.Tab tab = browser.openTab(url);
                if (!url.isEmpty() && body.optBoolean("waitForLoad", true)) {
                    waitForPageLoad(browser, 0, false);
                }
                JSONObject res = new JSONObject()
                    .put("success", true)
                    .put("tabIndex", browser.getActiveIndex())
                    .put("tabCount", browser.getTabCount())
                    .put("url", tab == null ? "" : tab.url)
                    .put("tabs", browser.tabSummaries());
                if (body.optBoolean("observe", true)) attachDom(browser, res, "", 0, 40, true);
                sendJson(out, 200, res);
                break;
            }

            case "switchtab": {
                int index = body.optInt("index", -1);
                if (!browser.switchTab(index)) {
                    sendJson(out, 400, new JSONObject().put("error", "No tab at index " + index));
                    return;
                }
                JSONObject res = new JSONObject()
                    .put("success", true)
                    .put("activeTab", browser.getActiveIndex())
                    .put("url", browser.getCurrentUrl())
                    .put("title", browser.getCurrentTitle())
                    .put("tabs", browser.tabSummaries());
                if (body.optBoolean("observe", true)) attachDom(browser, res, "", 0, 40, true);
                sendJson(out, 200, res);
                break;
            }

            case "closetab": {
                int index = body.optInt("index", -1);
                if (!browser.closeTab(index)) {
                    sendJson(out, 400, new JSONObject().put("error", "That tab cannot be closed."));
                    return;
                }
                sendJson(out, 200, new JSONObject()
                    .put("success", true)
                    .put("activeTab", browser.getActiveIndex())
                    .put("tabCount", browser.getTabCount())
                    .put("tabs", browser.tabSummaries()));
                break;
            }

            case "navigate": {
                String url = body.optString("url");
                if (url.isEmpty()) {
                    sendJson(out, 400, new JSONObject().put("error", "Missing url parameter"));
                    return;
                }
                // A page can be opened in a tab of its own, so the one in front is left as it is.
                if (body.has("tab")) browser.switchTab(body.optInt("tab", -1));
                boolean waitForLoad = body.optBoolean("waitForLoad", true);
                long before = browser.navigationCount();
                browser.navigate(url);

                if (waitForLoad) {
                    waitForPageLoad(browser, before, true);
                }

                JSONObject res = new JSONObject();
                res.put("success", true);
                res.put("url", browser.getCurrentUrl());
                res.put("title", browser.getCurrentTitle());
                res.put("isLoading", browser.isLoading());
                if (body.optBoolean("observe", true)) attachDom(browser, res, "", 0, 40, true);
                sendJson(out, 200, res);
                break;
            }

            case "dom": {
                try {
                    String query = body.optString("query", "");
                    int offset = body.optInt("offset", 0);
                    int limit = body.optInt("limit", 40);
                    boolean includeText = body.optBoolean("includeText", true);
                    String domJson = browser.extractInteractiveDom(query, offset, limit, includeText).get(8, TimeUnit.SECONDS);
                    sendRawJson(out, 200, domJson);
                } catch (Exception e) {
                    sendJson(out, 500, new JSONObject().put("error", "DOM extraction failed: " + e.getMessage()));
                }
                break;
            }

            case "click": {
                JSONObject res;
                if (body.has("id") || body.has("text") || body.has("selector")) {
                    Integer id = body.has("id") ? body.optInt("id", 0) : null;
                    String text = body.optString("text", "");
                    String selector = body.optString("selector", "");
                    JSONObject ans = browser.clickElement(id != null && id > 0 ? id : null, text, selector).get(6, TimeUnit.SECONDS);
                    boolean success = ans.optBoolean("ok", false);
                    res = new JSONObject().put("success", success);
                    if (id != null && id > 0) res.put("id", id);
                    if (ans.has("label")) res.put("label", ans.optString("label"));
                    if (!success && ans.has("error")) res.put("error", ans.optString("error"));
                } else if (body.has("x") && body.has("y")) {
                    float x = (float) body.getDouble("x");
                    float y = (float) body.getDouble("y");
                    browser.tapCoordinates(x, y);
                    res = new JSONObject().put("success", true).put("x", x).put("y", y);
                } else {
                    sendJson(out, 400, new JSONObject().put("error", "Provide 'id', 'text', 'selector', or coordinates 'x' and 'y'"));
                    return;
                }
                if (res.optBoolean("success", false) && body.optBoolean("observe", true)) {
                    settleAfterAction(browser, 180);
                    attachDom(browser, res, "", 0, 40, true);
                }
                sendJson(out, 200, res);
                break;
            }

            case "type": {
                int id = body.optInt("id", -1);
                String text = body.optString("text", "");
                boolean clear = body.optBoolean("clear", false);
                boolean submit = body.optBoolean("submit", false) || body.optBoolean("enter", false);
                if (id <= 0) {
                    sendJson(out, 400, new JSONObject().put("error", "Missing or invalid element id"));
                    return;
                }
                JSONObject answer = browser.inputTextById(id, text, clear, submit).get(5, TimeUnit.SECONDS);
                boolean success = answer.optBoolean("ok", false);
                JSONObject res = new JSONObject().put("success", success).put("id", id);
                // The reason travels with the answer, so the agent is told why the text did not go in.
                if (!success && answer.has("error")) res.put("error", answer.optString("error"));
                if (answer.has("options")) res.put("options", answer.optJSONArray("options"));
                if (answer.has("value")) res.put("value", answer.optString("value"));
                if (submit) res.put("submitted", true);
                if (success && body.optBoolean("observe", true)) {
                    settleAfterAction(browser, submit ? 300 : 120);
                    attachDom(browser, res, "", 0, 40, true);
                }
                sendJson(out, 200, res);
                break;
            }

            case "key": {
                String key = body.optString("key", "Enter");
                JSONObject ans = browser.pressKey(key).get(5, TimeUnit.SECONDS);
                JSONObject res = new JSONObject().put("success", ans.optBoolean("ok", false)).put("key", key);
                if (ans.has("error")) res.put("error", ans.optString("error"));
                if (res.optBoolean("success", false) && body.optBoolean("observe", true)) {
                    settleAfterAction(browser, 180);
                    attachDom(browser, res, "", 0, 40, true);
                }
                sendJson(out, 200, res);
                break;
            }

            case "scroll": {
                String direction = body.optString("direction", "");
                String selector = body.optString("selector", "");
                int amount = body.optInt("amount", 0);
                if (direction.isEmpty()) {
                    int dy = body.optInt("dy", 400);
                    direction = dy < 0 ? "up" : "down";
                    if (amount == 0) amount = Math.abs(dy);
                }
                JSONObject ans = browser.scrollSmart(direction, selector, amount).get(5, TimeUnit.SECONDS);
                JSONObject res = new JSONObject()
                    .put("success", ans.optBoolean("ok", true))
                    .put("direction", direction)
                    .put("movedPx", ans.optInt("movedPx", 0))
                    .put("percent", ans.optInt("percent", 0))
                    .put("atTop", ans.optBoolean("atTop", false))
                    .put("atBottom", ans.optBoolean("atBottom", false));
                if (body.optBoolean("observe", true)) {
                    settleAfterAction(browser, 120);
                    attachDom(browser, res, "", 0, 40, true);
                }
                sendJson(out, 200, res);
                break;
            }

            case "run_steps": {
                JSONArray steps = body.optJSONArray("steps");
                if (steps == null || steps.length() == 0 || steps.length() > 12) {
                    sendJson(out, 400, new JSONObject().put("error", "Provide between 1 and 12 steps"));
                    return;
                }
                boolean stopOnError = body.optBoolean("stopOnError", true);
                JSONObject res = browser.runSteps(steps, stopOnError).get(25, TimeUnit.SECONDS);
                res.put("success", res.optBoolean("ok", false));
                if (body.optBoolean("observe", true)) {
                    settleAfterAction(browser, 220);
                    attachDom(browser, res, "", 0, 40, true);
                }
                sendJson(out, 200, res);
                break;
            }

            case "screenshot": {
                try {
                    int width = body.optInt("width", 540);
                    int height = body.optInt("height", 960);
                    int quality = body.optInt("quality", 70);
                    String base64 = browser.captureScreenshotBase64(width, height, quality).get(6, TimeUnit.SECONDS);
                    JSONObject res = new JSONObject();
                    res.put("success", true);
                    res.put("mimeType", "image/jpeg");
                    res.put("screenshot", base64);
                    sendJson(out, 200, res);
                } catch (Exception e) {
                    sendJson(out, 500, new JSONObject().put("error", "Screenshot capture failed: " + e.getMessage()));
                }
                break;
            }

            case "ask_human": {
                String reason = body.optString("reason", "Please complete this step in the browser and hand back to the bot.");
                long timeoutMs = body.optLong("timeoutMs", 300000); // 5 minutes default

                try {
                    CompletableFuture<String> future = browser.requestHumanIntervention(reason);
                    String userNotes = future.get(timeoutMs, TimeUnit.MILLISECONDS);
                    JSONObject res = new JSONObject();
                    res.put("success", true);
                    res.put("userNotes", userNotes);
                    res.put("url", browser.getCurrentUrl());
                    res.put("title", browser.getCurrentTitle());
                    sendJson(out, 200, res);
                } catch (TimeoutException e) {
                    browser.completeHumanIntervention("Timeout waiting for human assistance");
                    sendJson(out, 408, new JSONObject().put("error", "Timed out waiting for human handoff"));
                } catch (Exception e) {
                    sendJson(out, 500, new JSONObject().put("error", "Human handoff error: " + e.getMessage()));
                }
                break;
            }

            case "complete_human": {
                String userNotes = body.optString("userNotes", "Completed by user");
                browser.completeHumanIntervention(userNotes);
                sendJson(out, 200, new JSONObject().put("success", true).put("userNotes", userNotes));
                break;
            }

            case "action": {
                String cmd = body.optString("cmd", "");
                if (cmd.equals("back")) browser.goBack();
                else if (cmd.equals("forward")) browser.goForward();
                else if (cmd.equals("reload")) browser.reload();
                else {
                    sendJson(out, 400, new JSONObject().put("error", "Unknown cmd: " + cmd));
                    return;
                }
                JSONObject res = new JSONObject().put("success", true).put("cmd", cmd);
                if (body.optBoolean("observe", true)) {
                    settleAfterAction(browser, 300);
                    attachDom(browser, res, "", 0, 40, true);
                }
                sendJson(out, 200, res);
                break;
            }

            default:
                sendJson(out, 404, new JSONObject().put("error", "Unknown browser action: " + action));
        }
    }

    private void waitForPageLoad(BotBrowserInstance browser, long beforeNavCount, boolean waitForStart) throws InterruptedException {
        if (waitForStart) {
            long started = System.currentTimeMillis() + 6000;
            while (System.currentTimeMillis() < started && browser.navigationCount() == beforeNavCount) {
                Thread.sleep(40);
            }
        }
        long deadline = System.currentTimeMillis() + 9000;
        while (System.currentTimeMillis() < deadline) {
            Thread.sleep(60);
            if (!browser.isLoading() && browser.getLoadProgress() >= 95) {
                Thread.sleep(140);
                break;
            }
        }
    }

    private void settleAfterAction(BotBrowserInstance browser, long minDelayMs) throws InterruptedException {
        Thread.sleep(minDelayMs);
        if (browser.isLoading()) {
            waitForPageLoad(browser, 0, false);
        }
    }

    private void attachDom(BotBrowserInstance browser, JSONObject res, String query, int offset, int limit, boolean includeText) {
        try {
            String domJson = browser.extractInteractiveDom(query, offset, limit, includeText).get(5, TimeUnit.SECONDS);
            res.put("dom", new JSONObject(domJson));
        } catch (Exception ignored) {
        }
    }

    private void sendJson(OutputStream out, int status, JSONObject json) throws IOException {
        sendRawJson(out, status, json.toString());
    }

    private void sendRawJson(OutputStream out, int status, String jsonStr) throws IOException {
        byte[] payload = jsonStr.getBytes(StandardCharsets.UTF_8);
        String statusText = status == 200 ? "OK" : status == 400 ? "Bad Request" : status == 403 ? "Forbidden" : status == 404 ? "Not Found" : status == 408 ? "Request Timeout" : "Internal Server Error";
        String header = "HTTP/1.1 " + status + " " + statusText + "\r\n" +
                        "Content-Type: application/json; charset=utf-8\r\n" +
                        "Content-Length: " + payload.length + "\r\n" +
                        "Connection: close\r\n" +
                        "\r\n";
        out.write(header.getBytes(StandardCharsets.UTF_8));
        out.write(payload);
        out.flush();
    }

    public void shutdown() {
        running = false;
        try {
            if (serverSocket != null && !serverSocket.isClosed()) {
                serverSocket.close();
            }
        } catch (Exception ignored) {}
        workers.shutdownNow();
    }
}
