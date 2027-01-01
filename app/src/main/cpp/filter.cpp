#include "filter.h"

#include <sys/resource.h>

#include <algorithm>
#include <cstring>

namespace colors {
namespace {

constexpr float kWr = 0.2126f, kWg = 0.7152f, kWb = 0.0722f;
constexpr float kInv255 = 1.0f / 255.0f;

// 32-bit ARM's cost model shies away from these loops, although NEON runs them several times
// faster. Interleaving gives small in-order cores something to do while a result is pending; with
// only 16 vector registers it would cause spills instead.
#if defined(__aarch64__)
#define VECTORIZE _Pragma("clang loop vectorize(enable) vectorize_width(4) interleave_count(2)")
#elif defined(__clang__)
#define VECTORIZE _Pragma("clang loop vectorize(enable) vectorize_width(4) interleave_count(1)")
#else
#define VECTORIZE
#endif

constexpr int kChunk = 256;  // pixels per inner block, keeps the working set inside L1

// By value: std::min and std::max take references, which gets in the vectoriser's way.
inline float min2(float a, float b) { return a < b ? a : b; }
inline float max2(float a, float b) { return a > b ? a : b; }
inline float clamp01(float v) { return min2(max2(v, 0.0f), 1.0f); }

/**
 * 1/x for x in (0, 2], within 0.2%. Division is the slowest thing small ARM cores do and does not
 * vectorise on 32-bit ones; this does.
 */
inline float rcp(float x) {
    uint32_t bits;
    std::memcpy(&bits, &x, sizeof bits);
    bits = 0x7EF311C7u - bits;
    float guess;
    std::memcpy(&guess, &bits, sizeof guess);
    return guess * (2.0f - x * guess);
}

}  // namespace

Filter::Filter(int threads) {
    const int n = std::max(1, threads);
    scratch_.resize(n);
    threads_.reserve(n - 1);
    for (int i = 1; i < n; ++i) threads_.emplace_back([this, i] { workerLoop(i); });
}

Filter::~Filter() {
    {
        std::lock_guard<std::mutex> lock(mutex_);
        quit_ = true;
    }
    wake_.notify_all();
    for (auto& t : threads_) t.join();
}

void Filter::workerLoop(int index) {
    // Same as THREAD_PRIORITY_DISPLAY: above background work, below audio and video decoding.
    setpriority(PRIO_PROCESS, 0, -4);
    uint64_t seen = 0;
    for (;;) {
        {
            std::unique_lock<std::mutex> lock(mutex_);
            wake_.wait(lock, [&] { return quit_ || generation_ != seen; });
            if (quit_) return;
            seen = generation_;
        }
        drainBands(index);
        {
            std::lock_guard<std::mutex> lock(mutex_);
            if (--running_ == 0) done_.notify_one();
        }
    }
}

void Filter::drainBands(int index) {
    Scratch& s = scratch_[index];
    for (;;) {
        const int band = nextBand_.fetch_add(1, std::memory_order_relaxed);
        if (band >= bandCount_) return;
        const int y0 = rowStart_ + band * kBand;
        processRows(y0, std::min(y0 + kBand, rowEnd_), s);
    }
}

void Filter::process(const View& view, const Params& params, int y0, int y1) {
    rowStart_ = std::max(y0, 0);
    rowEnd_ = std::min(y1, view.height);
    if (view.width <= 0 || rowStart_ >= rowEnd_) return;
    view_ = view;
    params_ = params;
    if (params_.hdr > 0.0f) buildBase();

    nextBand_.store(0, std::memory_order_relaxed);
    bandCount_ = (rowEnd_ - rowStart_ + kBand - 1) / kBand;
    {
        std::lock_guard<std::mutex> lock(mutex_);
        running_ = static_cast<int>(threads_.size());
        ++generation_;
    }
    wake_.notify_all();
    drainBands(0);
    std::unique_lock<std::mutex> lock(mutex_);
    done_.wait(lock, [&] { return running_ == 0; });
}

// Block-averaged luma (16 samples per 16x16 cell) followed by a 1-2-1 tent in both axes.
void Filter::buildBase() {
    baseW_ = (view_.width + kCell - 1) / kCell;
    baseH_ = (view_.height + kCell - 1) / kCell;
    const size_t n = static_cast<size_t>(baseW_) * baseH_;
    base_.resize(n);
    baseTmp_.resize(n);

    for (int cy = 0; cy < baseH_; ++cy) {
        for (int cx = 0; cx < baseW_; ++cx) {
            int r = 0, g = 0, b = 0;
            for (int j = 0; j < 4; ++j) {
                const int y = std::min(cy * kCell + 2 + j * 4, view_.height - 1);
                const uint8_t* row = view_.src + static_cast<size_t>(y) * view_.srcStride;
                for (int i = 0; i < 4; ++i) {
                    const uint8_t* p = row + 4 * std::min(cx * kCell + 2 + i * 4, view_.width - 1);
                    r += p[0];
                    g += p[1];
                    b += p[2];
                }
            }
            base_[cy * baseW_ + cx] = (kWr * r + kWg * g + kWb * b) * (kInv255 / 16.0f);
        }
    }
    for (int y = 0; y < baseH_; ++y) {
        const float* in = &base_[y * baseW_];
        float* out = &baseTmp_[y * baseW_];
        for (int x = 0; x < baseW_; ++x) {
            const float l = in[std::max(x - 1, 0)], r = in[std::min(x + 1, baseW_ - 1)];
            out[x] = 0.25f * (l + r) + 0.5f * in[x];
        }
    }
    for (int y = 0; y < baseH_; ++y) {
        const float* up = &baseTmp_[std::max(y - 1, 0) * baseW_];
        const float* mid = &baseTmp_[y * baseW_];
        const float* dn = &baseTmp_[std::min(y + 1, baseH_ - 1) * baseW_];
        float* out = &base_[y * baseW_];
        for (int x = 0; x < baseW_; ++x) out[x] = 0.25f * (up[x] + dn[x]) + 0.5f * mid[x];
    }
}

// Bilinear upsample of the base layer for one output row.
void Filter::baseRow(int y, std::vector<float>& out) const {
    const float fy = std::max((y + 0.5f) / kCell - 0.5f, 0.0f);
    const int y0 = std::min(static_cast<int>(fy), baseH_ - 1);
    const int y1 = std::min(y0 + 1, baseH_ - 1);
    const float ty = fy - y0;
    const float* a = &base_[y0 * baseW_];
    const float* b = &base_[y1 * baseW_];
    const int w = view_.width;
    const int half = kCell / 2;

    float prev = a[0] + (b[0] - a[0]) * ty;
    for (int x = 0; x < std::min(half, w); ++x) out[x] = prev;
    for (int cx = 0; cx < baseW_; ++cx) {
        const int nx = std::min(cx + 1, baseW_ - 1);
        const float next = a[nx] + (b[nx] - a[nx]) * ty;
        const int start = cx * kCell + half;
        const int count = std::min(kCell, w - start);
        const float step = (next - prev) / kCell;
        for (int i = 0; i < count; ++i) out[start + i] = prev + step * (i + 0.5f);
        prev = next;
    }
}

void Filter::lumaRow(int y, std::vector<float>& out) const {
    y = std::min(std::max(y, 0), view_.height - 1);
    const uint8_t* p = view_.src + static_cast<size_t>(y) * view_.srcStride;
    const int w = view_.width;
    float* o = out.data() + 1;  // one pixel of padding on both sides
    for (int x = 0; x < w; ++x) {
        o[x] = (kWr * p[4 * x] + kWg * p[4 * x + 1] + kWb * p[4 * x + 2]) * kInv255;
    }
    o[-1] = o[0];
    o[w] = o[w - 1];
}

void Filter::processRows(int yStart, int yEnd, Scratch& s) const {
    const int w = view_.width;
    const bool sharpen = params_.sharpen > 0.0f;
    const bool hdr = params_.hdr > 0.0f;
    const bool correction = params_.keep > 0.0f;
    const float k = params_.sharpen;
    const float h = params_.hdr;
    const float* m = params_.m;
    const float m0 = m[0], m1 = m[1], m2 = m[2], m3 = m[3], m4 = m[4], m5 = m[5];
    const float m6 = m[6], m7 = m[7], m8 = m[8], off = params_.offset;

    if (sharpen) {
        for (auto& row : s.luma) row.resize(w + 2);
        lumaRow(yStart - 1, s.luma[0]);
        lumaRow(yStart, s.luma[1]);
    }
    if (hdr) s.base.resize(w + kCell);

    float R[kChunk], G[kChunk], B[kChunk], A[kChunk];
    float SR[kChunk], SG[kChunk], SB[kChunk];  // the original, for the correction
    for (int y = yStart; y < yEnd; ++y) {
        const uint8_t* src = view_.src + static_cast<size_t>(y) * view_.srcStride;
        uint8_t* dst = view_.dst + static_cast<size_t>(y) * view_.dstStride;
        if (sharpen) lumaRow(y + 1, s.luma[2]);
        if (hdr) baseRow(y, s.base);

        for (int x0 = 0; x0 < w; x0 += kChunk) {
            const int n = std::min(kChunk, w - x0);
            const uint8_t* __restrict in = src + 4 * x0;
            uint8_t* __restrict out = dst + 4 * x0;

            for (int i = 0; i < n; ++i) {
                R[i] = SR[i] = in[4 * i] * kInv255;
                G[i] = SG[i] = in[4 * i + 1] * kInv255;
                B[i] = SB[i] = in[4 * i + 2] * kInv255;
            }
            if (sharpen) {
                const float* up = s.luma[0].data() + 1 + x0;
                const float* c = s.luma[1].data() + 1 + x0;
                const float* dn = s.luma[2].data() + 1 + x0;
                for (int i = 0; i < n; ++i) {
                    float d = k * (c[i] - 0.25f * (up[i] + dn[i] + c[i - 1] + c[i + 1]));
                    d = min2(max2(d, -0.15f), 0.15f);
                    R[i] += d;
                    G[i] += d;
                    B[i] += d;
                }
            }
            if (hdr) {
                const float* __restrict base = s.base.data() + x0;
                VECTORIZE
                for (int i = 0; i < n; ++i) {
                    const float b = base[i];
                    const float inv = 1.0f - b;
                    const float gain = 1.0f + h * (0.6f * inv * inv * b * rcp(b + 0.08f) - 0.15f * b * b);
                    const float luma = kWr * R[i] + kWg * G[i] + kWb * B[i];
                    const float detail = h * 0.45f * (luma - b);
                    const float r = R[i] * gain + detail;
                    const float g = G[i] * gain + detail;
                    const float bl = B[i] * gain + detail;
                    const float y1 = luma * gain + detail;
                    const float chroma = max2(r, max2(g, bl)) - min2(r, min2(g, bl));
                    const float v = 1.0f + h * 0.35f * (1.0f - min2(chroma, 1.0f));
                    R[i] = y1 + (r - y1) * v;
                    G[i] = y1 + (g - y1) * v;
                    B[i] = y1 + (bl - y1) * v;
                }
            }
            VECTORIZE
            for (int i = 0; i < n; ++i) {
                const float r = R[i], g = G[i], b = B[i];
                R[i] = clamp01(m0 * r + m1 * g + m2 * b + off) * 255.0f;
                G[i] = clamp01(m3 * r + m4 * g + m5 * b + off) * 255.0f;
                B[i] = clamp01(m6 * r + m7 * g + m8 * b + off) * 255.0f;
            }
            if (correction) {
                // Largest share k of the original that a valid blend can keep: the layer's colour
                // t - k * s has to end up between 0 and its opacity 1 - k. Per channel that is t/s
                // when darkening and (1-t)/(1-s) when brightening. The smallest of the three
                // fractions is found by cross-multiplying, which leaves a single division.
                VECTORIZE
                for (int i = 0; i < n; ++i) {
                    constexpr float e = 1.0f / 1024.0f;
                    const float tr = R[i] * kInv255, tg = G[i] * kInv255, tb = B[i] * kInv255;
                    const float sr = SR[i], sg = SG[i], sb = SB[i];
                    const float nr = tr < sr ? tr + e : 1.0f + e - tr, dr = tr < sr ? sr + e : 1.0f + e - sr;
                    const float ng = tg < sg ? tg + e : 1.0f + e - tg, dg = tg < sg ? sg + e : 1.0f + e - sg;
                    const float nb = tb < sb ? tb + e : 1.0f + e - tb, db = tb < sb ? sb + e : 1.0f + e - sb;
                    const bool green = ng * dr < nr * dg;
                    const float n1 = green ? ng : nr, d1 = green ? dg : dr;
                    const bool blue = nb * d1 < n1 * db;
                    A[i] = (1.0f - min2((blue ? nb : n1) * rcp(blue ? db : d1), 1.0f)) * 255.0f;
                }
                VECTORIZE
                for (int i = 0; i < n; ++i) {
                    // Work with the opacity as it will be stored, so rounding does not add up.
                    const float a = static_cast<float>(static_cast<int>(A[i] + 0.5f));
                    const float k = 255.0f - a;
                    A[i] = a;
                    R[i] = min2(max2(R[i] - k * SR[i], 0.0f), a);
                    G[i] = min2(max2(G[i] - k * SG[i], 0.0f), a);
                    B[i] = min2(max2(B[i] - k * SB[i], 0.0f), a);
                }
            } else {
                for (int i = 0; i < n; ++i) A[i] = 255.0f;
            }
            // Pure black in: leave a transparent hole. DRM-protected layers are captured as solid
            // black, so the real picture underneath stays visible.
            for (int i = 0; i < n; ++i) {
                const int lit = (in[4 * i] | in[4 * i + 1] | in[4 * i + 2]) != 0 ? 255 : 0;
                out[4 * i] = static_cast<uint8_t>(static_cast<int>(R[i] + 0.5f) & lit);
                out[4 * i + 1] = static_cast<uint8_t>(static_cast<int>(G[i] + 0.5f) & lit);
                out[4 * i + 2] = static_cast<uint8_t>(static_cast<int>(B[i] + 0.5f) & lit);
                out[4 * i + 3] = static_cast<uint8_t>(static_cast<int>(A[i]) & lit);
            }
        }
        if (sharpen) {
            std::swap(s.luma[0], s.luma[1]);
            std::swap(s.luma[1], s.luma[2]);
        }
    }
}

}  // namespace colors
