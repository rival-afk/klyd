# AGENTS.md — Klyd

## Hosts

- **`rsh phone` is a server, not a test phone.** It is a remote SSH host used for
  infrastructure/experiments. Do **not** use it for UI testing, touchscreen
  automation, screenshots, or as the target device for installs.
- The test device is the local `dev` device (the one this workspace runs on).
  Install builds there with **Shizuku / `rish`**, for example:

  ```sh
  RISH_APPLICATION_ID=com.termux rish -c \
    'cp /sdcard/Download/klyd-<version>.apk /data/local/tmp/klyd.apk &&
     pm install -r -d /data/local/tmp/klyd.apk'
  ```

- Builds and releases happen **only on `rsh debian`**:

  ```sh
  cd /root/klyd && ./make.sh deb   # patch
  cd /root/klyd && ./make.sh min   # minor
  cd /root/klyd && ./make.sh maj   # major
  ```

  Running `./make.sh` without an argument must refuse.

## Rules

- Never use `input keyevent 26` to wake the screen; use `input keyevent 224`.
- Do not use `rsh phone` for testing. It is infrastructure, not a device under test.
- Keep the `rsh phone` sshd log bounded. `~/.ssh/rc` for `u0_a165` truncates
  `/data/adb/ssh/sshd.log` to the last 1 MB when it exceeds 10 MB, so the limit
  is enforced on every login; `/data/adb/service.d/ssh-log-limit.sh` enforces
  the same limit continuously after boot.
