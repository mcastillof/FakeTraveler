package cl.coders.faketraveler;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.location.Location;
import android.location.LocationManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.app.ServiceCompat;
import androidx.core.content.ContextCompat;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import java.util.ArrayList;
import java.util.List;

/**
 * Mocks the stored {@link MockSession} until it ends or the user stops it, no matter whether the
 * app is still open.
 */
public class MockedLocationService extends Service {

    @NonNull
    private static final String TAG = MockedLocationService.class.getSimpleName();
    @NonNull
    private static final String ACTION_STOP = "cl.coders.faketraveler.STOP";
    @NonNull
    private static final String CHANNEL_ID = "mocking";
    private static final int NOTIFICATION_ID = 1;
    // Receivers may ignore a location which is older than a few seconds
    private static final long REFRESH_MILLIS = 1000L;

    // Only written by the service, so that every screen shows what is really going on
    @NonNull
    private static final MutableLiveData<MockState> mockState = new MutableLiveData<>(MockState.NOT_MOCKED);
    @NonNull
    private static final MutableLiveData<Location> movedLocation = new MutableLiveData<>();

    @NonNull
    private final List<MockedLocationProvider> providers = new ArrayList<>();
    @NonNull
    private final Handler handler = new Handler(Looper.getMainLooper());
    @NonNull
    private final Runnable tick = this::tick;

    private MockSession session;
    private int secondsUntilNext;

    @NonNull
    static LiveData<MockState> getMockState() {
        return mockState;
    }

    /**
     * The current location of a moving mock, null as long as it has not moved.
     */
    @NonNull
    static LiveData<Location> getMovedLocation() {
        return movedLocation;
    }

    /**
     * Mocks the stored session. A mock which is already running switches over to it.
     */
    static void start(@NonNull Context context) {
        ContextCompat.startForegroundService(context, new Intent(context, MockedLocationService.class));
    }

    static void stop(@NonNull Context context) {
        context.stopService(new Intent(context, MockedLocationService.class));
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }

        // The intent is null if the system restarted the service after killing the process
        enterForeground();
        session = MockSession.load(this);
        if (session == null) {
            stopSelf();
            return START_NOT_STICKY;
        }

        handler.removeCallbacks(tick);
        movedLocation.setValue(null);
        try {
            if (providers.isEmpty()) addProviders();
            pushLocation();
        } catch (SecurityException | IllegalArgumentException e) {
            fail(e);
            return START_NOT_STICKY;
        }
        mockState.setValue(MockState.MOCKED);
        secondsUntilNext = session.intervalSeconds();
        handler.postDelayed(tick, REFRESH_MILLIS);
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacks(tick);
        MockSession.clear(this);
        movedLocation.setValue(null);
        if (!removeProviders()) {
            mockState.setValue(MockState.MOCK_ERROR);
        } else if (mockState.getValue() == MockState.MOCKED) {
            mockState.setValue(MockState.NOT_MOCKED);
        }
        super.onDestroy();
    }

    private void tick() {
        if (--secondsUntilNext <= 0) {
            MockSession next = session.next();
            if (next == null) {
                stopSelf();
                return;
            }
            session = next;
            session.save(this);
            secondsUntilNext = session.intervalSeconds();
            if (session.isMoving()) publishMovedLocation();
        }

        try {
            pushLocation();
        } catch (SecurityException | IllegalArgumentException e) {
            fail(e);
            return;
        }
        handler.postDelayed(tick, REFRESH_MILLIS);
    }

    /**
     * The app is no longer selected as mock location app or another one removed the providers.
     */
    private void fail(@NonNull RuntimeException e) {
        Log.e(TAG, "Could not mock location!", e);
        mockState.setValue(MockState.MOCK_ERROR);
        stopSelf();
    }

    @NonNull
    private static List<String> providerNames() {
        List<String> names = new ArrayList<>();
        names.add(LocationManager.GPS_PROVIDER);
        names.add(LocationManager.NETWORK_PROVIDER);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            names.add(LocationManager.FUSED_PROVIDER);
        }
        return names;
    }

    private void addProviders() {
        for (String name : providerNames())
            providers.add(new MockedLocationProvider(name, this));
    }

    /**
     * Removes the providers by name, as an earlier process may have left them behind.
     */
    private boolean removeProviders() {
        providers.clear();
        boolean removed = true;
        for (String name : providerNames())
            removed &= MockedLocationProvider.remove(name, this);
        return removed;
    }

    private void pushLocation() {
        for (MockedLocationProvider prov : providers)
            prov.pushLocation(session.lat(), session.lng());
    }

    private void publishMovedLocation() {
        Location value = new Location(LocationManager.GPS_PROVIDER);
        value.setLatitude(session.lat());
        value.setLongitude(session.lng());
        if (session.speed() > 0) {
            value.setSpeed(session.speed());
            value.setAccuracy(0.1f);
            value.setTime(System.currentTimeMillis());

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                value.setSpeedAccuracyMetersPerSecond(0.01f);
            }
        }
        movedLocation.setValue(value);
    }

    private void enterForeground() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(CHANNEL_ID,
                    getString(R.string.MainActivity_MockLocRunning), NotificationManager.IMPORTANCE_LOW);
            channel.setShowBadge(false);
            getSystemService(NotificationManager.class).createNotificationChannel(channel);
        }

        int flags = Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ? PendingIntent.FLAG_IMMUTABLE : 0;
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), flags);
        PendingIntent stop = PendingIntent.getService(this, 0,
                new Intent(this, MockedLocationService.class).setAction(ACTION_STOP), flags);

        Notification notification = new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_location_on)
                .setContentTitle(getString(R.string.MainActivity_MockLocRunning))
                .setContentIntent(open)
                .addAction(0, getString(R.string.ActivityMain_Stop), stop)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
                .build();

        // The location type would need a granted location permission, but the app only sends locations
        int type = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE
                ? ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE : 0;
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type);
    }

}
