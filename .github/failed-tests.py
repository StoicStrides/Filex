"""Shows failed tests, and how many ran, on the build's own page, where they can be read without downloading anything."""
import pathlib
import sys
import xml.etree.ElementTree as ET

# Windows can't write everything otherwise.
sys.stdout.reconfigure(encoding="utf-8")

ran = skipped = 0
for path in pathlib.Path(sys.argv[1]).rglob("*.xml"):
    for case in ET.parse(path).getroot().iter("testcase"):
        ran += 1
        skipped += case.find("skipped") is not None
        for bad in case.findall("failure"):
            text = "\n".join((bad.text or "").splitlines()[:25])
            text = text.replace("%", "%25").replace("\r", "").replace("\n", "%0A")
            print(f"::error title={case.get('name').replace(',', '')}::{text}")
print(f"::notice title=Tests::{ran - skipped} ran, {skipped} skipped")
