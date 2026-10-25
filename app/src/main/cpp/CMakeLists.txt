cmake_minimum_required(VERSION 3.22)
project(licamki)
# ncnn-Fertigpaket (Tencent/ncnn 20260526, BSD-3, ohne Vulkan) liegt nur lokal unter cpp/ncnn, nicht im Repo
set(ncnn_DIR ${CMAKE_SOURCE_DIR}/ncnn/${ANDROID_ABI}/lib/cmake/ncnn)
find_package(ncnn REQUIRED)
add_library(licamki SHARED ki.cpp)
target_link_libraries(licamki ncnn log)
