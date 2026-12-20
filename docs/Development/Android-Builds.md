Forge's Android app is built with Maven, so Android Studio cannot build it. Build it from the command line.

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

## Release builds

In order to build and sign the android release, you will need the `forge.keystore` file (which is not present in the repository).  This file will need to be placed in the `forge-gui-android` folder.  This file should **never** be committed to the repository.

In preparation for the android release, update the version recorded in the following files:

```
forge-gui-android/pom.xml
forge-gui-ios/pom.xml
forge-gui-mobile/src/forge/Forge.java
```

In the first two, you're looking for `alpha-version` (~line 10 in both files) and setting the string accordingly.
In the last one, you're looking for the declaration of `CURRENT_VERSION` (~line 37) and setting it to the same value as the previous two files.

Commit the changes to these three files to the repository with an appropriately descriptive commit message.

A script such as the following will compile and sign the android build:

```
export ANDROID_HOME=/opt/android-sdk/
export _JAVA_OPTIONS="-Xmx2g"
mvn -U -B clean \\
    -P android-release-build,android-release-sign \\
    install \\
    -Dsign.keystore=forge.keystore \\
    -Dsign.alias=Forge \\
    -Dsign.storepass=${FORGE_STOREPASS} \\
    -Dsign.keypass=${FORGE_KEYPASS}
```

Once the above build has successfully completed and passed any desired testing, the following will build, sign, and publish the build:

```
export ANDROID_HOME=/opt/android-sdk/
export _JAVA_OPTIONS="-Xmx2g"
mvn -U -B clean \\
    -P android-release-build,android-release-sign,android-release-upload \\
    install \\
    -Dsign.keystore=forge.keystore \\
    -Dsign.alias=Forge \\
    -Dsign.storepass=${FORGE_STOREPASS} \\
    -Dsign.keypass=${FORGE_KEYPASS} \\
    -Dcardforge.user=${FORGE_FTP_USER} \\
    -Dcardforge.pass=${FORGE_FTP_PASS}
```

## Debug builds

Build a debuggable APK, then attach IntelliJ's debugger to the running app. This also needs:

1. IntelliJ with the Android plugin.
2. An Android emulator, or a device with USB debugging turned on.

### Build a debuggable APK

Run this from the project root. Replace the SDK path with your own.

```
mvn -pl forge-gui-android -am clean verify -P android-test-build -DskipTests "-Dandroid.sdk.path=/path/to/Android/Sdk" "-Dandroid.aaptExtraArgs=--debug-mode"
```

`android-test-build` is the profile the CI test build uses. `--debug-mode` marks the APK as debuggable. A debugger cannot attach to an APK built without it.

Keep `clean` in the command. The signing step fails if an APK from an earlier build is still in `forge-gui-android/target/`.

The build writes `forge-gui-android/target/forge-android-<version>-aligned-debugSigned.apk`.

### Attach the debugger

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
