#!/bin/sh
set -eu

: "${JAVA_HOME:?Set JAVA_HOME to the pinned JDK 8}"
classes=$(mktemp -d "${TMPDIR:-/tmp}/gif-sequence-check.XXXXXX")
trap 'rm -rf "$classes"' EXIT

"$JAVA_HOME/bin/javac" -d "$classes" \
    src/main/java/dev/froyln/schematicpreview/gui/GifSequenceWriter.java \
    tools/GifSequenceCheck.java
"$JAVA_HOME/bin/java" -ea -cp "$classes" GifSequenceCheck "$classes/sequence.gif" "$classes/mixed.gif"
python3 - "$classes/sequence.gif" "$classes/mixed.gif" <<'PY'
import sys
from PIL import Image

image = Image.open(sys.argv[1])
assert image.n_frames == 2
assert image.info["loop"] == 0

for index, visible in ((0, {(1, 0): (255, 0, 0, 255), (1, 1): (255, 0, 255, 255)}),
                       (1, {(1, 0): (0, 0, 255, 255)})):
    image.seek(index)
    frame = image.convert("RGBA")
    assert image.info["duration"] == 100
    assert image.disposal_method == 2
    assert frame.getpixel((0, 0))[3] == 0
    for background in ((255, 255, 255), (0, 0, 0)):
        pixel = frame.getpixel((0, 0))
        composited = tuple(pixel[channel] + background[channel] * (255 - pixel[3]) // 255
                           for channel in range(3))
        assert composited == background
    for position, color in visible.items():
        assert frame.getpixel(position) == color

mixed = Image.open(sys.argv[2])
assert mixed.convert("RGBA").getpixel((0, 0)) == (0, 0, 0, 255)
mixed.seek(1)
assert mixed.convert("RGBA").getpixel((0, 0))[3] == 0
PY
