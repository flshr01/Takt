# Takt

Set a default profile for your phone and override it per app. Profiles control
thermals, GPU limits, KProfile and touch settings. Sleep saver can request a
power-saving KProfile when the screen is off.

Tested on PenguinOS 17.1 (POCO F6, Takt 2.5.1).

## ROM integration

Build Takt as a platform-signed system app on Android 16 or newer. It uses
the system UID and needs privileged permissions.

1. Clone this repo into `packages/apps/NotGameTurbo`.
2. Inherit `notgameturbo.mk` in your product makefile and include
   `BoardConfig.mk` in your device configuration.
3. Select your build target and run `m NotGameTurbo`.

The launcher and the optional **Settings → Battery** entry both open
`com.grewal.notgamemode/.GameModeActivity`.

## Device support

- Check the thermal and touch nodes, permissions and SELinux labels in your device tree.
- KProfile needs kernel support and access to `/sys/kernel/kprofiles/kp_mode`.
- GPU limits use Qualcomm BoostFramework.
- The touch test reports Android input events. The panel may scan faster.

**Danger** in Performance+ is limited to the POCO F6 (`peridot`). It can increase
heat and battery drain. It requires confirmation, at least 30% battery, no charger
and Battery Saver off. It pauses at 51 °C on the Xiaomi board sensor and can
resume at 48 °C. Sensor readings can lag.

## Tests

Use Linux, Bash, Python 3.9+, JDK 21 and Android SDK platform 35.
The unsigned test build also needs AAPT2, R8 and your ROM’s `framework-res.apk`.

```sh
python3 tests/kotlin.py --fetch
bash tests/run-all.sh
python3 tests/build.py --framework /path/to/framework-res.apk
```

## Credits

Developed by **flshr01**. Based on [NotGameTurbo](https://github.com/AxionAOSP-devices/android_packages_apps_NotGameTurbo/tree/28eb8e36c9bf3a18fd3478dbbc6f74c3df38a325)
by AdarshGrewal and contributors. Kenway’s PowerTools inspired the presets.
See [Apache 2.0](LICENSE) and the attribution notices in the source files.
