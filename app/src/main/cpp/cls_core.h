// Sub-category classifiers: one small classification model per defect class.
// After detection, each box is cropped (expanded a little), prepared the way the training
// platform's classifier expects, and run through the classifier for that box's class.
//
// Preparation (from the export notes): expand the box by `pad` of its width / height on each
// side, resize the short side to S, centre-crop S x S, RGB, scaled by 1/255.
// "Resize short side, then centre crop" is the same as taking the centred square of side
// min(w, h) of the crop and resizing it to S x S, which ncnn does in one step.
#pragma once

#include <algorithm>
#include <cmath>
#include <string>
#include <vector>

#include "net.h"

namespace cls {

struct Classifier {
    ncnn::Net* net = nullptr;
    std::string in_name, out_name;
    int size = 256;
};

inline bool classify_rgba(const Classifier& c, const unsigned char* rgba, int img_w, int img_h,
                          int stride, float x1, float y1, float x2, float y2, float pad,
                          std::vector<float>& probs, std::string& err) {
    probs.clear();
    if (!c.net) { err = "no classifier"; return false; }
    const float bw = x2 - x1, bh = y2 - y1;
    if (!(bw > 0) || !(bh > 0)) { err = "empty box"; return false; }
    float cx1 = std::max(0.f, x1 - bw * pad), cy1 = std::max(0.f, y1 - bh * pad);
    float cx2 = std::min((float)img_w, x2 + bw * pad), cy2 = std::min((float)img_h, y2 + bh * pad);
    int rx = (int)std::floor(cx1), ry = (int)std::floor(cy1);
    int rw = std::min(img_w, (int)std::ceil(cx2)) - rx;
    int rh = std::min(img_h, (int)std::ceil(cy2)) - ry;
    if (rw < 2 || rh < 2) { err = "box too small"; return false; }

    const int s = std::min(rw, rh);
    const int sx = rx + (rw - s) / 2, sy = ry + (rh - s) / 2;
    const int S = c.size > 0 ? c.size : 256;
    ncnn::Mat in = ncnn::Mat::from_pixels_roi_resize(rgba, ncnn::Mat::PIXEL_RGBA2RGB, img_w, img_h,
                                                     stride, sx, sy, s, s, S, S);
    const float norm[3] = {1 / 255.f, 1 / 255.f, 1 / 255.f};
    in.substract_mean_normalize(nullptr, norm);

    ncnn::Extractor ex = c.net->create_extractor();
    if (ex.input(c.in_name.c_str(), in) != 0) { err = "classifier input failed"; return false; }
    ncnn::Mat out;
    if (ex.extract(c.out_name.c_str(), out) != 0 || out.empty()) {
        err = "classifier inference failed";
        return false;
    }
    // Flatten first: a 3-D result pads each channel to 16 bytes, so total() can include
    // padding (3 classes would read as 4 numbers).
    const int n = out.w * out.h * out.d * out.c;
    ncnn::Mat flat = out.reshape(n);
    if (flat.empty()) { err = "classifier output could not be read"; return false; }
    const float* p = (const float*)flat.data;
    probs.assign(p, p + n);

    // The exported model ends in Softmax already; apply it here only if it does not.
    float sum = 0.f;
    bool prob_like = true;
    for (float v : probs) {
        if (!std::isfinite(v)) { err = "classifier gave invalid numbers"; probs.clear(); return false; }
        if (v < 0.f || v > 1.f) prob_like = false;
        sum += v;
    }
    if (!prob_like || std::fabs(sum - 1.f) > 0.02f) {
        float mx = *std::max_element(probs.begin(), probs.end()), t = 0.f;
        for (float& v : probs) { v = std::exp(v - mx); t += v; }
        for (float& v : probs) v /= t;
    }
    return true;
}

}  // namespace cls
