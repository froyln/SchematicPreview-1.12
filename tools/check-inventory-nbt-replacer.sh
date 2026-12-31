#!/bin/sh
set -eu

: "${JAVA_HOME:?Set JAVA_HOME to the pinned JDK 8}"
MC_JAR="${MC_JAR:-$HOME/.gradle/caches/minecraft/net/minecraft/minecraft/1.12.2/stable/39/minecraftBin-1.12.2.jar}"

if [ ! -f "$MC_JAR" ]; then
    echo "Missing deobfuscated Minecraft jar at $MC_JAR (run ./gradlew compileJava first)" >&2
    exit 1
fi

JSR305_JAR=$(find "$HOME/.gradle/caches/modules-2/files-2.1/com.google.code.findbugs/jsr305" -name "*.jar" 2>/dev/null | head -n 1)
LOG4J_API_JAR=$(find "$HOME/.gradle/caches/modules-2/files-2.1/org.apache.logging.log4j/log4j-api" -name "*.jar" 2>/dev/null | head -n 1)
LOG4J_CORE_JAR=$(find "$HOME/.gradle/caches/modules-2/files-2.1/org.apache.logging.log4j/log4j-core" -name "*.jar" 2>/dev/null | head -n 1)
GUAVA_JAR=$(find "$HOME/.gradle/caches/modules-2/files-2.1/com.google.guava/guava" -name "*.jar" 2>/dev/null | head -n 1)

CP="$MC_JAR"
for jar in "$JSR305_JAR" "$LOG4J_API_JAR" "$LOG4J_CORE_JAR" "$GUAVA_JAR"; do
    if [ -n "$jar" ]; then
        CP="$CP:$jar"
    fi
done

classes=$(mktemp -d "${TMPDIR:-/tmp}/inventory-nbt-replacer-check.XXXXXX")
trap 'rm -rf "$classes"' EXIT

"$JAVA_HOME/bin/javac" -cp "$CP" -d "$classes" \
    src/main/java/dev/froyln/schematicpreview/materials/InventoryNbtReplacer.java \
    tools/InventoryNbtReplacerCheck.java
(cd "$classes" && "$JAVA_HOME/bin/java" -ea -cp "$classes:$CP" dev.froyln.schematicpreview.materials.InventoryNbtReplacerCheck)
