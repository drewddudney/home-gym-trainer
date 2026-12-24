#!/bin/bash
# preview.sh OUT.png WIDTH HEIGHT COLUMNS MOMENTS [figure...]   pictures of the moving drawings, without a device.
# Example: preview.sh /tmp/all.png 260 300 4 3        every drawing at three moments
set -e
here=$(cd "$(dirname "$0")" && pwd); src=$here/../../app/src/main/java
out=$(mktemp -d); trap 'rm -rf "$out"' EXIT
"${JAVA_HOME:+$JAVA_HOME/bin/}javac" -nowarn -d "$out" "$src/app/homegym/Figures.java" "$src/app/homegym/FigureBody.java" "$here/app/homegym/FigurePreview.java"
"${JAVA_HOME:+$JAVA_HOME/bin/}java" -Djava.awt.headless=true -cp "$out" app.homegym.FigurePreview "$@"
