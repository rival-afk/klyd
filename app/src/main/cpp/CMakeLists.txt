cmake_minimum_required(VERSION 3.22.1)

project(klyd-stretch CXX)

add_library(
    klyd_stretch
    SHARED
    klyd_stretch.cpp
)

target_include_directories(
    klyd_stretch
    PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}/stretch
)

target_compile_features(klyd_stretch PRIVATE cxx_std_17)
target_compile_options(
    klyd_stretch
    PRIVATE
    -O3
    -ffast-math
    -fvisibility=hidden
)

find_library(log-lib log)
target_link_libraries(klyd_stretch PRIVATE ${log-lib})
