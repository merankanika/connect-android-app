#!/system/bin/sh
# Один источник путей для всех скриптов в bin/. Источник: bin/connect-env.sh
# Значения берутся из окружения, которое ставит приложение (HomeSetup.runStartupScripts),
# а если скрипт запущен из SSH вручную — вычисляются от места, где лежит сам скрипт.

here=$(dirname "$0")
case "$here" in /*) ;; *) here=$(pwd)/$here ;; esac

CONNECT_HOME=${CONNECT_HOME:-$(cd "$here/.." && pwd)}
CONNECT_BIN=${CONNECT_BIN:-$here}
CONNECT_CONF=${CONNECT_CONF:-/storage/emulated/0/Documents/Connect}
CONNECT_STARTUP=${CONNECT_STARTUP:-$CONNECT_HOME/startup}
CONNECT_TMP=${CONNECT_TMP:-$CONNECT_HOME/tmp}

# Syncthing: конфиг — на /sdcard (его правят руками, он виден из файлового менеджера),
# база индексов — во внутренних данных: быстрее и не будит медиа-сканер.
ST_CONF=${ST_CONF:-$CONNECT_CONF/syncthing-config}
ST_DATA=${ST_DATA:-$CONNECT_HOME/syncthing-data}
ST_LOGDIR=${ST_LOGDIR:-$ST_DATA/logs}
ST_BIN=${ST_BIN:-$CONNECT_BIN/syncthing}
ST_UI=${ST_UI:-127.0.0.1:8384}
ST_MEMLIMIT=${ST_MEMLIMIT:-350MiB}
ST_GOGC=${ST_GOGC:-40}

mkdir -p "$ST_CONF" "$ST_DATA" "$ST_LOGDIR" "$CONNECT_TMP" 2>/dev/null
export HOME="$CONNECT_HOME" TMPDIR="$CONNECT_TMP"
export STNOUPGRADE=1 GOGC="$ST_GOGC" GOMEMLIMIT="$ST_MEMLIMIT"
export PATH="$CONNECT_BIN:$PATH"
