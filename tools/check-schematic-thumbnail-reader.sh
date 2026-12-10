#!/bin/sh
set -eu

: "${JAVA_HOME:?Set JAVA_HOME to the pinned JDK 8}"
classes=$(mktemp -d "${TMPDIR:-/tmp}/schematic-thumbnail-check.XXXXXX")
trap 'rm -rf "$classes"' EXIT

"$JAVA_HOME/bin/javac" -d "$classes" \
    src/main/java/dev/froyln/schematicpreview/gui/SchematicThumbnailReader.java \
    tools/SchematicThumbnailReaderCheck.java
"$JAVA_HOME/bin/java" -ea -cp "$classes" dev.froyln.schematicpreview.gui.SchematicThumbnailReaderCheck "$@"
