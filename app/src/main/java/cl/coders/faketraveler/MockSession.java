package cl.coders.faketraveler;

import static cl.coders.faketraveler.SharedPrefsUtil.getDouble;
import static cl.coders.faketraveler.SharedPrefsUtil.putDouble;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.SharedPreferences.Editor;
import android.os.Build;
import android.provider.Settings;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * The running mock. It is stored, so that mocking can go on after the process was killed.
 *
 * @param remaining how many times the location is still mocked, including the current one (0 = infinite)
 */
public record MockSession(double lat, double lng, double dLat, double dLng, int intervalSeconds,
                          int remaining, float speed) {

    private static final String PREFS = "cl.coders.faketraveler.session";

    /**
     * Returns the session after the next interval, or null if this was the last one.
     */
    @Nullable
    MockSession next() {
        if (remaining == 1) return null;
        return new MockSession(lat + dLat, lng + dLng, dLat, dLng, intervalSeconds,
                remaining == 0 ? 0 : remaining - 1, speed);
    }

    boolean isMoving() {
        return dLat != 0 || dLng != 0;
    }

    void save(@NonNull Context context) {
        Editor editor = prefs(context).edit();
        editor.putInt("bootCount", bootCount(context));
        putDouble(editor, "lat", lat);
        putDouble(editor, "lng", lng);
        putDouble(editor, "dLat", dLat);
        putDouble(editor, "dLng", dLng);
        editor.putInt("intervalSeconds", intervalSeconds);
        editor.putInt("remaining", remaining);
        editor.putFloat("speed", speed);
        editor.apply();
    }

    /**
     * Returns the stored session, or null if there is none. The system drops mocked locations on
     * reboot, so a session from before the last boot is over.
     */
    @Nullable
    static MockSession load(@NonNull Context context) {
        SharedPreferences prefs = prefs(context);
        if (prefs.getInt("bootCount", -1) != bootCount(context)) return null;
        return new MockSession(getDouble(prefs, "lat", 0), getDouble(prefs, "lng", 0),
                getDouble(prefs, "dLat", 0), getDouble(prefs, "dLng", 0),
                prefs.getInt("intervalSeconds", 10), prefs.getInt("remaining", 0),
                prefs.getFloat("speed", 0));
    }

    static void clear(@NonNull Context context) {
        prefs(context).edit().clear().apply();
    }

    private static int bootCount(@NonNull Context context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return 0;
        return Settings.Global.getInt(context.getContentResolver(), Settings.Global.BOOT_COUNT, 0);
    }

    private static SharedPreferences prefs(@NonNull Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

}
