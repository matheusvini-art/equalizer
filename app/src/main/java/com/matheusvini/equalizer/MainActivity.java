package com.matheusvini.equalizer;

import android.app.Activity;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.media.audiofx.Equalizer;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.util.Locale;

/** JBL-inspired equalizer. The reliable equalizer path is attached to this app's own player. */
public class MainActivity extends Activity {
    private static final int BG = Color.rgb(8, 11, 16);
    private static final int PANEL = Color.rgb(18, 23, 31);
    private static final int PANEL_ALT = Color.rgb(24, 30, 39);
    private static final int TEXT = Color.rgb(242, 245, 248);
    private static final int MUTED = Color.rgb(148, 158, 171);
    private static final int ACCENT = Color.rgb(199, 243, 107);
    private static final int PICK_AUDIO = 41;
    private static final int[] TARGET_FREQS = {31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000};

    private static final Profile[] PROFILES = {
            new Profile("JBL Signature", "Grave encorpado, médios naturais e agudos suaves",
                    new float[]{0.6f, 1.4f, 1.7f, 0.8f, 0.1f, -0.2f, 0.2f, 0.6f, 0.8f, 0.4f}),
            new Profile("JBL Vocal · Sennheiser", "Mais presença para vozes e instrumentos, sem perder o corpo",
                    new float[]{0.4f, 1.0f, 1.2f, 0.5f, 0.3f, 0.8f, 1.3f, 1.0f, 0.5f, 0.2f}),
            new Profile("JBL Detail · Sony", "Grave controlado e mais definição nos detalhes",
                    new float[]{0.3f, 0.9f, 1.2f, 0.5f, 0.0f, 0.1f, 0.5f, 1.0f, 1.4f, 1.0f}),
            new Profile("Neutro", "Referência plana, sem reforço adicional",
                    new float[]{0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f})
    };

    private MediaPlayer player;
    private Equalizer equalizer;
    private short[] bandRange;
    private short bandCount;
    private SeekBar[] bandSliders;
    private TextView[] bandValues;
    private LinearLayout bandsContainer;
    private LinearLayout profilesContainer;
    private TextView selectedProfileLabel;
    private TextView trackLabel;
    private Button playButton;
    private boolean updatingSliders;
    private int selectedProfile = 0;
    private String selectedTrack = "Nenhuma música selecionada";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        buildInterface();
    }

    @Override
    protected void onDestroy() {
        releaseAudio();
        super.onDestroy();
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
        heading.addView(text("EQUALIZADOR • LG XBOOM CK43N", 10, MUTED, true));
        brandRow.addView(heading, new LinearLayout.LayoutParams(0, -2, 1));
        root.addView(brandRow);

        TextView intro = text("Seu som, do seu jeito.", 27, TEXT, true);
        LinearLayout.LayoutParams introParams = new LinearLayout.LayoutParams(-1, -2);
        introParams.topMargin = dp(26);
        root.addView(intro, introParams);
        TextView introSub = text("Perfis de som inspirados em assinaturas conhecidas, com foco em equilíbrio, definição e controle.", 13, MUTED, false);
        introSub.setLineSpacing(dp(3), 1f);
        LinearLayout.LayoutParams introSubParams = new LinearLayout.LayoutParams(-1, -2);
        introSubParams.topMargin = dp(7);
        root.addView(introSub, introSubParams);

        addSectionTitle(root, "REPRODUÇÃO", "Escolha uma música para ouvir com o equalizador ativo.");
        LinearLayout playerCard = new LinearLayout(this);
        playerCard.setOrientation(LinearLayout.VERTICAL);
        playerCard.setPadding(dp(15), dp(14), dp(15), dp(14));
        playerCard.setBackground(round(PANEL, 18));
        LinearLayout.LayoutParams playerCardParams = new LinearLayout.LayoutParams(-1, -2);
        playerCardParams.topMargin = dp(12);
        root.addView(playerCard, playerCardParams);
        trackLabel = text(selectedTrack, 13, TEXT, true);
        playerCard.addView(trackLabel);
        LinearLayout playerButtons = new LinearLayout(this);
        playerButtons.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams playerButtonsParams = new LinearLayout.LayoutParams(-1, -2);
        playerButtonsParams.topMargin = dp(12);
        playerCard.addView(playerButtons, playerButtonsParams);
        Button chooseButton = button("ESCOLHER MÚSICA", true);
        playerButtons.addView(chooseButton, new LinearLayout.LayoutParams(0, dp(46), 1));
        playButton = button("TOCAR", false);
        LinearLayout.LayoutParams playParams = new LinearLayout.LayoutParams(0, dp(46), 1);
        playParams.leftMargin = dp(8);
        playerButtons.addView(playButton, playParams);
        chooseButton.setOnClickListener(v -> chooseAudio());
        playButton.setEnabled(false);
        playButton.setAlpha(0.45f);
        playButton.setOnClickListener(v -> togglePlayback());

        addSectionTitle(root, "ASSINATURAS", "Escolha a curva que combina com sua música.");
        profilesContainer = new LinearLayout(this);
        profilesContainer.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams profilesParams = new LinearLayout.LayoutParams(-1, -2);
        profilesParams.topMargin = dp(12);
        root.addView(profilesContainer, profilesParams);
        buildProfileButtons();

        LinearLayout eqHeader = new LinearLayout(this);
        eqHeader.setGravity(Gravity.CENTER_VERTICAL);
        TextView eqTitle = text("Equalizador", 18, TEXT, true);
        eqHeader.addView(eqTitle, new LinearLayout.LayoutParams(0, -2, 1));
        selectedProfileLabel = text(PROFILES[0].name, 11, ACCENT, true);
        eqHeader.addView(selectedProfileLabel);
        LinearLayout.LayoutParams eqHeaderParams = new LinearLayout.LayoutParams(-1, -2);
        eqHeaderParams.topMargin = dp(26);
        root.addView(eqHeader, eqHeaderParams);
        TextView bandHint = text("As frequências e os controles dependem do equalizador disponível no aparelho.", 12, MUTED, false);
        LinearLayout.LayoutParams bandHintParams = new LinearLayout.LayoutParams(-1, -2);
        bandHintParams.topMargin = dp(5);
        root.addView(bandHint, bandHintParams);

        bandsContainer = new LinearLayout(this);
        bandsContainer.setOrientation(LinearLayout.VERTICAL);
        bandsContainer.setPadding(dp(14), dp(8), dp(14), dp(8));
        bandsContainer.setBackground(round(PANEL, 18));
        LinearLayout.LayoutParams bandsParams = new LinearLayout.LayoutParams(-1, -2);
        bandsParams.topMargin = dp(14);
        root.addView(bandsContainer, bandsParams);
        bandsContainer.addView(text("Escolha uma música para habilitar os controles de equalização.", 13, MUTED, false));

        Button resetButton = button("RESTAURAR JBL SIGNATURE", false);
        LinearLayout.LayoutParams resetParams = new LinearLayout.LayoutParams(-1, dp(48));
        resetParams.topMargin = dp(14);
        root.addView(resetButton, resetParams);
        resetButton.setOnClickListener(v -> selectProfile(0));

        TextView note = text("Os perfis são curvas autorais inspiradas em características sonoras associadas a JBL, Sennheiser e Sony; não são presets oficiais dessas marcas. Este app não é afiliado a elas.\n\nO equalizador atua na música reproduzida dentro deste app. A equalização de Spotify, YouTube e outros aplicativos depende de suporte específico do Android/fabricante. Na CK43N, mantenha o modo CLASSIC.", 10, MUTED, false);
        note.setLineSpacing(dp(3), 1f);
        LinearLayout.LayoutParams noteParams = new LinearLayout.LayoutParams(-1, -2);
        noteParams.topMargin = dp(18);
        root.addView(note, noteParams);
        setContentView(scroll);
    }

    private void chooseAudio() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("audio/*");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivityForResult(intent, PICK_AUDIO);
        } catch (Exception error) {
            Toast.makeText(this, "Não foi possível abrir os arquivos de áudio.", Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != PICK_AUDIO || resultCode != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        selectedTrack = queryDisplayName(uri);
        trackLabel.setText("Preparando: " + selectedTrack);
        playButton.setEnabled(false);
        playButton.setText("CARREGANDO");
        playButton.setAlpha(0.65f);
        releaseAudio();
        MediaPlayer newPlayer = new MediaPlayer();
        player = newPlayer;
        newPlayer.setAudioAttributes(new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build());
        newPlayer.setOnPreparedListener(mp -> {
            attachEqualizer(mp.getAudioSessionId());
            mp.start();
            playButton.setEnabled(true);
            playButton.setAlpha(1f);
            playButton.setText("PAUSAR");
            trackLabel.setText("Tocando: " + selectedTrack);
        });
        newPlayer.setOnCompletionListener(mp -> {
            try { mp.seekTo(0); } catch (Exception ignored) { }
            playButton.setText("TOCAR NOVAMENTE");
            trackLabel.setText("Concluído: " + selectedTrack);
        });
        newPlayer.setOnErrorListener((mp, what, extra) -> {
            Toast.makeText(this, "Não foi possível reproduzir esse arquivo de áudio.", Toast.LENGTH_LONG).show();
            playButton.setEnabled(false);
            playButton.setText("TOCAR");
            trackLabel.setText("Erro ao abrir: " + selectedTrack);
            releaseAudio();
            return true;
        });
        try {
            newPlayer.setDataSource(this, uri);
            newPlayer.prepareAsync();
        } catch (IOException | IllegalArgumentException error) {
            Toast.makeText(this, "Formato de áudio não suportado.", Toast.LENGTH_LONG).show();
            releaseAudio();
            playButton.setText("TOCAR");
            trackLabel.setText("Não foi possível abrir: " + selectedTrack);
        }
    }

    private String queryDisplayName(Uri uri) {
        String name = null;
        try (Cursor cursor = getContentResolver().query(uri, null, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (index >= 0) name = cursor.getString(index);
            }
        } catch (Exception ignored) { }
        if (name == null || name.trim().isEmpty()) name = "Áudio selecionado";
        return name;
    }

    private void attachEqualizer(int audioSessionId) {
        releaseEqualizer();
        try {
            equalizer = new Equalizer(0, audioSessionId);
            if (equalizer == null || !equalizer.hasControl()) throw new IllegalStateException("Sem controle de equalização");
            bandCount = equalizer.getNumberOfBands();
            bandRange = equalizer.getBandLevelRange();
            if (bandCount <= 0 || bandRange == null || bandRange.length < 2) throw new IllegalStateException("Sem bandas de equalização");
            equalizer.setEnabled(true);
            buildBandControls();
            applyProfile(selectedProfile < 0 ? 0 : selectedProfile);
            Toast.makeText(this, "Equalizador aplicado à música deste app.", Toast.LENGTH_SHORT).show();
        } catch (Exception | LinkageError error) {
            releaseEqualizer();
            bandsContainer.removeAllViews();
            bandsContainer.addView(text("Este aparelho reproduz a música, mas não disponibilizou um efeito de equalização para esta sessão.", 13, MUTED, false));
            Toast.makeText(this, "Reprodução disponível; equalizador não suportado por este aparelho.", Toast.LENGTH_LONG).show();
        }
    }

    private void togglePlayback() {
        if (player == null) return;
        try {
            if (player.isPlaying()) {
                player.pause();
                playButton.setText("TOCAR");
                trackLabel.setText("Pausado: " + selectedTrack);
            } else {
                player.start();
                playButton.setText("PAUSAR");
                trackLabel.setText("Tocando: " + selectedTrack);
            }
        } catch (IllegalStateException ignored) { }
    }

    private void buildProfileButtons() {
        profilesContainer.removeAllViews();
        for (int i = 0; i < PROFILES.length; i++) {
            final int index = i;
            Profile profile = PROFILES[i];
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setPadding(dp(15), dp(13), dp(15), dp(13));
            card.setBackground(round(i == selectedProfile ? Color.rgb(37, 47, 34) : PANEL, 16));
            card.addView(text(profile.name, 14, i == selectedProfile ? ACCENT : TEXT, true));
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
        selectedProfile = index;
        selectedProfileLabel.setText(PROFILES[index].name);
        buildProfileButtons();
        if (equalizer != null) applyProfile(index);
    }

    private void buildBandControls() {
        bandsContainer.removeAllViews();
        bandSliders = new SeekBar[bandCount];
        bandValues = new TextView[bandCount];
        int minimum = bandRange[0];
        int maximum = bandRange[1];
        for (short band = 0; band < bandCount; band++) {
            final short bandIndex = band;
            int freq = Math.max(1, equalizer.getCenterFreq(band) / 1000);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(0, dp(8), 0, dp(5));
            LinearLayout labelRow = new LinearLayout(this);
            labelRow.setGravity(Gravity.CENTER_VERTICAL);
            labelRow.addView(text(formatFrequency(freq), 12, TEXT, true), new LinearLayout.LayoutParams(0, -2, 1));
            TextView value = text("0.0 dB", 11, ACCENT, true);
            labelRow.addView(value);
            row.addView(labelRow);
            SeekBar slider = new SeekBar(this);
            slider.setMax(Math.max(1, maximum - minimum));
            slider.setProgress(equalizer.getBandLevel(band) - minimum);
            slider.setProgressTintList(android.content.res.ColorStateList.valueOf(ACCENT));
            slider.setThumbTintList(android.content.res.ColorStateList.valueOf(ACCENT));
            slider.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(Color.rgb(58, 67, 77)));
            row.addView(slider);
            bandSliders[band] = slider;
            bandValues[band] = value;
            updateBandLabel(band, equalizer.getBandLevel(band));
            slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                    if (!fromUser || updatingSliders || equalizer == null) return;
                    short level = (short) (minimum + progress);
                    try {
                        equalizer.setBandLevel(bandIndex, level);
                        updateBandLabel(bandIndex, level);
                        selectedProfile = -1;
                        selectedProfileLabel.setText("Personalizado");
                        buildProfileButtons();
                    } catch (Exception ignored) { }
                }
                @Override public void onStartTrackingTouch(SeekBar seekBar) { }
                @Override public void onStopTrackingTouch(SeekBar seekBar) { }
            });
            bandsContainer.addView(row);
            if (band < bandCount - 1) {
                View divider = new View(this);
                divider.setBackgroundColor(Color.rgb(39, 46, 55));
                bandsContainer.addView(divider, new LinearLayout.LayoutParams(-1, dp(1)));
            }
        }
    }

    private void applyProfile(int index) {
        if (equalizer == null || bandRange == null) return;
        updatingSliders = true;
        float[] curve = PROFILES[index].gains;
        int minimum = bandRange[0];
        int maximum = bandRange[1];
        for (short band = 0; band < bandCount; band++) {
            int frequency = Math.max(1, equalizer.getCenterFreq(band) / 1000);
            float gain = interpolateCurve(frequency, curve);
            int level = Math.max(minimum, Math.min(maximum, Math.round(gain * 100f)));
            try {
                equalizer.setBandLevel(band, (short) level);
                if (bandSliders != null && bandSliders[band] != null) {
                    bandSliders[band].setProgress(level - minimum);
                    updateBandLabel(band, (short) level);
                }
            } catch (Exception ignored) { }
        }
        updatingSliders = false;
    }

    private float interpolateCurve(int frequency, float[] curve) {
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

    private void releaseEqualizer() {
        if (equalizer != null) {
            try { equalizer.setEnabled(false); } catch (Exception ignored) { }
            try { equalizer.release(); } catch (Exception ignored) { }
            equalizer = null;
        }
        bandSliders = null;
        bandValues = null;
    }

    private void releaseAudio() {
        releaseEqualizer();
        if (player != null) {
            try { player.setOnPreparedListener(null); } catch (Exception ignored) { }
            try { player.release(); } catch (Exception ignored) { }
            player = null;
        }
    }

    private void updateBandLabel(short band, short milliBel) {
        if (bandValues == null || band < 0 || band >= bandValues.length) return;
        bandValues[band].setText(String.format(Locale.getDefault(), "%+.1f dB", milliBel / 100f));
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

    private Button button(String label, boolean primary) {
        Button button = new Button(this);
        button.setText(label);
        button.setTextSize(10);
        button.setTextColor(primary ? BG : ACCENT);
        button.setAllCaps(false);
        button.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        button.setBackground(round(primary ? ACCENT : PANEL_ALT, 14));
        return button;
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
