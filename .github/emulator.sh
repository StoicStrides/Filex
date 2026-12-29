#!/usr/bin/env bash
# Starts an Android emulator on GitHub's machine and runs the tests that need a real Android.
set -uo pipefail
stop() { echo "::error title=Emulator::$1 $(tail -c 700 "${2:-/dev/null}" | tr '\n' ' ')"; exit 1; }
echo 'KERNEL=="kvm", GROUP="kvm", MODE="0666", OPTIONS+="static_node=kvm"' | sudo tee /etc/udev/rules.d/99-kvm.rules > /dev/null
sudo udevadm control --reload-rules && sudo udevadm trigger --name-match=kvm
export ANDROID_AVD_HOME="$PWD/avd"
mkdir -p "$ANDROID_AVD_HOME"
bin="$ANDROID_HOME/cmdline-tools/latest/bin"
image="system-images;android-35;default;x86_64"
# "yes" ends with an error by design, when nobody listens any more.
{ yes || true; } 2> /dev/null | "$bin/sdkmanager" --install emulator platform-tools "$image" > sdk.log 2>&1 || stop "Can't install it." sdk.log
echo no | "$bin/avdmanager" create avd --force --name filex --package "$image" > avd.log 2>&1 || stop "Can't create it." avd.log
"$ANDROID_HOME/emulator/emulator" -avd filex -no-window -no-audio -no-boot-anim -no-snapshot -gpu swiftshader_indirect -memory 3072 > emulator.log 2>&1 &
adb="$ANDROID_HOME/platform-tools/adb"
timeout 300 "$adb" wait-for-device shell 'while [ "$(getprop sys.boot_completed)" != 1 ]; do sleep 1; done' || stop "It didn't start." emulator.log
./gradlew --console=plain :app:connectedDebugAndroidTest 2>&1 | tee gradle.log
result=${PIPESTATUS[0]}
# GitHub shows ten notes at most, so it all goes in one.
echo "::notice title=On Android::$(timeout 30 "$adb" logcat -d -s FilexTest:I | sed -n 's/.*FilexTest: //p' | sed ":a;N;\$!ba;s/\n/%0A/g")"
if [ "$result" != 0 ]; then
  echo "::error title=Build::$(grep -A8 "went wrong" gradle.log | tr '\n' ' ' | cut -c1-900)"
  timeout 30 "$adb" logcat -d -s AndroidRuntime:E | tail -25 | sed 's/^/::error title=Crash::/'
fi
exit "$result"
