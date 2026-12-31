# Shared by the Linux dashboard and installer smoke tests.
cleanup_smoke_home() {
  local dir=${1:?missing temporary home} delay
  # The document portal may still be unmounting after the session bus exits.
  # Never walk into its FUSE mount or silently leave a leaked test directory.
  for delay in 0.1 0.2 0.5 1 2 3; do
    if ! mountpoint -q "$dir/runtime/doc" &&
       rm -rf --one-file-system -- "$dir" 2>/dev/null; then
      return 0
    fi
    sleep "$delay"
  done
  if mountpoint -q "$dir/runtime/doc"; then
    echo "Document portal still mounted at $dir/runtime/doc" >&2
    return 1
  fi
  rm -rf --one-file-system -- "$dir"
}
