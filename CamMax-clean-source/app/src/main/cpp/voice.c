#include "voice.h"
#include "rnnoise.h"
#include <math.h>
#include <stdlib.h>

typedef struct {
    float b0,b1,b2,a1,a2,s1,s2;
} Filter;

struct Voice {
    DenoiseState* state;
    float dry[480],scaled[480],wet[480],mix,gain;
    Filter wind,hum;
};

static float safe(float x) {
    if (!isfinite(x)) return 0.f;
    return x>1 ? 1 : x < -1 ? -1 : x;
}

static float protect(float x) {
    if (!isfinite(x)) return 0.f;
    const float v=fabs(x);
    if (v<=.85f) return x;
    const float limited=.85f+.14f*tanh((v-.85f)/.14f);
    return x<0 ? -limited : limited;
}

static void setup(Filter* f,float hz,float q,int highPass) {
    f->b0=1;
    if (hz==0) return;
    const float w=6.28318530718f*hz/48000.f;
    const float c=cos(w),alpha=sin(w)/(2*q),norm=1/(1+alpha);
    f->b0=f->b2=highPass ? .5f*(1+c)*norm : norm;
    f->b1=highPass ? -2*f->b0 : -2*c*norm;
    f->a1=-2*c*norm;
    f->a2=(1-alpha)*norm;
}

static float apply(Filter* f,float x) {
    const float y=f->b0*x+f->s1;
    f->s1=f->b1*x-f->a1*y+f->s2;
    f->s2=f->b2*x-f->a2*y;
    return y;
}

Voice* voice_create(float amount,float db,int hp,int notch) {
    if (!(amount>=0 && amount<=1 && db>=-6 && db<=12) ||
        (hp!=0 && hp!=80 && hp!=140) || (notch!=0 && notch!=50 && notch!=60) ||
        rnnoise_get_frame_size()!=480) return NULL;
    Voice* v=calloc(1,sizeof(Voice));
    if (!v) return NULL;
    v->state=rnnoise_create(NULL);
    if (!v->state) { free(v); return NULL; }
    v->mix=amount;
    v->gain=pow(10.f,db/20.f);
    setup(&v->wind,hp,.70710678f,1);
    setup(&v->hum,notch,10.f,0);
    return v;
}

void voice_destroy(Voice* v) {
    if (v) { rnnoise_destroy(v->state); free(v); }
}

float voice_process(Voice* v,const float* input,float* output) {
    for (int i=0;i<480;i++) {
        float x=apply(&v->hum,apply(&v->wind,safe(input[i])));
        v->scaled[i]=safe(x)*32768.f;
    }
    const float vad=rnnoise_process_frame(v->state,v->wet,v->scaled);
    // Overlap-add emits the PREVIOUS block. Delay the dry side by exactly 480 samples.
    for (int i=0;i<480;i++) {
        const float dry=v->dry[i];
        const float wet=isfinite(v->wet[i]) ? v->wet[i]/32768.f : dry;
        output[i]=protect((dry+v->mix*(wet-dry))*v->gain);
        v->dry[i]=v->scaled[i]/32768.f;
    }
    return safe(vad);
}
