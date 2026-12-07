#!/usr/bin/env bash
# Token audit for android/app/src/main/java/com/syna/app/ui/next.
#
# Fails on:
#   - Color(0x...) outside ui/next/theme
#   - legacy coral/mint/cyan names anywhere outside theme
#   - Color.White / Color.Black / Color.Transparent outside theme
#   - Material controls (Button, TextField, Switch, ...) in the new kit
#   - MaterialTheme and ui.glass imports in the new kit
#
# Run from the repository root or from android/.
set -euo pipefail

script_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
root="$(cd "$script_dir/.." && pwd)"
src="$root/app/src/main/java/com/syna/app/ui/next"

if [[ ! -d "$src" ]]; then
  echo "audit: source root not found: $src" >&2
  exit 1
fi

fail=0
report() {
  echo "TOKEN AUDIT FAIL: $*" >&2
  fail=1
}

# Colour literals are legal only in theme/.
while IFS= read -r -d '' file; do
  case "$file" in
    */ui/next/theme/*) continue ;;
  esac
  rel="${file#"$root"/}"
  if grep -nE 'Color\(0x' "$file" >/dev/null; then
    report "colour literal in $rel"
  fi
  if grep -nE 'Glass(Coral|Mint|Cyan)' "$file" >/dev/null; then
    report "legacy accent name in $rel"
  fi
  if grep -nE 'Color\.(White|Black|Transparent)' "$file" >/dev/null; then
    report "raw white/black/transparent colour in $rel"
  fi
  if grep -nE 'MaterialTheme' "$file" >/dev/null; then
    report "MaterialTheme in $rel"
  fi
  if grep -nE 'com\.syna\.app\.ui\.glass' "$file" >/dev/null; then
    report "frozen v6 dependency in $rel"
  fi
  if grep -nE 'import androidx\.compose\.material3\.(Button|TextField|Switch|Checkbox|RadioButton|Chip|TabRow|NavigationBar|NavigationRail|ModalBottomSheet|BottomSheet|AlertDialog|DropdownMenu|Snackbar|Slider|Scaffold|Surface|IconButton|Card|ListItem|SegmentedButton|FloatingActionButton|OutlinedButton|TextButton|FilledTonalButton|TopAppBar)([.[:space:]]|$)' "$file" >/dev/null; then
    report "Material control import in $rel"
  fi
  if grep -nE 'import androidx\.compose\.material\.' "$file" | grep -vE 'import androidx\.compose\.material\.icons\.' >/dev/null; then
    report "Material (non-icons) import in $rel"
  fi
done < <(find "$src" -name '*.kt' -print0)

if [[ "$fail" -ne 0 ]]; then
  exit 1
fi

count="$(find "$src" -name '*.kt' | wc -l | tr -d ' ')"
echo "TOKEN AUDIT PASS: $count Kotlin files, all colour literals confined to theme/"
