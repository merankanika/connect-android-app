#!/usr/bin/env bash
# Собирает dist/connect-bootstrap.sh: один файл, который кладёт все скрипты Connect в данные
# приложения без сети, curl и DNS. Переносится по SFTP (WinSCP) и запускается на телефоне.
#
# Почему не heredoc: mksh — оболочка /system/bin/sh в Android — реализует <<EOF через временный
# файл, а каталог для него (/data/local) приложениям недоступен:
#   connect-bootstrap.sh[49]: can't create temporary file /data/local/sh69ylni.tmp: Permission denied
# cat при этом создаёт файл и не пишет ни байта, а chmod 700 отрабатывает, поэтому сборщик
# рапортует «+ файл» и молча устанавливает нулевые скрипты. Единственный надёжный способ
# записать текст из-под sshd-lite — printf с восьмеричными побайтовыми escape: без временных
# файлов, без цитирования, без внешнего декодера.
set -e
cd "$(dirname "$0")/.."
OUT=dist/connect-bootstrap.sh
FILES="bin/connect-env.sh bin/syncthing-id bin/web bin/wget bin/syncthing bin/syncthing-start bin/syncthing-stop
       bin/syncthing-status bin/syncthing-restart bin/syncthing-peer bin/connect-backup bin/syncthing-set-password
       startup/01-syncthing.sh"
python3 - "$OUT" $FILES <<'PY'
import sys, re
out = sys.argv[1]
HD = re.compile(r'<<[-~]?["\']?[A-Za-z0-9_]')      # настоящий heredoc: без пробела после <<
for f in sys.argv[2:]:
    b = open(f, 'rb').read()
    body = '\n'.join(l for l in b.decode('utf-8').split('\n') if not l.lstrip().startswith('#'))
    if HD.search(body):
        sys.exit(f"{f}: heredoc на телефоне не пишет файл (mksh и /data/local), см. bin/README.md")
    if b'\r' in b:
        sys.exit(f"{f}: CRLF — на Android ломает shebang")
FILES = sys.argv[2:]
files = """bin/connect-env.sh bin/syncthing-id bin/web bin/wget bin/syncthing bin/syncthing-start bin/syncthing-stop
bin/syncthing-status bin/syncthing-restart bin/syncthing-peer bin/connect-backup bin/syncthing-set-password
startup/01-syncthing.sh""".split()
CH = 64  # байт исходника на одну строку -> ~256 символов escape
L = ['#!/system/bin/sh',
     '# СОБРАНО tools/make-bootstrap.sh — не править руками, правь bin/ и startup/.',
     '# Кладёт скрипты Connect в данные приложения. Сеть, curl и DNS не нужны; heredoc тут',
     "# невозможен (mksh не может создать временный файл -> нулевые скрипты), поэтому всё",
     '# записано побайтовыми octal-escape через printf.',
     'T=${CONNECT_HOME:-/data/user/0/com.connect.app/files}',
     '[ -d "$T" ] || { echo "нет каталога $T — запусти приложение хотя бы раз"; exit 1; }',
     'mkdir -p "$T/bin" "$T/startup"',
     '_F=""',
     '_b() { : > "$T/$1"; _F="$1"; }',
     '_a() { printf "$1" >> "$T/$_F"; }',
     'ok() { [ -s "$T/$1" ] && { echo "  + $1"; c=$((c+1)); } || echo "  ! $1 пустой — не записался"; }']
n = 0
for f in files:
    data = open(f, 'rb').read()
    L.append(f'echo "пишу {f}"') if False else None
    L.append(f'_b {f}')
    chunks = [data[i:i + CH] for i in range(0, len(data), CH)] or [b'']
    for c in chunks:
        esc = ''.join('\\%03o' % b for b in c)
        L.append(f"_a '{esc}'")
    L.append(f'ok {f}')
    n += 1
L += ['',
      'chmod 700 "$T"/bin/* "$T"/startup/*.sh 2>/dev/null',
      'echo',
      'echo "обновлено файлов: $c -> $T"',
      'echo "дальше:  sh $T/bin/syncthing-status"',
      'sh "$T/bin/syncthing-status"']
open(out, 'w', newline='\n').write('\n'.join(L) + '\n')
print(f'{out}: {n} файлов, {len(open(out).read())} байт')
PY
chmod +x "$OUT"
