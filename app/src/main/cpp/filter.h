#pragma once
#include <atomic>
#include <condition_variable>
#include <cstdint>
#include <mutex>
#include <thread>
#include <vector>

namespace colors {

/** Mirrors app.colors.tuner.engine.Kernel. Keep the order in sync with Kernel.toArray(). */
struct Params {
    float m[9];       // row-major 3x3 colour matrix
    float offset;     // added to every channel, in 0..1 units
    float sharpen;    // 0 = off
    float hdr;        // 0 = off
    float keep;       // 1 = output a correction layer, 0 = output the finished picture
};
constexpr int kParamCount = 13;

struct View {
    const uint8_t* src;
    int srcStride;  // bytes
    uint8_t* dst;
    int dstStride;  // bytes
    int width;
    int height;
};

/** Small persistent worker pool: no thread creation per frame. */
class Filter {
public:
    explicit Filter(int threads);
    ~Filter();
    Filter(const Filter&) = delete;
    Filter& operator=(const Filter&) = delete;

    /**
     * RGBA8888 in, premultiplied RGBA8888 out. Pure black source pixels become transparent.
     *
     * With keep = 1 the output is the most transparent layer that, blended over the original,
     * yields the filtered picture. Whatever the original has beyond our resolution (4K detail, a
     * newer video frame) therefore still shows.
     *
     * Only rows y0 until y1 are written.
     */
    void process(const View& view, const Params& params, int y0, int y1);
    void process(const View& view, const Params& params) { process(view, params, 0, view.height); }

    /** Rows around a changed one whose output can change too. */
    static int reach(const Params& p) { return p.hdr > 0.0f ? 3 * kCell : p.sharpen > 0.0f ? 1 : 0; }

private:
    static constexpr int kBand = 16;
    static constexpr int kCell = 16;

    struct Scratch {
        std::vector<float> luma[3];
        std::vector<float> base;
    };

    void workerLoop(int index);
    void drainBands(int index);
    void buildBase();
    void processRows(int y0, int y1, Scratch& s) const;
    void lumaRow(int y, std::vector<float>& out) const;
    void baseRow(int y, std::vector<float>& out) const;

    std::vector<std::thread> threads_;
    std::vector<Scratch> scratch_;
    std::mutex mutex_;
    std::condition_variable wake_;
    std::condition_variable done_;
    uint64_t generation_ = 0;
    int running_ = 0;
    bool quit_ = false;
    std::atomic<int> nextBand_{0};
    int bandCount_ = 0;
    int rowStart_ = 0;
    int rowEnd_ = 0;

    View view_{};
    Params params_{};
    std::vector<float> base_;  // blurred luma, one value per kCell x kCell block
    std::vector<float> baseTmp_;
    int baseW_ = 0;
    int baseH_ = 0;
};

}  // namespace colors
