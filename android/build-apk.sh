#!/usr/bin/env bash
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
ANDROID_DIR="${REPO_ROOT}/android"
BUILD_DIR="${ANDROID_DIR}/build"
SDK_DIR="${ANDROID_HOME:-/mnt/data/SDKs/Android/Sdk}"
NDK_DIR="${ANDROID_NDK_HOME:-${SDK_DIR}/ndk/28.2.13676358}"
BUILD_TOOLS="${SDK_DIR}/build-tools/36.0.0"
PLATFORM_JAR="${SDK_DIR}/platforms/android-35/android.jar"
KEYSTORE="${ANDROID_DIR}/aorta-debug.keystore"
OUT_APK="${ANDROID_DIR}/AortaNode.apk"

HEAD_SHA="$(git -C "${REPO_ROOT}" rev-parse HEAD)"
OVERLAY_DIR="${ANDROID_DIR}/overlay"
OVERLAY_SHA="$(find "${OVERLAY_DIR}" -type f | LC_ALL=C sort | xargs sha256sum | sha256sum | cut -c1-16)"
NATIVE_CACHE_DIR="${BUILD_DIR}/native-cache/${HEAD_SHA}-${OVERLAY_SHA}"
CACHED_SO="${NATIVE_CACHE_DIR}/libaorta.so"

mkdir -p "${NATIVE_CACHE_DIR}"

if [[ ! -f "${CACHED_SO}" ]]; then
    STAGE_BASE="${TMPDIR:-/tmp}"
    if [[ -d /mnt/data && -w /mnt/data ]]; then
        STAGE_BASE="/mnt/data"
    fi
    STAGE="$(mktemp -d "${STAGE_BASE}/aorta-android-build.XXXXXX")"
    trap 'rm -rf "${STAGE}"' EXIT
    mkdir -p "${STAGE}/src"
    git -C "${REPO_ROOT}" archive HEAD | tar -x -C "${STAGE}/src"
    cp -r "${OVERLAY_DIR}/." "${STAGE}/src/"
    if [[ -d "${REPO_ROOT}/.blood/pkgs" ]]; then
        mkdir -p "${STAGE}/src/.blood"
        cp -al "${REPO_ROOT}/.blood/pkgs" "${STAGE}/src/.blood/pkgs"
    fi
    (
        cd "${STAGE}/src"
        ANDROID_HOME="${SDK_DIR}" \
        ANDROID_NDK_HOME="${NDK_DIR}" \
        blood --slot android-apk build aorta.main --release --target android-arm64 -o "${CACHED_SO}"
    )
    rm -rf "${STAGE}"
    trap - EXIT
fi

readelf -l "${CACHED_SO}" | grep -q '0x4000' || {
    echo "error: libaorta.so missing 16 KiB (0x4000) LOAD alignment" >&2
    exit 1
}

rm -rf "${BUILD_DIR}/assets" "${BUILD_DIR}/gen" "${BUILD_DIR}/classes" "${BUILD_DIR}/dex" "${BUILD_DIR}/apk_root" "${BUILD_DIR}/res.zip" "${BUILD_DIR}/base.apk" "${BUILD_DIR}/aligned.apk"
mkdir -p \
    "${BUILD_DIR}/assets/networks/preview" \
    "${BUILD_DIR}/assets/networks/preprod" \
    "${BUILD_DIR}/assets/networks/mainnet" \
    "${BUILD_DIR}/gen" \
    "${BUILD_DIR}/classes" \
    "${BUILD_DIR}/dex" \
    "${BUILD_DIR}/apk_root/lib/arm64-v8a"

for f in config.json topology.json byron-genesis.json shelley-genesis.json alonzo-genesis.json conway-genesis.json preview-dijkstra-genesis.json; do
    cp "${REPO_ROOT}/.local-preview/cfg/${f}" "${BUILD_DIR}/assets/networks/preview/${f}"
done

for f in config.json topology.json byron-genesis.json shelley-genesis.json alonzo-genesis.json conway-genesis.json; do
    cp "${REPO_ROOT}/.local-preprod/cfg/${f}" "${BUILD_DIR}/assets/networks/preprod/${f}"
    cp "${REPO_ROOT}/.local-mainnet/cfg/${f}" "${BUILD_DIR}/assets/networks/mainnet/${f}"
done

"${BUILD_TOOLS}/aapt2" compile --dir "${ANDROID_DIR}/res" -o "${BUILD_DIR}/res.zip"

"${BUILD_TOOLS}/aapt2" link \
    -I "${PLATFORM_JAR}" \
    --manifest "${ANDROID_DIR}/AndroidManifest.xml" \
    -A "${BUILD_DIR}/assets" \
    --java "${BUILD_DIR}/gen" \
    -o "${BUILD_DIR}/base.apk" \
    "${BUILD_DIR}/res.zip"

JAVA_FILES=()
while IFS= read -r -d '' jf; do
    JAVA_FILES+=("${jf}")
done < <(find "${ANDROID_DIR}/src" "${BUILD_DIR}/gen" -name '*.java' -print0)

javac --release 17 \
    -classpath "${PLATFORM_JAR}" \
    -d "${BUILD_DIR}/classes" \
    "${JAVA_FILES[@]}"

CLASS_FILES=()
while IFS= read -r -d '' cf; do
    CLASS_FILES+=("${cf}")
done < <(find "${BUILD_DIR}/classes" -name '*.class' -print0)

"${BUILD_TOOLS}/d8" \
    --min-api 28 \
    --lib "${PLATFORM_JAR}" \
    --output "${BUILD_DIR}/dex" \
    "${CLASS_FILES[@]}"

cp "${BUILD_DIR}/dex/classes.dex" "${BUILD_DIR}/apk_root/classes.dex"
cp "${CACHED_SO}" "${BUILD_DIR}/apk_root/lib/arm64-v8a/libaorta.so"

(cd "${BUILD_DIR}/apk_root" && zip -q -r "${BUILD_DIR}/base.apk" classes.dex lib)

"${BUILD_TOOLS}/zipalign" -f -P 16 4 "${BUILD_DIR}/base.apk" "${BUILD_DIR}/aligned.apk"

if [[ ! -f "${KEYSTORE}" ]]; then
    keytool -genkeypair -noprompt \
        -keystore "${KEYSTORE}" \
        -storepass aorta123 \
        -keypass aorta123 \
        -alias aortanode \
        -keyalg RSA -keysize 2048 -validity 10000 \
        -dname "CN=Aorta Node, OU=Mobile, O=Aorta, L=Local, ST=Local, C=US"
fi

"${BUILD_TOOLS}/apksigner" sign \
    --ks "${KEYSTORE}" \
    --ks-key-alias aortanode \
    --ks-pass pass:aorta123 \
    --key-pass pass:aorta123 \
    --v2-signing-enabled true \
    --v3-signing-enabled true \
    --out "${OUT_APK}" \
    "${BUILD_DIR}/aligned.apk"

"${BUILD_TOOLS}/zipalign" -c -P 16 4 "${OUT_APK}"
"${BUILD_TOOLS}/apksigner" verify --verbose --print-certs "${OUT_APK}"
ls -lh "${OUT_APK}"
