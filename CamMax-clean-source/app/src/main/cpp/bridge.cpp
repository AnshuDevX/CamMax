#include <jni.h>
#include <mutex>
#include "voice.h"

extern "C" JNIEXPORT jlong JNICALL
Java_com_anshuabhya_cammax_audio_NativeVoice_create(JNIEnv*, jobject, jfloat mix, jfloat db, jint hp, jint hum) {
    // Warm the upstream process-global FFT plan before any worker processes live audio.
    static std::once_flag warm;
    Voice* engine=voice_create(mix,db,hp,hum);
    if (!engine) return 0;
    std::call_once(warm,[engine]{
        float silence[480]{},output[480];
        voice_process(engine,silence,output);
    });
    return reinterpret_cast<jlong>(engine);
}
extern "C" JNIEXPORT jfloat JNICALL
Java_com_anshuabhya_cammax_audio_NativeVoice_runFrame(JNIEnv* env,jobject,jlong id,jfloatArray in,jfloatArray out) {
    auto* engine=reinterpret_cast<Voice*>(id);
    if (!engine || !in || !out || env->GetArrayLength(in)!=480 || env->GetArrayLength(out)!=480) return -1;
    float x[480],y[480];
    env->GetFloatArrayRegion(in,0,480,x);
    const auto probability=voice_process(engine,x,y);
    env->SetFloatArrayRegion(out,0,480,y);
    return probability;
}
extern "C" JNIEXPORT void JNICALL
Java_com_anshuabhya_cammax_audio_NativeVoice_destroy(JNIEnv*,jobject,jlong id) {
    voice_destroy(reinterpret_cast<Voice*>(id));
}
