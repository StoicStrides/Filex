#!/bin/bash
# Puts the Tor Project's own program for Windows where the installer picks it up. Nothing else from the bundle is needed.
set -euo pipefail
version=16.0.4
# From the signed list next to the download. Has to be changed together with the version.
sum=a604c095282582fb7a466a47c945715f0ea148cbe8bbfe71a070970c702dbbd9
file=tor-expert-bundle-windows-x86_64-$version.tar.gz
to="$(cd "$(dirname "$0")/.." && pwd)/desktop/resources/windows/tor"
work=$(mktemp -d)
cd "$work"
curl -fsSL --retry 4 --retry-all-errors -o "$file" "https://dist.torproject.org/torbrowser/$version/$file"
echo "$sum  $file" | sha256sum -c -
tar xzf "$file"
rm -rf "$to"
mkdir -p "$to"
cp tor/tor.exe "$to/"
# Its licence, and those of the parts that it's made of.
find . -type f -name '*.txt' -not -path '*pluggable*' -exec cp {} "$to/" \;
echo "::notice title=Tor::$(ls "$to" | tr '\n' ' ')from: $(find . -type f | sort | tr '\n' ' ')"
