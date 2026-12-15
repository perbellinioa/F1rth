package app.f1rth;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * In-memory cache for small non-secret UI preferences (theme, preferred duration, arrival alerts).
 * Preloaded asynchronously so Activity startup and UI ticks avoid main-thread SharedPreferences disk I/O.
 */
final class UiPrefs {
    private static final String FILE = "appearance";
    private static final ExecutorService IO = Executors.newSingleThreadExecutor(r -> new Thread(r, "f1rth-prefs"));

    private static volatile boolean loaded;
    private static boolean preloadStarted;
    private static boolean themeWritten;
    private static boolean nearbyWritten;
    private static volatile String theme = "system";
    private static volatile int nearbyMinutes = 30;
    private static volatile boolean nearbyAlerts = true;

    private UiPrefs() { }

    static boolean isLoaded() { return loaded; }

    static void preload(Context context, Runnable onLoadedOnWorker) {
        if (loaded) return;
        synchronized (UiPrefs.class) {
            if (preloadStarted) return;
            preloadStarted = true;
        }
        Context app = context.getApplicationContext();
        IO.execute(() -> {
            SharedPreferences prefs = app.getSharedPreferences(FILE, Context.MODE_PRIVATE);
            String savedTheme = prefs.getString("theme", "system");
            int savedMinutes = prefs.getInt("nearby_minutes", 30);
            boolean savedAlerts = prefs.getBoolean("nearby_alerts", true);
            synchronized (UiPrefs.class) {
                if (!themeWritten) {
                    theme = ("light".equals(savedTheme) || "dark".equals(savedTheme)) ? savedTheme : "system";
                }
                if (!nearbyWritten) {
                    nearbyMinutes = (savedMinutes == 15 || savedMinutes == 30 || savedMinutes == 60) ? savedMinutes : 30;
                    nearbyAlerts = savedAlerts;
                }
                loaded = true;
            }
            if (onLoadedOnWorker != null) onLoadedOnWorker.run();
        });
    }

    static String theme() { return theme; }
    static int nearbyMinutes() { return nearbyMinutes; }
    static boolean nearbyAlerts() { return nearbyAlerts; }

    static void setTheme(Context context, String value) {
        String clean = ("light".equals(value) || "dark".equals(value)) ? value : "system";
        synchronized (UiPrefs.class) {
            theme = clean;
            themeWritten = true;
        }
        Context app = context.getApplicationContext();
        IO.execute(() -> app.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putString("theme", clean).apply());
    }

    static void setNearby(Context context, int minutes, boolean alerts) {
        int cleanMinutes = (minutes == 15 || minutes == 30 || minutes == 60) ? minutes : 30;
        synchronized (UiPrefs.class) {
            nearbyMinutes = cleanMinutes;
            nearbyAlerts = alerts;
            nearbyWritten = true;
        }
        Context app = context.getApplicationContext();
        IO.execute(() -> app.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
                .putInt("nearby_minutes", cleanMinutes)
                .putBoolean("nearby_alerts", alerts)
                .apply());
    }
}
