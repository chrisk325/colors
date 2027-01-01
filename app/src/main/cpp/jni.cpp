#include <android/bitmap.h>
#include <android/native_window.h>
#include <android/native_window_jni.h>
#include <jni.h>

#include <algorithm>
#include <new>

#include "filter.h"

using colors::Filter;
using colors::Params;
using colors::View;

namespace {

struct Session {
    ANativeWindow* window;
    int width;
    int height;
    Filter filter;
    Session(ANativeWindow* w, int width, int height, int threads)
        : window(w), width(width), height(height), filter(threads) {}
};

bool readParams(JNIEnv* env, jfloatArray array, Params& out) {
    static_assert(sizeof(Params) == colors::kParamCount * sizeof(float), "layout");
    if (env->GetArrayLength(array) != colors::kParamCount) return false;
    env->GetFloatArrayRegion(array, 0, colors::kParamCount, reinterpret_cast<float*>(&out));
    return true;
}

}  // namespace

#define JNI_FN(name) Java_app_colors_tuner_engine_NativeFilter_##name

extern "C" {

JNIEXPORT jlong JNICALL JNI_FN(open)(JNIEnv* env, jclass, jobject surface, jint w, jint h, jint threads) {
    ANativeWindow* window = ANativeWindow_fromSurface(env, surface);
    if (!window) return 0;
    if (ANativeWindow_setBuffersGeometry(window, w, h, WINDOW_FORMAT_RGBA_8888) != 0) {
        ANativeWindow_release(window);
        return 0;
    }
    auto* s = new (std::nothrow) Session(window, w, h, threads);
    if (!s) ANativeWindow_release(window);
    return reinterpret_cast<jlong>(s);
}

JNIEXPORT void JNICALL JNI_FN(close)(JNIEnv*, jclass, jlong handle) {
    auto* s = reinterpret_cast<Session*>(handle);
    if (!s) return;
    ANativeWindow_release(s->window);
    delete s;
}

JNIEXPORT jboolean JNICALL JNI_FN(render)(JNIEnv* env, jclass, jlong handle, jobject buffer, jint stride,
                                          jfloatArray params) {
    auto* s = reinterpret_cast<Session*>(handle);
    auto* src = static_cast<const uint8_t*>(env->GetDirectBufferAddress(buffer));
    const jlong capacity = env->GetDirectBufferCapacity(buffer);
    Params p;
    if (!s || !src || !readParams(env, params, p)) return JNI_FALSE;
    // The last row of an ImageReader plane may be shorter than the stride.
    if (capacity < static_cast<jlong>(stride) * (s->height - 1) + 4LL * s->width) return JNI_FALSE;

    ANativeWindow_Buffer out;
    if (ANativeWindow_lock(s->window, &out, nullptr) != 0) return JNI_FALSE;
    View v{src, stride, static_cast<uint8_t*>(out.bits), out.stride * 4,
           std::min(s->width, out.width), std::min(s->height, out.height)};
    s->filter.process(v, p);
    return ANativeWindow_unlockAndPost(s->window) == 0 ? JNI_TRUE : JNI_FALSE;
}

/** Clears the output and optionally paints an opaque marker square used by the loop self-test. */
JNIEXPORT jboolean JNICALL JNI_FN(mark)(JNIEnv*, jclass, jlong handle, jint x, jint y, jint size, jint rgba) {
    auto* s = reinterpret_cast<Session*>(handle);
    ANativeWindow_Buffer out;
    if (!s || ANativeWindow_lock(s->window, &out, nullptr) != 0) return JNI_FALSE;
    auto* px = static_cast<uint32_t*>(out.bits);
    for (int j = 0; j < out.height; ++j) {
        uint32_t* row = px + static_cast<size_t>(j) * out.stride;
        std::fill(row, row + out.width, 0u);
        if (j >= y && j < y + size) {
            const int x0 = std::max(0, std::min<int>(x, out.width));
            const int x1 = std::max(x0, std::min<int>(x + size, out.width));
            std::fill(row + x0, row + x1, static_cast<uint32_t>(rgba));
        }
    }
    return ANativeWindow_unlockAndPost(s->window) == 0 ? JNI_TRUE : JNI_FALSE;
}

/** In-app preview. Both bitmaps must be ARGB_8888 and the same size. */
JNIEXPORT jboolean JNICALL JNI_FN(bitmap)(JNIEnv* env, jclass, jobject src, jobject dst, jfloatArray params) {
    AndroidBitmapInfo a, b;
    Params p;
    if (AndroidBitmap_getInfo(env, src, &a) != 0 || AndroidBitmap_getInfo(env, dst, &b) != 0) return JNI_FALSE;
    if (a.format != ANDROID_BITMAP_FORMAT_RGBA_8888 || b.format != a.format || a.width != b.width ||
        a.height != b.height || !readParams(env, params, p)) {
        return JNI_FALSE;
    }
    void* in = nullptr;
    void* out = nullptr;
    if (AndroidBitmap_lockPixels(env, src, &in) != 0) return JNI_FALSE;
    if (AndroidBitmap_lockPixels(env, dst, &out) != 0) {
        AndroidBitmap_unlockPixels(env, src);
        return JNI_FALSE;
    }
    Filter filter(1);
    filter.process(View{static_cast<const uint8_t*>(in), static_cast<int>(a.stride), static_cast<uint8_t*>(out),
                        static_cast<int>(b.stride), static_cast<int>(a.width), static_cast<int>(a.height)},
                   p);
    AndroidBitmap_unlockPixels(env, dst);
    AndroidBitmap_unlockPixels(env, src);
    return JNI_TRUE;
}

}  // extern "C"
