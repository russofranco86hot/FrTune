cmake_minimum_required(VERSION 3.22)
project(frtune_spake CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

set(BSSL ${CMAKE_CURRENT_SOURCE_DIR}/boringssl)

# Subconjunto mínimo de BoringSSL para SPAKE2, en C puro (sin ensamblador: idéntico en toda ABI).
add_definitions(-DOPENSSL_NO_ASM)
include_directories(${BSSL} ${BSSL}/include)

add_library(frtune_spake SHARED
    spake_jni.cc
    frtune_spake_shim.cc
    sha512_fips.cc
    ${BSSL}/crypto/curve25519/spake25519.cc
    ${BSSL}/crypto/curve25519/curve25519.cc
    ${BSSL}/crypto/sha/sha512.cc
    ${BSSL}/crypto/mem.cc
    ${BSSL}/crypto/bytestring/cbb.cc
    ${BSSL}/crypto/bytestring/cbs.cc)

# Tamaño mínimo y descarte de código no usado del subconjunto de BoringSSL.
target_compile_options(frtune_spake PRIVATE -Os -fvisibility=hidden -ffunction-sections -fdata-sections -Wno-unused)
target_link_options(frtune_spake PRIVATE -Wl,--gc-sections -Wl,--exclude-libs,ALL)

find_library(log-lib log)
target_link_libraries(frtune_spake ${log-lib})
