#!/bin/sh
# Rebuilds the test mods. Compiles against stub entrypoint interfaces that are left out of the jars.
set -e
cd "$(dirname "$0")"
out=$(mktemp -d)
trap 'rm -rf "$out"' EXIT
assets=../assets/phonesafe
mkdir -p "$out/stub/net/fabricmc/api" "$out/classes" "$out/addon" "$out/late" $assets
printf 'package net.fabricmc.api;\npublic interface ModInitializer { void onInitialize(); }\n' > "$out/stub/net/fabricmc/api/ModInitializer.java"
printf 'package net.fabricmc.api;\npublic interface ClientModInitializer { void onInitializeClient(); }\n' > "$out/stub/net/fabricmc/api/ClientModInitializer.java"
javac --release 17 -d "$out/stubc" "$out"/stub/net/fabricmc/api/*.java
javac --release 17 -cp "$out/stubc" -d "$out/classes" src/dev/javrock/crashtest/CrashTest.java
javac --release 17 -cp "$out/stubc" -d "$out/late" src/dev/javrock/crashtest/CrashLate.java
cat > "$out/classes/fabric.mod.json" <<'J'
{"schemaVersion":1,"id":"crashtest","version":"1.0.0","name":"Crash Test","environment":"*","entrypoints":{"main":["dev.javrock.crashtest.CrashTest"]},"depends":{"fabricloader":"*"}}
J
cat > "$out/addon/fabric.mod.json" <<'J'
{"schemaVersion":1,"id":"crashtestaddon","version":"1.0.0","name":"Crash Test Addon","environment":"*","depends":{"crashtest":"*"}}
J
cat > "$out/late/fabric.mod.json" <<'J'
{"schemaVersion":1,"id":"crashlate","version":"1.0.0","name":"Crash Late","environment":"client","entrypoints":{"client":["dev.javrock.crashtest.CrashLate"]},"depends":{"fabricloader":"*"}}
J
(cd "$out/classes" && jar --create --file "$OLDPWD/$assets/crashtest-1.0.0.jar" --no-manifest .)
(cd "$out/addon" && jar --create --file "$OLDPWD/$assets/crashtestaddon-1.0.0.jar" --no-manifest .)
(cd "$out/late" && jar --create --file "$OLDPWD/$assets/crashlate-1.0.0.jar" --no-manifest .)
# Six mods that each throw from their own entrypoint, for the cap on mods disabled across Plays.
for n in 1 2 3 4 5 6; do
  d="$out/cap$n"
  mkdir -p "$d/src/dev/javrock/capcrash$n"
  cat > "$d/src/dev/javrock/capcrash$n/CapCrash.java" <<J
package dev.javrock.capcrash$n;
public class CapCrash implements net.fabricmc.api.ModInitializer {
    @Override public void onInitialize() { throw new IllegalStateException("capcrash$n stops the game on purpose"); }
}
J
  javac --release 17 -cp "$out/stubc" -d "$d/classes" "$d/src/dev/javrock/capcrash$n/CapCrash.java"
  printf '{"schemaVersion":1,"id":"capcrash%s","version":"1.0.0","name":"Cap Crash %s","environment":"*","entrypoints":{"main":["dev.javrock.capcrash%s.CapCrash"]},"depends":{"fabricloader":"*"}}\n' $n $n $n > "$d/classes/fabric.mod.json"
  (cd "$d/classes" && jar --create --file "$OLDPWD/$assets/capcrash$n-1.0.0.jar" --no-manifest .)
done
