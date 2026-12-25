#include "voice.h"
#include <math.h>
#include <stdio.h>
#include <stdint.h>
#include <stdlib.h>

#define VERIFY(x) do { if (!(x)) { fprintf(stderr,"Failure at %d: %s\n",__LINE__,#x); return 1; } } while (0)

static uint32_t seed=123;
static float noise(int index) {
    seed=1664525*seed+1013904223;
    return .025f*((float)seed/2147483648.f-1)+.02f*sin(.015708f*index);
}
int main(int argc,char** argv) {
    float x[480]={0},y[480]={0};
    Voice *clean=voice_create(1,0,0,0), *dry=voice_create(0,0,0,0), *protect=voice_create(0,12,0,0);
    VERIFY(clean && dry && protect);
    VERIFY(!voice_create(1,30,0,0) && !voice_create(.7f,0,0,51));
    for (int j=0;j<100;j++) {
        voice_process(clean,x,y);
        for (int i=0;i<480;i++) VERIFY(isfinite(y[i]) && fabs(y[i])<1e-6f);
    }
    x[0]=.25f; x[479]=-.75f;
    voice_process(dry,x,y);
    VERIFY(y[0]==0);
    voice_process(dry,x,y);
    VERIFY(y[0]==.25f && y[479]==-.75f);
    x[1]=NAN; x[2]=INFINITY;
    voice_process(protect,x,y);
    voice_process(protect,x,y);
    for (int i=0;i<480;i++) VERIFY(isfinite(y[i]) && fabs(y[i])<=.991f);
    VERIFY(y[0]>.9f && y[479]<-.9f);
    voice_destroy(dry); voice_destroy(protect);
    for(int k=0;k<3;k++) {
        int hz=k==0 ? 30 : k==1 ? 50 : 60;
        Voice *filter=voice_create(0,0,k==0 ? 140 : 0,k ? hz : 0);
        double energy=0;
        for(int j=0;j<150;j++) {
            for(int i=0;i<480;i++) x[i]=.3f*sin(6.28318530718f*hz*(480*j+i)/48000);
            voice_process(filter,x,y);
            if(j>100) for(int i=0;i<480;i++) energy+=y[i]*y[i];
        }
        VERIFY(energy/(49*480)<.001);
        voice_destroy(filter);
    }
    double input=0,output=0;
    for (int j=0;j<6000;j++) {
        for (int i=0;i<480;i++) x[i]=noise(480*j+i);
        voice_process(clean,x,y);
        for (int i=0;i<480;i++) {
            VERIFY(isfinite(y[i]) && fabs(y[i])<=1);
            if(j>100) { input+=x[i]*x[i]; output+=y[i]*y[i]; }
        }
    }
    printf("60s generated fan and hiss: %.2f dB RMS change\n",10*log10(output/input));
    VERIFY(output<input*.8);
    voice_destroy(clean);
    if (argc>1) {
        FILE *in=fopen(argv[1],"rb");
        VERIFY(in);
        Voice* speech=voice_create(.8f,0,0,0);
        double ref=0,energy=0;
        int frames=0;
        while (fread(x,sizeof(float),480,in)==480) {
            voice_process(speech,x,y);
            for(int i=0;i<480;i++) {
                ref+=x[i]*x[i];
                energy+=y[i]*y[i];
                VERIFY(isfinite(y[i]) && fabs(y[i])<=1);
            }
            frames++;
        }
        fclose(in);
        voice_destroy(speech);
        VERIFY(frames>=100 && ref>0 && energy/ref>.05 && energy/ref<3);
        printf("Speech: %d frames, %.2f dB RMS change\n",frames,10*log10(energy/ref));
    }
    puts("RNNoise core checks passed");
    return 0;
}
