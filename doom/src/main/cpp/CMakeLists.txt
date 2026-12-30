cmake_minimum_required(VERSION 3.22)
project(rawrdoom C)
set(N ${CMAKE_CURRENT_SOURCE_DIR}/../../../../native)
if(NOT EXISTS ${N}/doom/doomdef.h)   # inside Rawr the module has its own native folder
  set(N ${CMAKE_CURRENT_SOURCE_DIR}/../../../native)
endif()
file(GLOB DOOM CONFIGURE_DEPENDS ${N}/doom/*.c)
add_library(rawrdoom SHARED ${DOOM} ${N}/rawr/rd_game.c jni.c)
target_include_directories(rawrdoom PRIVATE ${N}/doom ${N}/rawr ${N})
# Doom's code expects plain char to be signed, which it is not on ARM.
target_compile_options(rawrdoom PRIVATE -std=gnu11 -w -fsigned-char -O2 -ffunction-sections -fdata-sections -fno-strict-aliasing)
target_compile_definitions(rawrdoom PRIVATE NORMALUNIX LINUX DOOMGENERIC_RESX=320 DOOMGENERIC_RESY=200)
target_link_options(rawrdoom PRIVATE -Wl,--gc-sections)
target_link_libraries(rawrdoom log jnigraphics m)
