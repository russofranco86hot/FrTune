#!/usr/bin/env bash
# Compila proot + su loader desde fuente (proot-me) con talloc (samba) para Android, 3 ABIs.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")" && pwd)"
NDK="${ANDROID_NDK:-/opt/android-sdk/ndk/27.2.12479018}"
TC="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin"
API=26
OUT="$ROOT/out"; rm -rf "$OUT"; mkdir -p "$OUT"
TALLOC_DEFS="-Ishim -DHAVE_VA_COPY -DHAVE_SYS_AUXV_H -DHAVE_GETAUXVAL -DHAVE_CONSTRUCTOR_ATTRIBUTE -D_GNU_SOURCE -DTALLOC_BUILD_VERSION_MAJOR=2 -DTALLOC_BUILD_VERSION_MINOR=6 -DTALLOC_BUILD_VERSION_RELEASE=0 -O2 -fPIC"

build() {  # $1=abi $2=clang-triple $3=gnu-binutils-prefix $4=extra-make-var
  local abi="$1" triple="$2" bu="$3"
  local cc="$TC/${triple}${API}-clang"
  echo ">>> $abi ($triple)"
  mkdir -p "$ROOT/inst/$abi/lib/pkgconfig" "$ROOT/inst/$abi/include"
  cp samba/lib/talloc/talloc.h shim/replace.h "$ROOT/inst/$abi/include/"
  "$cc" -c samba/lib/talloc/talloc.c -o "/tmp/talloc_$abi.o" $TALLOC_DEFS
  "$TC/llvm-ar" rcs "$ROOT/inst/$abi/lib/libtalloc.a" "/tmp/talloc_$abi.o"
  cat > "$ROOT/inst/$abi/lib/pkgconfig/talloc.pc" <<EOF
prefix=$ROOT/inst/$abi
libdir=\${prefix}/lib
includedir=\${prefix}/include
Name: talloc
Description: talloc
Version: 2.6.0
Libs: -L\${libdir} -ltalloc
Cflags: -I\${includedir}
EOF
  ( cd proot/src && find . -name "*.o" -delete; rm -f proot loader/loader loader/loader-m32 loader/*.elf build.h
    PKG_CONFIG_PATH="$ROOT/inst/$abi/lib/pkgconfig" \
    make -s CC="$cc" LD="$cc" OBJCOPY="${bu}-objcopy" OBJDUMP="${bu}-objdump" STRIP="$TC/llvm-strip" PKG_CONFIG=pkg-config ${4:-} )
  mkdir -p "$OUT/$abi"
  "$TC/llvm-strip" proot/src/proot -o "$OUT/$abi/libproot.so"
  "$TC/llvm-strip" proot/src/loader/loader -o "$OUT/$abi/libproot_loader.so"
  file "$OUT/$abi/libproot.so"
}

cd "$ROOT"
# Alinear a 16 KB (necesario en kernels con páginas de 16KB, p.ej. S25/Android 15+).
python3 - "$ROOT/proot/src/GNUmakefile" <<'PY'
import sys
p=sys.argv[1]; s=open(p).read()
if 'max-page-size=16384' not in s:
    s=s.replace('LDFLAGS  += -Wl,-z,noexecstack\n',
                'LDFLAGS  += -Wl,-z,noexecstack\nLDFLAGS  += -Wl,-z,max-page-size=16384,-z,common-page-size=16384\n',1)
    s=s.replace(',-Ttext=$(LOADER_ADDRESS$1),-z,noexecstack',
                ',-Ttext=$(LOADER_ADDRESS$1),-z,noexecstack,-z,max-page-size=16384')
    open(p,'w').write(s)
PY
build arm64-v8a   aarch64-linux-android      aarch64-linux-gnu
build armeabi-v7a armv7a-linux-androideabi   arm-linux-gnueabihf
build x86_64      x86_64-linux-android       x86_64-linux-gnu    HAS_LOADER_32BIT=
echo "=== OK ==="; ls -la "$OUT"/*/*.so
