package com.matheusvini.equalizer;

import android.Manifest;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;

import java.util.Locale;

public class MainActivity extends Activity {
    private static final String PREFS = "jbl_signature_prefs";
    private static final String ACTION_STATUS = "com.matheusvini.equalizer.STATUS";
    private static final String ACTION_ENABLE = "com.matheusvini.equalizer.ENABLE";
    private static final String ACTION_DISABLE = "com.matheusvini.equalizer.DISABLE";
    private static final String ACTION_PROFILE = "com.matheusvini.equalizer.PROFILE";
    private static final String ACTION_BAND = "com.matheusvini.equalizer.BAND";
    private static final int BG = Color.rgb(8, 11, 16);
    private static final int PANEL = Color.rgb(18, 23, 31);
    private static final int PANEL_ALT = Color.rgb(24, 30, 39);
    private static final int TEXT = Color.rgb(242, 245, 248);
    private static final int MUTED = Color.rgb(148, 158, 171);
    private static final int ACCENT = Color.rgb(199, 243, 107);
    private static final int[] TARGET_FREQS = {31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000};

    private static final Profile[] PROFILES = {
            new Profile("JBL Signature", "Grave encorpado, médios naturais e agudos suaves",
                    new float[]{0.6f, 1.4f, 1.7f, 0.8f, 0.1f, -0.2f, 0.2f, 0.6f, 0.8f, 0.4f}),
            new Profile("JBL Vocal · Sennheiser", "Mais presença para vozes e instrumentos",
                    new float[]{0.4f, 1.0f, 1.2f, 0.5f, 0.3f, 0.8f, 1.3f, 1.0f, 0.5f, 0.2f}),
            new Profile("JBL Detail · Sony", "Grave controlado e mais definição nos detalhes",
                    new float[]{0.3f, 0.9f, 1.2f, 0.5f, 0.0f, 0.1f, 0.5f, 1.0f, 1.4f, 1.0f}),
            new Profile("Neutro", "Referência plana, sem reforço adicional",
                    new float[]{0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f}),
            new Profile("CK43N Optimized", "Grave firme sem embolar, médios presentes e agudos controlados",
                    new float[]{-0.6f, 0.2f, 0.8f, -0.2f, 0.0f, 0.3f, 0.5f, 0.4f, 0.2f, 0.0f})
    };

    private SharedPreferences prefs;
    private Switch masterSwitch;
    private TextView statusLabel;
    private TextView statusDetail;
    private TextView selectedProfileLabel;
    private LinearLayout profilesContainer;
    private LinearLayout bandsContainer;
    private boolean updatingSwitch;
    private boolean receiverRegistered;
    private final BroadcastReceiver statusReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            refreshFromPreferences();
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        buildInterface();
        refreshFromPreferences();
        if (prefs.getBoolean("enabled", false)) {
            Intent service = new Intent(this, GlobalEqualizerService.class);
            service.setAction(ACTION_ENABLE);
            startServiceCompat(service);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        IntentFilter filter = new IntentFilter(ACTION_STATUS);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(statusReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(statusReceiver, filter);
        }
        receiverRegistered = true;
        refreshFromPreferences();
    }

    @Override
    protected void onPause() {
        if (receiverRegistered) {
            try { unregisterReceiver(statusReceiver); } catch (Exception ignored) { }
            receiverRegistered = false;
        }
        super.onPause();
    }

    private void startServiceCompat(Intent intent) {
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent);
        else startService(intent);
    }

    private void buildInterface() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(BG);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20), dp(18), dp(20), dp(28));
        scroll.addView(root);

        LinearLayout brandRow = new LinearLayout(this);
        brandRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView mark = text("EQ", 15, ACCENT, true);
        mark.setGravity(Gravity.CENTER);
        mark.setBackground(round(PANEL_ALT, 14));
        brandRow.addView(mark, new LinearLayout.LayoutParams(dp(46), dp(46)));
        LinearLayout heading = new LinearLayout(this);
        heading.setOrientation(LinearLayout.VERTICAL);
        heading.setPadding(dp(12), 0, 0, 0);
        heading.addView(text("JBL SIGNATURE EQ", 20, TEXT, true));
        heading.addView(text("GLOBAL AUDIO • LG XBOOM CK43N", 10, MUTED, true));
        brandRow.addView(heading, new LinearLayout.LayoutParams(0, -2, 1));
        root.addView(brandRow);

        TextView intro = text("Seu som, em todos os apps.", 25, TEXT, true);
        LinearLayout.LayoutParams introParams = new LinearLayout.LayoutParams(-1, -2);
        introParams.topMargin = dp(26);
        root.addView(intro, introParams);
        TextView introSub = text("Perfis sonoros aplicados à saída global do Android, quando o celular permite esse recurso.", 13, MUTED, false);
        introSub.setLineSpacing(dp(3), 1f);
        LinearLayout.LayoutParams introSubParams = new LinearLayout.LayoutParams(-1, -2);
        introSubParams.topMargin = dp(7);
        root.addView(introSub, introSubParams);

        addSectionTitle(root, "CONTROLE GLOBAL", "Ative para aplicar o perfil ao áudio de outros aplicativos.");
        LinearLayout masterCard = new LinearLayout(this);
        masterCard.setOrientation(LinearLayout.VERTICAL);
        masterCard.setPadding(dp(16), dp(15), dp(16), dp(15));
        masterCard.setBackground(round(PANEL, 18));
        LinearLayout.LayoutParams masterParams = new LinearLayout.LayoutParams(-1, -2);
        masterParams.topMargin = dp(12);
        root.addView(masterCard, masterParams);

        LinearLayout masterRow = new LinearLayout(this);
        masterRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout masterText = new LinearLayout(this);
        masterText.setOrientation(LinearLayout.VERTICAL);
        masterText.addView(text("Equalizador ligado", 15, TEXT, true));
        masterText.addView(text("Funciona em segundo plano enquanto estiver ativo", 11, MUTED, false));
        masterRow.addView(masterText, new LinearLayout.LayoutParams(0, -2, 1));
        masterSwitch = new Switch(this);
        masterSwitch.setShowText(false);
        masterSwitch.setTextOn("");
        masterSwitch.setTextOff("");
        masterSwitch.setButtonTintList(null);
        masterSwitch.setScaleX(1.12f);
        masterSwitch.setScaleY(1.12f);
        masterRow.addView(masterSwitch);
        masterCard.addView(masterRow);

        statusLabel = text("DESLIGADO", 11, MUTED, true);
        LinearLayout.LayoutParams statusParams = new LinearLayout.LayoutParams(-1, -2);
        statusParams.topMargin = dp(13);
        masterCard.addView(statusLabel, statusParams);
        statusDetail = text("Ligue para tentar ativar a equalização global deste aparelho.", 12, MUTED, false);
        LinearLayout.LayoutParams detailParams = new LinearLayout.LayoutParams(-1, -2);
        detailParams.topMargin = dp(4);
        masterCard.addView(statusDetail, detailParams);

        masterSwitch.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (updatingSwitch) return;
            if (isChecked) {
                prefs.edit().putBoolean("enabled", true).apply();
                Intent intent = new Intent(this, GlobalEqualizerService.class);
                intent.setAction(ACTION_ENABLE);
                startServiceCompat(intent);
                statusLabel.setText("ATIVANDO...");
                statusDetail.setText("O Android está tentando disponibilizar o efeito na saída global.");
            } else {
                prefs.edit().putBoolean("enabled", false).apply();
                Intent intent = new Intent(this, GlobalEqualizerService.class);
                intent.setAction(ACTION_DISABLE);
                startService(intent);
                statusLabel.setText("DESLIGANDO...");
                statusDetail.setText("O efeito global será liberado.");
                refreshFromPreferences();
            }
        });

        addSectionTitle(root, "ASSINATURAS", "Toque em um perfil para aplicar a curva imediatamente.");
        profilesContainer = new LinearLayout(this);
        profilesContainer.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams profilesParams = new LinearLayout.LayoutParams(-1, -2);
        profilesParams.topMargin = dp(12);
        root.addView(profilesContainer, profilesParams);
        buildProfileButtons();

        LinearLayout eqHeader = new LinearLayout(this);
        eqHeader.setGravity(Gravity.CENTER_VERTICAL);
        eqHeader.addView(text("Ajuste fino", 18, TEXT, true), new LinearLayout.LayoutParams(0, -2, 1));
        selectedProfileLabel = text(PROFILES[0].name, 11, ACCENT, true);
        eqHeader.addView(selectedProfileLabel);
        LinearLayout.LayoutParams eqHeaderParams = new LinearLayout.LayoutParams(-1, -2);
        eqHeaderParams.topMargin = dp(25);
        root.addView(eqHeader, eqHeaderParams);

        bandsContainer = new LinearLayout(this);
        bandsContainer.setOrientation(LinearLayout.VERTICAL);
        bandsContainer.setPadding(dp(14), dp(8), dp(14), dp(8));
        bandsContainer.setBackground(round(PANEL, 18));
        LinearLayout.LayoutParams bandsParams = new LinearLayout.LayoutParams(-1, -2);
        bandsParams.topMargin = dp(12);
        root.addView(bandsContainer, bandsParams);

        TextView reset = text("RESTAURAR JBL SIGNATURE", 11, ACCENT, true);
        reset.setGravity(Gravity.CENTER);
        reset.setBackground(round(PANEL_ALT, 14));
        LinearLayout.LayoutParams resetParams = new LinearLayout.LayoutParams(-1, dp(48));
        resetParams.topMargin = dp(14);
        root.addView(reset, resetParams);
        reset.setOnClickListener(v -> selectProfile(0));

        TextView note = text("Observação: o Android considera depreciado aplicar efeitos de equalização à saída global (sessão 0). Alguns fabricantes bloqueiam esse recurso ou dão prioridade a efeitos do sistema. Nesses aparelhos, o app avisará que não foi possível ativar; não existe uma permissão comum capaz de forçar o sistema a permitir.\\n\\nNa LG XBOOM CK43N, mantenha o modo CLASSIC. Os perfis deste app são curvas autorais inspiradas em características sonoras associadas a JBL, Sennheiser e Sony, não presets oficiais dessas marcas.", 10, MUTED, false);
        note.setLineSpacing(dp(3), 1f);
        LinearLayout.LayoutParams noteParams = new LinearLayout.LayoutParams(-1, -2);
        noteParams.topMargin = dp(18);
        root.addView(note, noteParams);
        setContentView(scroll);
    }

    private void buildProfileButtons() {
        if (profilesContainer == null) return;
        profilesContainer.removeAllViews();
        int selected = prefs.getInt("profile", 0);
        for (int i = 0; i < PROFILES.length; i++) {
            final int index = i;
            Profile profile = PROFILES[i];
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setPadding(dp(15), dp(13), dp(15), dp(13));
            card.setBackground(round(i == selected ? Color.rgb(37, 47, 34) : PANEL, 16));
            card.addView(text(profile.name, 14, i == selected ? ACCENT : TEXT, true));
            TextView desc = text(profile.description, 11, MUTED, false);
            LinearLayout.LayoutParams descParams = new LinearLayout.LayoutParams(-1, -2);
            descParams.topMargin = dp(4);
            card.addView(desc, descParams);
            LinearLayout.LayoutParams cardParams = new LinearLayout.LayoutParams(-1, -2);
            cardParams.bottomMargin = dp(8);
            profilesContainer.addView(card, cardParams);
            card.setOnClickListener(v -> selectProfile(index));
        }
    }

    private void selectProfile(int index) {
        if (index < 0 || index >= PROFILES.length) return;
        prefs.edit().putInt("profile", index).apply();
        selectedProfileLabel.setText(PROFILES[index].name);
        buildProfileButtons();
        if (prefs.getBoolean("enabled", false)) {
            Intent intent = new Intent(this, GlobalEqualizerService.class);
            intent.setAction(ACTION_PROFILE);
            intent.putExtra("profile", index);
            startService(intent);
        } else {
            statusDetail.setText("Perfil salvo. Ligue o controle global para tentar aplicá-lo.");
        }
    }

    private void refreshFromPreferences() {
        if (prefs == null || masterSwitch == null) return;
        boolean enabled = prefs.getBoolean("enabled", false);
        updatingSwitch = true;
        masterSwitch.setChecked(enabled);
        updatingSwitch = false;

        String status = prefs.getString("status", enabled ? "Preparando equalizador global..." : "Ligue para tentar ativar a equalização global deste aparelho.");
        boolean available = prefs.getBoolean("global_ok", false);
        if (enabled && available) {
            statusLabel.setText("ATIVO NA SAÍDA GLOBAL");
            statusLabel.setTextColor(ACCENT);
        } else if (enabled) {
            statusLabel.setText("VERIFICANDO COMPATIBILIDADE");
            statusLabel.setTextColor(ACCENT);
        } else {
            statusLabel.setText(status.toUpperCase(Locale.getDefault()).contains("NÃO SUPORTADO") ? "NÃO DISPONÍVEL" : "DESLIGADO");
            statusLabel.setTextColor(MUTED);
        }
        statusDetail.setText(status);
        selectedProfileLabel.setText(profileName(prefs.getInt("profile", 0)));
        buildProfileButtons();
        buildBandControls();
    }

    private String profileName(int index) {
        if (index < 0 || index >= PROFILES.length) return "Personalizado";
        return PROFILES[index].name;
    }

    private void buildBandControls() {
        if (bandsContainer == null) return;
        bandsContainer.removeAllViews();
        int count = prefs.getInt("band_count", 0);
        if (!prefs.getBoolean("global_ok", false) || count <= 0) {
            bandsContainer.addView(text("Ligue o equalizador global para carregar as bandas disponíveis no seu aparelho.", 13, MUTED, false));
            return;
        }
        int min = prefs.getInt("band_min", -1500);
        int max = prefs.getInt("band_max", 1500);
        for (int i = 0; i < count; i++) {
            final int band = i;
            int freq = prefs.getInt("band_center_" + i, 1000);
            int level = prefs.getInt("band_level_" + i, 0);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(0, dp(8), 0, dp(5));
            LinearLayout labelRow = new LinearLayout(this);
            labelRow.setGravity(Gravity.CENTER_VERTICAL);
            labelRow.addView(text(formatFrequency(freq), 12, TEXT, true), new LinearLayout.LayoutParams(0, -2, 1));
            TextView value = text(String.format(Locale.getDefault(), "%+.1f dB", level / 100f), 11, ACCENT, true);
            labelRow.addView(value);
            row.addView(labelRow);
            SeekBar slider = new SeekBar(this);
            slider.setMax(Math.max(1, max - min));
            slider.setProgress(Math.max(0, Math.min(max - min, level - min)));
            slider.setProgressTintList(android.content.res.ColorStateList.valueOf(ACCENT));
            slider.setThumbTintList(android.content.res.ColorStateList.valueOf(ACCENT));
            slider.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(Color.rgb(58, 67, 77)));
            row.addView(slider);
            slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                    if (!fromUser) return;
                    int valueMb = min + progress;
                    value.setText(String.format(Locale.getDefault(), "%+.1f dB", valueMb / 100f));
                    Intent intent = new Intent(MainActivity.this, GlobalEqualizerService.class);
                    intent.setAction(ACTION_BAND);
                    intent.putExtra("band", band);
                    intent.putExtra("level", valueMb);
                    startService(intent);
                    prefs.edit().putInt("profile", -1).apply();
                    selectedProfileLabel.setText("Personalizado");
                }
                @Override public void onStartTrackingTouch(SeekBar seekBar) { }
                @Override public void onStopTrackingTouch(SeekBar seekBar) { }
            });
            bandsContainer.addView(row);
            if (i < count - 1) {
                View divider = new View(this);
                divider.setBackgroundColor(Color.rgb(39, 46, 55));
                bandsContainer.addView(divider, new LinearLayout.LayoutParams(-1, dp(1)));
            }
        }
    }

    private void addSectionTitle(LinearLayout root, String title, String subtitle) {
        TextView titleView = text(title, 11, ACCENT, true);
        titleView.setLetterSpacing(0.12f);
        LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(-1, -2);
        titleParams.topMargin = dp(25);
        root.addView(titleView, titleParams);
        TextView subtitleView = text(subtitle, 12, MUTED, false);
        LinearLayout.LayoutParams subtitleParams = new LinearLayout.LayoutParams(-1, -2);
        subtitleParams.topMargin = dp(5);
        root.addView(subtitleView, subtitleParams);
    }

    private TextView text(String value, int sp, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(sp);
        view.setTextColor(color);
        view.setTypeface(Typeface.DEFAULT, bold ? Typeface.BOLD : Typeface.NORMAL);
        return view;
    }

    private GradientDrawable round(int color, int radiusDp) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(radiusDp));
        return drawable;
    }

    private int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private String formatFrequency(int hz) {
        if (hz >= 1000) {
            float khz = hz / 1000f;
            return (khz == Math.round(khz) ? String.format(Locale.getDefault(), "%.0f", khz)
                    : String.format(Locale.getDefault(), "%.1f", khz)) + " kHz";
        }
        return hz + " Hz";
    }

    private static final class Profile {
        final String name;
        final String description;
        final float[] gains;
        Profile(String name, String description, float[] gains) {
            this.name = name;
            this.description = description;
            this.gains = gains;
        }
    }
}
