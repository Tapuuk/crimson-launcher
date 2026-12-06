
# CodeText looks these up by name on R.string.
-keepclassmembers class com.phonelauncher.app.R$string {
    public static int reason_*;
    public static int crash_*;
}

# Navigation finds the enum type of a route argument, like ModDetailRoute.source, by its class name.
-keepnames enum com.phonelauncher.**
