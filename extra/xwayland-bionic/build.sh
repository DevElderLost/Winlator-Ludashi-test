#!/usr/bin/env bash
# Cross-compile Xwayland + xkbcomp untuk Android bionic (aarch64), link statis, untuk Display Server "Wayland" Ludashi.
# Resep mengikuti termux-packages (x11-packages/xwayland). Dijalankan di Ubuntu CI dengan Android NDK.
#   ANDROID_NDK_ROOT=/path/ndk extra/xwayland-bionic/build.sh <folder-keluaran>
# Hasil: <out>/xwayland-bionic.tzst (isi: bin/Xwayland, bin/xkbcomp). BELUM DIUJI di perangkat/CI: perbaiki sesuai log.
set -euo pipefail
OUT=$(mkdir -p "${1:?usage: build.sh <out dir>}" && cd "$1" && pwd)
: "${ANDROID_NDK_ROOT:?set ANDROID_NDK_ROOT}"
API=${ANDROID_API:-30}
TC=$ANDROID_NDK_ROOT/toolchains/llvm/prebuilt/linux-x86_64
HOST=aarch64-linux-android
W=${WORK:-$PWD/xwl-work}; PFX=$W/prefix; SRC=$W/src
mkdir -p "$PFX" "$SRC"; cd "$SRC"
export PATH=$TC/bin:$PATH
export CC=$HOST$API-clang CXX=$HOST$API-clang++ AR=llvm-ar RANLIB=llvm-ranlib STRIP=llvm-strip
export CFLAGS="-O2 -fPIC -fcommon -I$PFX/include" LDFLAGS="-L$PFX/lib"
export PKG_CONFIG_LIBDIR=$PFX/lib/pkgconfig:$PFX/share/pkgconfig PKG_CONFIG_PATH=
export ACLOCAL_PATH=$PFX/share/aclocal
# cross-compile: configure tidak bisa menjalankan tes malloc(0) (libX11, libXfont2, dll); bionic malloc(0) mengembalikan non-NULL
export xorg_cv_malloc0_returns_null=no

sudo apt-get update -qq && sudo apt-get install -y -qq meson ninja-build pkg-config autoconf automake libtool xutils-dev \
  wayland-protocols libwayland-bin libwayland-dev libexpat1-dev libxml2-dev xz-utils zstd python3-mako python3-pip >/dev/null

cat > "$W/cross.txt" <<X
[binaries]
c='$CC'
cpp='$CXX'
ar='$TC/bin/llvm-ar'
strip='$TC/bin/llvm-strip'
pkg-config='pkg-config'
[built-in options]
c_args=['-fPIC','-fcommon','-I$PFX/include']
c_link_args=['-L$PFX/lib']
default_library='static'
[properties]
pkg_config_libdir=['$PFX/lib/pkgconfig','$PFX/share/pkgconfig']
[host_machine]
system='android'
cpu_family='aarch64'
cpu='armv8'
endian='little'
X
mkdir -p "$PFX/share/pkgconfig"
cp /usr/share/pkgconfig/wayland-protocols.pc "$PFX/share/pkgconfig/"
[ -f /usr/share/pkgconfig/xorg-macros.pc ] && cp /usr/share/pkgconfig/xorg-macros.pc "$PFX/share/pkgconfig/"
get() { # url dir
  local f=${1##*/}; [ -f "$f" ] || curl -fsSL -O "$1"; rm -rf "$2"; mkdir "$2"; tar xf "$f" -C "$2" --strip-components=1; }
ac() { # dir [configure args]
  local d=$1; shift
  (cd "$d" && ./configure --host=$HOST --prefix="$PFX" --enable-static --disable-shared "$@" && make -j"$(nproc)" install)
}
ms() { # dir [meson args]
  local d=$1; shift
  env -u PKG_CONFIG_LIBDIR -u PKG_CONFIG_PATH meson setup "$d/b" "$d" --cross-file "$W/cross.txt" --default-library static --prefix "$PFX" --libdir lib "$@" && ninja -C "$d/b" install
}

# bionic tidak punya libpthread/librt terpisah (fungsinya sudah di libc), tapi os/meson.build memanggil
# cc.find_library('pthread') -> "ERROR: C shared or static library 'pthread' not found". Sediakan stub .a kosong.
mkdir -p "$PFX/lib"
echo 'int ludashi_stub_dummy;' > "$W/stub.c"
$CC -c -fPIC "$W/stub.c" -o "$W/stub.o"
for l in pthread rt; do [ -f "$PFX/lib/lib$l.a" ] || llvm-ar rcs "$PFX/lib/lib$l.a" "$W/stub.o"; done

# --- dependensi ---
get https://github.com/libffi/libffi/releases/download/v3.4.6/libffi-3.4.6.tar.gz libffi;      ac libffi
# versi library wayland harus SAMA dengan wayland-scanner sistem (meson mewajibkan scanner native = versi project)
WLV=$(env -u PKG_CONFIG_LIBDIR -u PKG_CONFIG_PATH pkg-config --modversion wayland-scanner)
echo "wayland-scanner sistem: $WLV"
get https://gitlab.freedesktop.org/wayland/wayland/-/releases/$WLV/downloads/wayland-$WLV.tar.xz wayland
ms wayland -Dlibraries=true -Ddocumentation=false -Dtests=false -Ddtd_validation=false -Dscanner=false
get https://cairographics.org/releases/pixman-0.43.4.tar.gz pixman;                              ms pixman -Dtests=disabled -Ddemos=disabled -Dlibpng=disabled -Dgtk=disabled
get https://www.x.org/releases/individual/proto/xorgproto-2024.1.tar.xz xorgproto;             ms xorgproto
get https://www.x.org/releases/individual/lib/xtrans-1.5.2.tar.xz xtrans;                       ac xtrans
# soket X di path RELATIF ".X11-unix/X0" (Xwayland dijalankan dengan cwd = imagefs/usr/tmp; cocok dengan libxcb imagefs yang memakai $TMPDIR)
sed -i 's#"/tmp/\.X11-unix#".X11-unix#g' "$PFX/include/X11/Xtrans/Xtranssock.c" || true
get https://www.x.org/releases/individual/lib/libXau-1.0.11.tar.xz libXau;                      ac libXau
# libX11 (+ libxcb, xcb-proto) dibutuhkan libxkbfile dan xkbcomp; makekeys dibuild untuk host lewat CC_FOR_BUILD
get https://www.x.org/releases/individual/proto/xcb-proto-1.17.0.tar.xz xcb-proto;               ac xcb-proto
get https://www.x.org/releases/individual/lib/libxcb-1.17.0.tar.xz libxcb;                      ac libxcb --without-doxygen --disable-devel-docs
get https://www.x.org/releases/individual/lib/libX11-1.8.10.tar.xz libX11;                      CC_FOR_BUILD=gcc ac libX11 --disable-specs --without-xmlto --without-fop --without-xsltproc --without-doxygen --disable-xf86bigfont
get https://www.x.org/releases/individual/lib/libxkbfile-1.1.3.tar.xz libxkbfile;               ac libxkbfile
get https://www.x.org/releases/individual/lib/libfontenc-1.1.8.tar.xz libfontenc;               ac libfontenc --with-zlib
get https://www.x.org/releases/individual/lib/libXfont2-2.0.7.tar.xz libXfont2;                 ac libXfont2 --disable-freetype --disable-fc --disable-devel-docs
get https://www.x.org/releases/individual/lib/libxcvt-0.1.2.tar.xz libxcvt;                     ms libxcvt
# Xwayland selalu mengompilasi miext/sync/misyncshm.c (butuh <X11/xshmfence.h>); juga wajib untuk DRI3
# libxshmfence meng-include <values.h> (header glibc, tidak ada di bionic) -> "fatal error: 'values.h' file not found"; sediakan shim khusus build ini
mkdir -p "$W/compat"
printf '#include <limits.h>\n#ifndef MAXINT\n#define MAXINT INT_MAX\n#endif\n' > "$W/compat/values.h"
get https://www.x.org/releases/individual/lib/libxshmfence-1.3.2.tar.xz libxshmfence;           ac libxshmfence CPPFLAGS="-I$W/compat"
# libdrm: dibutuhkan DRI3 (driver GPU dimatikan semua; hanya header + libdrm inti)
get https://dri.freedesktop.org/libdrm/libdrm-2.4.124.tar.xz libdrm
ms libdrm -Dintel=disabled -Dradeon=disabled -Damdgpu=disabled -Dnouveau=disabled -Dvmwgfx=disabled -Domap=disabled \
  -Dexynos=disabled -Dfreedreno=disabled -Dtegra=disabled -Dvc4=disabled -Detnaviv=disabled -Dudev=false \
  -Dvalgrind=disabled -Dcairo-tests=disabled -Dman-pages=disabled -Dtests=false
get https://www.openssl.org/source/openssl-3.0.15.tar.gz openssl
(cd openssl && ANDROID_NDK_HOME=$ANDROID_NDK_ROOT ./Configure android-arm64 -D__ANDROID_API__=$API no-shared no-tests --prefix="$PFX" --libdir=lib && make -j"$(nproc)" build_libs && make install_dev)

# --- xkbcomp ---
get https://www.x.org/releases/individual/app/xkbcomp-1.4.7.tar.xz xkbcomp
# libX11.a statis butuh libxcb + libXau di akhir baris link (x11.pc tidak menambahkannya tanpa --static)
(cd xkbcomp && ./configure --host=$HOST --prefix="$PFX" LDFLAGS="$LDFLAGS -static-libstdc++" LIBS="-lxcb -lXau" && make -j"$(nproc)" install)

# --- Xwayland ---
XV=24.1.15
get https://xorg.freedesktop.org/releases/individual/xserver/xwayland-$XV.tar.xz xwayland
cd xwayland
# patch bionic (dari termux-packages; Android tidak punya /bin/sh, /tmp, setuid)
sed -i 's#execl("/bin/sh", "sh", "-c", command, (char \*) NULL);#execl("/system/bin/sh", "sh", "-c", command, (char *) NULL);#' os/utils.c
sed -i 's#haslock = (link(tmp, LockFile) == 0);#haslock = (rename(tmp, LockFile) == 0);#' os/utils.c
python3 - <<'PY'
import re
p='os/utils.c'; s=open(p).read()
s=re.sub(r'Bool\s+PrivsElevated\(void\)\s*\{.*?\n\}\n','Bool\nPrivsElevated(void)\n{\n    return FALSE;\n}\n',s,count=1,flags=re.S)
s+='''
/* Ludashi: lokasi xkbcomp dari env (path app tidak tetap) */
extern const char *XkbBinDirectory;
static void __attribute__((constructor)) ludashi_xkb_bin_env(void) {
    const char *e = getenv("XKB_BIN_DIR");
    if (e && *e) XkbBinDirectory = e;
}
'''
open(p,'w').write(s)
p='os/osinit.c'; s=open(p).read()
s=s.replace('if (getpgrp() == 0)\n            setpgid(0, 0);','')
open(p,'w').write(s)
PY
sed -i 's#strcpy(outdir, "/tmp/");#strcpy(outdir, getenv("TMPDIR") ? getenv("TMPDIR") : "/data/local/tmp/");#' xkb/ddxLoad.c || true
# Xwayland menolak -nolock bila bukan root ("Warning: the -nolock option can only be used by root") lalu gagal membuat /tmp/.tX0-lock
# (/tmp tidak bisa ditulis di Android) -> "Fatal server error: Could not create lock file". Cabang non-root diganti agar tetap men-set nolock.
perl -0pi -e 's/ErrorF\s*\(\s*"Warning: the -nolock option can only be used by root\\n"\s*\)\s*;/nolock = TRUE;/' os/utils.c
grep -q 'can only be used by root' os/utils.c && { echo "GAGAL: patch -nolock di os/utils.c tidak cocok"; exit 1; }
# Popen()/System() di os/utils.c (dipakai untuk menjalankan xkbcomp) memanggil setgid(getgid())/setuid(getuid()) di proses anak.
# Filter seccomp aplikasi Android memblokir syscall itu -> SIGSYS ("Caught signal 31 (Bad system call)"), xkbcomp tidak pernah jalan
# -> "XKB: Failed to compile keymap". uid/gid tidak berubah, jadi panggilannya aman dibuang.
perl -0pi -e 's/\bset(u|g)id\s*\(\s*get\1id\s*\(\s*\)\s*\)/0/g' os/utils.c
# Cek hanya panggilan nyata: baris komentar upstream (mis. "/* ... running setuid (euid == 0 ...) */") bukan panggilan syscall.
if grep -n -E '\bset(u|g)id *\(' os/utils.c | grep -v -E '^[0-9]+:[[:space:]]*(/\*|\*|//)'; then echo "GAGAL: masih ada setuid/setgid di os/utils.c"; exit 1; fi
# Android tidak punya /bin/sh (shell ada di /system/bin/sh); Popen() memakai execl("/bin/sh", ...)
sed -i 's#"/bin/sh"#"/system/bin/sh"#g' os/utils.c
export CFLAGS="$CFLAGS -DFNDELAY=O_NDELAY -Wno-int-to-pointer-cast -Wno-implicit-function-declaration"
export PKG_CONFIG_PATH=$PFX/lib/pkgconfig
# libXfont2.a (gunzip.c) memanggil inflate*; -lz dari libz.so milik NDK/sistem Android harus ditambah manual di link akhir Xwayland
env -u PKG_CONFIG_LIBDIR -u PKG_CONFIG_PATH meson setup b . --cross-file "$W/cross.txt" --prefix "$PFX" --libdir lib \
  -Dmitshm=false -Dxres=false -Dxv=false -Dsecure-rpc=false -Dscreensaver=false -Dxdmcp=false -Dglx=false \
  -Ddri3=true -Dxinerama=false -Dxace=false -Dxcsecurity=false -Dxf86bigfont=false -Ddrm=true -Dglamor=false \
  -Dxvfb=false -Dlibunwind=false -Dipv6=false -Dsha1=libcrypto -Ddefault_font_path="$PFX/share/fonts" \
  -Dc_link_args="-L$PFX/lib -static-libstdc++ -lz"
ninja -C b
cd "$W"
mkdir -p pkg/bin
cp src/xwayland/b/hw/xwayland/Xwayland pkg/bin/Xwayland
cp "$PFX/bin/xkbcomp" pkg/bin/xkbcomp
# libxcvt (dan lib lain di $PFX/lib) bisa terbangun sebagai .so walau --default-library static -> di perangkat:
# 'CANNOT LINK EXECUTABLE ... library "libxcvt.so" not found'. Bundel setiap NEEDED yang ada di $PFX/lib ke pkg/lib
# (aplikasi sudah memasukkan <xwayland>/lib ke LD_LIBRARY_PATH).
mkdir -p pkg/lib
for n in $(llvm-readelf -d pkg/bin/Xwayland | sed -n 's/.*(NEEDED).*\[\(.*\)\]/\1/p'); do
  for f in "$PFX"/lib/"$n"*; do [ -e "$f" ] && cp -L "$f" pkg/lib/ && echo "bundled: $f"; done
done
llvm-readelf -d pkg/bin/Xwayland | grep NEEDED || true
llvm-strip pkg/bin/* pkg/lib/* 2>/dev/null || true
tar -C pkg -cf - . | zstd -19 -o "$OUT/xwayland-bionic.tzst"
echo "OK: $OUT/xwayland-bionic.tzst"
