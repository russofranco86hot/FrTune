# proot para FrTune (rootless Linux)

`libproot.so` y `libproot_loader.so` (en app/src/main/jniLibs/<abi>/) se compilan
DESDE FUENTE con el NDK, no son binarios de terceros. Se empaquetan como .so para
quedar en nativeLibraryDir (ejecutable bajo W^X); requieren android:extractNativeLibs=true.

## Fuentes
- proot: https://github.com/proot-me/proot  commit 25dc6a3134891f98a79f57ce1c2c1b23ff15cad1
- talloc (samba): https://github.com/samba-team/samba  (lib/talloc 2.6.0, lib/replace) commit aa48005e9185dadc51afeac8edbef54c2e6d3543
- talloc se compila con un replace.h mínimo propio (shim/replace.h) sobre bionic.

## Páginas de 16 KB
Los ELF se enlazan con max-page-size=16384 (segmentos alineados a 16 KB) para
funcionar en kernels con páginas de 16 KB (móviles 2024+ como Galaxy S25 / Android 15+)
y también en los de 4 KB. Sin esto, el loader inyectado por proot segfaultea (signal 11).

## Reproducir
1. git clone proot y samba (sparse: lib/talloc lib/replace) junto a este script.
2. Instalar binutils cruzados GNU: binutils-aarch64-linux-gnu, binutils-arm-linux-gnueabihf,
   binutils-x86-64-linux-gnu (para el objcopy del loader embebido).
3. ANDROID_NDK=<ndk r27> ./build_proot.sh  -> out/<abi>/libproot.so, libproot_loader.so
