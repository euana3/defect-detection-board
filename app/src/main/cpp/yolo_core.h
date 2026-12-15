// YOLO11 pre-processing and decoding for ncnn. Platform independent, so the same code
// runs in the app (native-lib.cpp) and in a desktop test.
//
// Matches the export notes of the training platform:
//   input  : letterbox, pad value 114, RGB, scaled by 1/255. Rectangular when the model allows
//            it (e.g. 640x480 for a 4:3 camera picture - no wasted grey bars), else square.
//   output : [N, 64 + nc]  raw head before DFL (reg_max 16, strides 8/16/32)
// Also accepts the transposed layout [64 + nc, N] and the already-decoded
// Ultralytics layout [4 + nc, N] (cx, cy, w, h + class scores).
#pragma once

#include <algorithm>
#include <cmath>
#include <cstdlib>
#include <string>
#include <vector>

#include "net.h"

namespace yolo {

struct Obj {
    float x1, y1, x2, y2;
    float prob;
    int label;
};

struct Model {
    ncnn::Net* net = nullptr;
    std::string in_name, out_name;
    int target = 640;    // long side of the model input
    int rect = -1;       // rectangular input: -1 = not tried yet, 1 = works, 0 = model needs square
    int fixed = 0;       // > 0: the model only works at exactly fixed x fixed (see fixed_input_size)
    int nc = 0;          // from the class list; 0 = unknown, work it out from the output
    int logits = -1;     // -1 = not checked yet, 0 = probabilities, 1 = logits
    std::string layout;  // filled after the first frame, for logging
};

inline float sigmoid(float x) { return 1.f / (1.f + std::exp(-x)); }

inline float iou_of(const Obj& a, const Obj& b) {
    float ix1 = std::max(a.x1, b.x1), iy1 = std::max(a.y1, b.y1);
    float ix2 = std::min(a.x2, b.x2), iy2 = std::min(a.y2, b.y2);
    float iw = std::max(0.f, ix2 - ix1), ih = std::max(0.f, iy2 - iy1);
    float inter = iw * ih;
    float ua = (a.x2 - a.x1) * (a.y2 - a.y1) + (b.x2 - b.x1) * (b.y2 - b.y1) - inter;
    return ua <= 0.f ? 0.f : inter / ua;
}

// Per-class NMS, like Ultralytics' default (agnostic=False)
inline std::vector<Obj> nms(std::vector<Obj>& in, float iou_thresh, int max_det = 100) {
    std::sort(in.begin(), in.end(), [](const Obj& a, const Obj& b) { return a.prob > b.prob; });
    if (in.size() > 1000) in.resize(1000);
    std::vector<Obj> out;
    std::vector<bool> removed(in.size(), false);
    for (size_t i = 0; i < in.size(); i++) {
        if (removed[i]) continue;
        out.push_back(in[i]);
        if ((int)out.size() >= max_det) break;
        for (size_t j = i + 1; j < in.size(); j++) {
            if (!removed[j] && in[j].label == in[i].label && iou_of(in[i], in[j]) > iou_thresh)
                removed[j] = true;
        }
    }
    return out;
}

inline int anchors_for(int tw, int th) {
    int n = 0;
    for (int s : {8, 16, 32}) n += (tw / s) * (th / s);
    return n;
}

inline int anchors_for(int target) { return anchors_for(target, target); }

// One detection with a model input of TW x TH. shape_mismatch is set when the model's output
// does not fit that input size (a model that only takes a square input).
inline bool detect_impl(Model& m, const unsigned char* rgba, int img_w, int img_h, int stride,
                        float conf, float iou, int TW, int TH, std::vector<Obj>& objs,
                        std::string& err, bool& shape_mismatch) {
    objs.clear();
    shape_mismatch = false;

    // ---- letterbox: keep aspect ratio, pad to TW x TH with 114 (centred)
    float scale = std::min((float)TW / img_w, (float)TH / img_h);
    int nw = std::max(1, (int)std::round(img_w * scale));
    int nh = std::max(1, (int)std::round(img_h * scale));
    ncnn::Mat in = ncnn::Mat::from_pixels_resize(rgba, ncnn::Mat::PIXEL_RGBA2RGB, img_w, img_h,
                                                 stride, nw, nh);
    int wpad = TW - nw, hpad = TH - nh;
    int pad_left = wpad / 2, pad_top = hpad / 2;
    ncnn::Mat in_pad;
    ncnn::copy_make_border(in, in_pad, pad_top, hpad - pad_top, pad_left, wpad - pad_left,
                           ncnn::BORDER_CONSTANT, 114.f);
    const float norm[3] = {1 / 255.f, 1 / 255.f, 1 / 255.f};
    in_pad.substract_mean_normalize(nullptr, norm);

    ncnn::Extractor ex = m.net->create_extractor();
    ex.input(m.in_name.c_str(), in_pad);
    ncnn::Mat out;
    if (ex.extract(m.out_name.c_str(), out) != 0) {
        err = "inference failed";
        return false;
    }
    if (out.dims == 3 && out.c == 1) out = out.reshape(out.w, out.h);
    if (out.dims != 2) {
        err = "unexpected output shape (dims=" + std::to_string(out.dims) + ")";
        return false;
    }

    // ---- work out the output layout
    const int N = anchors_for(TW, TH);
    bool row_per_anchor;   // true: one row per anchor (out.h == N)
    int feat;              // values per anchor
    if (out.h == N) { row_per_anchor = true; feat = out.w; }
    else if (out.w == N) { row_per_anchor = false; feat = out.h; }
    else {
        shape_mismatch = true;
        err = "output " + std::to_string(out.w) + "x" + std::to_string(out.h) +
              " does not match input size " + std::to_string(TW) + "x" + std::to_string(TH) +
              " - check the model's input size on the display";
        return false;
    }
    auto val = [&](int a, int k) -> float {
        return row_per_anchor ? out.row(a)[k] : out.row(k)[a];
    };

    bool raw_dfl;
    int nc;
    if (m.nc > 0 && feat == 64 + m.nc) { raw_dfl = true; nc = m.nc; }
    else if (m.nc > 0 && feat == 4 + m.nc) { raw_dfl = false; nc = m.nc; }
    else if (feat > 64) { raw_dfl = true; nc = feat - 64; }     // class list missing or wrong
    else if (feat > 4) { raw_dfl = false; nc = feat - 4; }
    else {
        err = "cannot understand output with " + std::to_string(feat) + " values per anchor";
        return false;
    }
    const int cls_off = raw_dfl ? 64 : 4;

    // First frame of a new model: are the class scores logits or probabilities?
    if (m.logits < 0) {
        bool outside = false;
        for (int a = 0; a < N && !outside; a++)
            for (int c = 0; c < nc; c++) {
                float v = val(a, cls_off + c);
                if (v < 0.f || v > 1.f) { outside = true; break; }
            }
        m.logits = outside ? 1 : 0;
        m.layout = std::string(row_per_anchor ? "[N,F]" : "[F,N]") +
                   (raw_dfl ? " raw-DFL" : " decoded") + " nc=" + std::to_string(nc) +
                   (m.logits ? " logits" : " probabilities");
    }

    // ---- decode
    std::vector<Obj> cands;
    int nonfinite = 0;
    int a = 0;
    for (int s : {8, 16, 32}) {
        int gw = TW / s, gh = TH / s;
        for (int gy = 0; gy < gh; gy++) {
            for (int gx = 0; gx < gw; gx++, a++) {
                int best = 0;
                float best_v = -1e9f;
                for (int c = 0; c < nc; c++) {
                    float v = val(a, cls_off + c);
                    if (v > best_v) { best_v = v; best = c; }
                }
                if (!std::isfinite(best_v)) { nonfinite++; continue; }
                float score = m.logits ? sigmoid(best_v) : best_v;
                if (!(score >= conf)) continue;

                float x1, y1, x2, y2;
                if (raw_dfl) {
                    float d[4];
                    for (int side = 0; side < 4; side++) {
                        float mx = -1e9f;
                        for (int j = 0; j < 16; j++) mx = std::max(mx, val(a, side * 16 + j));
                        float sum = 0.f, acc = 0.f;
                        for (int j = 0; j < 16; j++) {
                            float e = std::exp(val(a, side * 16 + j) - mx);
                            sum += e;
                            acc += e * j;
                        }
                        d[side] = acc / sum;
                    }
                    float cx = gx + 0.5f, cy = gy + 0.5f;
                    x1 = (cx - d[0]) * s;
                    y1 = (cy - d[1]) * s;
                    x2 = (cx + d[2]) * s;
                    y2 = (cy + d[3]) * s;
                } else {
                    float cx = val(a, 0), cy = val(a, 1), w = val(a, 2), h = val(a, 3);
                    x1 = cx - w / 2; y1 = cy - h / 2; x2 = cx + w / 2; y2 = cy + h / 2;
                }
                // undo the letterbox -> original image coordinates
                Obj o;
                o.x1 = std::clamp((x1 - pad_left) / scale, 0.f, (float)img_w);
                o.y1 = std::clamp((y1 - pad_top) / scale, 0.f, (float)img_h);
                o.x2 = std::clamp((x2 - pad_left) / scale, 0.f, (float)img_w);
                o.y2 = std::clamp((y2 - pad_top) / scale, 0.f, (float)img_h);
                o.prob = score;
                o.label = best;
                if (o.x2 - o.x1 > 1.f && o.y2 - o.y1 > 1.f) cands.push_back(o);
            }
        }
    }

    // A healthy model flags well under 1% of positions even at a 5% threshold. Garbage output
    // (typically GPU / Vulkan numeric problems on some chips) flags almost everything.
    if (nonfinite > N / 100 || (int)cands.size() > N / 4) {
        err = "IMPLAUSIBLE: model output looks broken (" + std::to_string(cands.size()) + " of " +
              std::to_string(N) + " positions flagged, " + std::to_string(nonfinite) +
              " invalid) - usually a GPU problem; try with GPU off";
        return false;
    }

    objs = nms(cands, iou);
    err.clear();
    return true;
}

// Runs the model on an RGBA image. Returns false (and sets err) when the output cannot be
// understood. Box coordinates are in the input image's pixels.
// Uses a rectangular input matching the picture (e.g. 640x480 for 4:3): about 25% less work than
// a square one, same detail. Falls back to square for models that only accept square input.
// ncnn on ARM (seen on the RealWear) crashes inside the network when the coarsest grid
// (input / 32) has a cell count that is not a multiple of 4, e.g. 416x416 (13x13) or 416x320
// (13x10). 640x640 (20x20) and 640x480 (20x15) are fine. These keep every size on the safe side.
inline bool grid_ok(int tw, int th) { return ((tw / 32) * (th / 32)) % 4 == 0; }
inline int safe_square(int t) { return (t / 32) % 2 ? t + 32 : t; }

// Some exports (e.g. the platform's "Android package") bake the picture size into the model:
// Reshape layers with fixed numbers such as "0=169 1=128 2=4" (169 = 13 x 13 positions at 416).
// Such a model must run at exactly its export size. Any other size makes ncnn read or write past
// the end of a buffer, which crashed the app on the RealWear and gives wrong boxes elsewhere.
// Flexible exports use -1 or size expressions (6="1w,1h,128") instead.
// Returns the export size (e.g. 416), or 0 when the model accepts other sizes.
inline int fixed_input_size(const std::string& param_text, int fallback) {
    bool fixed = false;
    int side = 0;
    size_t pos = 0;
    while (pos < param_text.size()) {
        size_t end = param_text.find('\n', pos);
        if (end == std::string::npos) end = param_text.size();
        const std::string line = param_text.substr(pos, end - pos);
        pos = end + 1;
        if (line.compare(0, 7, "Reshape") != 0) continue;
        if (line.find(" 6=") != std::string::npos) continue;          // size expression: flexible
        int d[3] = {0, 0, 0};
        bool any = false, inferred = false;
        for (int k = 0; k < 3; k++) {
            std::string key = " " + std::to_string(k) + "=";
            size_t at = line.find(key);
            if (at == std::string::npos) continue;
            int v = std::atoi(line.c_str() + at + key.size());
            d[k] = v;
            any = true;
            if (v <= 0) inferred = true;                               // -1 = worked out at run time
        }
        if (!any || inferred) continue;
        fixed = true;
        if (d[0] > 1 && d[0] == d[1] && d[0] <= 64) side = d[0];        // "0=13 1=13": a 13 x 13 grid
        else if (side == 0) {
            int r = (int)std::lround(std::sqrt((double)d[0]));
            if (r > 1 && r <= 64 && r * r == d[0]) side = r;            // "0=169": 13 x 13 positions
        }
    }
    if (!fixed) return 0;
    return side > 0 ? side * 32 : fallback;     // the coarsest grid is the input / 32
}

inline bool detect_rgba(Model& m, const unsigned char* rgba, int img_w, int img_h, int stride,
                        float conf, float iou, std::vector<Obj>& objs, std::string& err) {
    bool mismatch = false;
    if (m.fixed > 0) {   // a fixed-size model: only its own size, square
        return detect_impl(m, rgba, img_w, img_h, stride, conf, iou, m.fixed, m.fixed, objs, err, mismatch);
    }
    const int T = safe_square(m.target);
    if (m.rect != 0 && img_w != img_h) {
        int lo = std::min(img_w, img_h), hi = std::max(img_w, img_h);
        int shortSide = ((int)std::ceil((float)T * lo / hi) + 31) / 32 * 32;   // multiple of 32
        while (shortSide < T && !grid_ok(T, shortSide)) shortSide += 32;
        if (shortSide < T) {
            int TW = img_w >= img_h ? T : shortSide;
            int TH = img_w >= img_h ? shortSide : T;
            if (detect_impl(m, rgba, img_w, img_h, stride, conf, iou, TW, TH, objs, err, mismatch)) {
                m.rect = 1;
                return true;
            }
            if (!mismatch) return false;          // a real problem, not the input shape
            m.rect = 0;                           // this model needs a square input
            m.logits = -1;
            m.layout.clear();
        }
    }
    return detect_impl(m, rgba, img_w, img_h, stride, conf, iou, T, T, objs, err, mismatch);
}

}  // namespace yolo
