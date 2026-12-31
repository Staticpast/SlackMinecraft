#!/usr/bin/env bash
# Print the GitHub release notes for one version from CHANGELOG.md.
set -euo pipefail
fail() { printf '%s\n' "$*" >&2; exit 1; }
[[ $# -eq 1 ]] || fail "Usage: mise run release:notes -- VERSION"
version=$1
[[ -f CHANGELOG.md ]] || fail "CHANGELOG.md is missing."

notes=$(awk -v heading="## [$version]" '
  index($0, "## [") == 1 { found = (index($0, heading) == 1); next }
  found { print }
' CHANGELOG.md)
[[ $notes == *[![:space:]]* ]] || fail "Add a [$version] section with at least one change to CHANGELOG.md."

# The next heading in the file is the previous version.
previous=$(awk -v heading="## [$version]" '
  index($0, "## [") == 1 {
    if (found) { sub(/^## \[/, ""); sub(/\].*/, ""); print; exit }
    found = (index($0, heading) == 1)
  }
' CHANGELOG.md)

printf '%s\n' "${notes#$'\n'}"
if [[ -n $previous ]]; then
  printf '\n**Full Changelog**: https://github.com/Staticpast/SlackMinecraft/compare/v%s...v%s\n' "$previous" "$version"
fi
