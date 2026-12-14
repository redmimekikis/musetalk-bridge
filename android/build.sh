#!/bin/bash
set -e
# Muse Talk — build manual/offline (aapt2 + kotlinc + javac R.java + d8).
# Sesuaikan lewat environment variable sebelum menjalankan, contoh:
#   JAVA_HOME=/path/jdk17 ANDROID_HOME=/path/Android/sdk \
#   KOTLINC=/path/kotlinc/bin/kotlinc ./build.sh
# Butuh: JDK 17, Android SDK build-tools 34.0.0 + platform android-34,
# kotlinc, dan folder libs/ berisi AAR/JAR dependensi (tidak disertakan
# di repo — daftarnya di android/README.md).
export JAVA_HOME="${JAVA_HOME:-/opt/jdk17}"
export PATH=$JAVA_HOME/bin:$PATH
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Android/sdk}"
KOTLINC="${KOTLINC:-kotlinc}"
cd "$(dirname "$0")"
rm -rf out/gen out/classes out/compiled.zip out/app.apk out/app-aligned.apk out/dex out/lib-classes out/lib-res out/lib-compiled
mkdir -p out/gen out/classes out/dex out/lib-classes out/lib-res out/lib-compiled
AAPT2=$ANDROID_HOME/build-tools/34.0.0/aapt2
D8=$ANDROID_HOME/build-tools/34.0.0/d8
ANDROID_JAR=$ANDROID_HOME/platforms/android-34/android.jar

# ===== Dependensi pustaka (v1.7: FCM) =====
# AAR/JAR di libs/ (56 artefak: firebase-messaging 24.1.2 + transitifnya).
# - classes.jar dari tiap AAR diekstrak ke out/lib-classes/ untuk d8 + kotlinc.
# - res/ dari 6 AAR yang punya resource dicompile terpisah, lalu di-link
#   bersama resource aplikasi (aplikasi di urutan terakhir supaya menang
#   bila ada nama resource yang sama — --auto-add-overlay).
# - --extra-packages membuat R.java untuk tiap paket pustaka yang punya
#   resource, supaya kode pustaka (mis. FirebaseMessaging) menemukan
#   R.string / R.integer-nya di APK akhir.
LIB_AARS_WITH_RES="coordinatorlayout-1.0.0 core-1.2.0 firebase-common-21.0.0 firebase-messaging-24.1.2 play-services-base-18.1.0 play-services-basement-18.3.0"
# PERBAIKAN 9 Des 2026 (v1.7.5): --extra-packages HARUS satu flag per paket.
# Sebelumnya LIB_PACKAGES="a,b,c" dilewatkan sebagai SATU argumen, sehingga
# aapt2 menganggap "a,b,c" sebagai SATU nama paket (dengan koma!) dan
# menghasilkan R.java yang paketnya tidak valid — R$string pustaka
# (mis. com.google.android.gms.common.R$string) tidak pernah masuk dex,
# sehingga FirebaseApp.initializeApp() jatuh dengan NoClassDefFoundError
# dan aplikasi force close (crash log 9 Des 2026). Jangan kembalikan
# ke format koma-dipisah-satu-argumen.
EXTRA_PACKAGES_ARGS="--extra-packages androidx.coordinatorlayout --extra-packages androidx.core --extra-packages com.google.firebase --extra-packages com.google.firebase.messaging --extra-packages com.google.android.gms.base --extra-packages com.google.android.gms.common"
echo "== siapkan pustaka (libs/) =="
LIB_JARS=""
for aar in libs/*.aar; do
  base=$(basename "$aar" .aar)
  unzip -o -q "$aar" classes.jar -d out/lib-classes/tmp 2>/dev/null || true
  if [ -f out/lib-classes/tmp/classes.jar ]; then
    mv out/lib-classes/tmp/classes.jar "out/lib-classes/$base.jar"
    LIB_JARS="$LIB_JARS out/lib-classes/$base.jar"
  fi
done
rmdir out/lib-classes/tmp 2>/dev/null || true
for jar in libs/*.jar; do
  LIB_JARS="$LIB_JARS $jar"
done
echo "pustaka: $(echo $LIB_JARS | tr ' ' '\n' | wc -l) jar"

echo "== aapt2 compile (pustaka) =="
LIB_COMPILED=""
for aar in $LIB_AARS_WITH_RES; do
  unzip -o -q "libs/$aar.aar" "res/*" -d "out/lib-res/$aar"
  $AAPT2 compile --dir "out/lib-res/$aar/res" -o "out/lib-compiled/$aar.zip"
  LIB_COMPILED="$LIB_COMPILED out/lib-compiled/$aar.zip"
done
echo "== aapt2 compile (aplikasi) =="
$AAPT2 compile --dir res -o out/compiled.zip
echo "== aapt2 link =="
$AAPT2 link -o out/app.apk --manifest AndroidManifest.xml -I $ANDROID_JAR $LIB_COMPILED out/compiled.zip --java out/gen --auto-add-overlay $EXTRA_PACKAGES_ARGS
echo "== kotlinc =="
export JAVA_OPTS="-Xmx2048m"
LIB_CP="$ANDROID_JAR"
for j in $LIB_JARS; do LIB_CP="$LIB_CP:$j"; done
$KOTLINC -cp "$LIB_CP" -d out/classes $(find src -name "*.kt") $(find out/gen -name "*.java") 2>&1 | tee out/kotlinc.log
if grep -q "error:\|OutOfMemoryError\|^exception:" out/kotlinc.log; then echo "KOTLINC ERRORS — build dibatalkan"; exit 1; fi
if [ ! -f out/classes/com/aelyf/musetalk/MainActivity.class ]; then echo "KOTLINC GAGAL: MainActivity.class tidak dihasilkan — build dibatalkan"; exit 1; fi
if [ ! -f out/classes/com/aelyf/musetalk/FcmService.class ]; then echo "KOTLINC GAGAL: FcmService.class tidak dihasilkan — build dibatalkan"; exit 1; fi
echo "kotlinc done"
echo "== javac (R.java pustaka + aplikasi) =="
# PERBAIKAN 9 Des 2026 (v1.7.5): kotlinc TIDAK menghasilkan R.class dari
# R.java (hanya meng-inline konstantanya ke kode pemanggil), sehingga
# R$string pustaka tidak ada di dex dan Firebase jatuh dengan
# NoClassDefFoundError. Kompilasi R.java secara eksplisit dengan javac.
$JAVA_HOME/bin/javac -cp "$LIB_CP" -d out/classes $(find out/gen -name "*.java")
if [ ! -f out/classes/com/google/android/gms/common/R.class ]; then echo "JAVAC GAGAL: R.class gms.common tidak dihasilkan — build dibatalkan"; exit 1; fi
if [ ! -f out/classes/com/google/android/gms/common/R\$string.class ]; then echo "JAVAC GAGAL: R\$string gms.common tidak dihasilkan — build dibatalkan"; exit 1; fi
echo "javac done"
echo "== d8 =="
$D8 --lib $ANDROID_JAR --min-api 29 --output out/dex $(find out/classes -name '*.class') ${KOTLIN_STDLIB:-$(dirname "$(dirname "$KOTLINC")")/lib/kotlin-stdlib.jar} $LIB_JARS
ls -lh out/dex/
echo "== add dex to apk =="
python3 -c "import zipfile; z=zipfile.ZipFile('out/app.apk','a'); z.write('out/dex/classes.dex','classes.dex'); z.close()"
echo "== zipalign =="
$ANDROID_HOME/build-tools/34.0.0/zipalign -f 4 out/app.apk out/app-aligned.apk
echo "== keystore =="
if [ ! -f out/debug.keystore ]; then keytool -genkey -v -keystore out/debug.keystore -storepass android -alias androiddebugkey -keypass android -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Android Debug,O=Android,C=US" -noprompt; fi
echo "== apksigner =="
$ANDROID_HOME/build-tools/34.0.0/apksigner sign --ks out/debug.keystore --ks-pass pass:android --key-pass pass:android --out out/musetalk-debug.apk out/app-aligned.apk
$ANDROID_HOME/build-tools/34.0.0/apksigner verify out/musetalk-debug.apk && echo VERIFY-OK
ls -lh out/musetalk-debug.apk
