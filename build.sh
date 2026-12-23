#!/bin/sh
# Builds the mod. Minecraft has no obfuscation since 26.1, so Java and the files of a
# Fabric server that has been started once are all it takes.
#   build.sh <server folder> [<bin folder of a JDK 25>]
set -e
server=$1; bin=${2:+$2/}
here=$(cd "$(dirname "$0")" && pwd); out=$here/out
version=$(sed -n 's/.*"version": "\(.*\)".*/\1/p' "$here/res/fabric.mod.json")
rm -rf "$out"; mkdir -p "$out/classes" "$out/test"
case $(uname) in MINGW*|MSYS*) sep=';'; path() { cygpath -m "$1"; };; *) sep=:; path() { echo "$1"; };; esac
classpath=$(find "$server/libraries" "$server/versions" -name '*.jar' | while read -r jar; do printf '%s%s' "$(path "$jar")" "$sep"; done)
printf -- '-proc:none\n-Xlint:all,-classfile,-processing,-path,-serial\n-encoding UTF-8\n-cp "%s"\n' "$classpath" > "$out/options"
"${bin}javac" "@$(path "$out/options")" -d "$(path "$out/classes")" $(find "$here/src" -name '*.java' | while read -r f; do path "$f"; done)
"${bin}javac" "@$(path "$out/options")" -cp "$(path "$out/classes")$sep$classpath" -d "$(path "$out/test")" "$(path "$here/test/CopiesTest.java")"
"${bin}java" -cp "$(path "$out/classes")$sep$(path "$out/test")$sep$(path "$here/res")$sep$classpath" es.hinata.celine.backup.CopiesTest "$(path "$here/src")"
"${bin}jar" --create --file "$(path "$out/celine-backup-$version.jar")" -C "$(path "$out/classes")" . -C "$(path "$here/res")" .
echo "$out/celine-backup-$version.jar"
