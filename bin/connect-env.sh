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
# Склад: резервная копия bin/ и startup/ на общей памяти. Приложение (HomeSetup.
# restoreFromSharedStore) разворачивает её обратно в files/ при старте сервиса, поэтому
# «удалил и поставил заново» не означает «заливай всё по SFTP ещё раз».
CONNECT_STORE=${CONNECT_STORE:-$CONNECT_CONF/store}

# Syncthing: конфиг — на /sdcard (его правят руками, он виден из файлового менеджера),
# база индексов — во внутренних данных: быстрее и не будит медиа-сканер.
ST_CONF=${ST_CONF:-$CONNECT_CONF/syncthing-config}
ST_DATA=${ST_DATA:-$CONNECT_HOME/syncthing-data}
ST_LOGDIR=${ST_LOGDIR:-$ST_DATA/logs}
# curl и apikey: в bin/curl может лежать нулевой файл (классика этой платформы), поэтому
# проверяем размер, а не только -x; и пробуем системный как запасной.
if [ -z "$CURLPATH" ]; then
  if [ -s "$CONNECT_BIN/curl-android" ]; then
    CURLPATH="$CONNECT_BIN/curl-android"               # Android DNS + системные CA
  elif [ -s "$CONNECT_BIN/curl" ] && ! sed -n '1p' "$CONNECT_BIN/curl" 2>/dev/null | grep -q 'git-lfs.github.com'; then
    CURLPATH="$CONNECT_BIN/curl"                       # git-овский LFS-указатель выглядит как файл, но им не является
  else
    command -v curl >/dev/null 2>&1 && CURLPATH=$(command -v curl)
  fi
fi
export CURLPATH
APIKEY=$(sed -n 's:.*<apikey>\([^<]*\)</apikey>.*:\1:p' "$ST_CONF/config.xml" 2>/dev/null | head -1)
export APIKEY

# syncthing-bin — настоящий бинарник; syncthing — скрипт-раннер, подставляющий пути.
# Разделение принципиальное: голый бинарник без --config/--data берёт ~/.local/state/syncthing
# и генерирует НОВЫЙ ID устройства, с которым расшаренные папки расходятся.
ST_BIN=${ST_BIN:-$CONNECT_BIN/syncthing}
ST_BIN_REAL=${ST_BIN_REAL:-$CONNECT_BIN/syncthing-bin}
ST_UI=${ST_UI:-127.0.0.1:8384}
ST_MEMLIMIT=${ST_MEMLIMIT:-350MiB}
ST_GOGC=${ST_GOGC:-40}

# Drop-in для своих путей: положи bin/syncthing-local.sh со своими ST_CONF/ST_DATA/ST_UI,
# если хочется, например, держать ключи во внутренних данных (см. bin/README.md).
[ -f "$CONNECT_BIN/syncthing-local.sh" ] && . "$CONNECT_BIN/syncthing-local.sh"

mkdir -p "$ST_CONF" "$ST_DATA" "$ST_LOGDIR" "$CONNECT_TMP" 2>/dev/null
export HOME="$CONNECT_HOME" TMPDIR="$CONNECT_TMP"
export STNOUPGRADE=1 GOGC="$ST_GOGC" GOMEMLIMIT="$ST_MEMLIMIT"
# bin/ кладём в PATH последним: там лежат 87-байтовые заглушки busybox-applet'ов (tr, time,
# timeout, top, ...), и если поставить их в начало, они перекроют настоящие утилиты toybox.
export PATH="/system/bin:/system/xbin:$PATH:$CONNECT_BIN"

# Нулевой файл исполняется как пустой скрипт с кодом 0 — самый тихий способ всё сломать
# (именно так выглядели все наши «завершился с кодом 0»). На Android heredoc не пишет файлы:
# mksh делает свой временный файл в /data/local, который нам недоступен, поэтому пустоту
# замечать нужно явно.
if [ -z "$CONNECT_ENV_WARNED" ]; then
  export CONNECT_ENV_WARNED=1
  for _z in "$CONNECT_BIN/syncthing" "$CONNECT_BIN/syncthing-start" "$CONNECT_BIN/curl"; do
    [ -e "$_z" ] && [ ! -s "$_z" ] &&
      echo "connect-env: $_z пустой (0 байт) — перенеси его заново, heredoc не записал" >&2
  done
  unset _z
fi
