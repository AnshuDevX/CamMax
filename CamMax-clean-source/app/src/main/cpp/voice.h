#pragma once
#ifdef __cplusplus
extern "C" {
#endif
typedef struct Voice Voice;
Voice* voice_create(float amount,float db,int high_pass,int notch);
float voice_process(Voice* engine,const float* input,float* output);
void voice_destroy(Voice* engine);
#ifdef __cplusplus
}
#endif
