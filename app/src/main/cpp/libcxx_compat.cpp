// Build fix for newer ncnn packages.
//
// Recent ncnn Android releases are compiled with a newer NDK than the one Android Studio may
// have installed. Their GPU shader compiler (libglslang.a) then needs a C++ library function,
// std::__hash_memory, that older NDKs (e.g. r28) do not have, and linking fails with:
//     undefined symbol: std::__ndk1::__hash_memory(void const*, unsigned long)
// This file supplies that function. It is "weak": with a newer NDK that already has it, the
// NDK's own copy is used and this one is ignored, so it is safe with any NDK.
#include <cstddef>
#include <cstdint>

namespace std {
inline namespace __ndk1 {

__attribute__((weak, visibility("default")))
size_t __hash_memory(const void* data, size_t len) noexcept {
    // 64-bit FNV-1a. Only has to be consistent within the app; glslang uses it for its own tables.
    const unsigned char* p = static_cast<const unsigned char*>(data);
    uint64_t h = 1469598103934665603ULL;
    for (size_t i = 0; i < len; i++) {
        h ^= p[i];
        h *= 1099511628211ULL;
    }
    return static_cast<size_t>(h);
}

}  // namespace __ndk1
}  // namespace std
