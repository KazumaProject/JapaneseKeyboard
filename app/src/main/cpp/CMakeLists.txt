cmake_minimum_required(VERSION 3.22.1)
project(kana_typo_neon LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

add_compile_options(-O3 -ffast-math -fvisibility=hidden -DNDEBUG)

add_library(kana_typo_neon SHARED
    kana_typo_neon.cpp
    kana_typo_jni.cpp
)

target_include_directories(kana_typo_neon PRIVATE ${CMAKE_CURRENT_SOURCE_DIR})

add_library(converter_native SHARED
    converter_native.cpp
    louds_native.cpp
    session_native.cpp
    converter_jni.cpp
)

target_include_directories(converter_native PRIVATE ${CMAKE_CURRENT_SOURCE_DIR})

find_library(log-lib log)
if(log-lib)
    target_link_libraries(kana_typo_neon PRIVATE ${log-lib})
    target_link_libraries(converter_native PRIVATE ${log-lib})
endif()
