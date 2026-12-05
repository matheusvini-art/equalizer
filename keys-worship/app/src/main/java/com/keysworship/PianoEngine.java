package com.keysworship;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

final class PianoEngine {
    private static final int RATE=44100, BLOCK=256;
    private final AudioTrack track;
    private final Map<Integer,Voice> voices=new ConcurrentHashMap<>();
    private volatile float volume=.8f,pitch=0,mod=0;
    private volatile boolean sustain=false,running=true;
    private volatile int patch=0;
    private final Thread audioThread;
    PianoEngine(){
        int min=AudioTrack.getMinBufferSize(RATE,AudioFormat.CHANNEL_OUT_MONO,AudioFormat.ENCODING_PCM_16BIT);
        track=new AudioTrack(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build(),
          new AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build(),
          Math.max(min,BLOCK*4),AudioTrack.MODE_STREAM,AudioTrack.AUDIO_SESSION_ID_GENERATE);
        track.play();
        audioThread=new Thread(this::render,"KeysWorship-Audio");audioThread.setPriority(Thread.MAX_PRIORITY);audioThread.start();
    }
    void setPatch(int p){patch=Math.max(0,Math.min(2,p));}
    void setVolume(float v){volume=Math.max(0,Math.min(1,v));}
    void setPitch(float v){pitch=Math.max(-1,Math.min(1,v));}
    void setModulation(float v){mod=v;}
    void setSustain(boolean v){sustain=v;if(!v)for(Voice x:voices.values())if(x.releasedByPedal)x.release();}
    void noteOn(int note,int velocity,int channel){int key=channel*128+note;Voice v=new Voice(note,velocity/127f,patch);voices.put(key,v);}
    void noteOff(int note,int channel){Voice v=voices.get(channel*128+note);if(v!=null){if(sustain)v.releasedByPedal=true;else v.release();}}
    private void render(){
        short[] out=new short[BLOCK];
        while(running){
            Arrays.fill(out,(short)0);
            for(int i=0;i<BLOCK;i++){
                float sum=0;
                for(Voice v:voices.values())sum+=v.sample();
                float y=(float)Math.tanh(sum*.22f)*volume;
                out[i]=(short)(y*32767);
            }
            track.write(out,0,out.length,AudioTrack.WRITE_BLOCKING);
            voices.entrySet().removeIf(e->e.getValue().dead);
        }
    }
    void close(){running=false;try{audioThread.join(250);}catch(InterruptedException ignored){}track.pause();track.flush();track.release();}
    private final class Voice{
        final double base;final float velocity;final int timbre;double phase=0,phase2=0;float env=0;boolean released=false,releasedByPedal=false,dead=false;int age=0;
        Voice(int n,float v,int p){base=440*Math.pow(2,(n-69)/12.0);velocity=v;timbre=p;}
        void release(){released=true;releasedByPedal=false;}
        float sample(){
            age++;double hz=base*Math.pow(2,pitch*2/12.0);double step=2*Math.PI*hz/RATE;
            phase+=step;if(phase>Math.PI*2)phase-=Math.PI*2;phase2+=step*2.001;
            if(!released)env=Math.min(1,env+.0035f);else env*=timbre==1?.99925f:.9975f;
            if(env<.0005f&&released){dead=true;return 0;}
            double s=Math.sin(phase);
            if(timbre==0)s=.72*s+.19*Math.sin(phase*2)+.07*Math.sin(phase*3.01)+.025*Math.sin(phase*4.02);
            else if(timbre==1)s=.82*s+.12*Math.sin(phase*2)+.045*Math.sin(phase*3)+.015*Math.sin(phase*5);
            else s=.68*s+.22*Math.sin(phase*2)+.09*Math.sin(phase*3)+.035*Math.sin(phase*4);
            double attack=Math.min(1,age/180.0);double trem=1+mod*.025*Math.sin(phase2*.025);
            return (float)(s*env*velocity*attack*trem);
        }
    }
}
