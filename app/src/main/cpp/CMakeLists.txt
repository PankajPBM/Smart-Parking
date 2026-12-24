cmake_minimum_required(VERSION 3.22.1)
project("pbshield" LANGUAGES CXX)

add_library(pbshield SHARED pb_shield.cpp)

target_compile_features(pbshield PRIVATE cxx_std_17)
target_compile_options(pbshield PRIVATE
    -O2
    -fvisibility=hidden
    -fvisibility-inlines-hidden
    -fno-rtti
    -fno-exceptions
)
target_link_options(pbshield PRIVATE
    -Wl,--exclude-libs,ALL
    -Wl,-s
)
