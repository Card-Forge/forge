Forge's Android app is built with Maven, so Android Studio cannot build it. Build the APK from the command line, then attach IntelliJ's debugger to the running app.

## Prerequisites

1. JDK 17.
2. Android SDK with Platform 35, Build-Tools 35.0.0 and Platform-Tools (`adb`).
3. Forge's fork of android-maven-plugin, which is not on Maven Central. Download it into your local Maven repository:
    ```
    mkdir -p ~/.m2/repository/com/simpligility/maven/plugins/android-maven-plugin/4.6.2
    cd ~/.m2/repository/com/simpligility/maven/plugins/android-maven-plugin/4.6.2
    curl -L -O https://github.com/Card-Forge/android-maven-plugin/releases/download/4.6.2/android-maven-plugin-4.6.2.jar
    curl -L -O https://github.com/Card-Forge/android-maven-plugin/releases/download/4.6.2/android-maven-plugin-4.6.2.pom
    ```
4. IntelliJ with the Android plugin.
5. An Android emulator, or a device with USB debugging turned on.

## Build a debuggable APK

Run this from the project root. Replace the SDK path with your own.

```
mvn -pl forge-gui-android -am clean verify -P android-test-build -DskipTests "-Dandroid.sdk.path=/path/to/Android/Sdk" "-Dandroid.aaptExtraArgs=--debug-mode"
```

`android-test-build` is the profile the CI test build uses. `--debug-mode` marks the APK as debuggable. A debugger cannot attach to an APK built without it.

Keep `clean` in the command. The signing step fails if an APK from an earlier build is still in `forge-gui-android/target/`.

The build writes `forge-gui-android/target/forge-android-<version>-aligned-debugSigned.apk`.

## Attach the debugger

1. Start the emulator, or connect your device.
2. Install the APK:
    ```
    adb install -r forge-gui-android/target/forge-android-<version>-aligned-debugSigned.apk
    ```
3. Start Forge so that it waits for a debugger:
    ```
    adb shell am start -D -n forge.app/.Launcher
    ```
    The emulator shows "Waiting For Debugger". Leave out `-D` to start Forge normally and attach later.
4. In IntelliJ, press Ctrl+Shift+A, type `attach android` and choose "Attach Debugger to Android Process".
5. Pick `forge.app` from the list. Tick "Show all processes" if it is not listed.

Forge continues once the debugger attaches. Breakpoints and stepping work. Local variables show without their names, because the build removes them.
