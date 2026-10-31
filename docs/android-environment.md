# Native Android test environment

Provisioned on 2026-11-01 on the local Linux x86_64 host. This is a machine-specific
handoff, not portable application configuration. No application, UI, Gradle,
platform SDK or build-tools files were changed by the test agent. No commit/push.

## JDK 21

Eclipse Temurin **21.0.13+9 LTS**, installed separately at
`/home/fallstop/.local/share/bushline/jdk21`. Both `java -version` and
`javac -version` passed. Android Studio's existing Java 25 JBR was untouched.

The release was resolved from the [official Adoptium API](https://api.adoptium.net/v3/assets/latest/21/hotspot?architecture=x64&image_type=jdk&os=linux&vendor=eclipse).
The archive passed SHA-256 verification against both that API's checksum and the
release checksum file, following [Adoptium's archive instructions](https://adoptium.net/installation/archives).
GPG signature verification was not performed.

SHA-256: `d7f5d5cf865a2902b70ff549b97586a7d3f234e016f041ab447ea740c7d66d1c`

Exact installation commands (run once; the destination must not already exist):

```sh
set -e
mkdir -p /home/fallstop/.local/share/bushline/downloads
cd /home/fallstop/.local/share/bushline/downloads
curl --fail --location --silent --show-error \
  'https://api.adoptium.net/v3/assets/latest/21/hotspot?architecture=x64&image_type=jdk&os=linux&vendor=eclipse' \
  -o temurin21-metadata.json
curl --fail --location --silent --show-error \
  'https://github.com/adoptium/temurin21-binaries/releases/download/jdk-21.0.13%2B9/OpenJDK21U-jdk_x64_linux_hotspot_21.0.13_9.tar.gz' \
  -o OpenJDK21U-jdk_x64_linux_hotspot_21.0.13_9.tar.gz
curl --fail --location --silent --show-error \
  'https://github.com/adoptium/temurin21-binaries/releases/download/jdk-21.0.13%2B9/OpenJDK21U-jdk_x64_linux_hotspot_21.0.13_9.tar.gz.sha256.txt' \
  -o OpenJDK21U-jdk_x64_linux_hotspot_21.0.13_9.tar.gz.sha256.txt
sha256sum -c OpenJDK21U-jdk_x64_linux_hotspot_21.0.13_9.tar.gz.sha256.txt
printf '%s  %s\n' \
  d7f5d5cf865a2902b70ff549b97586a7d3f234e016f041ab447ea740c7d66d1c \
  OpenJDK21U-jdk_x64_linux_hotspot_21.0.13_9.tar.gz | sha256sum -c -
test ! -e /home/fallstop/.local/share/bushline/jdk21
mkdir /home/fallstop/.local/share/bushline/jdk21
tar -xzf OpenJDK21U-jdk_x64_linux_hotspot_21.0.13_9.tar.gz \
  --strip-components=1 -C /home/fallstop/.local/share/bushline/jdk21
/home/fallstop/.local/share/bushline/jdk21/bin/java -version
/home/fallstop/.local/share/bushline/jdk21/bin/javac -version
```

## Shell environment for builds and SDK commands

Use these exports in each build shell; shell profiles were not edited:

```sh
export JAVA_HOME=/home/fallstop/.local/share/bushline/jdk21
export ANDROID_HOME=/home/fallstop/Android/Sdk
export ANDROID_SDK_ROOT="$ANDROID_HOME"
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/cmdline-tools/latest/bin:$ANDROID_HOME/platform-tools:$PATH"
```

## Device discovery repair

Initial `device_list({})` returned `devices: []`, with host `local` marked ready
but detail: ``[android-utils] Failed to run `avdmanager list avd`:``.
Running that SDK command directly revealed:

```text
ERROR: JAVA_HOME is not set and no 'java' command could be found in your PATH.
Please set the JAVA_HOME variable in your environment to match the
location of your Java installation.
```

The running device hub had no `JAVA_HOME`, but its existing `PATH` included
`/home/fallstop/.local/bin`. A new symlink makes Java available without restarting
the hub, changing system packages, editing SDK tools or replacing another JDK:

```sh
test ! -e /home/fallstop/.local/bin/java
test ! -L /home/fallstop/.local/bin/java
ln -s /home/fallstop/.local/share/bushline/jdk21/bin/java \
  /home/fallstop/.local/bin/java
/home/fallstop/Android/Sdk/cmdline-tools/latest/bin/avdmanager list avd
```

The last command then succeeded. The symlink is user-wide: programs searching
the same `PATH` can now find Java 21. To undo just this repair, first verify
`readlink /home/fallstop/.local/bin/java` still points to the JDK above, then run
`rm /home/fallstop/.local/bin/java`. Discovery would again require Java through
the hub's environment. No `/usr/bin` links or system alternatives were changed.

## System image and AVD

Installed `system-images;android-36;google_apis;x86_64`, revision **7**, Android
16.0 / API 36, extension 17. The downloaded Google archive was
`https://dl.google.com/android/repository/sys-img/google_apis/x86_64-36_r07.zip`.
Installation exited successfully, and the installed `source.properties` confirms
the version. Existing emulator 37.2.12 satisfies the image's minimum 35.4.9.

Created exactly one AVD, **Bushline_Test**, using **Pixel 6a**: 1080 × 2400 pixels,
420 dpi (about 411 × 914 dp), portrait, 4 virtual CPU cores, 3072 MiB RAM,
GPU enabled in auto mode, keyboard input enabled, and a 512 MiB SD card.
The default writable data partition is 10 GB. This is an emulator test target,
not a basis for hardware performance or battery claims.

AVD files:

- `/home/fallstop/.android/avd/Bushline_Test.ini`
- `/home/fallstop/.android/avd/Bushline_Test.avd/config.ini`

Only this system image was requested from the stable channel:

```sh
sdkmanager --sdk_root="$ANDROID_HOME" --channel=0 \
  'system-images;android-36;google_apis;x86_64'
test ! -e /home/fallstop/.android/avd/Bushline_Test.ini
test ! -e /home/fallstop/.android/avd/Bushline_Test.avd
printf 'no\n' | avdmanager create avd --name Bushline_Test \
  --package 'system-images;android-36;google_apis;x86_64' \
  --device pixel_6a --sdcard 512M
```

The AVD was configured before boot with this exact script:

```sh
node <<'JS'
const fs = require('fs');
const path = '/home/fallstop/.android/avd/Bushline_Test.avd/config.ini';
const settings = {
  'avd.id': 'Bushline_Test',
  'avd.name': 'Bushline_Test',
  'hw.ramSize': '3072',
  'hw.cpu.ncore': '4',
  'hw.gpu.enabled': 'yes',
  'hw.gpu.mode': 'auto',
  'hw.keyboard': 'yes',
};
const lines = fs.readFileSync(path, 'utf8').trimEnd().split('\n');
for (const [key, value] of Object.entries(settings)) {
  const index = lines.findIndex(line => line.startsWith(key + '='));
  if (index === -1) lines.push(`${key}=${value}`);
  else lines[index] = `${key}=${value}`;
}
fs.writeFileSync(path, lines.join('\n') + '\n');
JS
avdmanager list avd
```

The existing SDK command-line tools are version 23. Their `sdkmanager` is a
compatibility wrapper that downloads/delegates to Google's Android CLI and
prints a deprecation warning. Its list output uses slash-separated package IDs;
it still accepts semicolon-separated installation IDs. No bulk SDK update was
requested. Platform/build-tool installs remain the native implementation agent's
responsibility.

## Device-tool handoff

Java repair fixed discovery: `device_list({})` returned `Bushline_Test` on
`local` without a host error. Then
`device_open({"hostId":"local","deviceId":"Bushline_Test"})` successfully
booted the emulator and reported it shown in the Device panel.

| Field | Value |
| --- | --- |
| Host ID | `local` |
| AVD ID before boot | `Bushline_Test` |
| Device ID / serial after boot | `emulator-5554` |
| OS | Android 16.0 |
| Device session | `t3-b06d27a9844dc2a9395793c5` |
| Hub version | `0.19.0-canary-20261023-1357114` |
| Agent-device version | `0.21.31` (installed automatically by device tools) |

Exact command returned by `device_open` for this thread:

```text
/home/fallstop/.codeslop/userdata/device/targets/t3-b06d27a9844dc2a9395793c5/agent-device
```

It is already bound to the device/session; no extra targeting flags are needed.
Its returned target metadata was:

```text
--platform android --serial emulator-5554
--config /home/fallstop/.codeslop/userdata/device/hosts/25bf8e1a2393f1108d37029b.json
--session t3-b06d27a9844dc2a9395793c5
```

**Blocker: device screenshot transport.**
`device_screenshot({"hostId":"local","deviceId":"emulator-5554"})` returned:

```text
Device screenshot failed: Could not communicate with device support. Try refreshing devices.
```

Followed its advice once with `device_list({"hostId":"local"})`. That confirmed
host `ready`, agent installed/running, `Bushline_Test` booted, and
`open: [{"hostId":"local","deviceId":"emulator-5554"}]`. Retrying the same
screenshot call produced the same error. Device interaction stopped as instructed;
no alternate screenshot mechanism, direct hub call, session takeover, app launch,
or UI automation was attempted. The booted emulator was left open for handoff.
Its screen, launcher readiness and app behavior are **not visually verified**.

The parent must open the device in its own thread with `device_open` and use
that call's returned command, rather than reusing this thread's session. Resolve
the screenshot/device-support problem before visual app validation. Use
`device_screenshot` to inspect, and the exact returned command for every UI action.
Run `<returned-command> open <package-id>` before snapshots or input. If the
command disappears after closure/restart, call `device_open` again. Do not use
shell `emulator`, `adb` UI automation or another thread's session.

KVM is available at `/dev/kvm`. All booting was through `device_open`; no emulator
was launched from the shell. No APK was installed, no test app was launched, and
no build or application test was run. Those remain with the native/parent agent.
