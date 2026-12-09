# `bin/` — утилиты, «пакеты» и запуск сторонних демонов

Каталог-зеркало того, что на устройстве лежит в `files/bin/` (домашняя папка приложения, она же
CWD SSH-сессии). Идея: `bin/` — хранилище инструментов, «установка» = выгрузка по SFTP, а
исполняемые биты приложение чинит само (`HomeSetup.ensureBinExecutable`). Отсюда вырастает
пакетный менеджер (манифест + версии + sha256), но и без него механизм уже рабочий.

## Что откуда берётся

| Что | Кто пишет | Примечание |
|---|---|---|
| `syncthing-bin`, `busybox*`, `curl`, `sslocal*` | человек (SFTP из этой папки) | бинарники под `arm64-v8a` / `armeabi-v7a` |
| `syncthing` (раннер), `connect-env.sh`, `syncthing-start\|stop\|restart\|status` | человек, источник — эта папка | управление Syncthing |
| `myip`, `sysinfo`, `profile.sh`, `bb` | **приложение** (`BusyboxSetup`) | перезаписываются при смене `SETUP_VERSION`, руками править бессмысленно |
| `../startup/01-syncthing.sh` | человек, шаблон → в `files/startup/` | автозапуск; порядок задаёт цифровой префикс |
| `connect-backup` | человек | кладёт `bin/` и `startup/` в `Documents/Connect/store/` — переживает удаление приложения |
| `syncthing-set-password` | человек | ставит логин/пароль на веб-морду, ID устройства не меняет |
| `web` | человек | curl, который сам резолвит: SOCKS5 приложения → DoH → таблица IP → напрямую |
| `wget` | человек | надстройка над `web` с флагами wget (`-O`, `-q`, `-c`) |

## Раннер и бинарник — почему это разные файлы

```
files/bin/syncthing-bin   # настоящий бинарник
files/bin/syncthing       # скрипт: подставляет --config/--data и exec-ит бинарник
```

Голый `syncthing` без флагов берёт домашний каталог по умолчанию
(`$HOME/.local/state/syncthing`) и при первом запуске **создаёт там новые key.pem/cert.pem**,
то есть новое устройство с другим ID. Один забытый флаг — и папки расшарены уже не туда, а
выглядит это как «Syncthing не работает». Раннер paths не даёт разойтись: подставляет
`--config`/`--data` из `connect-env.sh`, не дублирует их, если ты передал сам, а без
аргументов запускает `serve`. Если `syncthing-bin` окажется скриптом (начинается с `#!`) —
раннер остановится, чтобы не запускать самого себя.

```sh
sh bin/syncthing serve --no-browser      # как обычно
sh bin/syncthing paths                   # куда он реально смотрит
bin/syncthing-id [cert.pem]              # ID устройства из сертификата, без сети и без сервиса
bin/syncthing-status                     # pid, ID, устройства и папки конфига, ключи, ERR/WRN
bin/syncthing-start / -stop / -restart   # идемпотентный старт (нужен для надзора)
```

## Пути и приватность ключа

По умолчанию (`connect-env.sh`):

- `ST_CONF=/sdcard/Documents/Connect/syncthing-config` — `config.xml` **+ key.pem/cert.pem** тут,
  чтобы править конфиг из файлового менеджера и чтобы он был доступен, когда SSH не поднялся;
- `ST_DATA=files/syncthing-data` — база индексов во внутренних данных (быстрее, не будит
  медиа-сканер);
- `ST_UI=127.0.0.1:8384`.

Это **осознанный выбор**, а не случайность: удаление и установка приложения не должны ничего
ломать, поэтому ключи тоже на sdcard. Расплата — `key.pem` и `config.xml` (с apikey морды)
читаются любым приложением с доступом к файлам, хотя документация требует хранить ключ приватно
([syncthing-config](https://docs.syncthing.net/users/config.html)); `syncthing-status` напоминает
об этом и предлагает минимум: `sh bin/syncthing-set-password` (пароль ставится `generate`-ом,
сертификат устройства не трогается, ID остаётся прежним).

Если хочется строгости — перенеси весь дом Syncthing во внутренние данные; отдельных флагов
«ключ в другом месте» у `serve` нет, поэтому меняется именно `ST_CONF`/`ST_DATA`, и делается это
drop-in файлом, чтобы не переписывать скрипты:

```sh
# files/bin/syncthing-local.sh
ST_CONF="$CONNECT_HOME/syncthing-config"
ST_DATA="$CONNECT_HOME/syncthing-data"
```

```sh
bin/syncthing-stop
mkdir -p files/syncthing-config
cp -p /sdcard/Documents/Connect/syncthing-config/{key.pem,cert.pem,config.xml,https-*.pem} files/syncthing-config/
bin/syncthing-start && bin/syncthing-status      # ID обязан остаться прежним
```

(Симлинк `files/Documents-Connect` → `/sdcard/Documents/Connect` уже есть, так что до переноса
одно и то же видно с двух путей — это нормально, а не две копии.)

## Почему обычному curl на Android не хватает DNS

`curl: (6) Could not resolve host` при живом интернете — норма, а не поломка связи: в Android нет
`/etc/resolv.conf`, резолвер сидит в `netd` ([DnsResolver.cpp](https://android.googlesource.com/platform/system/netd/+/master/server/DnsResolver.cpp))
и доступен только через binder, о котором сторонний статический бинарник не знает. Приложение
резолвит само ([DnsResolver.java](../app/src/main/java/com/connect/app/DnsResolver.java) — UDP-запрос
к серверу из `socks5.conf`, по умолчанию 1.1.1.1) и умеет резолвить доменные запросы в SOCKS5
([Socks5Server.java](../app/src/main/java/com/connect/app/Socks5Server.java)) — отсюда рабочий обход:
`curl --socks5-hostname 127.0.0.1:1080`. `web` перебирает способы сам, `WEB_VIA=socks|doh|table|direct`
перебивает выбор, `WEB_VERBOSE=1` показывает, что происходит, `WEB_INSECURE=1` разрешает `-k`,
если на устройстве нечем проверить сертификат.

## PATH: `/system/bin` важнее, чем `bin/`

`connect-env.sh` добавляет `$CONNECT_BIN` в `PATH`, чтобы из SSH можно было звать
`myip`, `bb`, `syncthing-status` без префикса. Опасность: в `bin/` осели 87-байтовые
заглушки applet'ов (`tr`, `time`, `timeout`, `top`, `touch`, `true`, `uname`, `uniq`,
`unlink`, `usleep`, `uuidgen`, `tty`, `ulimit`, `vconfig`, …), и если ставить `bin/` в
начало, они перекрывают настоящие утилиты toybox. Один раз это дало вот такой вывод
в середине нормального отчёта:

```
/data/user/0/com.connect.app/files/bin/tr[2]: vi: inaccessible or not found
```

Поэтому порядок теперь `/system/bin:/system/xbin:$PATH:$CONNECT_BIN`: системные имена
выигрывают, а свои по-прежнему видны. В скриптах `tr` и `awk` не используем вовсе —
в Android 12 нет `awk` как такового, а `tr` может оказаться той самой заглушкой; весь
разбор текста делает `sed`. Заглушки из `bin/` можно смело удалить (`rm bin/tr bin/time
bin/timeout bin/top bin/touch bin/true bin/uname bin/uniq bin/unix2dos bin/unlink
bin/unshare bin/uptime bin/usleep bin/uudecode bin/uuencode bin/uuidgen bin/vconfig
bin/tty bin/ulimit bin/umount bin/traceroute bin/traceroute6 bin/test`) — их пересоздаёт
`BusyboxSetup`, если они вообще нужны.

## Heredoc на телефоне не работает

`cat > файл` с heredoc под mksh (`/system/bin/sh` в Android) требует временный файл, а делает его
mksh в `/data/local`, куда приложению писать нельзя. Результат выглядит как успех:

```
connect-bootstrap.sh[49]: can't create temporary file /data/local/sh69ylni.tmp: Permission denied
  + bin/connect-env.sh
```

Файл создан, в нём ноль байт, `chmod 700` прошёл, рапорт напечатан. Дальше этот нулевой файл
«успешно» исполняется с кодом 0 — и все наши фантомы оттуда: пустой `startup/01-syncthing.sh`
(«завершился с кодом 0» вместо вердикта раннера), пустой `bin/curl` (curl молчит и ничего не
скачивает), «Syncthing не стартует автоматически» при работающем процессе. Единственный
надёжный способ записать текст из-под sshd-lite — `printf` с восьмеричными escape, побайтово:
так собран `dist/connect-bootstrap.sh` (`sh tools/make-bootstrap.sh`), и сборщик отказывается
строить, если в исходном файле встретит heredoc или CRLF.

## ID устройства считается из cert.pem, и для него не нужен curl

Собственный ID в `config.xml` не хранится: это base32 от SHA-256 DER-сертификата, дополненный
контрольными символами Luhn mod 32 и разбитый на группы по семь символов
([device-ids](https://docs.syncthing.net/dev/device-ids.html) [deviceid.go](https://github.com/syncthing/syncthing/blob/main/lib/protocol/deviceid.go)),
то есть производная от `cert.pem`, а не строка из конфига. У Syncthing v1 был флаг `--device-id`, в v2 это подкоманда `syncthing device-id`
([command line](https://docs.syncthing.net/users/syncthing.html)) — статус пробует обе формы.
([syncthing#4390](https://github.com/syncthing/syncthing/pull/4390)), но на незнакомом
диалекте CLI он молчит, а REST недоступен, пока не поднят сервис и не найден рабочий `curl` - на
телефоне, где `bin/curl` оказался нулевым, было недоступно ничего. `bin/syncthing-id` делает то же
самое на чистом `sh`: PEM -> DER (`base64 -d`), `sha256sum`, base32 и контрольные символы; три
fork на весь расчёт, остальное арифметика шелла.

```sh
sh bin/syncthing-id                       # ID из ST_CONF/cert.pem
sh bin/syncthing-id --self-test           # сверка с примером из документации: ждём C5PD
sh bin/syncthing-peer show              # что расшарено и с кем, глазами (GUI-API)
```

`syncthing-status` зовёт его первым и сравнивает с `--device-id` и с GUI-API: если источники
расходятся, это видно сразу. И если вычисленный ID стоит в конфиге как `<device id=...>`,
статус говорит прямо: телефон добавил сам себя, а значит `config.xml` приехал с другого
устройства и папки в нём расшарены тоже не тем.

## syncthing-peer — расшаривание без мыши

`bin/syncthing-peer` ходит в тот же GUI-API, что и браузер (`/rest/config/devices`,
`/rest/config/folders`, `…/<id>` для удаления; изменения применяются сразу, без рестарта —
[config endpoints](https://docs.syncthing.net/rest/config.html)). Нужен рабочий `curl` и
`<apikey>` из `config.xml` — и то и другое находит `connect-env.sh`. Ключи он не трогает:
ID устройства — производная от `cert.pem`, так что ни `add`, ни `drop`, ни `folder`
идентичность не меняют.

```sh
sh bin/syncthing-peer show                                # устройства, папки, кто на связи
sh bin/syncthing-peer add <ID второй стороны> [имя]
sh bin/syncthing-peer name <имя>                          # переименовать своё устройство
sh bin/syncthing-peer folder packages /storage/emulated/0/Documents/Connect/packages \
     <ID компьютера> --type=receiveonly --ignore-delete     # папка, принимающая пакеты
sh bin/syncthing-peer folder <id> <путь> [ID второй стороны]
```

Записывать `drop` без аргумента нельзя: собственный ID удалить можно, но Syncthing тут же
вернёт эту же запись с дефолтным именем `localhost`, и потеряется только то, что ты вчера
задавал сам — имя устройства. Отсюда `name`: `PATCH /rest/config/devices/<свой ID>` с одним
полем `{"name": …}` меняет именно его, ничего не удаляя.

И обратное, о чём я раньше говорил неверно: верхняя `<device>` с собственным ID — это не ошибка
и не «приехавший чужой конфиг». Syncthing держит запись о локальном устройстве сам, потому что
локальный ID по умолчанию входит в расшаренные папки, а к каждому упомянутому в `<folder>`
устройству требуется верхний элемент ([config](https://docs.syncthing.net/users/config.html)).
Синхронизировать это не помогает: соседа в списке всё равно нет.

Одна поправка к прошлому абзацу, уже про деньги: имя локального устройства живёт именно в этой
записи, поэтому `drop` без аргумента (он целился в собственный ID) не «почистил конфиг», а
сбросил имя, заданное в панели, на `localhost`. Отсюда и отказ удалять свой ID без `--force`.

## Как это автозапускается и кто за этим следит

1. FRP-сервис стартует → `HomeSetup.runPass()` проходит по `files/startup/` по алфавиту и запускает
   каждый файл отдельным процессом, не дожидаясь завершения.
2. Рабочий каталог — `files/` (тот же, что у SSH-сессии), окружение: `CONNECT_HOME`, `CONNECT_BIN`,
   `CONNECT_CONF`, `CONNECT_STARTUP`, `HOME`, `TMPDIR`, `PATH=$CONNECT_BIN:…`.
3. Прямой `execve` не удался (CRLF в shebang → `ENOEXEC`) — повтор через `/system/bin/sh <файл>`;
   файл без `+x` (так и приходит из SFTP: 0644) получает бит на месте.
4. Весь вывод прогонов — в `files/startup.log` с метками времени; он же попадает в отчёт «💾 лог»,
   то есть «почему не стартует» видно без adb.
5. Раз в минуту `FrpService` зовёт `runStartupScriptsThrottled()` — это и есть надзор: упал
   Syncthing, следующий прогон его поднимет. Идемпотентность старта (pid-файл + `kill -0`)
   гарантирует, что надзор не множит процессы.

## Про «phantom processes» и почему хитрить бессмысленно

Android 12+ следит не за «моими детьми», а за **количеством процессов в cgroup приложения**:
лимит ~32, при превышении лишние убиваются. Поэтому `nohup`, двойной fork и перепривязка к `init`
от этого не спасают — спасает только поднять лимит (`WRITE_SECURE_SETTINGS` или shell) либо не
плодить процессы. `Hardening.noAdbChecklist()` в приложении печатает, сколько своих процессов мы
сейчас занимаем, — это единственное, что по-лезно смотреть без adb.

## Задел под пакетный менеджер

Следующий шаг — манифест `Documents/Connect/packages.conf`:

```
syncthing  https://github.com/syncthing/syncthing/releases/download/v2.1.7/…-linux-arm64.tar.gz  sha256=…  start=syncthing-start
```

и один конвейер: скачка по своему же SOCKS5/туннелю → sha256 → раскладка в `files/bin/` по ABI →
`+x` → запись в `startup/`. Плюс `files/bin/.versions`, чтобы «обновить всё» было чем считать.
Механизм запуска и надзора уже есть — не хватает только менеджера версий.
