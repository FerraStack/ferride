#!/system/bin/sh
# Let the regular Ferrux interpreter launch these binaries. Its package
# runtime sets the executable identity and keeps the process library path.
# Each server's executable and libraries stay under this AVD's temporary home.
set -eu
base="$HOME/compat"
export LD_LIBRARY_PATH="$base/lib:$PREFIX/lib:${LD_LIBRARY_PATH:-}"
exec 2>>"$HOME/compat.stderr"
case "${0##*/}" in
  clangd)
    exec "$base/bin/clangd" -j=2 --background-index=false --log=info "$@"
    ;;
  marksman)
    export DOTNET_CLI_TELEMETRY_OPTOUT=1 DOTNET_NOLOGO=1
    export DOTNET_ROOT="$base/lib/dotnet"
    test -f "$DOTNET_ROOT/dotnet"
    export LD_LIBRARY_PATH="$DOTNET_ROOT:$LD_LIBRARY_PATH"
    exec "$DOTNET_ROOT/dotnet" "$base/lib/marksman/marksman.dll" "$@"
    ;;
  jdtls|kotlin-language-server)
    export JAVA_HOME="$(dirname "$(dirname "$(find "$base/lib/jvm" -type f -path '*/bin/java'|head -1)")")"
    test -x "$JAVA_HOME/bin/java"
    export LD_LIBRARY_PATH="$JAVA_HOME/lib/jli:$JAVA_HOME/lib:$JAVA_HOME/lib/server:$LD_LIBRARY_PATH"
    export XDG_CONFIG_HOME="$HOME/.config"
    if [ "${0##*/}" = jdtls ]; then
      jdt="$base/jdt"
      exec "$JAVA_HOME/bin/java" \
        -Xms64m -Xmx560m -XX:+UseSerialGC -XX:ActiveProcessorCount=2 \
        -Djava.io.tmpdir="$TMPDIR" -Djava.awt.headless=true -Duser.home="$HOME" \
        -Declipse.application=org.eclipse.jdt.ls.core.id1 \
        -Dosgi.bundles.defaultStartLevel=4 -Dosgi.checkConfiguration=true \
        -Declipse.product=org.eclipse.jdt.ls.core.product \
        -Dosgi.os=linux -Dosgi.arch=x86_64 \
        --add-modules=ALL-SYSTEM --add-opens java.base/java.util=ALL-UNNAMED \
        --add-opens java.base/java.lang=ALL-UNNAMED --enable-native-access=ALL-UNNAMED \
        -jar "$jdt"/plugins/org.eclipse.equinox.launcher_*.jar \
        -configuration "$jdt/config_linux" -data "$HOME/jdt-data" "$@"
    else
      exec "$JAVA_HOME/bin/java" \
        -Xms64m -Xmx560m -XX:+UseSerialGC -XX:ActiveProcessorCount=2 \
        -Djava.io.tmpdir="$TMPDIR" -Djava.awt.headless=true -Duser.home="$HOME" \
        --add-opens java.base/java.util=ALL-UNNAMED --add-opens java.base/java.lang=ALL-UNNAMED \
        -cp "$base/kotlin/lib/*" org.javacs.kt.MainKt "$@"
    fi
    ;;
  *) exit 2 ;;
esac
