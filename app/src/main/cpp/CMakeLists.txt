cmake_minimum_required(VERSION 3.22.1)
project(eboxdetect)

# ---------------------------------------------------------------------------
# ncnn is NOT included in this project. Download the prebuilt Android package
#   ncnn-YYYYMMDD-android-vulkan.zip   from https://github.com/Tencent/ncnn/releases
# and unzip it into THIS folder (app/src/main/cpp/), so you get e.g.
#   app/src/main/cpp/ncnn-20260526-android-vulkan/arm64-v8a/...
# Any release date works - the folder is found automatically.
# ---------------------------------------------------------------------------
file(GLOB NCNN_CANDIDATES LIST_DIRECTORIES true "${CMAKE_SOURCE_DIR}/ncnn-*-android*")
set(NCNN_ROOTS "")
foreach(d ${NCNN_CANDIDATES})
    if(IS_DIRECTORY "${d}/${ANDROID_ABI}")      # skip a leftover .zip, keep unzipped folders
        list(APPEND NCNN_ROOTS "${d}")
    endif()
endforeach()
list(LENGTH NCNN_ROOTS NCNN_COUNT)
if(NCNN_COUNT EQUAL 0)
    message(FATAL_ERROR
        "\nncnn not found.\n"
        "Download ncnn-YYYYMMDD-android-vulkan.zip from https://github.com/Tencent/ncnn/releases\n"
        "and unzip it into: ${CMAKE_SOURCE_DIR}\n")
endif()
list(SORT NCNN_ROOTS)
list(REVERSE NCNN_ROOTS)          # newest release first
list(GET NCNN_ROOTS 0 NCNN_ROOT)
message(STATUS "Using ncnn from ${NCNN_ROOT}")

set(ncnn_DIR ${NCNN_ROOT}/${ANDROID_ABI}/lib/cmake/ncnn)
find_package(ncnn REQUIRED)

add_library(eboxdetect SHARED native-lib.cpp yolo_core.h cls_core.h libcxx_compat.cpp)
target_link_libraries(eboxdetect ncnn jnigraphics log android)
