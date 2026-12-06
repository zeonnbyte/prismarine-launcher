cmake_minimum_required(VERSION 3.22.1)
project(pairipstub)

add_library(pairipcore SHARED
    libpairipcore_stub.c)

target_link_libraries(pairipcore log dl)

set_target_properties(pairipcore PROPERTIES
    OUTPUT_NAME "pairipcore")

# V0.0.43: libmaesdk.so sekarang prebuilt (binary asli dari MC yang di-patch:
# .init_array + .fini_array di-zero-out, fungsi INIT di-nop) supaya semua
# symbol tersedia tanpa constructor jalan.
# File ada di src/main/jniLibs/armeabi-v7a/libmaesdk.so
