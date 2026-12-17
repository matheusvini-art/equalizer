package com.keysworship;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

final class PianoEngine {
    private static final int RATE=44100, BLOCK=128;
    private final AudioTrack track;
    private final Map<Integer,Voice> voices=new ConcurrentHashMap<>();
    private volatile float volume=.82f,pitch=0,mod=0;
    private volatile boolean sustain=false,running=true;
    private volatile int patch=0;
    private final Thread audioThread;

    PianoEngine(){
        int min=AudioTrack.getMinBufferSize(RATE,AudioFormat.CHANNEL_OUT_STEREO,AudioFormat.ENCODING_PCM_16BIT);
        track=new AudioTrack.Builder()
          .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
          .setAudioFormat(new AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build())
          .setBufferSizeInBytes(Math.max(min,BLOCK*4))
          .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
          .build();
        track.play();
        audioThread=new Thread(this::render,"KeysWorship-Audio");audioThread.setPriority(Thread.MAX_PRIORITY);audioThread.start();
    }
    void setPatch(int p){patch=Math.max(0,Math.min(2,p));}
    void setVolume(float v){volume=Math.max(0,Math.min(1,v));}
    void setPitch(float v){pitch=Math.max(-1,Math.min(1,v));}
    void setModulation(float v){mod=Math.max(0,Math.min(1,v));}
    void setSustain(boolean v){sustain=v;if(!v)for(Voice x:voices.values())if(x.releasedByPedal)x.release();}
    void noteOn(int note,int velocity,int channel){int key=channel*128+note;Voice old=voices.put(key,new Voice(note,velocity/127f,patch));if(old!=null)old.release();}
    void noteOff(int note,int channel){Voice v=voices.get(channel*128+note);if(v!=null){if(sustain)v.releasedByPedal=true;else v.release();}}

    private void render(){
        short[] out=new short[BLOCK*2];
        while(running){
            for(int i=0;i<BLOCK;i++){
                float sum=0;
                for(Voice v:voices.values())sum+=v.sample();
                float y=(float)Math.tanh(sum*.30f)*volume;
                // Small stereo spread without changing pitch or phase.
                out[i*2]=(short)(y*32767);
                out[i*2+1]=(short)(y*32767);
            }
            track.write(out,0,out.length,AudioTrack.WRITE_BLOCKING);
            voices.entrySet().removeIf(e->e.getValue().dead);
        }
    }
    void close(){running=false;try{audioThread.join(300);}catch(InterruptedException ignored){}track.pause();track.flush();track.release();}

    private final class Voice{
        final double base;final float velocity;final int timbre;
        double phase=0,phase2=0,phase3=0;
        float env=0;boolean released=false,releasedByPedal=false,dead=false;int age=0;
        Voice(int n,float v,int p){base=440*Math.pow(2,(n-69)/12.0);velocity=v;timbre=p;}
        void release(){released=true;releasedByPedal=false;}
        float sample(){
            age++;
            double hz=base*Math.pow(2,pitch*2/12.0);
            double step=2*Math.PI*hz/RATE;
            phase+=step;phase2+=step*2.003;phase3+=step*3.009;
            if(!released)env+=(1-env)*Math.min(.035f,.006f+velocity*.012f);
            else env*=timbre==1?.99972f:(timbre==2?.9988f:.99925f);
            if(env<.00025f&&released){dead=true;return 0;}
            double fundamental=Math.sin(phase);
            double second=Math.sin(phase2),third=Math.sin(phase3);
            // Hammer transient: a short, bright attack that fades naturally.
            double hammer=Math.exp(-age/(timbre==2?420.0:250.0))*Math.sin(phase*5.17)*.10;
            double body;
            if(timbre==0){ // Concert grand: rounded fundamental and singing upper partials
                body=.76*fundamental+.17*second+.065*third+.025*Math.sin(phase*4.02)+.012*Math.sin(phase*5.03);
            }else if(timbre==1){ // Warm: softer hammer and darker upper register
                body=.86*fundamental+.105*second+.035*third+.012*Math.sin(phase*4.01);
                hammer*=.45;
            }else{ // Stage: brighter attack and stronger presence
                body=.66*fundamental+.22*second+.085*third+.04*Math.sin(phase*4.02)+.018*Math.sin(phase*6.01);
                hammer*=1.35;
            }
            double decay=1.0/(1.0+age/(timbre==1?260000.0:190000.0));
            double trem=1+mod*.012*Math.sin(phase2*.012);
            double attack=Math.min(1,age/95.0);
            return (float)((body+hammer)*env*velocity*attack*decay*trem);
        }
    }
}