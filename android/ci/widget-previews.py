"""Refresh the static launcher picker from WidgetArtTest's synthetic widget evidence.

Run with the widgets directory of a verified emulator artifact. Never supply a
screenshot of a personal home screen. Each preview must use its default grid.
"""
import argparse
from pathlib import Path
import struct
from xml.etree import ElementTree

RES = Path(__file__).resolve().parents[1] / "app/src/main/res"
ANDROID = "{http://schemas.android.com/apk/res/android}"
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("widgets", type=Path)
args = parser.parse_args()

pending = {}
for xml in sorted((RES / "xml").glob("*_widget.xml")):
    name = xml.stem.removesuffix("_widget")
    widget = {"today": "screen", "top_apps": "apps"}.get(name, name)
    provider = ElementTree.parse(xml).getroot()
    size = tuple((int(provider.attrib[ANDROID + "targetCell" + axis]) * 84 - 16) * 3
                 for axis in ("Width", "Height"))
    for mode, suffix in (("", "-day"), ("-night", "")):
        source = args.widgets / f"picker-{widget}{suffix}.png"
        data = source.read_bytes()
        if (data[:8] != b"\x89PNG\r\n\x1a\n" or struct.unpack(">II", data[16:24]) != size
                or len(data) > 256 * 1024):
            raise ValueError(f"Expected a small {size} PNG at {source}")
        pending[RES / f"drawable{mode}-nodpi/widget_preview_{widget}.png"] = data

for path, data in pending.items():
    if not path.is_file() or path.read_bytes() != data:
        path.parent.mkdir(exist_ok=True)
        path.write_bytes(data)
        print(path.name, path.parent.name)
