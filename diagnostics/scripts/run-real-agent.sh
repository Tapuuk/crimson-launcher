#!/usr/bin/env bash
# Runs the real stats-agent.jar against the on-device listener of AgentSocketOnDeviceTest.realAgentJar.
# The test APK must be installed (./gradlew :diagnostics:installDebugAndroidTest).
#
#   ANDROID_SERIAL=emulator-5556 run-real-agent.sh device <jre dir on device> <java major>
#       Runs one of the engine's Android JREs on the emulator, e.g. /data/local/tmp/pl-diag-jre/8.
#       Java 25 also needs libc++_shared.so from the NDK in <jre>/lib.
#   ANDROID_SERIAL=emulator-5554 run-real-agent.sh host [path/to/java]
#       Runs a host JVM and reaches the device through adb forward.
set -euo pipefail
here="$(cd "$(dirname "$0")/.." && pwd)"
mode="${1:?host or device}"
jar="$here/agent/build/libs/stats-agent.jar"
work="$(mktemp -d)"
hostport=""
devtmp=/data/local/tmp/pl-diag-agent
cleanup() {
  rm -rf "$work"
  [ -n "$hostport" ] && adb forward --remove "tcp:$hostport" 2>/dev/null || true
  [ "$mode" = device ] && adb shell rm -rf "$devtmp" || true
}
trap cleanup EXIT

cat > "$work/Idle.java" <<'JAVA'
public class Idle {
    public static void main(String[] a) throws Exception {
        java.util.List<byte[]> junk = new java.util.ArrayList<byte[]>();
        for (int i = 0; i < 80; i++) { junk.add(new byte[1 << 20]); if (junk.size() > 16) junk.clear(); Thread.sleep(50); }
    }
}
JAVA
"${JAVA_HOME:?set JAVA_HOME}/bin/javac" --release 8 -d "$work" "$work/Idle.java" 2>/dev/null

since="$(adb shell date +'%m-%d\ %H:%M:%S.000' | tr -d '\r')"
adb shell am instrument -w -e realAgent true \
  -e class com.phonelauncher.diagnostics.AgentSocketOnDeviceTest#realAgentJar \
  com.phonelauncher.diagnostics.test/androidx.test.runner.AndroidJUnitRunner > "$work/instrument.txt" &
inst=$!

line=""
for _ in $(seq 1 60); do
  line="$(adb logcat -d -T "$since" -s PLDiagTest:I | grep -o 'AGENT_PORT=[0-9]* AGENT_TOKEN=[a-z]*' | tail -1 || true)"
  [ -n "$line" ] && break
  sleep 0.5
done
[ -n "$line" ] || { echo "device listener did not start"; exit 1; }
devport="${line#AGENT_PORT=}"; devport="${devport%% *}"; token="${line##*AGENT_TOKEN=}"

if [ "$mode" = host ]; then
  java="${2:-$JAVA_HOME/bin/java}"
  hostport="$(adb forward tcp:0 "tcp:$devport")"
  "$java" -javaagent:"$jar"=port="$hostport",token="$token" -cp "$work" Idle
else
  jre="${2:?jre dir on device}"; major="${3:?java major}"
  adb shell mkdir -p "$devtmp"
  adb push -q "$jar" "$work/Idle.class" "$devtmp/"
  if [ "$major" -le 8 ]; then
    libs="$jre/lib/aarch64:$jre/lib/aarch64/server:$jre/lib/aarch64/jli"
    gc="-Xloggc:$devtmp/gc.log -XX:+PrintGCDetails"
  else
    libs="$jre/lib:$jre/lib/server"
    gc="-Xlog:gc*:file=$devtmp/gc.log:uptime,level,tags"
  fi
  adb shell "LD_LIBRARY_PATH=$libs $jre/bin/java -javaagent:$devtmp/stats-agent.jar=port=$devport,token=$token $gc -cp $devtmp Idle" 2>&1 \
    | grep -v "unused DT entry\|No monotonic clock" || true
  echo "gc.log: $(adb shell wc -l < /dev/null "$devtmp/gc.log" 2>/dev/null | tr -d '\r') ; first line: $(adb shell head -1 "$devtmp/gc.log" | tr -d '\r')"
fi
wait "$inst"
grep -E "OK|FAIL|Error" "$work/instrument.txt" || cat "$work/instrument.txt"
adb logcat -d -T "$since" -s PLDiagTest:I | grep 'real agent' || true
grep -q "OK (1 test)" "$work/instrument.txt"
