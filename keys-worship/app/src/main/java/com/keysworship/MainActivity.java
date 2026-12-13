package com.keysworship;

import android.app.Activity;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.media.midi.*;
import android.media.AudioAttributes;
import android.media.SoundPool;
import android.media.ToneGenerator;
import android.media.AudioManager;
import android.net.Uri;
import android.content.Intent;
import android.content.res.AssetFileDescriptor;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.content.SharedPreferences;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.*;
import java.io.IOException;
import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.io.InputStream;
import java.util.*;

public class MainActivity extends Activity {
    private static final String[] INSTRUMENT_NAMES={"Concert Grand","Bright Grand","Stage EP 1","Stage EP 2","Harpsichord","Clavinet","Vibraphone","Marimba","Drawbar Organ","Percussive Organ","Church Organ","Rock Organ","Nylon Guitar","Steel Guitar","Clean Guitar","Warm Strings","Slow Strings","Synth Strings","Choir Aahs","Voice Oohs","Warm Pad","Sweep Pad","Brass Section","Flute","Saxophone","Celesta"};
    private static final String[] DEFAULT_PAD_NAMES={"KICK","SNARE","CLAP","CLOSED HH","OPEN HH","CRASH","RIDE","SHAKER"};
    private static final int[] DEFAULT_PAD_NOTES={36,38,39,42,46,49,51,70};
    private final int[] padNotes=DEFAULT_PAD_NOTES.clone();
    private final String[] padLabels=DEFAULT_PAD_NAMES.clone();
    private final float[] padVolumes={.85f,.8f,.8f,.65f,.7f,.8f,.7f,.75f};
    private final Button[] padButtons=new Button[8];
    private final String[] padSampleUris=new String[8];
    private final boolean[] padLoop=new boolean[8];
    private final int[] padSampleIds=new int[8];
    private final int[] padStreamIds=new int[8];
    private final Map<Integer,Integer> sampleIdToPad=new HashMap<>();
    private SoundPool padSoundPool;
    private int pendingPadImport=-1;
    private static final int REQUEST_PAD_WAV=731;
    private static final int REQUEST_MIDI_EXPORT=732;
    private static final int REQUEST_BACKUP_EXPORT=733;
    private static final int REQUEST_BACKUP_IMPORT=734;
    private float padMaster=.8f;
    private int tempoBpm=100;
    private boolean metronomeOn=false;
    private ToneGenerator metronomeTone;
    private final Handler metronomeHandler=new Handler(Looper.getMainLooper());
    private Runnable metronomeRunnable;
    private final int[] midiCcMap={-1,-1,-1,-1,-1,-1}; // volume, reverb, chorus, sustain, modulation, transpose
    
    private final int bg=Color.rgb(12,15,20), panel=Color.rgb(25,31,40), lime=Color.rgb(190,245,40);
    private PianoEngine engine;
    private NativeSynth sampled;
    private volatile boolean sampledReady=false;
    private MidiManager midi;
    private TextView status, patchName, lastNote;
    private PianoView pianoView;
    private int patch=0;
    private int octaveShift=0;
    private float reverbAmount=0.40f, chorusAmount=0.20f;
    private boolean sustain=false;
    private final Map<Integer,MidiDevice> opened=new HashMap<>();
    private final Map<Integer,MidiInputPort> inputPorts=new HashMap<>();
    private boolean keyboardLocalSound=false;
    private int performanceMode=0, secondaryPatch=4, splitPoint=60, velocityCurve=0;
    private boolean recording=false, playingRecording=false;
    private long recordingStart=0;
    private final ArrayList<RecordedEvent> take=new ArrayList<>();
    private final Handler playbackHandler=new Handler(Looper.getMainLooper());
    private Runnable playbackRunnable;
    private float layerBalance=.5f;
    private final MidiReceiver receiver=new MidiReceiver(){
        @Override public void onSend(byte[] data,int offset,int count,long timestamp){
            for(int i=offset;i<offset+count;){
                int s=data[i++]&255;
                if(s>=0xF8) continue;
                if(s==0xF0){while(i<offset+count&&(data[i++]&255)!=0xF7){} continue;}
                int cmd=s&0xF0,ch=s&15; // preserve channel 10 (MIDI channel 9): percussion/drum bank
                if(cmd==0x90||cmd==0x80){
                    if(i+1>=offset+count) break;
                    int note=data[i++]&127, vel=data[i++]&127;
                    if(cmd==0x90&&vel>0){
    dispatchMidiNoteOnRealtime(note,vel,ch);
    runOnUiThread(()->recordEvent(true,note,vel,ch));
    showPlayedNote(note,true);
} else {
    dispatchMidiNoteOffRealtime(note,ch);
    runOnUiThread(()->recordEvent(false,note,0,ch));
    showPlayedNote(note,false);
}
                } else if(cmd==0xB0){
                    if(i+1>=offset+count) break;
                    int cc=data[i++]&127,val=data[i++]&127;
                    if(cc==64)sustain=val>=64;
                    applyMidiCcMapping(cc,val);
                    if(sampledReady) sampled.controlChange(ch,cc,val);
                    else {if(cc==64&&engine!=null)engine.setSustain(sustain);if(cc==1&&engine!=null)engine.setModulation(val/127f);if(cc==7&&engine!=null)engine.setVolume(val/127f);}
                } else if(cmd==0xC0){
                    // Physical PATCH buttons send MIDI Program Change (one data byte).
                    if(i>=offset+count) break;
                    int program=data[i++]&127;
                    if(sampledReady) sampled.setMidiProgram(ch,program);
                    runOnUiThread(()->{
                        if(ch!=9) patchName.setText(String.format(Locale.ROOT,"PATCH GM %03d",program+1));
                    });
                } else if(cmd==0xE0){
                    if(i+1>=offset+count) break;
                    int v=(data[i++]&127)|((data[i++]&127)<<7);
                    if(sampledReady)sampled.pitchBend(ch,v);else if(engine!=null)engine.setPitch((v-8192)/8192f);
                } else if(cmd==0xD0){
                    // Channel pressure / aftertouch: forward as channel pressure CC-style expression.
                    if(i<offset+count){int pressure=data[i++]&127;if(sampledReady)sampled.controlChange(ch,ChannelPressureCompat.CC,pressure);}
                } else if(cmd==0xA0){ if(i+1<offset+count){i+=2;} }
            }
        }
    };

    @Override public void onCreate(Bundle b){
        super.onCreate(b);
        getWindow().getDecorView().setSystemUiVisibility(5894|1024|512);
        engine=new PianoEngine();
        loadMidiCcMapping();
        loadPadSettings();
        initPadSampler();
        buildUi();
        midi=(MidiManager)getSystemService(Context.MIDI_SERVICE);
        initSampledEngine();
        scanMidi();
        if(midi!=null)midi.registerDeviceCallback(new MidiManager.DeviceCallback(){
            @Override public void onDeviceAdded(MidiDeviceInfo info){scanMidi();}
            @Override public void onDeviceRemoved(MidiDeviceInfo info){scanMidi();}
        },null);
    }

    private TextView text(String s,int size,int color,boolean bold){
        TextView t=new TextView(this);t.setText(s);t.setTextColor(color);t.setTextSize(size);
        if(bold)t.setTypeface(Typeface.DEFAULT,Typeface.BOLD);return t;
    }
    private GradientDrawableBg shape(int color,int radius){
        return new GradientDrawableBg(color,radius);
    }
    private void buildUi(){
        LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setPadding(18,12,18,10);root.setBackgroundColor(bg);setContentView(root);
        LinearLayout top=new LinearLayout(this);top.setGravity(Gravity.CENTER_VERTICAL);root.addView(top,new LinearLayout.LayoutParams(-1,52));
        TextView logo=text("KEYS",22,Color.WHITE,true);top.addView(logo);
        TextView worship=text(" WORSHIP",22,lime,true);top.addView(worship);
        View spacer=new View(this);top.addView(spacer,new LinearLayout.LayoutParams(0,1,1));
        status=text("MIDI: procurando teclado…",12,Color.LTGRAY,false);top.addView(status);
        LinearLayout card=new LinearLayout(this);card.setOrientation(LinearLayout.VERTICAL);card.setPadding(16,12,16,12);card.setBackground(shape(panel,18));LinearLayout.LayoutParams cp=new LinearLayout.LayoutParams(-1,0,1);cp.topMargin=8;root.addView(card,cp);
        TextView over=text("INSTRUMENTO",11,Color.LTGRAY,true);card.addView(over);
        patchName=text("Concert Grand",25,Color.WHITE,true);LinearLayout.LayoutParams pn=new LinearLayout.LayoutParams(-1,-2);pn.topMargin=3;card.addView(patchName,pn);
        HorizontalScrollView patchScroll=new HorizontalScrollView(this);patchScroll.setHorizontalScrollBarEnabled(false);LinearLayout.LayoutParams pp=new LinearLayout.LayoutParams(-1,50);pp.topMargin=9;card.addView(patchScroll,pp);
        LinearLayout patches=new LinearLayout(this);patches.setOrientation(LinearLayout.HORIZONTAL);patchScroll.addView(patches);
        String[] names=INSTRUMENT_NAMES;
        for(int i=0;i<names.length;i++){final int ix=i;Button bt=new Button(this);bt.setText(names[i]);bt.setTextSize(11);bt.setAllCaps(false);bt.setTextColor(Color.WHITE);bt.setMinWidth(112);bt.setBackground(shape(i==patch?Color.rgb(67,87,25):Color.rgb(40,47,57),14));LinearLayout.LayoutParams bp=new LinearLayout.LayoutParams(-2,-1);bp.setMargins(3,0,5,0);patches.addView(bt,bp);bt.setOnClickListener(v->{patch=ix;setTone(ix);patchName.setText(names[ix]);for(int j=0;j<patches.getChildCount();j++)patches.getChildAt(j).setBackground(shape(j==patch?Color.rgb(67,87,25):Color.rgb(40,47,57),14));});}
        LinearLayout controls=new LinearLayout(this);controls.setGravity(Gravity.CENTER_VERTICAL);LinearLayout.LayoutParams ctr=new LinearLayout.LayoutParams(-1,54);ctr.topMargin=6;card.addView(controls,ctr);
        Button patchToggle=new Button(this);patchToggle.setText("SOM INTERNO: OFF");patchToggle.setTextSize(11);patchToggle.setAllCaps(false);patchToggle.setTextColor(lime);patchToggle.setBackground(shape(Color.rgb(40,47,57),12));controls.addView(patchToggle);patchToggle.setOnClickListener(v->{keyboardLocalSound=!keyboardLocalSound;setKeyboardLocalControl(keyboardLocalSound);patchToggle.setText("SOM INTERNO: "+(keyboardLocalSound?"ON":"OFF"));});
        Button connect=new Button(this);connect.setText("CONECTAR MIDI");connect.setTextSize(11);connect.setAllCaps(false);connect.setTextColor(lime);connect.setBackground(shape(Color.rgb(40,47,57),12));controls.addView(connect);connect.setOnClickListener(v->scanMidi());
        Button hold=new Button(this);hold.setText("SUSTAIN: OFF");hold.setTextSize(11);hold.setAllCaps(false);hold.setTextColor(Color.WHITE);hold.setBackground(shape(Color.rgb(40,47,57),12));LinearLayout.LayoutParams hp=new LinearLayout.LayoutParams(-2,-1);hp.leftMargin=8;controls.addView(hold,hp);hold.setOnClickListener(v->{sustain=!sustain;setSustainState(sustain);hold.setText("SUSTAIN: "+(sustain?"ON":"OFF"));});
        View sp=new View(this);controls.addView(sp,new LinearLayout.LayoutParams(0,1,1));
        TextView vol=text("VOLUME",10,Color.LTGRAY,true);controls.addView(vol);
        SeekBar volume=new SeekBar(this);volume.setMax(100);volume.setProgress(80);LinearLayout.LayoutParams vp=new LinearLayout.LayoutParams(150,-2);vp.leftMargin=8;controls.addView(volume,vp);volume.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){public void onProgressChanged(SeekBar b,int p,boolean u){setEngineVolume(p/100f);}public void onStartTrackingTouch(SeekBar b){}public void onStopTrackingTouch(SeekBar b){}});
        TextView hint=text("TOQUE NAS TECLAS OU CONECTE O SMK-37 VIA USB-C / OTG",10,Color.LTGRAY,true);LinearLayout.LayoutParams hnp=new LinearLayout.LayoutParams(-1,-2);hnp.topMargin=10;root.addView(hint,hnp);
        LinearLayout noteTools=new LinearLayout(this);noteTools.setGravity(Gravity.CENTER_VERTICAL);LinearLayout.LayoutParams ntp=new LinearLayout.LayoutParams(-1,42);ntp.topMargin=4;root.addView(noteTools,ntp);
        lastNote=text("AGUARDANDO NOTA  •  TOQUE UMA TECLA",13,lime,true);noteTools.addView(lastNote,new LinearLayout.LayoutParams(0,-1,1));
        Button downOct=new Button(this);downOct.setText("− OIT");downOct.setTextSize(10);downOct.setAllCaps(false);downOct.setTextColor(Color.WHITE);downOct.setBackground(shape(Color.rgb(40,47,57),12));noteTools.addView(downOct,new LinearLayout.LayoutParams(64,-1));downOct.setOnClickListener(v->{octaveShift=Math.max(-3,octaveShift-1);});
        Button upOct=new Button(this);upOct.setText("+ OIT");upOct.setTextSize(10);upOct.setAllCaps(false);upOct.setTextColor(Color.WHITE);upOct.setBackground(shape(Color.rgb(40,47,57),12));LinearLayout.LayoutParams uop=new LinearLayout.LayoutParams(64,-1);uop.leftMargin=4;noteTools.addView(upOct,uop);upOct.setOnClickListener(v->{octaveShift=Math.min(3,octaveShift+1);});
        Button fx=new Button(this);fx.setText("FX");fx.setTextSize(11);fx.setAllCaps(false);fx.setTextColor(lime);fx.setBackground(shape(Color.rgb(40,47,57),12));LinearLayout.LayoutParams fxp=new LinearLayout.LayoutParams(52,-1);fxp.leftMargin=4;noteTools.addView(fx,fxp);fx.setOnClickListener(v->showEffectsDialog());
        Button live=new Button(this);live.setText("LIVE");live.setTextSize(10);live.setAllCaps(false);live.setTextColor(lime);live.setBackground(shape(Color.rgb(40,47,57),12));LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(56,-1);lp.leftMargin=4;noteTools.addView(live,lp);live.setOnClickListener(v->showPerformanceDialog());
        Button set=new Button(this);set.setText("SET");set.setTextSize(10);set.setAllCaps(false);set.setTextColor(lime);set.setBackground(shape(Color.rgb(40,47,57),12));LinearLayout.LayoutParams setp=new LinearLayout.LayoutParams(48,-1);setp.leftMargin=4;noteTools.addView(set,setp);set.setOnClickListener(v->showSetlistDialog());
        Button rec=new Button(this);rec.setText("REC");rec.setTextSize(10);rec.setAllCaps(false);rec.setTextColor(Color.WHITE);rec.setBackground(shape(Color.rgb(110,35,35),12));LinearLayout.LayoutParams rp=new LinearLayout.LayoutParams(48,-1);rp.leftMargin=4;noteTools.addView(rec,rp);rec.setOnClickListener(v->{recording=!recording;if(recording){take.clear();recordingStart=android.os.SystemClock.elapsedRealtime();rec.setText("STOP");}else rec.setText("REC");});
        Button play=new Button(this);play.setText("▶");play.setTextSize(10);play.setAllCaps(false);play.setTextColor(Color.WHITE);play.setBackground(shape(Color.rgb(40,47,57),12));LinearLayout.LayoutParams pp2=new LinearLayout.LayoutParams(42,-1);pp2.leftMargin=4;noteTools.addView(play,pp2);play.setOnClickListener(v->playTake());
        Button export=new Button(this);export.setText("MIDI");export.setTextSize(9);export.setAllCaps(false);export.setTextColor(lime);export.setBackground(shape(Color.rgb(40,47,57),12));LinearLayout.LayoutParams ep=new LinearLayout.LayoutParams(54,-1);ep.leftMargin=4;noteTools.addView(export,ep);export.setOnClickListener(v->exportMidi());
        Button mix=new Button(this);mix.setText("MIX");mix.setTextSize(10);mix.setAllCaps(false);mix.setTextColor(lime);mix.setBackground(shape(Color.rgb(40,47,57),12));LinearLayout.LayoutParams mxp=new LinearLayout.LayoutParams(52,-1);mxp.leftMargin=4;noteTools.addView(mix,mxp);mix.setOnClickListener(v->showMixerDialog());
        Button clock=new Button(this);clock.setText("BPM");clock.setTextSize(10);clock.setAllCaps(false);clock.setTextColor(lime);clock.setBackground(shape(Color.rgb(40,47,57),12));LinearLayout.LayoutParams clp=new LinearLayout.LayoutParams(54,-1);clp.leftMargin=4;noteTools.addView(clock,clp);clock.setOnClickListener(v->showMetronomeDialog());
        LinearLayout padHeader=new LinearLayout(this);padHeader.setGravity(Gravity.CENTER_VERTICAL);LinearLayout.LayoutParams ph=new LinearLayout.LayoutParams(-1,26);ph.topMargin=5;root.addView(padHeader,ph);
        TextView padTitle=text("PADS • SONS INDEPENDENTES",10,Color.LTGRAY,true);padHeader.addView(padTitle,new LinearLayout.LayoutParams(0,-1,1));
        Button padMix=new Button(this);padMix.setText("PAD MIX");padMix.setTextSize(9);padMix.setAllCaps(false);padMix.setTextColor(lime);padMix.setBackground(shape(Color.rgb(40,47,57),10));padHeader.addView(padMix,new LinearLayout.LayoutParams(72,-1));padMix.setOnClickListener(v->showPadMixer());
        GridLayout padGrid=new GridLayout(this);padGrid.setColumnCount(4);padGrid.setRowCount(2);LinearLayout.LayoutParams pgp=new LinearLayout.LayoutParams(-1,176);pgp.topMargin=3;root.addView(padGrid,pgp);
        for(int i=0;i<8;i++){final int ix=i;Button pad=new Button(this);pad.setText(padLabels[i]);pad.setTextSize(10);pad.setAllCaps(false);pad.setTextColor(Color.WHITE);pad.setBackground(shape(Color.rgb(42,51,64),12));GridLayout.LayoutParams gp=new GridLayout.LayoutParams();gp.width=0;gp.height=82;gp.columnSpec=GridLayout.spec(i%4,1f);gp.rowSpec=GridLayout.spec(i/4);gp.setMargins(3,2,3,2);padGrid.addView(pad,gp);padButtons[i]=pad;pad.setOnClickListener(v->triggerPad(ix));pad.setOnLongClickListener(v->{editPad(ix,pad);return true;});}
        pianoView=new PianoView(this);LinearLayout.LayoutParams kp=new LinearLayout.LayoutParams(-1,0,1);kp.topMargin=4;root.addView(pianoView,kp);
        TextView foot=text("ÁUDIO DO CELULAR  •  MIDI USB  •  SEM INTERNET",9,Color.GRAY,false);foot.setGravity(Gravity.CENTER);root.addView(foot,new LinearLayout.LayoutParams(-1,20));
    }

    private void showMetronomeDialog(){
        LinearLayout box=new LinearLayout(this);box.setOrientation(LinearLayout.VERTICAL);box.setPadding(24,12,24,8);
        TextView value=text("TEMPO: "+tempoBpm+" BPM",18,Color.WHITE,true);box.addView(value);
        SeekBar tempo=new SeekBar(this);tempo.setMax(140);tempo.setProgress(tempoBpm-40);box.addView(tempo);
        tempo.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){public void onProgressChanged(SeekBar b,int p,boolean user){tempoBpm=Math.max(40,Math.min(180,p+40));value.setText("TEMPO: "+tempoBpm+" BPM");if(user&&metronomeOn)startMetronome();}public void onStartTrackingTouch(SeekBar b){}public void onStopTrackingTouch(SeekBar b){}});
        new android.app.AlertDialog.Builder(this).setTitle("METRÔNOMO").setView(box)
            .setPositiveButton(metronomeOn?"PARAR":"INICIAR",(d,w)->{if(metronomeOn)stopMetronome();else startMetronome();})
            .setNeutralButton("TESTAR BATIDA",(d,w)->{if(metronomeTone==null)metronomeTone=new ToneGenerator(AudioManager.STREAM_MUSIC,70);metronomeTone.startTone(ToneGenerator.TONE_PROP_BEEP,100);})
            .setNegativeButton("FECHAR",null).show();
    }
    private void startMetronome(){
        stopMetronome();metronomeOn=true;if(metronomeTone==null)metronomeTone=new ToneGenerator(AudioManager.STREAM_MUSIC,65);
        metronomeRunnable=new Runnable(){boolean accent=true;public void run(){if(!metronomeOn)return;metronomeTone.startTone(accent?ToneGenerator.TONE_PROP_ACK:ToneGenerator.TONE_PROP_BEEP,65);accent=!accent;metronomeHandler.postDelayed(this,60000L/tempoBpm);}};
        metronomeHandler.post(metronomeRunnable);Toast.makeText(this,"Metrônomo ligado • "+tempoBpm+" BPM",Toast.LENGTH_SHORT).show();
    }
    private void stopMetronome(){metronomeOn=false;if(metronomeRunnable!=null)metronomeHandler.removeCallbacks(metronomeRunnable);metronomeRunnable=null;}
    private void showMidiCcMappingDialog(){
        String[] labels={"Volume geral","Reverb","Chorus","Sustain","Modulação","Transposição (oitavas)"};
        LinearLayout box=new LinearLayout(this);box.setOrientation(LinearLayout.VERTICAL);box.setPadding(24,8,24,8);
        EditText[] fields=new EditText[labels.length];
        SharedPreferences prefs=getSharedPreferences("keys_worship_midi",MODE_PRIVATE);
        for(int i=0;i<labels.length;i++){TextView label=text(labels[i]+" • CC (0–127; -1 desativa)",11,Color.WHITE,true);box.addView(label);EditText input=new EditText(this);input.setSingleLine(true);input.setInputType(2|4096);input.setText(String.valueOf(prefs.getInt("map"+i,-1)));box.addView(input);fields[i]=input;}
        new android.app.AlertDialog.Builder(this).setTitle("MAPEAMENTO MIDI PERSONALIZADO").setView(box)
            .setPositiveButton("SALVAR",(d,w)->{SharedPreferences.Editor e=prefs.edit();for(int i=0;i<fields.length;i++){try{int cc=Integer.parseInt(fields[i].getText().toString());if(cc< -1||cc>127)throw new NumberFormatException();midiCcMap[i]=cc;e.putInt("map"+i,cc);}catch(Exception ex){Toast.makeText(this,"CC inválido em "+labels[i],Toast.LENGTH_LONG).show();return;}}e.apply();Toast.makeText(this,"Mapeamento MIDI salvo",Toast.LENGTH_SHORT).show();})
            .setNegativeButton("CANCELAR",null).show();
    }
    private void loadMidiCcMapping(){SharedPreferences p=getSharedPreferences("keys_worship_midi",MODE_PRIVATE);for(int i=0;i<midiCcMap.length;i++)midiCcMap[i]=p.getInt("map"+i,-1);}
    private void applyMidiCcMapping(int cc,int value){
        for(int i=0;i<midiCcMap.length;i++)if(midiCcMap[i]>=0&&midiCcMap[i]==cc){
            switch(i){case 0:setEngineVolume(value/127f);break;case 1:reverbAmount=value/127f;if(sampledReady)sampled.setEffects(reverbAmount,chorusAmount);break;case 2:chorusAmount=value/127f;if(sampledReady)sampled.setEffects(reverbAmount,chorusAmount);break;case 3:sustain=value>=64;setSustainState(sustain);break;case 4:if(sampledReady)sampled.controlChange(0,1,value);else if(engine!=null)engine.setModulation(value/127f);break;case 5:octaveShift=Math.max(-3,Math.min(3,Math.round((value-64)/21f)));break;}
        }
    }

    private void showMixerDialog(){
        LinearLayout box=new LinearLayout(this);box.setOrientation(LinearLayout.VERTICAL);box.setPadding(24,8,24,8);
        TextView label=text("BALANÇO ENTRE TIMBRES (LAYER / SPLIT)",12,Color.WHITE,true);box.addView(label);
        SeekBar balance=new SeekBar(this);balance.setMax(100);balance.setProgress((int)(layerBalance*100));box.addView(balance);
        TextView hint=text("Esquerda: timbre principal  •  Direita: segundo timbre",10,Color.LTGRAY,false);box.addView(hint);
        balance.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){public void onProgressChanged(SeekBar b,int p,boolean user){if(user){layerBalance=p/100f;if(sampledReady){sampled.controlChange(0,7,Math.round(127*(1-layerBalance)));sampled.controlChange(1,7,Math.round(127*layerBalance));}}}public void onStartTrackingTouch(SeekBar b){}public void onStopTrackingTouch(SeekBar b){}});
        new android.app.AlertDialog.Builder(this).setTitle("MIXER").setView(box).setPositiveButton("OK",null).show();
    }

    private void showEffectsDialog(){
        LinearLayout box=new LinearLayout(this);box.setOrientation(LinearLayout.VERTICAL);box.setPadding(28,12,28,8);
        TextView rv=text("REVERB  •  AMBIÊNCIA",12,Color.WHITE,true);box.addView(rv);
        SeekBar reverb=new SeekBar(this);reverb.setMax(100);reverb.setProgress((int)(reverbAmount*100));box.addView(reverb);
        TextView ch=text("CHORUS  •  LARGURA",12,Color.WHITE,true);LinearLayout.LayoutParams cp=new LinearLayout.LayoutParams(-1,-2);cp.topMargin=14;box.addView(ch,cp);
        SeekBar chorus=new SeekBar(this);chorus.setMax(100);chorus.setProgress((int)(chorusAmount*100));box.addView(chorus);
        android.widget.SeekBar.OnSeekBarChangeListener listener=new android.widget.SeekBar.OnSeekBarChangeListener(){public void onProgressChanged(SeekBar b,int p,boolean user){if(user){reverbAmount=reverb.getProgress()/100f;chorusAmount=chorus.getProgress()/100f;if(sampledReady)sampled.setEffects(reverbAmount,chorusAmount);}}public void onStartTrackingTouch(SeekBar b){}public void onStopTrackingTouch(SeekBar b){}};
        reverb.setOnSeekBarChangeListener(listener);chorus.setOnSeekBarChangeListener(listener);
        new android.app.AlertDialog.Builder(this).setTitle("EFEITOS DO INSTRUMENTO").setView(box).setPositiveButton("OK",(d,w)->{}).setNegativeButton("PADRÃO",(d,w)->{reverbAmount=.40f;chorusAmount=.20f;if(sampledReady)sampled.setEffects(reverbAmount,chorusAmount);}).show();
    }

    private void initSampledEngine(){
        status.setText("CARREGANDO BANCO DE SONS…");
        new Thread(() -> {
            boolean ok=false;
            try{
                sampled=new NativeSynth();
                ok=sampled.initialize(getApplicationContext());
                if(ok){sampled.setVolume(.80f);sampled.controlChange(9,7,Math.round(padMaster*127));sampled.setTone(patch);sampled.setEffects(reverbAmount,chorusAmount);}
            }catch(Throwable error){ok=false;}
            final boolean ready=ok;
            runOnUiThread(()->{
                sampledReady=ready;
                if(ready){
                    if(engine!=null){engine.close();engine=null;}
                    status.setText("ÁUDIO DO CELULAR PRONTO • MIDI DISPONÍVEL");
                }else{status.setText("MODO DE RESERVA • SINTETIZADOR INTERNO");}
            });
        },"KeysWorship-AudioInit").start();
    }
    // Send hardware MIDI notes straight to the native audio queue.
    // UI feedback and recording are kept outside the sound-dispatch path.
    private void dispatchMidiNoteOnRealtime(int note,int velocity,int channel){
        int shifted=Math.max(0,Math.min(127,note+octaveShift*12));
        int vel=shapeVelocity(velocity);
        if(sampledReady){
            // MIDI channel 10 (zero-based 9) is the General MIDI percussion channel.
            // Never route drums through Layer/Split: doing so changes the drum bank.
            if(channel==9){sampled.noteOn(9,shifted,vel);return;}
            if(performanceMode==1){sampled.noteOn(0,shifted,vel);sampled.noteOn(1,shifted,vel);}
            else if(performanceMode==2)sampled.noteOn(shifted>=splitPoint?0:1,shifted,vel);
            else sampled.noteOn(channel,shifted,vel);
        }else if(engine!=null)engine.noteOn(shifted,vel,channel);
    }
    private void dispatchMidiNoteOffRealtime(int note,int channel){
        int shifted=Math.max(0,Math.min(127,note+octaveShift*12));
        if(sampledReady){
            if(channel==9){sampled.noteOff(9,shifted);return;}
            if(performanceMode==1){sampled.noteOff(0,shifted);sampled.noteOff(1,shifted);}
            else if(performanceMode==2)sampled.noteOff(shifted>=splitPoint?0:1,shifted);
            else sampled.noteOff(channel,shifted);
        }else if(engine!=null)engine.noteOff(shifted,channel);
    }
    private void playNoteOn(int note,int velocity,int channel){
        int shifted=Math.max(0,Math.min(127,note+octaveShift*12));int vel=shapeVelocity(velocity);recordEvent(true,note,velocity,channel);
        if(sampledReady){if(performanceMode==1){sampled.noteOn(0,shifted,vel);sampled.noteOn(1,shifted,vel);}else if(performanceMode==2)sampled.noteOn(shifted>=splitPoint?0:1,shifted,vel);else sampled.noteOn(channel,shifted,vel);}
        else if(engine!=null)engine.noteOn(shifted,vel,channel);
    }
    private void playNoteOff(int note,int channel){
        int shifted=Math.max(0,Math.min(127,note+octaveShift*12));recordEvent(false,note,0,channel);
        if(sampledReady){if(performanceMode==1){sampled.noteOff(0,shifted);sampled.noteOff(1,shifted);}else if(performanceMode==2)sampled.noteOff(shifted>=splitPoint?0:1,shifted);else sampled.noteOff(channel,shifted);}
        else if(engine!=null)engine.noteOff(shifted,channel);
    }
    private void setSustainState(boolean enabled){
        if(sampledReady)sampled.setSustain(enabled);
        else if(engine!=null)engine.setSustain(enabled);
    }
    private void setEngineVolume(float value){
        if(sampledReady){
            if(performanceMode==1){
                int main=Math.round(Math.max(0f,Math.min(1f,value))*(1f-layerBalance)*127f);
                int second=Math.round(Math.max(0f,Math.min(1f,value))*layerBalance*127f);
                sampled.controlChange(0,7,main);sampled.controlChange(1,7,second);
                for(int ch=2;ch<16;ch++)if(ch!=9)sampled.controlChange(ch,7,Math.round(value*127f));
            }else sampled.setVolume(value);
        }else if(engine!=null)engine.setVolume(value);
    }
    private void setTone(int tone){
        if(sampledReady){sampled.setTone(tone);sampled.setEffects(reverbAmount,chorusAmount);if(performanceMode!=0){sampled.setChannelTone(0,patch);sampled.setChannelTone(1,secondaryPatch);}}
        else if(engine!=null)engine.setPatch(tone);
    }

    private void loadPadSettings(){SharedPreferences p=getSharedPreferences("keys_worship_pads",MODE_PRIVATE);padMaster=p.getFloat("master",.8f);for(int i=0;i<8;i++){padNotes[i]=p.getInt("note"+i,DEFAULT_PAD_NOTES[i]);padLabels[i]=p.getString("label"+i,DEFAULT_PAD_NAMES[i]);padVolumes[i]=p.getFloat("volume"+i,padVolumes[i]);padSampleUris[i]=p.getString("sampleUri"+i,null);padLoop[i]=p.getBoolean("loop"+i,false);}}
    private void savePadSettings(){SharedPreferences.Editor e=getSharedPreferences("keys_worship_pads",MODE_PRIVATE).edit().putFloat("master",padMaster);for(int i=0;i<8;i++){e.putInt("note"+i,padNotes[i]).putString("label"+i,padLabels[i]).putFloat("volume"+i,padVolumes[i]).putBoolean("loop"+i,padLoop[i]);if(padSampleUris[i]!=null)e.putString("sampleUri"+i,padSampleUris[i]);else e.remove("sampleUri"+i);}e.apply();}
    private void initPadSampler(){
        AudioAttributes attrs=new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build();
        padSoundPool=new SoundPool.Builder().setMaxStreams(8).setAudioAttributes(attrs).build();
        padSoundPool.setOnLoadCompleteListener((pool,sampleId,statusCode)->{
            Integer pad=sampleIdToPad.get(sampleId);
            if(pad!=null&&statusCode==0){padSampleIds[pad]=sampleId;Toast.makeText(this,"Sample carregado no PAD "+(pad+1),Toast.LENGTH_SHORT).show();}
            else if(pad!=null){padSampleIds[pad]=0;Toast.makeText(this,"Não foi possível carregar este WAV",Toast.LENGTH_SHORT).show();}
        });
        for(int i=0;i<8;i++)if(padSampleUris[i]!=null)loadPadSample(i);
    }
    private void loadPadSample(int index){
        if(padSoundPool==null)return;
        if(padStreamIds[index]!=0){padSoundPool.stop(padStreamIds[index]);padStreamIds[index]=0;}
        if(padSampleIds[index]!=0){sampleIdToPad.remove(padSampleIds[index]);padSoundPool.unload(padSampleIds[index]);padSampleIds[index]=0;}
        if(padSampleUris[index]==null)return;
        try(AssetFileDescriptor afd=getContentResolver().openAssetFileDescriptor(Uri.parse(padSampleUris[index]),"r")){
            if(afd==null)throw new IOException("Arquivo indisponível");
            int id=padSoundPool.load(afd.getFileDescriptor(),afd.getStartOffset(),afd.getLength(),1);
            if(id!=0)sampleIdToPad.put(id,index);
        }catch(Exception error){padSampleIds[index]=0;}
    }
    private void choosePadWav(int index){
        pendingPadImport=index;
        Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT);intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("audio/*");intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        startActivityForResult(intent,REQUEST_PAD_WAV);
    }
    @Override protected void onActivityResult(int requestCode,int resultCode,Intent data){
        super.onActivityResult(requestCode,resultCode,data);
        if(requestCode==REQUEST_MIDI_EXPORT&&resultCode==RESULT_OK&&data!=null&&data.getData()!=null){writeMidiFile(data.getData());return;}
        if(requestCode==REQUEST_BACKUP_EXPORT&&resultCode==RESULT_OK&&data!=null&&data.getData()!=null){writeSetlistBackup(data.getData());return;}
        if(requestCode==REQUEST_BACKUP_IMPORT&&resultCode==RESULT_OK&&data!=null&&data.getData()!=null){readSetlistBackup(data.getData());return;}
        if(requestCode==REQUEST_PAD_WAV&&resultCode==RESULT_OK&&data!=null&&data.getData()!=null&&pendingPadImport>=0){
            int index=pendingPadImport;Uri uri=data.getData();
            try{getContentResolver().takePersistableUriPermission(uri,data.getFlags()&Intent.FLAG_GRANT_READ_URI_PERMISSION);}catch(Exception ignored){}
            if(padStreamIds[index]!=0&&padSoundPool!=null){padSoundPool.stop(padStreamIds[index]);padStreamIds[index]=0;}
            padSampleUris[index]=uri.toString();padSampleIds[index]=0;savePadSettings();loadPadSample(index);
            padLabels[index]="WAV PAD "+(index+1);if(padButtons[index]!=null)padButtons[index].setText(padLabels[index]);
        }
        pendingPadImport=-1;
    }
    private void exportMidi(){
        if(take.isEmpty()){Toast.makeText(this,"Grave uma execução antes de exportar",Toast.LENGTH_SHORT).show();return;}
        Intent intent=new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("audio/midi");
        intent.putExtra(Intent.EXTRA_TITLE,"Keys-Worship-take.mid");
        startActivityForResult(intent,REQUEST_MIDI_EXPORT);
    }
    private void writeMidiFile(Uri uri){
        try{
            ByteArrayOutputStream track=new ByteArrayOutputStream();
            // Tempo padrão: 120 BPM; 480 ticks por semínima.
            track.write(new byte[]{0x00,(byte)0xFF,0x51,0x03,0x07,(byte)0xA1,0x20});
            long previousTick=0;
            for(RecordedEvent event:take){
                long tick=Math.max(previousTick,Math.round(event.time*0.96d));
                writeMidiVariable(track,tick-previousTick);
                previousTick=tick;
                int channel=Math.max(0,Math.min(15,event.channel));
                track.write((event.on?0x90:0x80)|channel);
                track.write(Math.max(0,Math.min(127,event.note)));
                track.write(event.on?Math.max(1,Math.min(127,event.velocity)):0);
            }
            track.write(new byte[]{0x00,(byte)0xFF,0x2F,0x00});
            byte[] body=track.toByteArray();
            ByteArrayOutputStream file=new ByteArrayOutputStream();
            file.write(new byte[]{'M','T','h','d',0,0,0,6,0,0,0,1,1,(byte)0xE0});
            file.write(new byte[]{'M','T','r','k'});
            int len=body.length;
            file.write(new byte[]{(byte)(len>>>24),(byte)(len>>>16),(byte)(len>>>8),(byte)len});
            file.write(body);
            try(OutputStream out=getContentResolver().openOutputStream(uri,"w")){
                if(out==null)throw new IOException("Não foi possível abrir o destino");
                out.write(file.toByteArray());out.flush();
            }
            Toast.makeText(this,"Arquivo MIDI exportado com sucesso",Toast.LENGTH_LONG).show();
        }catch(Exception error){
            Toast.makeText(this,"Falha ao exportar MIDI: "+error.getMessage(),Toast.LENGTH_LONG).show();
        }
    }
    private static void writeMidiVariable(ByteArrayOutputStream out,long value){
        long v=Math.max(0,Math.min(0x0FFFFFFF,value));
        int buffer=(int)(v&0x7F);
        while((v>>=7)>0)buffer=(buffer<<8)|((int)(v&0x7F)|0x80);
        while(true){out.write(buffer&0xFF);if((buffer&0x80)!=0)buffer>>=8;else break;}
    }
    private void triggerPad(int index){
        if(padSampleIds[index]!=0&&padSoundPool!=null){
            if(padLoop[index]&&padStreamIds[index]!=0){padSoundPool.stop(padStreamIds[index]);padStreamIds[index]=0;return;}
            float volume=Math.max(0f,Math.min(1f,padMaster*padVolumes[index]));
            padStreamIds[index]=padSoundPool.play(padSampleIds[index],volume,volume,1,padLoop[index]?-1:0,1f);
            return;
        }
        if(!sampledReady){Toast.makeText(this,"Banco de sons ainda está carregando",Toast.LENGTH_SHORT).show();return;}
        int velocity=Math.max(1,Math.min(127,Math.round(110*padVolumes[index])));
        sampled.noteOn(9,padNotes[index],velocity);
        final int note=padNotes[index];
        playbackHandler.postDelayed(()->{if(sampledReady)sampled.noteOff(9,note);},180);
    }
    private void editPad(int index,Button button){
        String[] choices={"Kick","Snare","Clap","Closed Hi-hat","Open Hi-hat","Crash Cymbal","Ride Cymbal","Shaker","Tambourine","Cowbell","Low Conga","High Conga","Low Tom","High Tom","Claves","Woodblock","Hand Clap","Triangle","Alternar One Shot / Loop"};
        int[] notes={36,38,39,42,46,49,51,70,54,56,64,63,45,50,75,76,39,81};
        new android.app.AlertDialog.Builder(this).setTitle("ATRIBUIR SOM AO PAD "+(index+1))
            .setItems(choices,(d,which)->{
                if(which==18){
                    if(padSampleUris[index]==null){Toast.makeText(this,"Importe um WAV para usar Loop",Toast.LENGTH_SHORT).show();return;}
                    padLoop[index]=!padLoop[index];savePadSettings();
                    Toast.makeText(this,padLoop[index]?"Modo Loop ativado":"Modo One Shot ativado",Toast.LENGTH_SHORT).show();return;
                }
                padNotes[index]=notes[which];padSampleUris[index]=null;padLoop[index]=false;
                padLabels[index]=choices[which].toUpperCase(Locale.ROOT);button.setText(padLabels[index]);loadPadSample(index);savePadSettings();
            }).setPositiveButton("Importar WAV",(d,w)->choosePadWav(index))
            .setNeutralButton("Restaurar GM",(d,w)->{
                if(padStreamIds[index]!=0&&padSoundPool!=null)padSoundPool.stop(padStreamIds[index]);
                padSampleUris[index]=null;padLoop[index]=false;loadPadSample(index);
                padNotes[index]=DEFAULT_PAD_NOTES[index];padLabels[index]=DEFAULT_PAD_NAMES[index];
                button.setText(padLabels[index]);savePadSettings();
            }).setNegativeButton("Fechar",null).show();
    }
    private void showPadMixer(){LinearLayout box=new LinearLayout(this);box.setOrientation(LinearLayout.VERTICAL);box.setPadding(24,8,24,8);TextView title=text("VOLUME GERAL DOS PADS",12,Color.WHITE,true);box.addView(title);SeekBar master=new SeekBar(this);master.setMax(100);master.setProgress((int)(padMaster*100));box.addView(master);master.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){public void onProgressChanged(SeekBar b,int p,boolean user){if(user){padMaster=p/100f;if(sampledReady)sampled.controlChange(9,7,Math.round(padMaster*127));savePadSettings();}}public void onStartTrackingTouch(SeekBar b){}public void onStopTrackingTouch(SeekBar b){}});for(int i=0;i<8;i++){final int ix=i;TextView label=text(padLabels[i]+" • VOLUME",10,Color.LTGRAY,true);box.addView(label);SeekBar level=new SeekBar(this);level.setMax(100);level.setProgress((int)(padVolumes[i]*100));box.addView(level);level.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){public void onProgressChanged(SeekBar b,int p,boolean user){if(user){padVolumes[ix]=p/100f;savePadSettings();}}public void onStartTrackingTouch(SeekBar b){}public void onStopTrackingTouch(SeekBar b){}});}new android.app.AlertDialog.Builder(this).setTitle("MIXER DE PADS").setView(box).setPositiveButton("OK",null).show();}
    private int shapeVelocity(int v){float x=Math.max(0,Math.min(127,v))/127f;if(velocityCurve==1)x=(float)Math.pow(x,.72);else if(velocityCurve==2)x=x*x;return Math.max(1,Math.round(x*127));}
    private void recordEvent(boolean on,int n,int v,int ch){if(recording&&!playingRecording)take.add(new RecordedEvent(on,n,v,ch,android.os.SystemClock.elapsedRealtime()-recordingStart));}
    private static class RecordedEvent{boolean on;int note,velocity,channel;long time;RecordedEvent(boolean o,int n,int v,int c,long t){on=o;note=n;velocity=v;channel=c;time=t;}}
    private void playTake(){if(playingRecording){playingRecording=false;if(playbackRunnable!=null)playbackHandler.removeCallbacks(playbackRunnable);return;}if(take.isEmpty()){Toast.makeText(this,"Grave uma execução primeiro",0).show();return;}playingRecording=true;long start=android.os.SystemClock.elapsedRealtime();ArrayList<RecordedEvent> copy=new ArrayList<>(take);int[] ix={0};playbackRunnable=new Runnable(){public void run(){if(!playingRecording)return;long elapsed=android.os.SystemClock.elapsedRealtime()-start;while(ix[0]<copy.size()&&copy.get(ix[0]).time<=elapsed){RecordedEvent e=copy.get(ix[0]++);if(e.on)playNoteOn(e.note,e.velocity,e.channel);else playNoteOff(e.note,e.channel);}if(ix[0]>=copy.size()){playingRecording=false;return;}playbackHandler.postDelayed(this,Math.max(1,Math.min(20,copy.get(ix[0]).time-elapsed)));}};playbackHandler.post(playbackRunnable);}
    private void showPerformanceDialog(){String[] m={"Single","Layer (dois timbres juntos)","Split (grave/agudo)","Mapear controles MIDI"};new android.app.AlertDialog.Builder(this).setTitle("MODO LIVE").setItems(m,(d,w)->{if(w==3){showMidiCcMappingDialog();return;}performanceMode=w; if(w==1||w==2)showSecondaryPatchDialog();else setTone(patch);}).setNegativeButton("Curva de velocity",(d,w)->showVelocityDialog()).setPositiveButton("Mixer",(d,w)->showMixerDialog()).show();}
    private void showSecondaryPatchDialog(){String[] n=INSTRUMENT_NAMES;new android.app.AlertDialog.Builder(this).setTitle(performanceMode==1?"SEGUNDO TIMBRE":"PONTO DE SPLIT").setItems(performanceMode==1?n:new String[]{"Dó 3","Dó 4","Dó 5"},(d,w)->{if(performanceMode==1){secondaryPatch=w;if(sampledReady){sampled.setChannelTone(0,patch);sampled.setChannelTone(1,secondaryPatch);}}else{splitPoint=48+w*12;showSplitPatchDialog();}}).show();}
    private void showSplitPatchDialog(){String[] n=INSTRUMENT_NAMES;new android.app.AlertDialog.Builder(this).setTitle("TIMBRE DA REGIÃO GRAVE").setItems(n,(d,w)->{secondaryPatch=w;if(sampledReady){sampled.setChannelTone(0,patch);sampled.setChannelTone(1,secondaryPatch);}}).show();}
    private void showVelocityDialog(){String[] n={"Natural","Leve","Pesada"};new android.app.AlertDialog.Builder(this).setTitle("VELOCITY").setSingleChoiceItems(n,velocityCurve,(d,w)->{velocityCurve=w;d.dismiss();}).show();}
    private void showSetlistBackupDialog(){
        new android.app.AlertDialog.Builder(this).setTitle("BACKUP DE SETLIST")
            .setItems(new String[]{"Exportar backup (.kwset)","Importar backup (.kwset)"},(d,w)->{Intent i=new Intent(w==0?Intent.ACTION_CREATE_DOCUMENT:Intent.ACTION_OPEN_DOCUMENT);i.addCategory(Intent.CATEGORY_OPENABLE);i.setType("application/octet-stream");if(w==0){i.putExtra(Intent.EXTRA_TITLE,"Keys-Worship-Setlist.kwset");startActivityForResult(i,REQUEST_BACKUP_EXPORT);}else startActivityForResult(i,REQUEST_BACKUP_IMPORT);})
            .setNegativeButton("Voltar",null).show();
    }
    private void writeSetlistBackup(Uri uri){
        try{Properties props=new Properties();SharedPreferences p=getSharedPreferences("keys_worship_setlist",MODE_PRIVATE);for(int i=0;i<8;i++){String value=p.getString("s"+i,null);if(value!=null)props.setProperty("slot"+i,value);}props.setProperty("format","KeysWorshipSetlist-1");
            try(OutputStream out=getContentResolver().openOutputStream(uri,"w")){if(out==null)throw new IOException("Destino indisponível");props.store(out,"Keys Worship setlist backup");}
            Toast.makeText(this,"Backup exportado",Toast.LENGTH_LONG).show();
        }catch(Exception e){Toast.makeText(this,"Falha no backup: "+e.getMessage(),Toast.LENGTH_LONG).show();}
    }
    private void readSetlistBackup(Uri uri){
        try(InputStream in=getContentResolver().openInputStream(uri)){if(in==null)throw new IOException("Arquivo indisponível");Properties props=new Properties();props.load(in);if(!"KeysWorshipSetlist-1".equals(props.getProperty("format")))throw new IOException("Formato de backup inválido");SharedPreferences.Editor edit=getSharedPreferences("keys_worship_setlist",MODE_PRIVATE).edit();int count=0;for(int i=0;i<8;i++){String value=props.getProperty("slot"+i);if(value!=null){edit.putString("s"+i,value);count++;}}edit.apply();Toast.makeText(this,"Backup importado • "+count+" banco(s). Reabra a setlist para atualizar.",Toast.LENGTH_LONG).show();
        }catch(Exception e){Toast.makeText(this,"Não foi possível importar: "+e.getMessage(),Toast.LENGTH_LONG).show();}
    }
    private void showSetlistDialog(){
        SharedPreferences prefs=getSharedPreferences("keys_worship_setlist",MODE_PRIVATE);
        String[] slots=new String[8];
        for(int i=0;i<8;i++){
            String saved=prefs.getString("s"+i,null);
            slots[i]=saved==null?"Banco "+(i+1)+" • vazio":"Banco "+(i+1)+" • "+(saved.contains("|")?"salvo":"preset antigo");
        }
        new android.app.AlertDialog.Builder(this).setTitle("SETLIST • BANCOS DE PERFORMANCE")
            .setItems(slots,(dialog,index)->showSetlistSlotActions(index)).setNeutralButton("Backup",(dialog,which)->showSetlistBackupDialog()).setNegativeButton("Fechar",null).show();
    }
    private void showSetlistSlotActions(int slot){
        SharedPreferences prefs=getSharedPreferences("keys_worship_setlist",MODE_PRIVATE);
        String saved=prefs.getString("s"+slot,null);
        if(saved==null){new android.app.AlertDialog.Builder(this).setTitle("BANCO "+(slot+1))
            .setMessage("Salvar a configuração atual neste banco?")
            .setPositiveButton("Salvar",(d,w)->saveSetlistSlot(slot)).setNegativeButton("Cancelar",null).show();return;}
        String[] actions={"Carregar configuração","Substituir pelo estado atual","Apagar banco"};
        new android.app.AlertDialog.Builder(this).setTitle("BANCO "+(slot+1)).setItems(actions,(d,choice)->{
            if(choice==0)loadSetlistSlot(slot);
            else if(choice==1)new android.app.AlertDialog.Builder(this).setMessage("Substituir o preset salvo neste banco?")
                .setPositiveButton("Substituir",(x,y)->saveSetlistSlot(slot)).setNegativeButton("Cancelar",null).show();
            else new android.app.AlertDialog.Builder(this).setMessage("Apagar este preset permanentemente?")
                .setPositiveButton("Apagar",(x,y)->{prefs.edit().remove("s"+slot).apply();Toast.makeText(this,"Banco apagado",Toast.LENGTH_SHORT).show();})
                .setNegativeButton("Cancelar",null).show();
        }).show();
    }
    private void saveSetlistSlot(int slot){
        StringBuilder value=new StringBuilder();
        value.append(patch).append('|').append(secondaryPatch).append('|').append(performanceMode).append('|')
            .append(splitPoint).append('|').append(velocityCurve).append('|').append(reverbAmount).append('|')
            .append(chorusAmount).append('|').append(octaveShift).append('|').append(padMaster);
        for(int i=0;i<8;i++)value.append('|').append(padNotes[i]).append('|').append(padVolumes[i]).append('|')
            .append(padLabels[i].replace("|","")).append('|').append(padSampleUris[i]==null?"":padSampleUris[i]).append('|').append(padLoop[i]);
        getSharedPreferences("keys_worship_setlist",MODE_PRIVATE).edit().putString("s"+slot,value.toString()).apply();
        Toast.makeText(this,"Preset salvo com timbres, efeitos e pads",Toast.LENGTH_SHORT).show();
    }
    private void loadSetlistSlot(int slot){
        String saved=getSharedPreferences("keys_worship_setlist",MODE_PRIVATE).getString("s"+slot,null);
        if(saved==null)return;
        try{
            if(saved.contains("|")){
                String[] a=saved.split("\\|",-1);
                if(a.length<33)throw new IllegalArgumentException("Preset incompleto");
                patch=Integer.parseInt(a[0]);secondaryPatch=Integer.parseInt(a[1]);performanceMode=Integer.parseInt(a[2]);
                splitPoint=Integer.parseInt(a[3]);velocityCurve=Integer.parseInt(a[4]);reverbAmount=Float.parseFloat(a[5]);
                chorusAmount=Float.parseFloat(a[6]);octaveShift=Integer.parseInt(a[7]);padMaster=Float.parseFloat(a[8]);
                for(int i=0;i<8;i++){
                    if(a.length>=49){
                        int k=9+i*5;padNotes[i]=Integer.parseInt(a[k]);padVolumes[i]=Float.parseFloat(a[k+1]);padLabels[i]=a[k+2];
                        padSampleUris[i]=a[k+3].isEmpty()?null:a[k+3];padLoop[i]=Boolean.parseBoolean(a[k+4]);
                    }else{
                        int k=9+i*3;padNotes[i]=Integer.parseInt(a[k]);padVolumes[i]=Float.parseFloat(a[k+1]);padLabels[i]=a[k+2];
                        padSampleUris[i]=null;padLoop[i]=false;
                    }
                }
            }else{
                String[] a=saved.split(",");
                patch=Integer.parseInt(a[0]);secondaryPatch=Integer.parseInt(a[1]);performanceMode=Integer.parseInt(a[2]);
                splitPoint=Integer.parseInt(a[3]);velocityCurve=Integer.parseInt(a[4]);reverbAmount=Float.parseFloat(a[5]);
                chorusAmount=Float.parseFloat(a[6]);octaveShift=Integer.parseInt(a[7]);
            }
            patch=Math.max(0,Math.min(INSTRUMENT_NAMES.length-1,patch));
            secondaryPatch=Math.max(0,Math.min(INSTRUMENT_NAMES.length-1,secondaryPatch));
            performanceMode=Math.max(0,Math.min(2,performanceMode));
            setTone(patch);patchName.setText(INSTRUMENT_NAMES[patch]);
            if(sampledReady){if(performanceMode!=0){sampled.setChannelTone(0,patch);sampled.setChannelTone(1,secondaryPatch);}sampled.controlChange(9,7,Math.round(padMaster*127));sampled.setEffects(reverbAmount,chorusAmount);}
            for(int i=0;i<8;i++){
                if(padButtons[i]!=null)padButtons[i].setText(padLabels[i]);
                loadPadSample(i);
            }
            savePadSettings();
            Toast.makeText(this,"Preset carregado",Toast.LENGTH_SHORT).show();
        }catch(Exception error){Toast.makeText(this,"Não foi possível carregar este preset",Toast.LENGTH_SHORT).show();}
    }
    // MIDI CC 122 (Local Control) alterna o gerador de som interno do teclado.
    private void setKeyboardLocalControl(boolean enabled){
        byte value=(byte)(enabled?127:0);
        for(MidiInputPort port:inputPorts.values()){
            for(int ch=0;ch<16;ch++){
                byte[] msg={(byte)(0xB0|ch),(byte)122,value};
                try{port.send(msg,0,msg.length,android.os.SystemClock.uptimeMillis()*1000L);}catch(IOException ignored){}
            }
        }
    }

    private void scanMidi(){
        if(midi==null){status.setText("MIDI não disponível neste aparelho");return;}
        MidiDeviceInfo[] devices=midi.getDevices();
        if(devices.length==0){status.setText("MIDI: conecte o SMK-37 via OTG");return;}
        status.setText("MIDI: "+devices.length+" dispositivo(s) encontrado(s)");
        for(MidiDeviceInfo info:devices){
            boolean hasOut=false;for(MidiDeviceInfo.PortInfo p:info.getPorts())if(p.getType()==MidiDeviceInfo.PortInfo.TYPE_OUTPUT)hasOut=true;
            if(!hasOut||opened.containsKey(info.getId()))continue;
            midi.openDevice(info,device->{
                if(device==null)return;
                opened.put(info.getId(),device);
                for(MidiDeviceInfo.PortInfo p:info.getPorts())if(p.getType()==MidiDeviceInfo.PortInfo.TYPE_OUTPUT){
                    MidiOutputPort port=device.openOutputPort(p.getPortNumber());if(port!=null)port.connect(receiver);
                } else if(p.getType()==MidiDeviceInfo.PortInfo.TYPE_INPUT){
                    MidiInputPort in=device.openInputPort(p.getPortNumber());if(in!=null)inputPorts.put(info.getId(),in);
                }
                runOnUiThread(()->status.setText("MIDI conectado: "+info.getProperties().getString(MidiDeviceInfo.PROPERTY_NAME)));
            },null);
        }
    }

    private void showPlayedNote(int note,boolean pressed){
        runOnUiThread(()->{if(lastNote!=null&&pressed){String[] names={"DÓ","DÓ♯","RÉ","RÉ♯","MI","FÁ","FÁ♯","SOL","SOL♯","LÁ","LÁ♯","SI"};lastNote.setText(names[note%12]+" "+(note/12-1)+"  •  MIDI "+note);}
            if(pianoView!=null){if(pressed)pianoView.down.add(note);else pianoView.down.remove(note);pianoView.invalidate();}});
    }

    private class PianoView extends View{
        private final PaintCompat paint=new PaintCompat();
        private final int first=48; // Dó 3
        // Duas oitavas completas: 14 teclas brancas e 10 sustenidos.
        private final int[] whiteNotes=new int[14];
        private final Set<Integer> down=new HashSet<>();
        private int activeTouchNote=-1;
        PianoView(Context c){
            super(c);
            int count=0;
            for(int n=first;n<first+24;n++)if(!isBlack(n)&&count<whiteNotes.length)whiteNotes[count++]=n;
            setLayerType(View.LAYER_TYPE_SOFTWARE,null);
        }
        private boolean isBlack(int n){
            int k=Math.floorMod(n,12);
            return k==1||k==3||k==6||k==8||k==10;
        }
        private float whiteWidth(){return getWidth()/14f;}
        private float blackWidth(){return whiteWidth()*.62f;}
        private float blackLeft(int note){
            int whiteIndex=0;
            for(int n=first;n<note;n++)if(!isBlack(n))whiteIndex++;
            return (whiteIndex-.31f)*whiteWidth();
        }
        @Override protected void onDraw(android.graphics.Canvas c){
            super.onDraw(c);
            float ww=whiteWidth(), h=getHeight();
            // Desenha primeiro as 14 teclas brancas, sem notas repetidas.
            for(int i=0;i<whiteNotes.length;i++){
                int n=whiteNotes[i];
                paint.p.setColor(down.contains(n)?lime:Color.WHITE);
                c.drawRoundRect(i*ww+1,1,(i+1)*ww-1,h-2,6,6,paint.p);
                paint.p.setColor(Color.rgb(35,39,45));
                paint.p.setStrokeWidth(1);
                c.drawLine((i+1)*ww,0,(i+1)*ww,h,paint.p);
            }
            // Desenha os 10 sustenidos uma única vez, no padrão 2 + 3 por oitava.
            for(int n=first;n<first+24;n++){
                if(!isBlack(n))continue;
                float x=blackLeft(n);
                paint.p.setColor(down.contains(n)?lime:Color.rgb(17,20,26));
                c.drawRoundRect(x,0,x+blackWidth(),h*.62f,5,5,paint.p);
            }
        }
        private int noteAt(float x,float y){
            float ww=whiteWidth(), h=getHeight();
            // As teclas pretas têm prioridade na metade superior.
            if(y<=h*.62f){
                for(int n=first;n<first+24;n++){
                    if(!isBlack(n))continue;
                    float left=blackLeft(n);
                    if(x>=left&&x<=left+blackWidth())return n;
                }
            }
            int index=Math.max(0,Math.min(whiteNotes.length-1,(int)(x/Math.max(1f,ww))));
            return whiteNotes[index];
        }
        @Override public boolean onTouchEvent(MotionEvent e){
            int action=e.getActionMasked();
            if(action==MotionEvent.ACTION_DOWN||action==MotionEvent.ACTION_MOVE){
                int note=noteAt(e.getX(),e.getY());
                if(activeTouchNote!=note){
                    if(activeTouchNote>=0){
                        int previous=activeTouchNote;
                        playNoteOff(previous,0);
                        down.remove(previous);
                        showPlayedNote(previous,false);
                    }
                    activeTouchNote=note;
                    down.add(note);
                    playNoteOn(note,100,0);
                    showPlayedNote(note,true);
                    invalidate();
                }
                return true;
            }
            if(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL){
                if(activeTouchNote>=0){
                    int released=activeTouchNote;
                    activeTouchNote=-1;
                    playNoteOff(released,0);
                    down.remove(released);
                    showPlayedNote(released,false);
                    invalidate();
                }
                return true;
            }
            return true;
        }
        class PaintCompat{android.graphics.Paint p=new android.graphics.Paint(3);}
    }
    @Override protected void onDestroy(){stopMetronome();if(metronomeTone!=null){metronomeTone.release();metronomeTone=null;}super.onDestroy();for(MidiInputPort p:inputPorts.values())try{p.close();}catch(IOException ignored){}for(MidiDevice d:opened.values())try{d.close();}catch(IOException ignored){}if(engine!=null)engine.close();if(sampled!=null)sampled.close();if(padSoundPool!=null){for(int stream:padStreamIds)if(stream!=0)padSoundPool.stop(stream);padSoundPool.release();padSoundPool=null;}}
    static class GradientDrawableBg extends android.graphics.drawable.GradientDrawable{GradientDrawableBg(int c,int r){setColor(c);setCornerRadius(r);}}
}
