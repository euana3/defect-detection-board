// JNI bridge for com.eboard.defect.common.NcnnDetector.
// The detection itself is in yolo_core.h.

#include <jni.h>
#include <android/bitmap.h>
#include <android/log.h>

#include <cstdlib>
#include <mutex>
#include <string>
#include <vector>

#include "net.h"
#include "platform.h"
#include "cpu.h"
#if NCNN_VULKAN
#include "gpu.h"
#endif

#include "yolo_core.h"
#include "cls_core.h"

#include <fstream>
#include <map>
#include <sstream>

#define TAG "EBoardNative"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)

namespace {
std::mutex g_lock;
yolo::Model g_model;
std::string g_last_error;
bool g_layout_logged = false;
// sub-category classifiers, keyed by the detection class they refine (always on the CPU)
std::map<int, cls::Classifier> g_cls;

void release_classifiers() {
    for (auto& kv : g_cls) delete kv.second.net;
    g_cls.clear();
}
}  // namespace

extern "C" {

JNIEXPORT jint JNI_OnLoad(JavaVM*, void*) {
    // OpenMP's own CPU pinning aborted the app on the RealWear (__kmp_affinity_initialize) when a
    // model was loaded on a new thread. ncnn does its own pinning (set_cpu_powersave), so turn
    // OpenMP's off. Must happen before the first OpenMP call.
    setenv("KMP_AFFINITY", "disabled", 1);
#if NCNN_VULKAN
    ncnn::create_gpu_instance();
#endif
    return JNI_VERSION_1_6;
}

JNIEXPORT void JNI_OnUnload(JavaVM*, void*) {
    {
        std::lock_guard<std::mutex> lk(g_lock);
        delete g_model.net;
        g_model.net = nullptr;
        release_classifiers();
    }
#if NCNN_VULKAN
    ncnn::destroy_gpu_instance();
#endif
}

// Returns "OK GPU", "OK CPU" or "ERR <reason>"
JNIEXPORT jstring JNICALL
Java_com_eboard_defect_common_NcnnDetector_nativeLoad(JNIEnv* env, jclass, jstring jparam,
                                                          jstring jbin, jint target, jint nc,
                                                          jboolean use_gpu, jboolean gpu_safe) {
    const char* param = env->GetStringUTFChars(jparam, nullptr);
    const char* bin = env->GetStringUTFChars(jbin, nullptr);
    std::string result;
    {
        std::lock_guard<std::mutex> lk(g_lock);
        delete g_model.net;
        g_model.net = nullptr;

        auto* net = new ncnn::Net();
        bool gpu = false;
#if NCNN_VULKAN
        gpu = use_gpu && ncnn::get_gpu_count() > 0;
#else
        (void)use_gpu;   // ncnn package without Vulkan: CPU only
#endif
        net->opt.use_vulkan_compute = gpu;
        // CPU: run only on the fast "big" cores; small cores slow every frame down
        ncnn::set_cpu_powersave(2);
        int big = ncnn::get_physical_big_cpu_count();
        net->opt.num_threads = big > 0 ? big : 4;
        net->opt.lightmode = true;
        if (gpu_safe) {
            // "safe" mode: full 32-bit numbers. Some mobile GPUs - and ARM CPUs, which also use
            // 16-bit numbers by default - overflow on some models and return garbage.
            net->opt.use_fp16_packed = false;
            net->opt.use_fp16_storage = false;
            net->opt.use_fp16_arithmetic = false;
            net->opt.use_bf16_storage = false;
        }

        if (net->load_param(param) != 0) {
            result = "ERR could not read the .param file";
        } else if (net->load_model(bin) != 0) {
            result = "ERR could not read the .bin file (does it belong to this .param?)";
        } else if (net->input_names().empty() || net->output_names().empty()) {
            result = "ERR the model has no input or output blob";
        } else {
            g_model = yolo::Model();
            g_model.net = net;
            g_model.in_name = net->input_names()[0];
            g_model.out_name = net->output_names()[0];
            g_model.target = target > 0 ? target : 640;
            g_model.nc = nc;
            {   // does this export only work at its own size?
                std::ifstream f(param);
                std::stringstream ss;
                ss << f.rdbuf();
                g_model.fixed = yolo::fixed_input_size(ss.str(), g_model.target);
                if (g_model.fixed > 0) {
                    LOGI("fixed-size model: runs at %dx%d only (input size given: %d)",
                         g_model.fixed, g_model.fixed, g_model.target);
                }
            }
            g_last_error.clear();
            g_layout_logged = false;
            result = gpu ? (gpu_safe ? "OK GPU-SAFE" : "OK GPU") : (gpu_safe ? "OK CPU-SAFE" : "OK CPU");
            LOGI("model loaded: in=%s out=%s target=%d nc=%d gpu=%d", g_model.in_name.c_str(),
                 g_model.out_name.c_str(), g_model.target, g_model.nc, (int)gpu);
        }
        if (g_model.net != net) delete net;
    }
    env->ReleaseStringUTFChars(jparam, param);
    env->ReleaseStringUTFChars(jbin, bin);
    return env->NewStringUTF(result.c_str());
}

JNIEXPORT jboolean JNICALL
Java_com_eboard_defect_common_NcnnDetector_nativeIsLoaded(JNIEnv*, jclass) {
    std::lock_guard<std::mutex> lk(g_lock);
    return g_model.net != nullptr;
}

JNIEXPORT jstring JNICALL
Java_com_eboard_defect_common_NcnnDetector_nativeLastError(JNIEnv* env, jclass) {
    std::lock_guard<std::mutex> lk(g_lock);
    return env->NewStringUTF(g_last_error.c_str());
}

JNIEXPORT void JNICALL
Java_com_eboard_defect_common_NcnnDetector_nativeRelease(JNIEnv*, jclass) {
    std::lock_guard<std::mutex> lk(g_lock);
    delete g_model.net;
    g_model.net = nullptr;
}

// Returns a flat array [x1, y1, x2, y2, score, label] * n in bitmap pixels,
// or null when no model is loaded / the output could not be decoded.
JNIEXPORT jfloatArray JNICALL
Java_com_eboard_defect_common_NcnnDetector_nativeDetect(JNIEnv* env, jclass, jobject bitmap,
                                                            jfloat conf, jfloat iou, jint target) {
    std::lock_guard<std::mutex> lk(g_lock);
    if (!g_model.net) return nullptr;

    AndroidBitmapInfo info;
    if (AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS ||
        info.format != ANDROID_BITMAP_FORMAT_RGBA_8888) {
        g_last_error = "bitmap must be ARGB_8888";
        return nullptr;
    }
    void* pixels = nullptr;
    if (AndroidBitmap_lockPixels(env, bitmap, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS || !pixels) {
        g_last_error = "could not read the camera image";
        return nullptr;
    }
    std::vector<yolo::Obj> objs;
    std::string err;
    // target > 0: run this call at another input size (centre-area mode), then restore
    const int saved_target = g_model.target;
    if (target > 0) g_model.target = target;
    bool ok = yolo::detect_rgba(g_model, static_cast<const unsigned char*>(pixels),
                                (int)info.width, (int)info.height, (int)info.stride,
                                conf, iou, objs, err);
    g_model.target = saved_target;
    AndroidBitmap_unlockPixels(env, bitmap);

    if (!g_layout_logged && !g_model.layout.empty()) {
        LOGI("model output layout: %s", g_model.layout.c_str());
        g_layout_logged = true;
    }
    if (!ok) {
        g_last_error = err;
        return nullptr;
    }
    g_last_error.clear();

    std::vector<float> flat(objs.size() * 6);
    for (size_t i = 0; i < objs.size(); i++) {
        flat[i * 6 + 0] = objs[i].x1;
        flat[i * 6 + 1] = objs[i].y1;
        flat[i * 6 + 2] = objs[i].x2;
        flat[i * 6 + 3] = objs[i].y2;
        flat[i * 6 + 4] = objs[i].prob;
        flat[i * 6 + 5] = (float)objs[i].label;
    }
    jfloatArray arr = env->NewFloatArray((jsize)flat.size());
    if (!flat.empty()) env->SetFloatArrayRegion(arr, 0, (jsize)flat.size(), flat.data());
    return arr;
}

// ---------------------------------------------------------------- sub-category classifiers

// Loads the classifier for detection class `label`. Returns "OK" or "ERR <reason>".
JNIEXPORT jstring JNICALL
Java_com_eboard_defect_common_NcnnDetector_nativeLoadClassifier(JNIEnv* env, jclass, jint label,
                                                                 jstring jparam, jstring jbin,
                                                                 jint size) {
    const char* param = env->GetStringUTFChars(jparam, nullptr);
    const char* bin = env->GetStringUTFChars(jbin, nullptr);
    std::string result;
    {
        std::lock_guard<std::mutex> lk(g_lock);
        auto old = g_cls.find(label);
        if (old != g_cls.end()) {
            delete old->second.net;
            g_cls.erase(old);
        }
        auto* net = new ncnn::Net();
        net->opt.use_vulkan_compute = false;   // the RealWear GPU is unreliable; classifiers are small
        int big = ncnn::get_physical_big_cpu_count();
        net->opt.num_threads = big > 0 ? big : 4;
        net->opt.lightmode = true;
        if (net->load_param(param) != 0) {
            result = "ERR could not read the classifier .param file";
        } else if (net->load_model(bin) != 0) {
            result = "ERR could not read the classifier .bin file";
        } else if (net->input_names().empty() || net->output_names().empty()) {
            result = "ERR the classifier has no input or output blob";
        } else {
            cls::Classifier c;
            c.net = net;
            c.in_name = net->input_names()[0];
            c.out_name = net->output_names()[0];
            c.size = size > 0 ? size : 256;
            g_cls[label] = c;
            result = "OK";
            LOGI("classifier for class %d loaded: in=%s out=%s size=%d", (int)label,
                 c.in_name.c_str(), c.out_name.c_str(), c.size);
        }
        if (result != "OK") delete net;
    }
    env->ReleaseStringUTFChars(jparam, param);
    env->ReleaseStringUTFChars(jbin, bin);
    return env->NewStringUTF(result.c_str());
}

JNIEXPORT void JNICALL
Java_com_eboard_defect_common_NcnnDetector_nativeReleaseClassifiers(JNIEnv*, jclass) {
    std::lock_guard<std::mutex> lk(g_lock);
    release_classifiers();
}

// Classifies the box (x1, y1, x2, y2) of `bitmap` with the classifier of detection class `label`.
// Returns the class probabilities, or null when there is no such classifier or it failed.
JNIEXPORT jfloatArray JNICALL
Java_com_eboard_defect_common_NcnnDetector_nativeClassify(JNIEnv* env, jclass, jobject bitmap,
                                                          jint label, jfloat x1, jfloat y1,
                                                          jfloat x2, jfloat y2, jfloat pad) {
    std::lock_guard<std::mutex> lk(g_lock);
    auto it = g_cls.find(label);
    if (it == g_cls.end()) return nullptr;

    AndroidBitmapInfo info;
    if (AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS ||
        info.format != ANDROID_BITMAP_FORMAT_RGBA_8888) {
        return nullptr;
    }
    void* pixels = nullptr;
    if (AndroidBitmap_lockPixels(env, bitmap, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS || !pixels) {
        return nullptr;
    }
    std::vector<float> probs;
    std::string err;
    bool ok = cls::classify_rgba(it->second, static_cast<const unsigned char*>(pixels),
                                 (int)info.width, (int)info.height, (int)info.stride,
                                 x1, y1, x2, y2, pad, probs, err);
    AndroidBitmap_unlockPixels(env, bitmap);
    if (!ok) {
        LOGI("classify (class %d) failed: %s", (int)label, err.c_str());
        return nullptr;
    }
    jfloatArray arr = env->NewFloatArray((jsize)probs.size());
    if (!probs.empty()) env->SetFloatArrayRegion(arr, 0, (jsize)probs.size(), probs.data());
    return arr;
}

}  // extern "C"
