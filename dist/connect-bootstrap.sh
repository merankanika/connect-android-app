#!/system/bin/sh
# СОБРАНО tools/make-bootstrap.sh — не править руками, правь исходники в bin/ и startup/.
# Кладёт набор скриптов Connect в данные приложения. Сеть, curl и DNS не нужны.
DEST=${1:-/data/user/0/com.connect.app/files}
[ -d "$DEST" ] || { echo "нет каталога $DEST — запусти приложение хотя бы раз"; exit 1; }
mkdir -p "$DEST/bin" "$DEST/startup"
n=0
cat > "$DEST/bin/connect-env.sh" <<'__CB_EOF__'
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
export PATH="$CONNECT_BIN:$PATH"
__CB_EOF__
chmod 700 "$DEST/bin/connect-env.sh" && { echo "  + bin/connect-env.sh"; n=$((n+1)); }
cat > "$DEST/bin/web" <<'__CB_EOF__'
#!/system/bin/sh
# web — curl с обходом android-DNS. Аргументы те же, что у curl:  web -o файл https://…
#
# Почему без этого никак: Android не отдаёт DNS обычным бинарникам. /etc/resolv.conf нет,
# резолвер живёт в демоне netd и доступен только через binder-сервис android.system.net.
# resolver, о котором знает системная libc, но не статический curl/wget/busybox из /data.
# Отсюда ровно одна ошибка: «Could not resolve host» (код 6) при полностью живом интернете.
# Лечение — заставить резолвить кого-то другого, четыре способа по убыванию приятности:
#   1) SOCKS5 самого приложения (--socks5-hostname): домен уезжает в прокси, DNS делает
#      приложение (DnsResolver, сервер берётся из socks5.conf, там по умолчанию 1.1.1.1);
#   2) DoH (--doh-url https://1.1.1.1/dns-query) — адрес сервера числом, резолвить нечего;
#      работает только если curl собран с AsynchDNS и HTTP2;
#   3) жёсткая таблица --resolve: для raw/objects.githubusercontent.com это anycast
#      185.199.108.133 (Fastly), адреса стабильны годами;
#   4) прямой запуск — вдруг резолвер всё-таки есть (LADB, rooted, другой Android).
_e="$(dirname "$0")/connect-env.sh"; [ -f "$_e" ] || { echo "нет $_e"; exit 1; }; . "$_e"

CURL=${CURL:-$CONNECT_BIN/curl}
[ -x "$CURL" ] || { echo "нет $CURL — положить бинарник curl в bin/"; exit 1; }

confval() { sed -n "s/^$1=//p" "$CONNECT_CONF/socks5.conf" 2>/dev/null | head -1 | tr -d '\r\n '; }
socks_up() { grep -qi ":$(printf '%04X' "$1")[[:space:]]" /proc/net/tcp /proc/net/tcp6 2>/dev/null; }

SP=$(confval port); SP=${SP:-1080}
SU=$(confval username); SU=${SU:-connect}
SW=$(confval password)

doh_ok() {
  f=$("$CURL" -V 2>/dev/null | sed -n 's/^Features: //p')
  case " $f " in *" AsynchDNS "*) case " $f " in *" HTTP2 "*) return 0 ;; esac ;; esac
  return 1
}

# Таблица только для тех хостов, что реально упоминаются в команде. Сырые и objects —
# anycast Fastly 185.199.108/109/110/111.133, лежат стабильно (проверено DoH-запросом).
# github.com — 140.82.114.3, но TTL 60 сек: этот адрес может поехать, тогда способ
# отработает как «не сработал» и web перейдёт к следующему.
table=""
for spec in "raw.githubusercontent.com=185.199.108.133" "objects.githubusercontent.com=185.199.108.133" "github.com=140.82.114.3"; do
  h=${spec%%=*}; ip=${spec##*=}
  case "$*" in
    *"$h"*) table="$table --resolve $h:443:$ip --resolve $h:80:$ip" ;;
  esac
done

via_socks=""; [ -n "$SW" ] && via_socks="--proxy-user $SU:$SW"; via_socks="--socks5-hostname 127.0.0.1:$SP $via_socks"
[ -n "$SW" ] || via_socks="--socks5-hostname 127.0.0.1:$SP"

cands=""
case "${WEB_VIA:-auto}" in
  direct) cands="direct" ;;
  socks)  cands="socks" ;;
  doh)    cands="doh" ;;
  table)  cands="table" ;;
  auto)   cands="socks doh table direct" ;;
  *)      echo "WEB_VIA бывает auto|socks|doh|table|direct"; exit 1 ;;
esac

run() {
  label=$1; shift
  [ -n "$WEB_VERBOSE" ] && echo "web: пробуем $label" >&2
  "$CURL" "$@"
  rc=$?
  # 5/6 — прокси/имя не разрешились, 7 — коннект, 9 — логин на SOCKS5 не принят: пробуем дальше.
  # 35/60 — TLS: у статического curl нет своей базы CA, а в Android она лежит каталогом
  # /system/etc/security/cacerts (имена по hash, как и ждёт OpenSSL) — пробую с --capath.
  case "$rc" in 35|60) "$CURL" --capath /system/etc/security/cacerts "$@"; rc=$?
                     [ "$rc" -ne 0 ] && [ -n "$WEB_INSECURE" ] && "$CURL" -k "$@" && rc=0 ;; esac
  case "$rc" in 0|22|23|26|28|35|36|47|51|52|53|54|55|56|58|59|60|61|62|63|64|65|66|67|68|69|70|71|72|73|74|75|76|77|78|79|80|81|82|83|84|85|90|91|92|93|94|95|96|97) return $rc ;; esac
  return 255
}

first=1
for c in $cands; do
  case $c in
    socks) socks_up "$SP" || { [ -n "$WEB_VERBOSE" ] && echo "web: SOCKS5 на $SP не слушается" >&2; continue; }
           run "SOCKS5 127.0.0.1:$SP" $via_socks "$@"; rc=$? ;;
    doh)   doh_ok || { [ -n "$WEB_VERBOSE" ] && echo "web: этот curl без AsynchDNS/HTTP2 — DoH недоступен" >&2; continue; }
           run "DoH 1.1.1.1" --doh-url https://1.1.1.1/dns-query "$@"; rc=$? ;;
    table) [ -n "$table" ] || { continue; }; run "таблица IP" $table "$@"; rc=$? ;;
    direct) run "напрямую" "$@"; rc=$? ;;
  esac
  [ "$rc" -ne 255 ] && exit $rc
  first=0
done

echo "web: ни один способ не сработал. Дальше так:"
echo "  - включи SOCKS5 в приложении и проверь:  sh bin/web --verbose https://api.ipify.org"
echo "  - или возьми файлы из репозитория по SFTP (WinSCP), DNS там не нужен"
echo "  - или явно:  WEB_VIA=table sh bin/web -o файл https://raw.githubusercontent.com/…"
exit 6
__CB_EOF__
chmod 700 "$DEST/bin/web" && { echo "  + bin/web"; n=$((n+1)); }
cat > "$DEST/bin/wget" <<'__CB_EOF__'
#!/system/bin/sh
# wget → тонкая надстройка над web: busybox wget резолвит сам (значит падает так же) и
# вообще не умеет SOCKS5, поэтому единственный рабочий путь — curl с чужим резолвером.
# Поддерживаются привычные флажки: -O файл, -q, -c, -nv; остальное уходит в curl как есть.
_e="$(dirname "$0")/connect-env.sh"; [ -f "$_e" ] || { echo "нет $_e"; exit 1; }; . "$_e"
out=""; quiet=""; cont=""
while [ $# -gt 0 ]; do
  case "$1" in
    -O) shift; out="$1" ;;
    -O*) out=${1#-O} ;;
    -q|-nv|--quiet) quiet=1 ;;
    -c) cont="-C -" ;;
    *) break ;;
  esac
  shift
done
args=""
[ -n "$cont" ] && args="$args $cont"
[ -n "$quiet" ] && args="$args -sS"
[ -n "$out" ] && args="$args -o $out"
exec sh "$CONNECT_BIN/web" $args "$@"
__CB_EOF__
chmod 700 "$DEST/bin/wget" && { echo "  + bin/wget"; n=$((n+1)); }
cat > "$DEST/bin/syncthing" <<'__CB_EOF__'
#!/system/bin/sh
# syncthing — раннер, а не бинарник. Настоящий бинарник должен лежать рядом как syncthing-bin.
#
# Зачем это нужно: Syncthing без --config/--data берёт домашний каталог ($HOME/.local/state/syncthing)
# и при первом запуске СОЗДАЁТ там ключи, то есть новое «устройство» с новым ID. Один забытый
# флаг — и папки расшарены уже не туда. Раннер подставляет пути всегда, поэтому и из SSH,
# и из скрипта автозапуска попадает в одну и ту же конфигурацию.
_e="$(dirname "$0")/connect-env.sh"; [ -f "$_e" ] || { echo "нет $_e — доли его из репозитория (bin/connect-env.sh), без него пути не определить"; exit 1; }; . "$_e"

if [ ! -x "$ST_BIN_REAL" ]; then
  echo "нет исполняемого $ST_BIN_REAL"
  echo "  переименуй бинарник:  mv $CONNECT_BIN/syncthing $CONNECT_BIN/syncthing-bin   (и chmod +x)"
  exit 1
fi
# защита от рекурсии: если syncthing-bin оказался копией этого же скрипта
head=$(head -c 2 "$ST_BIN_REAL" 2>/dev/null)
if [ "$head" = "#!" ]; then
  echo "подозрение: $ST_BIN_REAL — это скрипт, а не бинарник (начинается с «#!»)."
  echo "  иначе этот раннер будет запускать сам себя. Проверь, что переименовал именно бинарник."
  exit 1
fi

args="$*"
case " $args " in
  *" --config "*|*" --config="*) ;;
  *) set -- "$@" --config="$ST_CONF" ;;
esac
case " $args " in
  *" --data "*|*" --data="*) ;;
  *) set -- "$@" --data="$ST_DATA" ;;
esac
if [ -z "$args" ]; then set -- serve "$@"; fi
exec "$ST_BIN_REAL" "$@"
__CB_EOF__
chmod 700 "$DEST/bin/syncthing" && { echo "  + bin/syncthing"; n=$((n+1)); }
cat > "$DEST/bin/syncthing-start" <<'__CB_EOF__'
#!/system/bin/sh
# Поднимает Syncthing, если он ещё не поднят. Идемпотентен: именно поэтому приложение
# может звать его периодически (надзор) — живой процесс не продублируется.
_e="$(dirname "$0")/connect-env.sh"; [ -f "$_e" ] || { echo "нет $_e — доли его из репозитория (bin/connect-env.sh), без него пути не определить"; exit 1; }; . "$_e"

running_pid() {
  [ -f "$ST_DATA/st.pid" ] || return 1
  p=$(cat "$ST_DATA/st.pid" 2>/dev/null)
  [ -n "$p" ] || return 1
  kill -0 "$p" 2>/dev/null || return 1
  echo "$p"
}

if p=$(running_pid); then
  echo "уже работает, pid $p (gui $ST_UI)"
  exit 0
fi

if [ ! -x "$ST_BIN_REAL" ]; then
  echo "НЕТ ИСПОЛНЯЕМОГО $ST_BIN_REAL"
  echo "  бинарник должен называться syncthing-bin (без суффикса он перезаписывается раннером),"
  echo "  а syncthing — это скрипт-раннер из этого же каталога."
  exit 1
fi

# Конфиг создаётся ОДИН РАЗ и только с этими путями. Запуск с другими --config/--data —
# это другая key.pem, то есть ДРУГОЙ ID устройства, и все расшаренные папки отваливаются.
if [ ! -f "$ST_CONF/config.xml" ]; then
  echo "конфига нет — генерирую в $ST_CONF"
  "$ST_BIN" generate --config="$ST_CONF" --data="$ST_DATA" --no-port-probing >"$ST_LOGDIR/generate.log" 2>&1
  [ -f "$ST_CONF/config.xml" ] || { echo "generate не удался:"; tail -5 "$ST_LOGDIR/generate.log"; exit 1; }
fi

bg=""
[ -x /system/bin/nohup ] && bg="nohup"

# флаги путей не дублируем намеренно: их подставляет раннер, иначе будет два источника истины.
$bg "$ST_BIN" serve \
  --no-browser --no-upgrade \
  --log-file="$ST_LOGDIR/syncthing.log" --log-max-size=5242880 --log-max-old-files=1 \
  >"$ST_LOGDIR/stdout.log" 2>&1 &
pid=$!
echo "$pid" > "$ST_DATA/st.pid"

# Честная проверка: «запустили» и «живёт» — разные вещи. Если процесс умер сразу,
# печатаем хвосты логов прямо сюда: они попадут в files/startup.log, который виден
# в приложении без adb.
i=0
while [ "$i" -lt 5 ]; do
  kill -0 "$pid" 2>/dev/null && break
  sleep 1
  i=$((i+1))
done

if kill -0 "$pid" 2>/dev/null; then
  echo "started, pid $pid"
  echo "gui: http://$ST_UI/  (снаружи — через FRP-туннель или SOCKS5)"
else
  echo "УМЕР сразу после запуска (pid $pid)"
  echo "--- stdout.log ---"; tail -15 "$ST_LOGDIR/stdout.log" 2>/dev/null
  echo "--- syncthing.log ---"; tail -15 "$ST_LOGDIR/syncthing.log" 2>/dev/null
  exit 1
fi
__CB_EOF__
chmod 700 "$DEST/bin/syncthing-start" && { echo "  + bin/syncthing-start"; n=$((n+1)); }
cat > "$DEST/bin/syncthing-stop" <<'__CB_EOF__'
#!/system/bin/sh
# Остановка по сохранённому pid: сначала TERM (Syncthing успевает закрыть базу корректно),
# если не ушёл — KILL.
_e="$(dirname "$0")/connect-env.sh"; [ -f "$_e" ] || { echo "нет $_e — доли его из репозитория (bin/connect-env.sh), без него пути не определить"; exit 1; }; . "$_e"

p=$(cat "$ST_DATA/st.pid" 2>/dev/null)
if [ -z "$p" ]; then echo "pid не записан — ничего не останавливаем"; exit 0; fi
if ! kill -0 "$p" 2>/dev/null; then echo "не запущен (pid $p мёртв)"; rm -f "$ST_DATA/st.pid"; exit 0; fi

kill "$p" 2>/dev/null
i=0
while [ "$i" -lt 10 ]; do
  kill -0 "$p" 2>/dev/null || break
  sleep 1
  i=$((i+1))
done
if kill -0 "$p" 2>/dev/null; then
  echo "не реагировал на TERM за 10с — убиваю принудительно"
  kill -9 "$p" 2>/dev/null
fi
rm -f "$ST_DATA/st.pid"
echo "остановлен (был pid $p)"
__CB_EOF__
chmod 700 "$DEST/bin/syncthing-stop" && { echo "  + bin/syncthing-stop"; n=$((n+1)); }
cat > "$DEST/bin/syncthing-status" <<'__CB_EOF__'
#!/system/bin/sh
_e="$(dirname "$0")/connect-env.sh"; [ -f "$_e" ] || { echo "нет $_e — доли его из репозитория (bin/connect-env.sh), без него пути не определить"; exit 1; }; . "$_e"

echo "== пути, которые использует раннер =="
sh "$ST_BIN" paths 2>&1 | sed 's/^/  /'

echo "== процесс =="
if [ -f "$ST_DATA/st.pid" ] && kill -0 "$(cat "$ST_DATA/st.pid")" 2>/dev/null; then
  echo "  жив, pid $(cat "$ST_DATA/st.pid")"
else
  echo "  НЕ запущен"
fi
ps -A 2>/dev/null | grep '[s]yncthing' | sed 's/^/  ps: /'

echo "== ID устройства в ЭТОМ конфиге =="
id=$(grep -o '<myID>[^<]*</myID>' "$ST_CONF/config.xml" 2>/dev/null | head -1 | sed 's/<[^>]*>//g')
# myID в config.xml есть не во всех версиях — если пусто, спрашиваем GUI-API или показываем хэш сертификата
if [ -z "$id" ]; then
  cu=""
  [ -x "$CONNECT_BIN/curl" ] && cu="$CONNECT_BIN/curl"
  [ -z "$cu" ] && command -v curl >/dev/null 2>&1 && cu=curl
  if [ -n "$cu" ]; then
    # если на морду поставлен пароль (syncthing-set-password), REST требует apikey — берём его из конфига
    apikey=$(grep -o '<apikey>[^<]*</apikey>' "$ST_CONF/config.xml" 2>/dev/null | head -1 | sed 's/<[^>]*>//g')
    if [ -n "$apikey" ]; then
      id=$("$cu" -s -m 4 -H "X-API-Key: $apikey" "http://$ST_UI/rest/system/status" 2>/dev/null | tr ',' '\n' | grep -m1 '"myID"' | sed 's/.*: *"//; s/"//')
    else
      id=$("$cu" -s -m 4 "http://$ST_UI/rest/system/status" 2>/dev/null | tr ',' '\n' | grep -m1 '"myID"' | sed 's/.*: *"//; s/"//')
    fi
  fi
fi
echo "  ${id:-config.xml не найден — тогда это НЕ та конфигурация, что надо}"
if [ -z "$id" ]; then
  h=$(sha256sum "$ST_CONF/cert.pem" 2>/dev/null | cut -c1-24)
  echo "  ID из API не получен (Syncthing не запущен или морда на другом адресе); хэш сертификата: $h"
fi
ls -l "$ST_CONF/key.pem" 2>/dev/null | sed 's/^/  ключ: /' || echo "  ключа в $ST_CONF нет"
[ -f "$ST_CONF/key.pem" ] && case "$ST_CONF" in
  /storage/*|/sdcard*)
    echo "  ключ на общей памяти — это осознанный выбор (переустановка приложения его переживёт)."
    echo "  чем это оплачено: читается любым приложением с доступом к файлам, а syncthing требует"
    echo "  приватности ключа; как минимум поставь пароль на морду: sh bin/syncthing-set-password" ;;
esac

# Сколько комплектов ключей вообще накопилось: каждый — отдельное «устройство» в сети.
echo "== все найденные конфиги (если ID различаются — где-то запускали без флагов) =="
for d in "$ST_CONF" "$CONNECT_CONF/syncthing" "$CONNECT_HOME/.local/state/syncthing"; do
  [ -f "$d/config.xml" ] || continue
  id=$(grep -o '<myID>[^<]*</myID>' "$d/config.xml" 2>/dev/null | head -1 | sed 's/<[^>]*>//g')
  echo "  ${id:-без ID}  <-  $d"
done

echo "== слушатели из конфига =="
grep -o '<address>[^<]*</address>' "$ST_CONF/config.xml" 2>/dev/null | head -6 | sed 's/^/  /'

echo "== ERR/WRN из syncthing.log (последние 20 строк) =="
tail -20 "$ST_LOGDIR/syncthing.log" 2>/dev/null | grep -E 'ERR|WRN' | tail -6 | sed 's/^/  /'
echo "== хвост stdout.log =="
tail -6 "$ST_LOGDIR/stdout.log" 2>/dev/null | sed 's/^/  /'
__CB_EOF__
chmod 700 "$DEST/bin/syncthing-status" && { echo "  + bin/syncthing-status"; n=$((n+1)); }
cat > "$DEST/bin/syncthing-restart" <<'__CB_EOF__'
#!/system/bin/sh
_e="$(dirname "$0")/connect-env.sh"; [ -f "$_e" ] || { echo "нет $_e — доли его из репозитория (bin/connect-env.sh), без него пути не определить"; exit 1; }; . "$_e"
sh "$CONNECT_BIN/syncthing-stop"
sh "$CONNECT_BIN/syncthing-start"
__CB_EOF__
chmod 700 "$DEST/bin/syncthing-restart" && { echo "  + bin/syncthing-restart"; n=$((n+1)); }
cat > "$DEST/bin/connect-backup" <<'__CB_EOF__'
#!/system/bin/sh
# Кладёт резервные копии инструментов на общую память: files/bin и files/startup ->
# Documents/Connect/store/. После «удалил приложение — поставил заново» приложение само
# разворачивает склад обратно (HomeSetup.restoreFromSharedStore), руками долить по SFTP
# нужно только если ты менял склад впервые.
#
# Файлы, которые генерирует приложение (bb, busybox, myip, sysinfo, profile.sh, libbusybox.so),
# не копируем: их пересоздаст BusyboxSetup, а со склада приехали бы устаревшие.
. "$(dirname "$0")/connect-env.sh"

mkdir -p "$CONNECT_STORE/bin" "$CONNECT_STORE/startup" || { echo "не могу создать $CONNECT_STORE"; exit 1; }
n=0
for f in "$CONNECT_BIN"/*; do
  [ -f "$f" ] || continue
  b=$(basename "$f")
  case "$b" in bb|busybox|myip|sysinfo|profile.sh|libbusybox.so) continue ;; esac
  case "$b" in .*) continue ;; esac
  dst="$CONNECT_STORE/bin/$b"
  if [ ! -f "$dst" ] || [ "$(wc -c <"$f")" != "$(wc -c <"$dst")" ]; then
    cp "$f" "$dst" && { echo "  + bin/$b"; n=$((n+1)); }
  fi
done
for f in "$CONNECT_STARTUP"/*; do
  [ -f "$f" ] || continue
  b=$(basename "$f")
  case "$b" in 00-workdirs.sh|01-links.sh) continue ;; esac     # эти пишет приложение
  dst="$CONNECT_STORE/startup/$b"
  if [ ! -f "$dst" ] || [ "$(wc -c <"$f")" != "$(wc -c <"$dst")" ]; then
    cp "$f" "$dst" && { echo "  + startup/$b"; n=$((n+1)); }
  fi
done

echo
echo "склад: $CONNECT_STORE  обновлено файлов: $n"
ls -l "$CONNECT_STORE/bin" 2>/dev/null | tail -n +2 | awk '{printf "  %8s  %s\n",$5,$9}'
[ -d "$CONNECT_STORE/startup" ] && ls "$CONNECT_STORE/startup" 2>/dev/null | sed 's/^/  startup\//'
echo
echo "Склад содержит ключи и конфиги — не выкладывай его в облако и не отдай в чужие руки."
__CB_EOF__
chmod 700 "$DEST/bin/connect-backup" && { echo "  + bin/connect-backup"; n=$((n+1)); }
cat > "$DEST/bin/syncthing-set-password" <<'__CB_EOF__'
#!/system/bin/sh
# Ставит пользователя и пароль на веб-морду Syncthing. Нужно потому, что конфиг (вместе с
# apikey) лежит на общей памяти: без пароля REST-API открыт любому приложению на телефоне.
#
# ID устройства НЕ меняется: generate трогает только учётные данные GUI, сертификат устройства
# остаётся как был (docs.syncthing.net/users/syncthing.html — «An existing device certificate
# is left untouched»).
. "$(dirname "$0")/connect-env.sh"

[ -x "$ST_BIN_REAL" ] || { echo "нет $ST_BIN_REAL"; exit 1; }
[ -f "$ST_CONF/config.xml" ] || { echo "конфига ещё нет — сначала bin/syncthing-start"; exit 1; }

u=${1:-admin}
printf 'пароль для %s (ввод не виден): ' "$u"
stty -echo 2>/dev/null
read p
stty echo 2>/dev/null
echo
[ -n "$p" ] || { echo "пустой пароль — не ставлю"; exit 1; }

sh "$CONNECT_BIN/syncthing-stop"
cp "$ST_CONF/config.xml" "$ST_CONF/config.xml.bak" 2>/dev/null
# пароль через stdin (--gui-password=-), чтобы его не было видно в списке процессов
printf '%s' "$p" | "$ST_BIN_REAL" generate --config="$ST_CONF" --data="$ST_DATA" \
  --gui-user="$u" --gui-password=- 2>&1 | tail -3
if grep -q '<user>' "$ST_CONF/config.xml" 2>/dev/null; then
  echo "пользователь GUI: $u"
else
  echo "в конфиге не появилось <user> — значит не вышло; прежний конфиг: $ST_CONF/config.xml.bak"
  exit 1
fi
sh "$CONNECT_BIN/syncthing-start"
echo
echo "морда: http://$ST_UI (логин $u). Старый конфиг сохранён в $ST_CONF/config.xml.bak"
echo "не забудь: этот пароль нужно ввести и в закладке/приложении, где ты открывал морду."
__CB_EOF__
chmod 700 "$DEST/bin/syncthing-set-password" && { echo "  + bin/syncthing-set-password"; n=$((n+1)); }
cat > "$DEST/startup/01-syncthing.sh" <<'__CB_EOF__'
#!/system/bin/sh
# КЛАСТЬ В: files/startup/01-syncthing.sh (порядок задаёт цифровой префикс).
# Приложение зовёт это при старте FRP-сервиса и потом раз в минуту (надзор).
# Относительные пути не используем: рабочий каталог задаёт приложение.
H="${CONNECT_HOME:-$(cd "$(dirname "$0")/.." && pwd)}"
sh "$H/bin/syncthing-start"
__CB_EOF__
chmod 700 "$DEST/startup/01-syncthing.sh" && { echo "  + startup/01-syncthing.sh"; n=$((n+1)); }
# старые версии скриптов, если они отличались, остаются в *.bak от предыдущего прогона
echo
echo "обновлено файлов: $n -> $DEST"
echo "дальше:  sh $DEST/bin/syncthing-status"
sh "$DEST/bin/syncthing-status"
