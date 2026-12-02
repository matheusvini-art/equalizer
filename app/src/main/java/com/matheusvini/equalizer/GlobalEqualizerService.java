package com.matheusvini.equalizer;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.media.audiofx.Equalizer;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

import java.util.Locale;

public class GlobalEqualizerService extends Service {
    static final String PREFS = "jbl_signature_prefs";
    static final String ACTION_STATUS = "com.matheusvini.equalizer.STATUS";
    static final String ACTION_ENABLE = "com.matheusvini.equalizer.ENABLE";
    static final String ACTION_DISABLE = "com.matheusvini.equalizer.DISABLE";
    static final String ACTION_PROFILE = "com.matheusvini.equalizer.PROFILE";
    static final String ACTION_BAND = "com.matheusvini.equalizer.BAND";

    private static final String CHANNEL_ID = "jbl_global_eq";
    private static final int NOTIFICATION_ID = 2401;
    private static final int[] TARGET_FREQS = {31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000};
    private static final float[][] CURVES = {
            {0.6f, 1.4f, 1.7f, 0.8f, 0.1f, -0.2f, 0.2f, 0.6f, 0.8f, 0.4f},
            {0.4f, 1.0f, 1.2f, 0.5f, 0.3f, 0.8f, 1.3f, 1.0f, 0.5f, 0.2f},
            {0.3f, 0.9f, 1.2f, 0.5f, 0.0f, 0.1f, 0.5f, 1.0f, 1.4f, 1.0f},
            {0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f},
            {-0.6f, 0.2f, 0.8f, -0.2f, 0.0f, 0.3f, 0.5f, 0.4f, 0.2f, 0.0f}
    };

    private final Handler handler = new Handler(Looper.getMainLooper());
    private SharedPreferences prefs;
    private Equalizer equalizer;
    private boolean stopping;

    @Override
    public void onCreate() {
        super.onCreate();
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        createNotificationChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? ACTION_ENABLE : intent.getAction();
        if (ACTION_DISABLE.equals(action)) {
            disableAndStop("Equalizador desligado pelo usuário.");
            return START_NOT_STICKY;
        }

        try {
            startAsForeground();
        } catch (Exception error) {
            reportFailure("O Android bloqueou o serviço em segundo plano: " + safeMessage(error));
            stopSelf();
            return START_NOT_STICKY;
        }

        if (ACTION_PROFILE.equals(action)) {
            int profile = intent.getIntExtra("profile", prefs.getInt("profile", 0));
            applyProfile(profile);
        } else if (ACTION_BAND.equals(action)) {
            int band = intent.getIntExtra("band", -1);
            int level = intent.getIntExtra("level", 0);
            setBand(band, level);
        } else {
            activateGlobalEffect();
        }
        return START_STICKY;
    }

    private void startAsForeground() {
        Notification notification = buildNotification();
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }
    }

    private void activateGlobalEffect() {
        if (equalizer != null) {
            try {
                if (equalizer.hasControl()) {
                    equalizer.setEnabled(true);
                    applyCurrentProfile();
                    reportSuccess();
                    return;
                }
            } catch (Exception ignored) { }
            releaseEqualizer();
        }

        try {
            // The legacy global mix (session 0) is deprecated. Some manufacturers still
            // expose it, while others reject it or give control to their own audio effects.
            final Equalizer candidate = new Equalizer(1000, 0);
            equalizer = candidate;
            candidate.setControlStatusListener((effect, controlGranted) -> {
                if (candidate != equalizer) return;
                if (controlGranted) {
                    try {
                        enableCandidate(candidate);
                    } catch (Exception error) {
                        releaseEqualizer();
                        reportFailure("O sistema não permitiu ativar o equalizador global: " + safeMessage(error));
                    }
                } else {
                    prefs.edit().putBoolean("global_ok", false)
                            .putString("status", "O Android ou outro efeito do sistema não entregou o controle do áudio global a este app.")
                            .apply();
                    notifyStatus();
                    updateNotification("Aguardando controle do áudio");
                }
            });

            if (candidate.hasControl()) {
                enableCandidate(candidate);
            } else {
                prefs.edit().putString("status", "Solicitando acesso ao áudio global do Android...")
                        .putBoolean("global_ok", false).apply();
                notifyStatus();
                updateNotification("Solicitando acesso ao áudio global");

                // Some audio-effect implementations grant control asynchronously.
                // Give the framework time to notify us before reporting incompatibility.
                handler.postDelayed(() -> {
                    if (candidate != equalizer) return;
                    try {
                        if (candidate.hasControl()) {
                            enableCandidate(candidate);
                        } else {
                            releaseEqualizer();
                            reportFailure("O M34 não liberou o efeito na saída global. A permissão de áudio está incluída; o firmware pode bloquear a sessão global 0. Sem suporte do sistema, um app comum não consegue forçar o processamento de YouTube e Spotify.");
                            stopForeground(true);
                            stopSelf();
                        }
                    } catch (Exception error) {
                        releaseEqualizer();
                        reportFailure("Falha ao ativar a saída global: " + safeMessage(error));
                        stopForeground(true);
                        stopSelf();
                    }
                }, 1500L);
            }
        } catch (Exception | LinkageError error) {
            releaseEqualizer();
            reportFailure("Equalização global não suportada pelo sistema deste celular: " + safeMessage(error));
            stopForeground(true);
            stopSelf();
        }
    }

    private void enableCandidate(Equalizer candidate) throws Exception {
        if (candidate != equalizer || !candidate.hasControl()) return;
        candidate.setEnabled(true);
        saveBandInfo();
        applyCurrentProfile();
        reportSuccess();
    }

    private void applyCurrentProfile() {
        int profile = prefs.getInt("profile", 0);
        if (profile < 0 || profile >= CURVES.length) profile = 0;
        applyProfile(profile);
    }

    private void applyProfile(int profile) {
        if (profile < 0 || profile >= CURVES.length) profile = 0;
        prefs.edit().putInt("profile", profile).apply();

        if (equalizer == null) {
            if (prefs.getBoolean("enabled", false)) activateGlobalEffect();
            else notifyStatus();
            return;
        }
        try {
            if (!equalizer.hasControl()) {
                reportFailure("O Android não entregou o controle da saída global a este app.");
                return;
            }
            short[] range = equalizer.getBandLevelRange();
            short count = equalizer.getNumberOfBands();
            for (short band = 0; band < count; band++) {
                int centerHz = Math.max(1, equalizer.getCenterFreq(band) / 1000);
                float db = interpolate(centerHz, CURVES[profile]);
                int levelMb = Math.max(range[0], Math.min(range[1], Math.round(db * 100f)));
                equalizer.setBandLevel(band, (short) levelMb);
                prefs.edit().putInt("band_level_" + band, levelMb).apply();
            }
            prefs.edit().putString("status", "Perfil aplicado ao mix global. Teste no YouTube ou Spotify para confirmar se o firmware encaminha esses áudios pelo efeito.")
                    .putBoolean("global_ok", true).apply();
            notifyStatus();
            updateNotification("Ativo • " + profileName(profile));
        } catch (Exception error) {
            reportFailure("Não foi possível aplicar o perfil: " + safeMessage(error));
        }
    }

    private void setBand(int band, int levelMb) {
        if (equalizer == null) {
            if (prefs.getBoolean("enabled", false)) activateGlobalEffect();
            return;
        }
        try {
            if (band < 0 || band >= equalizer.getNumberOfBands() || !equalizer.hasControl()) return;
            short[] range = equalizer.getBandLevelRange();
            short level = (short) Math.max(range[0], Math.min(range[1], levelMb));
            equalizer.setBandLevel((short) band, level);
            prefs.edit().putInt("band_level_" + band, level).putInt("profile", -1).apply();
            notifyStatus();
        } catch (Exception error) {
            reportFailure("O aparelho não aceitou esse ajuste de frequência: " + safeMessage(error));
        }
    }

    private void saveBandInfo() {
        if (equalizer == null) return;
        try {
            short[] range = equalizer.getBandLevelRange();
            short count = equalizer.getNumberOfBands();
            SharedPreferences.Editor editor = prefs.edit()
                    .putInt("band_count", count)
                    .putInt("band_min", range[0])
                    .putInt("band_max", range[1]);
            for (short i = 0; i < count; i++) {
                editor.putInt("band_center_" + i, equalizer.getCenterFreq(i) / 1000);
                editor.putInt("band_level_" + i, equalizer.getBandLevel(i));
            }
            editor.apply();
        } catch (Exception ignored) { }
    }

    private float interpolate(int frequency, float[] curve) {
        if (frequency <= TARGET_FREQS[0]) return curve[0];
        if (frequency >= TARGET_FREQS[TARGET_FREQS.length - 1]) return curve[curve.length - 1];
        for (int i = 0; i < TARGET_FREQS.length - 1; i++) {
            if (frequency >= TARGET_FREQS[i] && frequency <= TARGET_FREQS[i + 1]) {
                float left = (float) Math.log(TARGET_FREQS[i]);
                float right = (float) Math.log(TARGET_FREQS[i + 1]);
                float at = (float) Math.log(frequency);
                float fraction = (at - left) / (right - left);
                return curve[i] + (curve[i + 1] - curve[i]) * fraction;
            }
        }
        return 0f;
    }

    private void reportSuccess() {
        saveBandInfo();
        int profile = prefs.getInt("profile", 0);
        prefs.edit().putBoolean("enabled", true).putBoolean("global_ok", true)
                .putString("status", "Mix global controlado. Teste no YouTube e Spotify: alguns caminhos de áudio do Android podem não passar pelo efeito global.")
                .apply();
        notifyStatus();
        updateNotification("Ativo • " + profileName(profile));
    }

    private void reportFailure(String message) {
        prefs.edit().putBoolean("enabled", false).putBoolean("global_ok", false)
                .putString("status", message).apply();
        notifyStatus();
        updateNotification("Não disponível neste aparelho");
    }

    private void disableAndStop(String message) {
        stopping = true;
        handler.removeCallbacksAndMessages(null);
        releaseEqualizer();
        prefs.edit().putBoolean("enabled", false).putBoolean("global_ok", false)
                .putString("status", message).apply();
        notifyStatus();
        stopForeground(true);
        stopSelf();
    }

    private void releaseEqualizer() {
        if (equalizer != null) {
            try { equalizer.setEnabled(false); } catch (Exception ignored) { }
            try { equalizer.release(); } catch (Exception ignored) { }
            equalizer = null;
        }
    }

    private void notifyStatus() {
        Intent status = new Intent(ACTION_STATUS);
        status.setPackage(getPackageName());
        sendBroadcast(status);
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel channel = new NotificationChannel(CHANNEL_ID, "Equalizador global", NotificationManager.IMPORTANCE_LOW);
            channel.setDescription("Mostra quando o equalizador global está ativado.");
            NotificationManager manager = getSystemService(NotificationManager.class);
            if (manager != null) manager.createNotificationChannel(channel);
        }
    }

    private Notification buildNotification() {
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent openPending = PendingIntent.getActivity(this, 1, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Intent off = new Intent(this, GlobalEqualizerService.class);
        off.setAction(ACTION_DISABLE);
        PendingIntent offPending = PendingIntent.getService(this, 2, off, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        builder.setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle("JBL Signature EQ")
                .setContentText("Equalizador global ativo")
                .setContentIntent(openPending)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .addAction(android.R.drawable.ic_media_pause, "Desligar", offPending);
        return builder.build();
    }

    private void updateNotification(String message) {
        try {
            Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(this, CHANNEL_ID)
                    : new Notification.Builder(this);
            Intent open = new Intent(this, MainActivity.class);
            PendingIntent pending = PendingIntent.getActivity(this, 1, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Intent off = new Intent(this, GlobalEqualizerService.class);
            off.setAction(ACTION_DISABLE);
            PendingIntent offPending = PendingIntent.getService(this, 2, off, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Notification notification = builder.setSmallIcon(android.R.drawable.ic_media_play)
                    .setContentTitle("JBL Signature EQ")
                    .setContentText(message)
                    .setContentIntent(pending)
                    .setOngoing(true).setOnlyAlertOnce(true)
                    .addAction(android.R.drawable.ic_media_pause, "Desligar", offPending).build();
            NotificationManager manager = getSystemService(NotificationManager.class);
            if (manager != null) manager.notify(NOTIFICATION_ID, notification);
        } catch (Exception ignored) { }
    }

    private String profileName(int profile) {
        switch (profile) {
            case 0: return "JBL Signature";
            case 1: return "JBL Vocal";
            case 2: return "Sony Detail";
            case 4: return "CK43N Optimized";
            default: return "Neutro";
        }
    }

    private String safeMessage(Throwable error) {
        String message = error.getMessage();
        return message == null || message.trim().isEmpty() ? error.getClass().getSimpleName() : message;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        releaseEqualizer();
        if (!stopping && prefs != null && prefs.getBoolean("enabled", false)) {
            prefs.edit().putBoolean("global_ok", false)
                    .putString("status", "O serviço foi encerrado pelo Android. Abra o app e ligue novamente.")
                    .apply();
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
