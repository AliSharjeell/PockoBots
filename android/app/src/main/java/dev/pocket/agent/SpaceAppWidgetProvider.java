package dev.pocket.agent;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.widget.RemoteViews;
import android.widget.Toast;
import org.json.JSONArray;
import org.json.JSONObject;

/** Native Android home-screen AppWidget backed by a live PockoBots Space. */
public class SpaceAppWidgetProvider extends AppWidgetProvider {
    private static final String PREFS = "pocko-space-widgets";
    private static final String ACTION_PINNED = "dev.pocket.agent.SPACE_WIDGET_PINNED";
    private static final String EXTRA_SPACE_ID = "spaceId";

    @Override
    public void onReceive(Context context, Intent intent) {
        super.onReceive(context, intent);
        if (ACTION_PINNED.equals(intent.getAction())) {
            String spaceId = intent.getStringExtra(EXTRA_SPACE_ID);
            int appWidgetId = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID);
            if (spaceId != null && !spaceId.isEmpty() && appWidgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
                prefs(context).edit().putString("binding-" + appWidgetId, spaceId).apply();
                updateWidget(context, AppWidgetManager.getInstance(context), appWidgetId);
            }
        }
    }

    @Override
    public void onUpdate(Context context, AppWidgetManager manager, int[] appWidgetIds) {
        for (int id : appWidgetIds) {
            updateWidget(context, manager, id);
        }
    }

    @Override
    public void onDeleted(Context context, int[] appWidgetIds) {
        SharedPreferences.Editor editor = prefs(context).edit();
        for (int id : appWidgetIds) editor.remove("binding-" + id);
        editor.apply();
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** Persists a Space's latest widgetCard and refreshes every pinned widget showing it. */
    public static void syncSpace(Context context, JSONObject space) {
        if (context == null || space == null) return;
        String id = space.optString("id");
        if (id.isEmpty()) return;
        JSONObject snapshot = new JSONObject();
        try {
            snapshot.put("id", id);
            snapshot.put("name", space.optString("name", "Space"));
            snapshot.put("icon", space.optString("icon", "✨"));
            snapshot.put("accent", space.optString("accent", "#007AFF"));
            JSONObject card = space.optJSONObject("widgetCard");
            if (card != null) snapshot.put("widgetCard", card);
        } catch (Exception ignored) {}
        prefs(context).edit()
            .putString("space-" + id, snapshot.toString())
            .putString("latest-space", id)
            .apply();
        refreshAll(context);
    }

    /** Refreshes all active home-screen Space widgets. */
    public static void refreshAll(Context context) {
        AppWidgetManager manager = AppWidgetManager.getInstance(context);
        int[] ids = manager.getAppWidgetIds(new ComponentName(context, SpaceAppWidgetProvider.class));
        for (int id : ids) updateWidget(context, manager, id);
    }

    /** Requests the Android launcher to pin this Space's widget directly onto the home screen. */
    public static void requestPin(Context context, JSONObject space) {
        if (context == null || space == null) return;
        syncSpace(context, space);
        String spaceId = space.optString("id");
        AppWidgetManager manager = AppWidgetManager.getInstance(context);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && manager.isRequestPinAppWidgetSupported()) {
            ComponentName provider = new ComponentName(context, SpaceAppWidgetProvider.class);
            Intent callback = new Intent(context, SpaceAppWidgetProvider.class)
                .setAction(ACTION_PINNED)
                .putExtra(EXTRA_SPACE_ID, spaceId);
            PendingIntent success = PendingIntent.getBroadcast(
                context,
                Math.abs(spaceId.hashCode()),
                callback,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE
            );
            Bundle extras = new Bundle();
            extras.putString(EXTRA_SPACE_ID, spaceId);
            prefs(context).edit().putString("pending-pin-space", spaceId).apply();
            boolean started = manager.requestPinAppWidget(provider, extras, success);
            if (!started) {
                Toast.makeText(context, "Long-press your home screen → Widgets → PockoBots Space to add it.", Toast.LENGTH_LONG).show();
            }
        } else {
            Toast.makeText(context, "Long-press your home screen → Widgets → PockoBots Space to add it.", Toast.LENGTH_LONG).show();
        }
    }

    private static void updateWidget(Context context, AppWidgetManager manager, int appWidgetId) {
        SharedPreferences p = prefs(context);
        String spaceId = p.getString("binding-" + appWidgetId, "");
        if (spaceId.isEmpty()) {
            String pending = p.getString("pending-pin-space", "");
            if (!pending.isEmpty()) {
                spaceId = pending;
                p.edit().putString("binding-" + appWidgetId, spaceId).remove("pending-pin-space").apply();
            } else {
                spaceId = p.getString("latest-space", "");
            }
        }

        RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.widget_space_card);
        String raw = spaceId.isEmpty() ? "" : p.getString("space-" + spaceId, "");
        if (!raw.isEmpty()) {
            try {
                JSONObject space = new JSONObject(raw);
                JSONObject card = space.optJSONObject("widgetCard");
                String icon = space.optString("icon", "✨");
                String title = card != null && !card.optString("title").isEmpty() ? card.optString("title") : space.optString("name", "Space");
                String headline = card != null && !card.optString("headline").isEmpty() ? card.optString("headline") : space.optString("name", "Space");
                String subtitle = card != null ? card.optString("subtitle", "") : "";
                String badge = card != null ? card.optString("badge", "") : "";
                String accentHex = card != null && !card.optString("accent").isEmpty() ? card.optString("accent") : space.optString("accent", "#007AFF");

                views.setTextViewText(R.id.widget_icon, icon);
                views.setTextViewText(R.id.widget_title, title);
                views.setTextViewText(R.id.widget_headline, headline);
                views.setTextViewText(R.id.widget_subtitle, subtitle);
                views.setViewVisibility(R.id.widget_subtitle, subtitle.isEmpty() ? View.GONE : View.VISIBLE);

                if (!badge.isEmpty()) {
                    views.setTextViewText(R.id.widget_badge, badge);
                    views.setViewVisibility(R.id.widget_badge, View.VISIBLE);
                    try {
                        views.setTextColor(R.id.widget_badge, Color.parseColor(accentHex));
                    } catch (Exception ignored) {}
                } else {
                    views.setViewVisibility(R.id.widget_badge, View.GONE);
                }

                if (card != null && card.has("progress") && !card.isNull("progress")) {
                    int progress = Math.max(0, Math.min(100, card.optInt("progress", 0)));
                    views.setViewVisibility(R.id.widget_progress, View.VISIBLE);
                    views.setProgressBar(R.id.widget_progress, 100, progress, false);
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        try {
                            views.setColorStateList(R.id.widget_progress, "setProgressTintList", ColorStateList.valueOf(Color.parseColor(accentHex)));
                        } catch (Exception ignored) {}
                    }
                } else {
                    views.setViewVisibility(R.id.widget_progress, View.GONE);
                }

                JSONArray items = card != null ? card.optJSONArray("items") : null;
                if (items != null && items.length() > 0) {
                    StringBuilder sb = new StringBuilder();
                    for (int i = 0; i < Math.min(items.length(), 3); i++) {
                        JSONObject row = items.optJSONObject(i);
                        if (row == null) continue;
                        if (sb.length() > 0) sb.append('\n');
                        String label = row.optString("label");
                        String value = row.optString("value");
                        sb.append(label);
                        if (!label.isEmpty() && !value.isEmpty()) sb.append("  ·  ");
                        sb.append(value);
                    }
                    views.setTextViewText(R.id.widget_items, sb.toString());
                    views.setViewVisibility(R.id.widget_items, sb.length() > 0 ? View.VISIBLE : View.GONE);
                } else {
                    views.setViewVisibility(R.id.widget_items, View.GONE);
                }
            } catch (Exception ignored) {}
        }

        Intent launch = new Intent(context, BotsActivity.class)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        if (!spaceId.isEmpty()) launch.putExtra("spaceId", spaceId);
        PendingIntent tap = PendingIntent.getActivity(
            context,
            appWidgetId,
            launch,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );
        views.setOnClickPendingIntent(R.id.widget_root, tap);
        manager.updateAppWidget(appWidgetId, views);
    }
}
