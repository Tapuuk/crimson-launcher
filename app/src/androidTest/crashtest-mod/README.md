Small Fabric mods for the phone-safe live tests. `crashtest` throws from its main entrypoint; `crashtestaddon` has no
code and needs `crashtest`. `crashlate` throws an Error on the render thread a few seconds after the 1.20.1 title
screen shows. `capcrash1` to `capcrash6` each throw from their own entrypoint. `build.sh` rebuilds the jars into
`../assets/phonesafe/`.
