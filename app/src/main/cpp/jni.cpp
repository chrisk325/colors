#include <android/bitmap.h>
#include <android/native_window.h>
#include <android/native_window_jni.h>
#include <jni.h>

#include <algorithm>
#include <cstring>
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

/**
 * Filters one frame. When previous holds the frame before it, only rows that changed are touched,
 * and if nothing changed nothing is drawn at all.
 *
 * @return 1 drawn, 0 nothing to do, -1 failed
 */
JNIEXPORT jint JNICALL JNI_FN(render)(JNIEnv* env, jclass, jlong handle, jobject current, jint stride,
                                      jobject previous, jint previousStride, jfloatArray params) {
    auto* s = reinterpret_cast<Session*>(handle);
    if (!s) return -1;
    auto pixels = [&](jobject buffer, jint rowBytes) -> const uint8_t* {
        if (!buffer) return nullptr;
        // The last row of an ImageReader plane may be shorter than the stride.
        const jlong need = static_cast<jlong>(rowBytes) * (s->height - 1) + 4LL * s->width;
        return env->GetDirectBufferCapacity(buffer) >= need
                   ? static_cast<const uint8_t*>(env->GetDirectBufferAddress(buffer)) : nullptr;
    };
    const uint8_t* src = pixels(current, stride);
    const uint8_t* old = pixels(previous, previousStride);
    Params p;
    if (!src || !readParams(env, params, p)) return -1;

    ARect dirty{0, 0, s->width, s->height};
    if (old) {
        const size_t rowBytes = 4u * s->width;
        auto same = [&](int y) {
            return memcmp(src + static_cast<size_t>(y) * stride, old + static_cast<size_t>(y) * previousStride, rowBytes) == 0;
        };
        int top = 0, bottom = s->height;
        while (top < bottom && same(top)) ++top;
        if (top == bottom) return 0;
        while (same(bottom - 1)) --bottom;
        dirty.top = std::max(0, top - Filter::reach(p));
        dirty.bottom = std::min(s->height, bottom + Filter::reach(p));
    }

    ANativeWindow_Buffer out;
    // The system copies the clean rows over from the last buffer and widens the area if it cannot.
    if (ANativeWindow_lock(s->window, &out, &dirty) != 0) return -1;
    View v{src, stride, static_cast<uint8_t*>(out.bits), out.stride * 4,
           std::min(s->width, out.width), std::min(s->height, out.height)};
    s->filter.process(v, p, dirty.top, dirty.bottom);
    return ANativeWindow_unlockAndPost(s->window) == 0 ? 1 : -1;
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
