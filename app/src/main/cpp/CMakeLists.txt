cmake_minimum_required(VERSION 3.10.2)
project(loopaudio LANGUAGES CXX)

# Oboe viene como paquete "prefab" dentro del AAR (ver app/build.gradle).
find_package(oboe REQUIRED CONFIG)

add_library(loopaudio SHARED loopaudio.cpp)
target_compile_features(loopaudio PRIVATE cxx_std_17)
target_compile_options(loopaudio PRIVATE -O3 -Wall)
# Compatible con celulares con páginas de memoria de 16 KB.
target_link_options(loopaudio PRIVATE -Wl,-z,max-page-size=16384)
target_link_libraries(loopaudio oboe::oboe log)
