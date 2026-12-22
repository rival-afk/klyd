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

<!-- SPANNERCG_START -->
## SpannerCG

In repositories indexed by SpannerCG (a `.spannercg/` directory exists at the repo root), reach for it BEFORE grep/find or reading files when you need to understand or locate code:

- **MCP tool** (when available): `spannercg_explore` answers most code questions in one call — the relevant symbols' verbatim source plus the call paths between them, including dynamic-dispatch hops grep can't follow. Name a file or symbol in the query to read its current line-numbered source. If it's listed but deferred, load it by name via tool search.
- **Shell** (always works): `spannercg explore "<symbol names or question>"` prints the same output.

If there is no `.spannercg/` directory, skip SpannerCG entirely — indexing is the user's decision.
<!-- SPANNERCG_END -->
