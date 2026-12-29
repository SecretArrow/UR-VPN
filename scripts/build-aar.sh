#!/bin/bash
# Build URnetworkSdk.aar (the gomobile Android binding of github.com/urnetwork/sdk) and copy it
# to app/libs/URnetworkSdk.aar, where app/build.gradle picks it up.
#
# Requirements: Go 1.27.x, JDK 17+, the Android SDK (platform 34+) and NDK r29, make, git,
# gomobile/gobind (make -C sdk/build init_tools installs the pinned versions), checksec.
# Run on macOS or Linux. Everything happens in a work directory you choose:
#
#   UR_WORK=~/ur-src ANDROID_HOME=$HOME/Android/Sdk ANDROID_NDK_HOME=$HOME/Android/Sdk/ndk/29.0.14206865 \
#     scripts/build-aar.sh
#
# Set SEQUENTIAL=1 on a small disk (it builds one ABI at a time and merges the AARs).
set -euo pipefail

WORK="${UR_WORK:-$HOME/ur-src}"
SDK_VERSION="${WARP_VERSION:-$(date +%Y.%m.%d)-local}"
SEQ="${SEQUENTIAL:-0}"
SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
APP_LIBS="$SCRIPT_DIR/../app/libs"

ANDROID_HOME="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
ANDROID_NDK_HOME="${ANDROID_NDK_HOME:-}"
if [ -z "$ANDROID_HOME" ] || [ -z "$ANDROID_NDK_HOME" ]; then
  echo "set ANDROID_HOME and ANDROID_NDK_HOME (see the header of this script)" >&2
  exit 64
fi
export ANDROID_HOME ANDROID_NDK_HOME
export PATH="$PATH:$(go env GOPATH)/bin"

mkdir -p "$WORK"
cd "$WORK"
for repo in sdk connect glog quic-go goidenticons gvisor proxy userwireguard; do
  if [ ! -d "$repo/.git" ]; then
    echo "cloning urnetwork/$repo"
    git clone --depth 1 "https://github.com/urnetwork/$repo.git"
  fi
done

if ! command -v gomobile >/dev/null 2>&1 || ! command -v gobind >/dev/null 2>&1; then
  echo "installing gomobile/gobind/checksec (pinned by the SDK)"
  make -C "$WORK/sdk/build" init_tools
fi

cd "$WORK/sdk/build"
mkdir -p "$APP_LIBS"

if [ "$SEQ" != "1" ]; then
  # The SDK's own target: all three ABIs, symbol table kept, exports validated.
  WARP_VERSION="$SDK_VERSION" make build_android
  cp "$WORK/sdk/build/android/URnetworkSdk.aar" "$APP_LIBS/URnetworkSdk.aar"
else
  export GOEXPERIMENT=greenteagc
  mkdir -p "$WORK/seq"
  go build -o "$WORK/seq/gobind" ./cmd/gobind
  export PATH="$WORK/seq:$PATH"
  rm -rf "$WORK/seq/merge" && mkdir -p "$WORK/seq/merge"
  for pair in android/arm64:arm64-v8a android/arm:armeabi-v7a android/amd64:x86_64; do
    target="${pair%%:*}"; abi="${pair##*:}"
    go clean -cache
    rm -rf "$WORK/seq/$target"
    gomobile bind -target "$target" -androidapi 24 -tags sdk_mobile_bind -javapkg com.bringyour -trimpath \
      -gcflags "-dwarf=false" \
      -ldflags "-w -X github.com/urnetwork/sdk.Version=$SDK_VERSION -compressdwarf=false -buildid= -checklinkname=0" \
      -o "$WORK/seq/$abi.aar" github.com/urnetwork/sdk github.com/urnetwork/sdk/hotspot
    mkdir -p "$WORK/seq/merge/jni/$abi" "$WORK/seq/merge/classes"
    unzip -q -o "$WORK/seq/$abi.aar" -d "$WORK/seq/unz-$abi"
    cp "$WORK/seq/unz-$abi/jni/$abi/libgojni.so" "$WORK/seq/merge/jni/$abi/"
    cp "$WORK/seq/unz-$abi/classes.jar" "$WORK/seq/merge/classes.jar"
    cp "$WORK/seq/unz-$abi/AndroidManifest.xml" "$WORK/seq/merge/" 2>/dev/null || true
    cp -R "$WORK/seq/unz-$abi/res" "$WORK/seq/merge/" 2>/dev/null || true
    cp "$WORK/seq/unz-$abi"/*.proto "$WORK/seq/merge/" 2>/dev/null || true
    rm -rf "$WORK/seq/unz-$abi"
  done
  (cd "$WORK/seq/merge" && zip -q -r "$APP_LIBS/URnetworkSdk.aar" .)
fi

echo "done: $APP_LIBS/URnetworkSdk.aar"
ls -la "$APP_LIBS/URnetworkSdk.aar"
