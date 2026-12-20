#!/bin/bash
# Starts Material Term with the newest Java in /usr/lib/jvm, or the one in MATERIAL_TERM_JAVA_HOME.

app=/usr/share/java/material-term
minimum=17

# Splits the version of the Java in $1 into the array version.
read_version() {
    local name value text=
    while IFS='=' read -r name value; do
        [[ $name == JAVA_VERSION ]] && text=${value//\"/}
    done 2>/dev/null < "$1/release"
    IFS=. read -ra version <<< "${text%%[!0-9.]*}"
}

find_java() {
    local home version key best_key=
    # The default comes first, so that it wins against others of the same version.
    for home in /usr/lib/jvm/default-runtime /usr/lib/jvm/*; do
        # Headless ones don't have libjawt.
        [[ -x $home/bin/java && -e $home/lib/libjawt.so && -r $home/release ]] || continue
        read_version "$home"
        (( 10#0${version[0]} >= minimum )) || continue
        printf -v key '%05d' "${version[0]}" "${version[1]:-0}" "${version[2]:-0}" "${version[3]:-0}"
        if [[ $key > $best_key ]]; then
            best_key=$key
            java_home=$home
        fi
    done
}

java_home=$MATERIAL_TERM_JAVA_HOME
[[ $java_home ]] || find_java
if [[ ! $java_home ]]; then
    echo "material-term: needs Java $minimum or later in /usr/lib/jvm, and not a headless one" >&2
    exit 1
fi

# Generational ZGC collects garbage while the app runs, instead of pausing it for up to several frames.
# Without the soft limit it would take twice the memory, and some versions start with a 64th of the computer's.
# MATERIAL_TERM_ZGC=0 leaves the choice to Java.
collector=()
read_version "$java_home"
if [[ $MATERIAL_TERM_ZGC != 0 ]] && (( version[0] >= 21 )); then
    collector=(-XX:+UseZGC -XX:SoftMaxHeapSize=512m -XX:InitialHeapSize=64m)
    # Later ones are always generational, and complain about the option or don't start with it.
    (( version[0] <= 22 )) && collector+=(-XX:+ZGenerational)
fi

exec "$java_home/bin/java" "@$app/java-options" "${collector[@]}" "-Dcompose.application.resources.dir=$app/resources" \
    -cp "$app/lib/*" dev.varapp.materialterm.desktop.MainKt "$@"
