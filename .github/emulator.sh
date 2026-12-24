#!/usr/bin/env bash
# Starts an Android emulator on GitHub's machine and runs the tests that need a real Android.
set -uo pipefail
echo 'KERNEL=="kvm", GROUP="kvm", MODE="0666", OPTIONS+="static_node=kvm"' | sudo tee /etc/udev/rules.d/99-kvm.rules > /dev/null
sudo udevadm control --reload-rules && sudo udevadm trigger --name-match=kvm
bin="$ANDROID_HOME/cmdline-tools/latest/bin"
image="system-images;android-35;default;x86_64"
yes | "$bin/sdkmanager" --install emulator platform-tools "$image" > /dev/null || exit 1
echo no | "$bin/avdmanager" create avd --force --name filex --package "$image" > /dev/null || exit 1
"$ANDROID_HOME/emulator/emulator" -avd filex -no-window -no-audio -no-boot-anim -no-snapshot -gpu swiftshader_indirect -memory 3072 > emulator.log 2>&1 &
adb="$ANDROID_HOME/platform-tools/adb"
timeout 300 "$adb" wait-for-device shell 'while [ "$(getprop sys.boot_completed)" != 1 ]; do sleep 1; done' || { tail -20 emulator.log; exit 1; }
./gradlew --console=plain :app:connectedDebugAndroidTest
result=$?
"$adb" logcat -d -s FilexTest:I | sed -n 's/.*FilexTest: //p' | tail -45 | sed 's/^/::notice title=On Android::/'
if [ $result != 0 ]; then "$adb" logcat -d -s AndroidRuntime:E | tail -25 | sed 's/^/::error title=Crash::/'; fi
exit $result
