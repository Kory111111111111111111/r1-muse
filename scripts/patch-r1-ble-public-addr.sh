#!/usr/bin/env bash
# Reproducibly patch a Rabbit R1 Android GSI system image in userspace (no sudo, no loop mounts)
# to advertise a stable public BLE address (`bluetooth.core.gap.le.privacy.enabled=false`).
set -euo pipefail

export PATH="/usr/sbin:/sbin:$PATH"

DEFAULT_GSI_URL="https://downloads.sourceforge.net/project/andyyan-gsi/lineage-21-td/lineage-21.0-20250621-UNOFFICIAL-arm64_bgN-signed.img.gz"
DEFAULT_GSI_SHA256="2ad81102b6902737c182d791f0f88c0c1e31aa11e7f7d0c3e3864c49b04a4aa6"
PROP_KEY="bluetooth.core.gap.le.privacy.enabled"
PROP_VAL="false"

MODE=""
INPUT_PATH=""
DOWNLOAD_URL=""
EXPECTED_SHA256=""
OUTPUT_PATH=""
WORK_DIR="/tmp/r1-ble-patch"
DO_FLASH=0
EXPECTED_SLOT=""
ASSUME_YES=0
KEEP_TMP=0

TMP_DIR=""
cleanup() {
  if [[ -n "$TMP_DIR" && -d "$TMP_DIR" && "$KEEP_TMP" -eq 0 ]]; then
    rm -rf "$TMP_DIR"
  fi
}
trap cleanup EXIT

usage() {
  cat <<'EOF'
Usage: patch-r1-ble-public-addr.sh <source> [options]

Sources (pick exactly one):
  --input <path>        Patch a local .img, .img.gz, or .img.xz (original is left untouched)
  --download            Download and verify the tested LineageOS 21 GSI from docs/install-android.md
  --url <url>           Download a custom .img, .img.gz, or .img.xz from <url>
  --pull-from-device    Pull active system_<slot> from a USB-connected R1 (requires ADB root)

Options:
  --sha256 <hex>        Expected SHA-256 of the downloaded archive/image (for --url)
  --output <path>       Output path for the patched raw .img (default: <work-dir>/system-ble-public.img)
  --work-dir <dir>      Directory for downloads/backups (default: /tmp/r1-ble-patch)
  --flash               Reboot R1 into fastbootd, verify active slot, flash system_<slot>, and verify boot
  --expected-slot <a|b> Refuse --flash unless active slot matches a or b
  --yes                 Skip confirmation prompt before --flash
  --keep-tmp            Keep intermediate working files in <work-dir>
  -h, --help            Show this help message

Examples:
  # 1) Patch and verify a local GSI without touching the device:
  ./scripts/patch-r1-ble-public-addr.sh --input ~/Downloads/lineage.img.gz

  # 2) Download the tested LineageOS 21 GSI, patch it, and inspect output before flashing:
  ./scripts/patch-r1-ble-public-addr.sh --download --work-dir ~/r1-ble-work

  # 3) Pull active system_<slot> from R1, patch it, keep a verified rollback backup, and flash:
  ./scripts/patch-r1-ble-public-addr.sh --pull-from-device --work-dir ~/r1-ble-backup --flash
EOF
}

die() {
  echo "ERROR: $*" >&2
  exit 1
}

require_cmd() {
  local c
  for c in "$@"; do
    command -v "$c" >/dev/null 2>&1 || die "Missing required command: $c"
  done
}

sha256_file() {
  if command -v sha256sum >/dev/null 2>&1; then
    sha256sum "$1" | awk '{print $1}'
  elif command -v shasum >/dev/null 2>&1; then
    shasum -a 256 "$1" | awk '{print $1}'
  else
    die "Missing sha256sum or shasum"
  fi
}

write_sha256_sidecar() {
  local target="$1"
  local dir base digest
  dir=$(cd "$(dirname "$target")" && pwd)
  base=$(basename "$target")
  digest=$(sha256_file "$target")
  printf '%s  %s\n' "$digest" "$base" > "$dir/$base.sha256"
  echo "Wrote SHA-256: $dir/$base.sha256 ($digest)"
}

strip_cr() {
  printf '%s' "$1" | tr -d '\r'
}

set_mode() {
  if [[ -n "$MODE" ]]; then
    die "Specify only one source mode (--input, --download, --url, or --pull-from-device)"
  fi
  MODE="$1"
}

while [[ $# -gt 0 ]]; do
  case "$1" in
    --input)
      [[ $# -ge 2 ]] || die "--input requires a path"
      set_mode "input"
      INPUT_PATH="$2"
      shift 2
      ;;
    --download)
      set_mode "download"
      DOWNLOAD_URL="$DEFAULT_GSI_URL"
      EXPECTED_SHA256="$DEFAULT_GSI_SHA256"
      shift
      ;;
    --url)
      [[ $# -ge 2 ]] || die "--url requires a URL"
      set_mode "url"
      DOWNLOAD_URL="$2"
      shift 2
      ;;
    --sha256)
      [[ $# -ge 2 ]] || die "--sha256 requires a hex digest"
      EXPECTED_SHA256="$2"
      shift 2
      ;;
    --pull-from-device)
      set_mode "pull"
      shift
      ;;
    --output)
      [[ $# -ge 2 ]] || die "--output requires a path"
      OUTPUT_PATH="$2"
      shift 2
      ;;
    --work-dir)
      [[ $# -ge 2 ]] || die "--work-dir requires a directory path"
      WORK_DIR="$2"
      shift 2
      ;;
    --flash)
      DO_FLASH=1
      shift
      ;;
    --expected-slot)
      [[ $# -ge 2 ]] || die "--expected-slot requires 'a' or 'b'"
      [[ "$2" == "a" || "$2" == "b" ]] || die "--expected-slot must be 'a' or 'b'"
      EXPECTED_SLOT="$2"
      shift 2
      ;;
    --yes)
      ASSUME_YES=1
      shift
      ;;
    --keep-tmp)
      KEEP_TMP=1
      shift
      ;;
    -h|--help)
      usage
      exit 0
      ;;
    *)
      die "Unknown argument: $1 (use --help)"
      ;;
  esac
done

[[ -n "$MODE" ]] || { usage >&2; exit 2; }

require_cmd debugfs dumpe2fs e2fsck resize2fs truncate diff cmp stat awk grep sed wc
mkdir -p "$WORK_DIR"
WORK_DIR=$(cd "$WORK_DIR" && pwd)
TMP_DIR=$(mktemp -d "$WORK_DIR/tmp.XXXXXX")

if [[ -z "$OUTPUT_PATH" ]]; then
  OUTPUT_PATH="$WORK_DIR/system-ble-public.img"
else
  mkdir -p "$(dirname "$OUTPUT_PATH")"
  OUTPUT_PATH="$(cd "$(dirname "$OUTPUT_PATH")" && pwd)/$(basename "$OUTPUT_PATH")"
fi

ensure_single_adb_device() {
  require_cmd adb
  local count
  count=$(adb devices | awk 'NR>1 && $2=="device" {c++} END {print c+0}')
  [[ "$count" -eq 1 ]] || die "Expected exactly 1 connected ADB device in 'device' state (found $count)"
}

check_fastboot_single_device() {
  local count
  count=$(fastboot devices | awk 'NF>=2 {c++} END {print c+0}')
  [[ "$count" -eq 1 ]]
}

get_active_adb_slot() {
  local suffix
  suffix=$(strip_cr "$(adb shell getprop ro.boot.slot_suffix)")
  case "$suffix" in
    _a) printf 'a' ;;
    _b) printf 'b' ;;
    *) die "Unexpected ro.boot.slot_suffix: '$suffix'" ;;
  esac
}

check_main_headroom_if_connected() {
  local img_size="$1" slot="$2"
  local lp max_bytes prod_sec vend_sec used_other avail
  lp=$(adb shell lpdump 2>/dev/null | tr -d '\r' || true)
  [[ -n "$lp" ]] || return 0
  max_bytes=$(printf '%s\n' "$lp" | awk -v g="main_${slot}" '
    $1=="Name:" && $2==g {found=1; next}
    found && $1=="Maximum" && $2=="size:" {print $3; exit}
  ')
  [[ "$max_bytes" =~ ^[0-9]+$ && "$max_bytes" -gt 0 ]] || return 0
  prod_sec=$(printf '%s\n' "$lp" | awk -v p="product_${slot}" '$2==p {s+=$5} END {print s+0}')
  vend_sec=$(printf '%s\n' "$lp" | awk -v p="vendor_${slot}" '$2==p {s+=$5} END {print s+0}')
  if [[ "$prod_sec" -eq 0 && "$vend_sec" -eq 0 ]]; then
    # Fallback parse from partition extents if super layout wasn't matched.
    prod_sec=$(printf '%s\n' "$lp" | awk -v p="product_${slot}" '
      $1=="Name:" && $2==p {in_p=1; next}
      in_p && $1=="Name:" {in_p=0}
      in_p && $2==".." {s += ($3 - $1 + 1)}
      END {print s+0}
    ')
    vend_sec=$(printf '%s\n' "$lp" | awk -v p="vendor_${slot}" '
      $1=="Name:" && $2==p {in_p=1; next}
      in_p && $1=="Name:" {in_p=0}
      in_p && $2==".." {s += ($3 - $1 + 1)}
      END {print s+0}
    ')
  fi
  used_other=$(( (prod_sec + vend_sec) * 512 ))
  avail=$(( max_bytes - used_other ))
  echo "Dynamic partition headroom on main_${slot}: need ${img_size} bytes, available ${avail} bytes"
  [[ "$img_size" -le "$avail" ]] || die "Patched image (${img_size} bytes) exceeds main_${slot} headroom (${avail} bytes)"
}

SOURCE_RAW_IMG=""
ROLLBACK_IMG=""
ADB_SLOT=""

case "$MODE" in
  input)
    [[ -f "$INPUT_PATH" ]] || die "Input file not found: $INPUT_PATH"
    ROLLBACK_IMG="$INPUT_PATH"
    case "$INPUT_PATH" in
      *.gz)
        require_cmd gzip
        echo "Verifying gzip integrity..."
        gzip -t "$INPUT_PATH"
        SOURCE_RAW_IMG="$TMP_DIR/source.img"
        echo "Decompressing $INPUT_PATH -> $SOURCE_RAW_IMG..."
        gzip -dc "$INPUT_PATH" > "$SOURCE_RAW_IMG"
        ;;
      *.xz)
        require_cmd xz
        echo "Verifying xz integrity..."
        xz -t "$INPUT_PATH"
        SOURCE_RAW_IMG="$TMP_DIR/source.img"
        echo "Decompressing $INPUT_PATH -> $SOURCE_RAW_IMG..."
        xz -dc "$INPUT_PATH" > "$SOURCE_RAW_IMG"
        ;;
      *)
        SOURCE_RAW_IMG="$INPUT_PATH"
        ;;
    esac
    ;;
  download|url)
    require_cmd curl
    local_dl="$WORK_DIR/downloaded-system.img"
    case "$DOWNLOAD_URL" in
      *.img.gz*|*.gz) local_dl="$WORK_DIR/downloaded-system.img.gz" ;;
      *.img.xz*|*.xz) local_dl="$WORK_DIR/downloaded-system.img.xz" ;;
    esac
    echo "Downloading GSI from $DOWNLOAD_URL..."
    curl -fL --retry 2 -o "$local_dl" "$DOWNLOAD_URL"
    if [[ -n "$EXPECTED_SHA256" ]]; then
      got_sha=$(sha256_file "$local_dl")
      [[ "$got_sha" == "$EXPECTED_SHA256" ]] || die "SHA-256 mismatch on download: expected $EXPECTED_SHA256, got $got_sha"
      echo "Download SHA-256 verified ($got_sha)"
    else
      write_sha256_sidecar "$local_dl"
    fi
    ROLLBACK_IMG="$local_dl"
    case "$local_dl" in
      *.gz)
        require_cmd gzip
        gzip -t "$local_dl"
        SOURCE_RAW_IMG="$WORK_DIR/downloaded-system.img"
        echo "Decompressing to $SOURCE_RAW_IMG..."
        gzip -dc "$local_dl" > "$SOURCE_RAW_IMG"
        ROLLBACK_IMG="$SOURCE_RAW_IMG"
        ;;
      *.xz)
        require_cmd xz
        xz -t "$local_dl"
        SOURCE_RAW_IMG="$WORK_DIR/downloaded-system.img"
        echo "Decompressing to $SOURCE_RAW_IMG..."
        xz -dc "$local_dl" > "$SOURCE_RAW_IMG"
        ROLLBACK_IMG="$SOURCE_RAW_IMG"
        ;;
      *)
        SOURCE_RAW_IMG="$local_dl"
        ;;
    esac
    ;;
  pull)
    ensure_single_adb_device
    ADB_SLOT=$(get_active_adb_slot)
    if [[ -n "$EXPECTED_SLOT" && "$ADB_SLOT" != "$EXPECTED_SLOT" ]]; then
      die "Active R1 slot is '$ADB_SLOT', expected '$EXPECTED_SLOT'"
    fi
    echo "Elevating ADB to root to pull /dev/block/mapper/system_${ADB_SLOT}..."
    adb root >/dev/null
    adb wait-for-device
    uid=$(strip_cr "$(adb shell id -u)")
    [[ "$uid" == "0" ]] || die "ADB root failed (uid=$uid). Enable 'Rooted debugging' or use --input/--download."
    dev_bytes=$(strip_cr "$(adb shell "blockdev --getsize64 /dev/block/mapper/system_${ADB_SLOT}")")
    [[ "$dev_bytes" =~ ^[0-9]+$ && "$dev_bytes" -gt 0 ]] || die "Could not read block device size"
    echo "Computing on-device SHA-256 for system_${ADB_SLOT} (${dev_bytes} bytes)..."
    dev_sha=$(strip_cr "$(adb shell "sha256sum /dev/block/mapper/system_${ADB_SLOT}" | awk '{print $1}')")
    [[ "$dev_sha" =~ ^[0-9a-f]{64}$ ]] || die "Could not compute device SHA-256"
    ROLLBACK_IMG="$WORK_DIR/r1-system-${ADB_SLOT}-orig.img"
    echo "Pulling system_${ADB_SLOT} -> $ROLLBACK_IMG..."
    adb exec-out "dd if=/dev/block/mapper/system_${ADB_SLOT} bs=4M 2>/dev/null" > "$ROLLBACK_IMG"
    pulled_bytes=$(stat -c %s "$ROLLBACK_IMG")
    [[ "$pulled_bytes" == "$dev_bytes" ]] || die "Pulled size mismatch: expected $dev_bytes, got $pulled_bytes"
    pulled_sha=$(sha256_file "$ROLLBACK_IMG")
    [[ "$pulled_sha" == "$dev_sha" ]] || die "Pulled SHA-256 mismatch: device=$dev_sha, host=$pulled_sha"
    write_sha256_sidecar "$ROLLBACK_IMG"
    SOURCE_RAW_IMG="$ROLLBACK_IMG"
    ;;
esac

[[ -f "$SOURCE_RAW_IMG" ]] || die "Missing raw source image: $SOURCE_RAW_IMG"
[[ "$SOURCE_RAW_IMG" != "$OUTPUT_PATH" ]] || die "Refusing to overwrite input image ($OUTPUT_PATH)"

# Check filesystem type & /system/build.prop before copying 3 GB unnecessarily.
dumpe2fs -h "$SOURCE_RAW_IMG" >/dev/null 2>&1 || die "Source image is not a readable ext4 image (if sparse, run simg2img first)"

STAT_OUT="$TMP_DIR/stat.orig"
EA_OUT="$TMP_DIR/ea.orig"
SELINUX_ORIG="$TMP_DIR/build.prop.selinux.orig"
PROP_ORIG="$TMP_DIR/build.prop.orig"
PROP_NEW="$TMP_DIR/build.prop.new"
PROP_VERIFY="$TMP_DIR/build.prop.verify"
SELINUX_VERIFY="$TMP_DIR/build.prop.selinux.verify"

debugfs -R "stat /system/build.prop" "$SOURCE_RAW_IMG" > "$STAT_OUT" 2>/dev/null || die "Could not read /system/build.prop"
grep -q "Type: regular" "$STAT_OUT" || die "/system/build.prop was not found as a regular file in the image"

ORIG_MODE=$(sed -nE 's/.*Mode:[[:space:]]*0?([0-7]{3,4}).*/\1/p' "$STAT_OUT" | head -n1)
ORIG_UID=$(sed -nE 's/.*User:[[:space:]]*([0-9]+).*/\1/p' "$STAT_OUT" | head -n1)
ORIG_GID=$(sed -nE 's/.*Group:[[:space:]]*([0-9]+).*/\1/p' "$STAT_OUT" | head -n1)
[[ "$ORIG_MODE" =~ ^[0-7]{3,4}$ && "$ORIG_UID" =~ ^[0-9]+$ && "$ORIG_GID" =~ ^[0-9]+$ ]] || die "Could not parse mode/uid/gid for /system/build.prop"
ORIG_MODE=$(printf '%04o' "0$ORIG_MODE")

debugfs -R "ea_list /system/build.prop" "$SOURCE_RAW_IMG" > "$EA_OUT" 2>/dev/null
OTHER_EAS=$(awk '/^[[:space:]]+/ && $1 != "security.selinux" {print $1}' "$EA_OUT")
[[ -z "$OTHER_EAS" ]] || die "Unexpected extra xattrs on /system/build.prop: $OTHER_EAS"
grep -q "security.selinux" "$EA_OUT" || die "Missing security.selinux xattr on /system/build.prop"

debugfs -R "ea_get -f $SELINUX_ORIG /system/build.prop security.selinux" "$SOURCE_RAW_IMG" 2>/dev/null
[[ -s "$SELINUX_ORIG" ]] || die "Failed to extract security.selinux xattr"

debugfs -R "dump /system/build.prop $PROP_ORIG" "$SOURCE_RAW_IMG" 2>/dev/null
[[ -s "$PROP_ORIG" ]] || die "Failed to extract /system/build.prop"

if grep -q "^${PROP_KEY}=${PROP_VAL}\$" "$PROP_ORIG"; then
  echo "Notice: ${PROP_KEY}=${PROP_VAL} is already present in $SOURCE_RAW_IMG."
  cp "$SOURCE_RAW_IMG" "$OUTPUT_PATH"
  write_sha256_sidecar "$OUTPUT_PATH"
  exit 0
fi

if grep -q "^${PROP_KEY}=" "$PROP_ORIG"; then
  sed "s|^${PROP_KEY}=.*|${PROP_KEY}=${PROP_VAL}|" "$PROP_ORIG" > "$PROP_NEW"
else
  cp "$PROP_ORIG" "$PROP_NEW"
  printf '%s=%s\n' "$PROP_KEY" "$PROP_VAL" >> "$PROP_NEW"
fi

echo "Planned /system/build.prop diff:"
diff -u "$PROP_ORIG" "$PROP_NEW" || true

echo "Copying image to working output: $OUTPUT_PATH..."
cp "$SOURCE_RAW_IMG" "$OUTPUT_PATH"

FEATURES=$(dumpe2fs -h "$OUTPUT_PATH" 2>/dev/null | sed -nE 's/^Filesystem features:[[:space:]]*(.*)/\1/p')
if printf '%s\n' "$FEATURES" | grep -qw "shared_blocks"; then
  echo "Filesystem uses shared_blocks; growing by 256 MiB before unsharing..."
  truncate -s +268435456 "$OUTPUT_PATH"
  resize2fs "$OUTPUT_PATH"
  e2fsck -f -E unshare_blocks -y "$OUTPUT_PATH"
  FEATURES_AFTER=$(dumpe2fs -h "$OUTPUT_PATH" 2>/dev/null | sed -nE 's/^Filesystem features:[[:space:]]*(.*)/\1/p')
  if printf '%s\n' "$FEATURES_AFTER" | grep -qw "shared_blocks"; then
    die "shared_blocks feature is still present after unshare_blocks"
  fi
fi

echo "Updating /system/build.prop in $OUTPUT_PATH (mode=$ORIG_MODE uid=$ORIG_UID gid=$ORIG_GID)..."
debugfs -w -R "rm /system/build.prop" "$OUTPUT_PATH" >/dev/null
debugfs -w -R "write $PROP_NEW /system/build.prop" "$OUTPUT_PATH" >/dev/null
debugfs -w -R "set_inode_field /system/build.prop mode 010${ORIG_MODE}" "$OUTPUT_PATH" >/dev/null
debugfs -w -R "set_inode_field /system/build.prop uid ${ORIG_UID}" "$OUTPUT_PATH" >/dev/null
debugfs -w -R "set_inode_field /system/build.prop gid ${ORIG_GID}" "$OUTPUT_PATH" >/dev/null
debugfs -w -R "ea_set -f $SELINUX_ORIG /system/build.prop security.selinux" "$OUTPUT_PATH" >/dev/null

echo "Shrinking filesystem to compact size..."
resize2fs -M "$OUTPUT_PATH"

echo "Running strict pre-flash verification..."
e2fsck -fn "$OUTPUT_PATH"

STAT_VERIFY="$TMP_DIR/stat.verify"
debugfs -R "stat /system/build.prop" "$OUTPUT_PATH" > "$STAT_VERIFY" 2>/dev/null
VER_MODE=$(sed -nE 's/.*Mode:[[:space:]]*0?([0-7]{3,4}).*/\1/p' "$STAT_VERIFY" | head -n1)
VER_UID=$(sed -nE 's/.*User:[[:space:]]*([0-9]+).*/\1/p' "$STAT_VERIFY" | head -n1)
VER_GID=$(sed -nE 's/.*Group:[[:space:]]*([0-9]+).*/\1/p' "$STAT_VERIFY" | head -n1)
VER_MODE=$(printf '%04o' "0$VER_MODE")
[[ "$VER_MODE" == "$ORIG_MODE" && "$VER_UID" == "$ORIG_UID" && "$VER_GID" == "$ORIG_GID" ]] || \
  die "Inode metadata mismatch after patch (got $VER_MODE $VER_UID:$VER_GID, expected $ORIG_MODE $ORIG_UID:$ORIG_GID)"

debugfs -R "ea_get -f $SELINUX_VERIFY /system/build.prop security.selinux" "$OUTPUT_PATH" 2>/dev/null
cmp -s "$SELINUX_ORIG" "$SELINUX_VERIFY" || die "security.selinux xattr mismatch after patch"

debugfs -R "dump /system/build.prop $PROP_VERIFY" "$OUTPUT_PATH" 2>/dev/null
cmp -s "$PROP_NEW" "$PROP_VERIFY" || die "Verified /system/build.prop bytes differ from expected content"

FINAL_SIZE=$(stat -c %s "$OUTPUT_PATH")
(( FINAL_SIZE % 4096 == 0 )) || die "Final image size ($FINAL_SIZE) is not 4096-byte aligned"

write_sha256_sidecar "$OUTPUT_PATH"
echo "VERIFIED patched image: $OUTPUT_PATH (${FINAL_SIZE} bytes)"

if [[ "$DO_FLASH" -eq 0 ]]; then
  cat <<EOF

Dry patch complete (device was NOT flashed).
Rollback image kept at: $ROLLBACK_IMG

When ready to flash from Linux/WSL2:
  1) adb reboot fastboot
  2) Verify userspace fastbootd and active slot:
       fastboot getvar is-userspace    # must be yes
       fastboot getvar current-slot    # note 'a' or 'b'
  3) Flash ONLY the active system_<slot> partition (do NOT flash the other slot):
       fastboot flash system_<slot> "$OUTPUT_PATH"
       fastboot reboot
  4) Verify after boot:
       adb shell getprop ${PROP_KEY}   # must print false

Or re-run with --flash to automate steps 1-4 safely.
EOF
  exit 0
fi

require_cmd adb fastboot
ensure_single_adb_device
if [[ -z "$ADB_SLOT" ]]; then
  ADB_SLOT=$(get_active_adb_slot)
fi
if [[ -n "$EXPECTED_SLOT" && "$ADB_SLOT" != "$EXPECTED_SLOT" ]]; then
  die "Active R1 slot is '$ADB_SLOT', expected '$EXPECTED_SLOT'"
fi
check_main_headroom_if_connected "$FINAL_SIZE" "$ADB_SLOT"

if [[ "$ASSUME_YES" -eq 0 ]]; then
  read -r -p "Ready to reboot R1 into fastbootd and flash system_${ADB_SLOT} with $OUTPUT_PATH. Continue? [y/N] " REPLY
  [[ "$REPLY" =~ ^[Yy]$ ]] || die "Aborted before flashing."
fi

echo "Rebooting R1 into userspace fastbootd..."
adb reboot fastboot

WAIT_TRIES=0
until check_fastboot_single_device; do
  WAIT_TRIES=$((WAIT_TRIES + 1))
  [[ "$WAIT_TRIES" -le 30 ]] || die "Timed out waiting for R1 in fastbootd (check USB/udev permissions)"
  sleep 2
done

IS_USERSPACE=$(fastboot getvar is-userspace 2>&1 | awk -F': ' '/is-userspace:/ {print $2}' | tr -d '\r')
FB_SLOT=$(fastboot getvar current-slot 2>&1 | awk -F': ' '/current-slot:/ {print $2}' | tr -d '\r')
IS_LOGICAL=$(fastboot getvar "is-logical:system_${FB_SLOT}" 2>&1 | awk -F': ' '/is-logical:/ {print $2}' | tr -d '\r')

[[ "$IS_USERSPACE" == "yes" ]] || die "Device is not in userspace fastbootd (is-userspace='$IS_USERSPACE')"
[[ "$FB_SLOT" == "$ADB_SLOT" ]] || die "Fastboot current-slot ('$FB_SLOT') does not match pre-reboot slot ('$ADB_SLOT')"
[[ "$IS_LOGICAL" == "yes" ]] || die "system_${FB_SLOT} is not reported as a logical partition (is-logical='$IS_LOGICAL')"

if fastboot getvar partition-size:scratch >/dev/null 2>&1; then
  echo "Removing stale dynamic 'scratch' overlay partition..."
  fastboot delete-logical-partition scratch
fi

echo "Flashing system_${FB_SLOT}..."
fastboot flash "system_${FB_SLOT}" "$OUTPUT_PATH"
echo "Rebooting R1..."
fastboot reboot

echo "Waiting for ADB and Android boot completion..."
adb wait-for-device
BOOT_TRIES=0
until [[ "$(strip_cr "$(adb shell getprop sys.boot_completed 2>/dev/null || true)")" == "1" ]]; do
  BOOT_TRIES=$((BOOT_TRIES + 1))
  [[ "$BOOT_TRIES" -le 45 ]] || die "Timed out waiting for sys.boot_completed=1"
  sleep 2
done

PROP_AFTER=$(strip_cr "$(adb shell getprop "$PROP_KEY")")
[[ "$PROP_AFTER" == "$PROP_VAL" ]] || die "Post-boot check failed: $PROP_KEY='$PROP_AFTER' (expected '$PROP_VAL')"

cat <<EOF
SUCCESS: R1 booted on slot _${FB_SLOT} with ${PROP_KEY}=${PROP_AFTER}.
Rollback image saved at: $ROLLBACK_IMG
Remember to turn Rooted debugging OFF in Developer options if you enabled it for --pull-from-device.
EOF
