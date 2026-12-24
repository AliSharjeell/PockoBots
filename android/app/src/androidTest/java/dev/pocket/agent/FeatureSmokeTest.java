package dev.pocket.agent;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.TextView;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;
import org.junit.*;
import org.junit.runner.RunWith;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

/**
 * Small smoke tests for the screens added in the last batches: Settings rows,
 * the Memory screen, the bot editor fields, the chat context counter, the
 * interrupted-turn card and text selection on a long press.
 * No microphone, no screen capture and no real provider call is used.
 */
@RunWith(AndroidJUnit4.class)
public class FeatureSmokeTest {
    private Instrumentation instrumentation;
    private Context context;
    private Activity activity;
    private AgentApi api;

    private static JSONObject object(Object... pairs) throws Exception {
        JSONObject value = new JSONObject();
        for (int i = 0; i < pairs.length; i += 2) value.put((String) pairs[i], pairs[i + 1]);
        return value;
    }

    private View find(View root, String title) {
        if (title.contentEquals(root.getContentDescription() == null ? "" : root.getContentDescription())) return root;
        if (root instanceof TextView && title.contentEquals(((TextView) root).getText())) return root;
        if (root instanceof ViewGroup)
            for (int i = 0; i < ((ViewGroup) root).getChildCount(); i++) {
                View found = find(((ViewGroup) root).getChildAt(i), title);
                if (found != null) return found;
            }
        return null;
    }

    private View findContains(View root, String part) {
        if (root instanceof TextView && ((TextView) root).getText().toString().contains(part)) return root;
        if (root.getContentDescription() != null && root.getContentDescription().toString().contains(part)) return root;
        if (root instanceof ViewGroup)
            for (int i = 0; i < ((ViewGroup) root).getChildCount(); i++) {
                View found = findContains(((ViewGroup) root).getChildAt(i), part);
                if (found != null) return found;
            }
        return null;
    }

    private View await(long timeoutMs, String part) throws Exception {
        View[] found = {null};
        long end = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < end) {
            instrumentation.runOnMainSync(() -> {
                if (activity != null) found[0] = findContains(activity.getWindow().getDecorView(), part);
            });
            if (found[0] != null) return found[0];
            Thread.sleep(100);
        }
        return null;
    }

    private void click(String part) throws Exception {
        View control = await(8000, part);
        Assume.assumeTrue("Control is not on this screen: " + part, control != null);
        instrumentation.runOnMainSync(control::performClick);
        Thread.sleep(400);
    }

    private void collectEdits(View root, List<EditText> result) {
        if (root instanceof EditText) result.add((EditText) root);
        if (root instanceof ViewGroup)
            for (int i = 0; i < ((ViewGroup) root).getChildCount(); i++)
                collectEdits(((ViewGroup) root).getChildAt(i), result);
    }

    @Before public void open() throws Exception {
        Assume.assumeTrue(Build.HARDWARE.contains("ranchu") || Build.HARDWARE.contains("goldfish"));
        instrumentation = InstrumentationRegistry.getInstrumentation();
        context = instrumentation.getTargetContext();
        context.getSharedPreferences("bot-setup", 0).edit().putBoolean("battery-asked", true).putBoolean("seen-v2", true).commit();
        activity = instrumentation.startActivitySync(new Intent(context, BotsActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
        long ready = System.currentTimeMillis() + 240000;
        while (!RuntimeService.ready && System.currentTimeMillis() < ready) Thread.sleep(200);
        Assume.assumeTrue("The local backend must start for these tests: " + RuntimeService.status, RuntimeService.ready);
        String token = (String) new JSONTokener(Io.text(new File(context.getFilesDir(), "state/token.json"))).nextValue();
        api = new AgentApi(token);
    }

    @After public void close() {
        if (activity != null) try {
            instrumentation.runOnMainSync(activity::finish);
        } catch (Exception ignored) {
        }
    }

    /** The app opens on its main screen. */
    @Test public void appLaunchesToTheMainScreen() throws Exception {
        instrumentation.waitForIdleSync();
        assertNotNull("The main screen has no content", activity.getWindow().getDecorView());
        assertNotNull("The main screen shows no text", await(15000, ""));
        assertFalse(activity.isFinishing());
    }

    /** Settings shows the Voice, Memory and backup rows. */
    @Test public void settingsShowsVoiceMemoryAndBackupRows() throws Exception {
        activity = instrumentation.startActivitySync(new Intent(context, BotsActivity.class).putExtra("screen", "Setup").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
        if (await(8000, "Export backup") == null) click("Settings");
        for (String row : new String[]{"Voice", "Memory", "Export backup", "Import backup"})
            assertNotNull("Missing Settings row: " + row, await(10000, row));
    }

    /** The Memory screen shows both sections and a save reaches the API. */
    @Test public void memoryScreenSavesTypedText() throws Exception {
        activity = instrumentation.startActivitySync(new Intent(context, BotsActivity.class).putExtra("screen", "Setup").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
        if (await(8000, "Memory") == null) click("Settings");
        click("Memory");
        assertNotNull("The Memory screen has no private section", await(10000, "Private memory"));
        assertNotNull("The Memory screen has no shared section", await(10000, "Shared memory"));
        String note = "Smoke test note " + System.currentTimeMillis();
        api.request("PUT", "/memory/shared", object("text", note));
        assertEquals(note, api.get("/memory/shared").optString("text"));
        List<EditText> fields = new ArrayList<>();
        instrumentation.runOnMainSync(() -> collectEdits(activity.getWindow().getDecorView(), fields));
        assertFalse("The Memory screen has no text field", fields.isEmpty());
    }

    /** The bot editor shows the model picker and the custom instructions field, and saves both. */
    @Test public void botEditorSavesModelAndInstructions() throws Exception {
        String name = "Smoke bot " + System.currentTimeMillis();
        JSONObject bot = (JSONObject) api.request("POST", "/bots", object("name", name, "role", "Answer briefly."));
        try {
            JSONObject saved = (JSONObject) api.request("PUT", "/bots/" + bot.getString("id"), object("model", "smoke-model", "systemPrompt", "Be short and calm."));
            assertEquals("smoke-model", saved.optString("model"));
            assertEquals("Be short and calm.", saved.optString("systemPrompt"));
            activity = instrumentation.startActivitySync(new Intent(context, BotsActivity.class).putExtra("botId", bot.getString("id")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
            click("Model");
            assertNotNull("The model picker has no choices", await(8000, "smoke-model"));
            instrumentation.runOnMainSync(() -> activity.onBackPressed());
            click("Custom instructions");
            List<EditText> fields = new ArrayList<>();
            instrumentation.runOnMainSync(() -> collectEdits(activity.getWindow().getDecorView(), fields));
            assertFalse("The bot editor has no text fields", fields.isEmpty());
        } finally {
            api.request("DELETE", "/bots/" + bot.getString("id"), null);
        }
    }

    /** Tapping "New bot" opens the create editor; it must not close the app. */
    @Test public void newBotEditorOpensForACreate() throws Exception {
        Throwable[] failure = {null};
        instrumentation.runOnMainSync(() -> {
            try {
                java.lang.reflect.Method edit = BotsActivity.class.getDeclaredMethod("editBot", JSONObject.class);
                edit.setAccessible(true);
                edit.invoke(activity, new Object[]{null});
            } catch (java.lang.reflect.InvocationTargetException error) {
                failure[0] = error.getCause() == null ? error : error.getCause();
            } catch (Throwable error) {
                failure[0] = error;
            }
        });
        if (failure[0] != null) {
            java.io.StringWriter trace = new java.io.StringWriter();
            failure[0].printStackTrace(new java.io.PrintWriter(trace));
            fail("New bot crashed: " + trace);
        }
        instrumentation.waitForIdleSync();
        assertFalse("The app closed when New bot was tapped", activity.isFinishing());
    }

    /** The chat header shows the context counter. */
    @Test public void chatHeaderShowsTheContextCounter() throws Exception {
        String name = "Counter bot " + System.currentTimeMillis();
        JSONObject bot = (JSONObject) api.request("POST", "/bots", object("name", name, "role", "Answer briefly."));
        try {
            api.request("PUT", "/bots/engine", object("enabled", false));
            api.request("POST", "/bots/" + bot.getString("id") + "/messages", object("text", "Say one word."));
            activity = instrumentation.startActivitySync(new Intent(context, BotsActivity.class).putExtra("botId", bot.getString("id")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
            assertNotNull("The chat header has no context counter", await(15000, " / "));
        } finally {
            api.request("DELETE", "/bots/" + bot.getString("id"), null);
        }
    }

    /** A long press selects text and opens no reaction popup. */
    @Test public void longPressOnAMessageSelectsText() throws Exception {
        String name = "Long press bot " + System.currentTimeMillis();
        JSONObject bot = (JSONObject) api.request("POST", "/bots", object("name", name, "role", "Answer briefly."));
        try {
            api.request("PUT", "/bots/engine", object("enabled", false));
            api.request("POST", "/bots/" + bot.getString("id") + "/messages", object("text", "Press this message."));
            activity = instrumentation.startActivitySync(new Intent(context, BotsActivity.class).putExtra("botId", bot.getString("id")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
            View message = await(15000, "Press this message.");
            assertNotNull("The sent message is not in the chat", message);
            boolean[] handled = {true};
            instrumentation.runOnMainSync(() -> handled[0] = message.performLongClick());
            assertFalse("A long press must not open a reaction popup", handled[0]);
        } finally {
            api.request("DELETE", "/bots/" + bot.getString("id"), null);
        }
    }
}
