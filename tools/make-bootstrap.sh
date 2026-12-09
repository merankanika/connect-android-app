#!/usr/bin/env bash
# Собирает dist/connect-bootstrap.sh — один файл, который кладёт все скрипты на телефон
# без сети, curl и DNS (на Android сторонний бинарник не резолвит, см. bin/README.md).
# Файл переносится по SFTP из WinSCP и запускается:  sh connect-bootstrap.sh
set -e
cd "$(dirname "$0")/.."
OUT=dist/connect-bootstrap.sh
FILES="bin/connect-env.sh bin/web bin/wget bin/syncthing bin/syncthing-start bin/syncthing-stop
       bin/syncthing-status bin/syncthing-restart bin/connect-backup bin/syncthing-set-password
       startup/01-syncthing.sh"
{
  echo '#!/system/bin/sh'
  echo '# СОБРАНО tools/make-bootstrap.sh — не править руками, правь исходники в bin/ и startup/.'
  echo '# Кладёт набор скриптов Connect в данные приложения. Сеть, curl и DNS не нужны.'
  echo 'DEST=${1:-/data/user/0/com.connect.app/files}'
  echo '[ -d "$DEST" ] || { echo "нет каталога $DEST — запусти приложение хотя бы раз"; exit 1; }'
  echo 'mkdir -p "$DEST/bin" "$DEST/startup"'
  echo 'n=0'
  for f in $FILES; do
    grep -qx '__CB_EOF__' "$f" && { echo "в $f встречается метка __CB_EOF__" >&2; exit 1; }
    printf 'cat > "$DEST/%s" <<%s\n' "$f" "'__CB_EOF__'"
    cat "$f"
    printf '__CB_EOF__\n'
    printf 'chmod 700 "$DEST/%s" && { echo "  + %s"; n=$((n+1)); }\n' "$f" "$f"
  done
  cat <<'TAIL'
# старые версии скриптов, если они отличались, остаются в *.bak от предыдущего прогона
echo
echo "обновлено файлов: $n -> $DEST"
echo "дальше:  sh $DEST/bin/syncthing-status"
sh "$DEST/bin/syncthing-status"
TAIL
} > "$OUT"
chmod +x "$OUT"
printf '%s: %s байт, %s строк\n' "$OUT" "$(wc -c <"$OUT" | tr -d ' ')" "$(wc -l <"$OUT" | tr -d ' ')"
