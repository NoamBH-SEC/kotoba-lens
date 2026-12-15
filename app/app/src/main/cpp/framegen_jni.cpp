// JNI bridge for com.kotobalens.video.FrameGen (see framegen.h).
#include <jni.h>
#include <android/bitmap.h>
#include "framegen.h"

extern "C" JNIEXPORT jlong JNICALL
Java_com_kotobalens_video_FrameGen_nativeCreate(JNIEnv *env, jclass, jstring dir, jboolean gpu, jint threads) {
    const char *d = env->GetStringUTFChars(dir, nullptr);
    if (!d) return 0;                          // out of memory: Java sees a null handle
    void *fg = fg_create(d, gpu ? 1 : 0, threads);
    env->ReleaseStringUTFChars(dir, d);
    return (jlong)fg;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_kotobalens_video_FrameGen_nativeUsesGpu(JNIEnv *, jclass, jlong h) {
    return fg_uses_gpu((void *)h) ? JNI_TRUE : JNI_FALSE;
}

// a, b and out: ARGB_8888 bitmaps of the same size. Returns 0 on success.
extern "C" JNIEXPORT jint JNICALL
Java_com_kotobalens_video_FrameGen_nativeInterpolate(JNIEnv *env, jclass, jlong h, jobject a, jobject b, jfloat t, jobject out) {
    AndroidBitmapInfo ia, ib, io;
    if (AndroidBitmap_getInfo(env, a, &ia) || AndroidBitmap_getInfo(env, b, &ib) || AndroidBitmap_getInfo(env, out, &io)) return -10;
    if (ia.format != ANDROID_BITMAP_FORMAT_RGBA_8888 || ib.format != ia.format || io.format != ia.format) return -11;
    if (ia.width != ib.width || ia.height != ib.height || ia.width != io.width || ia.height != io.height) return -12;
    if (ia.stride != ib.stride || ia.stride != io.stride) return -13;
    void *pa = nullptr, *pb = nullptr, *po = nullptr;
    int r = -14;
    if (AndroidBitmap_lockPixels(env, a, &pa) == 0) {
        if (AndroidBitmap_lockPixels(env, b, &pb) == 0) {
            if (AndroidBitmap_lockPixels(env, out, &po) == 0) {
                r = fg_interpolate((void *)h, (const uint8_t *)pa, (const uint8_t *)pb, (int)ia.width, (int)ia.height,
                                   (int)ia.stride, t, (uint8_t *)po);
                AndroidBitmap_unlockPixels(env, out);
            }
            AndroidBitmap_unlockPixels(env, b);
        }
        AndroidBitmap_unlockPixels(env, a);
    }
    return r;
}

extern "C" JNIEXPORT void JNICALL
Java_com_kotobalens_video_FrameGen_nativeDestroy(JNIEnv *, jclass, jlong h) {
    fg_destroy((void *)h);
}
