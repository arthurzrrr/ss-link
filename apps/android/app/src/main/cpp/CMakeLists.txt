cmake_minimum_required(VERSION 3.22.1)
project(sslink_native LANGUAGES CXX)

add_library(sslink_native SHARED native_core.cpp)
target_include_directories(sslink_native PRIVATE ${CMAKE_CURRENT_SOURCE_DIR})

find_library(log-lib log)
target_compile_features(sslink_native PRIVATE cxx_std_17)
target_compile_options(sslink_native PRIVATE -Wall -Wextra -Werror)
target_link_libraries(sslink_native ${log-lib} dl)
