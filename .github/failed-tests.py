"""Shows failed tests on the build's own page, where they can be read without downloading anything."""
import pathlib
import sys
import xml.etree.ElementTree as ET

for path in pathlib.Path(sys.argv[1]).rglob("*.xml"):
    for case in ET.parse(path).getroot().iter("testcase"):
        for bad in case.findall("failure"):
            text = "\n".join((bad.text or "").splitlines()[:25])
            text = text.replace("%", "%25").replace("\r", "").replace("\n", "%0A")
            print(f"::error title={case.get('name').replace(',', '')}::{text}")
