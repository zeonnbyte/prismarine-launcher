cmake_minimum_required(VERSION 3.22.1)
project(pairipstub)

add_library(pairipcore SHARED
    libpairipcore_stub.c)

target_link_libraries(pairipcore log)

set_target_properties(pairipcore PROPERTIES
    OUTPUT_NAME "pairipcore")

add_library(maesdk SHARED
    libmaesdk_stub.c)

target_link_libraries(maesdk log)

set_target_properties(maesdk PROPERTIES
    OUTPUT_NAME "maesdk")
