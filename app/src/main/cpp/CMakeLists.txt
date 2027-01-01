cmake_minimum_required(VERSION 3.22)
project(colorsfilter CXX)

add_library(colorsfilter SHARED filter.cpp jni.cpp)
target_compile_features(colorsfilter PRIVATE cxx_std_17)
# -O3 + -ffast-math lets clang auto-vectorise the kernel (on armv7 NEON is only used for floats
# when strict IEEE behaviour is waived).
target_compile_options(colorsfilter PRIVATE
    -O3 -ffast-math -fno-exceptions -fno-rtti -fvisibility=hidden
    -ffunction-sections -fdata-sections -flto=thin -Wall -Wextra)
target_link_options(colorsfilter PRIVATE -flto=thin -Wl,-O2 -Wl,--gc-sections -Wl,--exclude-libs,ALL)
target_link_libraries(colorsfilter PRIVATE android jnigraphics)
