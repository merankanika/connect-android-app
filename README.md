# Connect

Монолитный Android APK для удалённого управления устройством: FRP-туннель, встроенный SOCKS5-прокси и SSH-сервер (sshd-lite) — всё в одном приложении, без Gradle и без root (но с поддержкой root-устройств).

Собран вручную через `aapt2` + `javac` + `dalvik-exchange` (без Android Studio/Gradle) — подробности в [docs/BUILD.md](docs/BUILD.md).

## Возможности

- **FRP-туннель** (frpc v0.54.0) — проброс SSH/SOCKS5/ADB через внешний VDS с frps
- **Встроенный SOCKS5-прокси** (чистая Java, RFC 1928, опциональная авторизация)
- **SSH-сервер** (sshd-lite, Go) с SFTP — автогенерация RSA-ключа при первом запуске
- **⚡ INIT** — самостоятельная выдача `WRITE_SECURE_SETTINGS` (pm grant / su, без ADB с компьютера) и отключение Android 12+ Phantom Process Killer
- **🔌 ADB** — попытка поднять Wireless ADB daemon через `IAdbManager` Binder reflection
- Многоуровневая живучесть в фоне: `PhoneStateListener` (рестарт после звонка), watchdog-поток каждые 10 сек, `AlarmManager` каждые 3 мин, `AccessibilityService`-вотчдог
- Автосоздание конфигов по умолчанию в `/sdcard/Documents/Connect/`

## Установка

Готовые APK — в [GitHub Releases](https://github.com/merankanika/connect-android-app/releases):
CI режет тег из строки `Connect vN` в `MainActivity.boot()`, файл всегда называется
`Connect.apk`. Версия в дереве (`releases/Connect-v22.apk`) — старый снапшот, неориентируйтесь
на него: актуальная версия — **v39** (собрана CI, подписана тем же ключом, что v22/v34 — ставится
поверх без удаления: `adb install -r`). Подробности — [docs/SIGNING.md](docs/SIGNING.md).

```
1. Установить APK
2. Создать /sdcard/Documents/Connect/frpc.toml (файл с заглушками создаётся сам при первом запуске)
3. START FRP → START SSH
4. ⚡ INIT — выдать WRITE_SECURE_SETTINGS (на root-устройстве заодно снимет Doze/appops/standby)
5. Настройки → Спец. возможности → Connect → ВКЛ
6. (опционально, когда есть компьютер) один раз:
     adb shell sh /sdcard/Documents/Connect/init_connect.sh
```

Бинарники в `files/bin/` запускаются через скрипты-раннеры: `syncthing` подставляет
`--config`/`--data` из `connect-env.sh`, а настоящий бинарник лежит как `syncthing-bin`. Это не
косметика: Syncthing без этих флагов создаёт в `$HOME/.local/state/syncthing` новые ключи и
становится другим устройством, с новым ID.

Сторонние утилиты (Syncthing, curl, sslocal, busybox) кладутся в `files/bin/`, автозапуск —
файлами в `files/startup/`: приложение чинит им `+x`, запускает с домашним каталогом `files/`,
раз в минуту перепроверяет (надзор) и пишет весь вывод в `files/startup.log`. Подробности и
готовые скрипты — [bin/README.md](bin/README.md).

Без adb и root пункт 6 недоступен — приложение само показывает, чего не хватает: при открытии и
при неудачном ⚡ INIT печатается чек-лист (`doze`, `WRITE_SECURE_SETTINGS`, standby-bucket, джобы,
будильник) с подсказкой, какой экран MIUI открыть. Тап по стрке «⚡ INIT» ведёт на экран
разрешений приложения, где на MIUI есть и «Автозапуск», и «Изменение системных настроек».

Скрипт из шага 6 генерируется приложением (`Hardening`): Doze-whitelist, `appops
RUN_ANY_IN_BACKGROUND allow`, `am set-standby-bucket active` и снятие лимита phantom-процессов
через `device_config`. Проверка живучести — в логе приложения строка `страж:` (кнопка «💾 лог»).

Дефолтные SSH-credentials: `connect` / `Myconnect` (порт 8022) — меняются в `sshd.conf`.

## Структура проекта

```
app/src/main/
├── AndroidManifest.xml
├── java/com/connect/app/
│   ├── MainActivity.java          — UI, статус, логи; следит за реальным состоянием процессов
│   ├── FrpService.java            — frpc/frps + SOCKS5 + watchdog + PhoneStateListener + Backoff
│   ├── SshdService.java           — sshd-lite + RSA-ключ (PKCS#8→PKCS#1) + свой watchdog
│   ├── Socks5Server.java          — SOCKS5 (RFC 1928/1929), CONNECT + опциональный remote DNS
│   ├── DnsResolver.java           — UDP A-запрос к выбранному DNS, вместо DNS оператора
│   ├── ConfigReader.java          — автосоздание и разбор конфигов (socks5/sshd/frpc)
│   ├── HomeSetup.java             — HOME для SSH, симлинки Documents/linked, bin/ +x, startup/
│   ├── BusyboxSetup.java          — libbusybox + bb/myip/sysinfo в bin/
│   ├── NetInfo.java / SysInfo.java— network.txt / sysinfo.txt для myip и sysinfo
│   ├── SelfInit.java              — выдача WRITE_SECURE_SETTINGS без ADB (pm grant / su)
│   ├── AdbInitManager.java        — обёртка над SelfInit
│   ├── AdbManager.java            — попытка запуска ADB daemon через Binder
│   ├── WatchdogReceiver.java      — AlarmManager (1 мин), BOOT_COMPLETED, MY_PACKAGE_REPLACED
│   ├── Guard.java / GuardJobService.java — страж: джоба раз в 15 мин + диагностика живучести
│   ├── Wanted.java                — межпроцессные флаги «что должно работать» и state-файлы
│   ├── Hardening.java             — init_connect.sh: Doze/appops/standby/phantom-лимиты
│   └── ConnectAccessibilityService.java — доп. уровень живучести (проверка раз в 30 сек)
├── jniLibs/{arm64-v8a,armeabi-v7a}/
│   ├── libfrpc.so   — frp client v0.54.0 (Go, кросс-компилирован)
│   ├── libfrps.so   — frp server v0.61.1
│   └── libsshd.so   — sshd-lite (форк jpillora/sshd-lite, commit 7f42235)
└── res/

bin/                         — утилиты: что кладётся в files/bin/ на устройстве
├── syncthing                — раннер: подставляет --config/--data, см. ниже
│                              (бинарник рядом называется syncthing-bin и в git не лежит —
│                               он весит ~40 МБ: скачиваешь сам, кладёшь в files/bin/)
├── connect-env.sh           — один источник путей для всех скриптов (обязателен)
├── syncthing-start|stop|restart|status|id|peer
│                              (id — ID устройства из cert.pem, работает без сети и без curl)
├── busybox, curl, sslocal   — то, что удобно иметь в SSH-сессии (curl — именно в bin/, не рядом)
startup/                     — шаблоны автозапуска: что кладётся в files/startup/
└── 01-syncthing.sh
```

## Сторонние утилиты: как это запускается и кто за этим следит

Приложение умеет поднимать чужие долгоживущие процессы без root и без adb. Схема из трёх
уровней, и каждый уровень проверяется отдельно:

**1. `files/bin/` — инструменты.** Любая выгрузка по SFTP попадает в домашнюю папку приложения,
а `targetSdkVersion=28` (как у Termux) разрешает исполнение файлов из собственных данных.
Android не вешает `+x` на загруженное по SFTP (файл приходит 0644), поэтому `HomeSetup.ensureBinExecutable()`
чинит биты на всём в `bin/` при старте сервиса и далее раз в минуту.

**2. `files/startup/` — что должно запуститься.** Файлы вида `NN-имя.sh` исполняются по алфавиту
каждым отдельным процессом; приложение их не ждёт (демон может жить вечно). Рабочий каталог —
`files/`, то есть ровно тот же, что у SSH-сессии, плюс переменные `CONNECT_HOME`, `CONNECT_BIN`,
`CONNECT_CONF`, `CONNECT_STARTUP`. Если прямой `execve` не удался (например, Windows-перевод строк
ломает shebang → `ENOEXEC`) — файл перезапускается через `/system/bin/sh`. Весь вывод прогона
пишется в `files/startup.log`, а не в logcat: без adb смотреть больше некуда, и этот же файл
попадает в отчёт «💾 лог».

**3. Надзор.** Раз в минуту `FrpService` вызывает `runStartupScriptsThrottled()` — тот же прогон
`startup/`. Чтобы это не множило процессы, стартовые скрипты обязаны быть идемпотентными:
`syncthing-start` смотрит pid-файл и `kill -0`, и если процесс жив — выходит.

### Syncthing: почему бинарник и скрипт — разные файлы

`bin/syncthing-bin` — это бинарник. `bin/syncthing` — скрипт-раннер, который подставляет
`--config=$ST_CONF --data=$ST_DATA` (если эти флаги не переданы явно) и при запуске без аргументов
вызывает `serve`. Разделение принципиальное: Syncthing без флагов берёт домашний каталог по
умолчанию (`$HOME/.local/state/syncthing`) и при первом запуске **генерирует там новые key.pem и
cert.pem**, а из них складывается ID устройства ([syncthing-config](https://docs.syncthing.net/users/config.html)).
Забытый флаг — и ты расшариваешь папки уже с другим устройством; выглядит это ровно как
«Syncthing не работает». Раннер делает так, что разойтись путями невозможно, а заодно
не даёт запустить сам себя (если `syncthing-bin` вдруг окажется скриптом).

Пути заданы в одном месте — `bin/connect-env.sh`: конфиг в `Documents/Connect/syncthing-config`
(правится руками и виден из файлового менеджера, в том числе когда SSH не поднялся), база
индексов — в `files/syncthing-data`, веб-морда на `127.0.0.1:8384`. Хочешь держать ключи в
приватных данных — положи переопределение в `bin/syncthing-local.sh`, скрипты его подхватят.

### Как положить скрипты на телефон

Ни сеть, ни DNS для этого не нужны — и хорошо, потому что оба играют против нас. Обычный
`curl`/`wget`/`busybox` на Android не резолвит имена: `/etc/resolv.conf` отсутствует, резолвер
отдаётся только через binder-сервис [DnsResolver](https://developer.android.com/reference/android/system/net/resolver/DnsResolver)
из демона `netd` ([DnsResolver.cpp](https://android.googlesource.com/platform/system/netd/+/master/server/DnsResolver.cpp)),
о котором статический бинарник из `/data` не знает; интернет при этом живой, и Syncthing спокойно
доходит до discovery и relay. А heredoc под `mksh` (`/system/bin/sh`) тем более бесполезен: mksh
реализует его временным файлом в `/data/local`, куда приложению нельзя писать, — `cat` создаёт
файл нулевым, `chmod 700` проходит, и «запись» выглядит успешной. Дальше этот нулевой файл
«успешно» исполняется с кодом 0, и начинается охота за фантомами.

Поэтому всё доставляется **одним самораспаковывающимся файлом**
[`dist/connect-bootstrap.sh`](https://github.com/merankanika/connect-android-app/blob/main/dist/connect-bootstrap.sh),
где тела скриптов записаны `printf`-ом по байтам (octal escape: ни временных файлов, ни
цитирования). Собирается из `bin/` и `startup/` командой `sh tools/make-bootstrap.sh` и
отказывается строить, если в исходнике попадётся heredoc или CRLF.

1. WinSCP/SFTP → `connect-bootstrap.sh` в `/data/user/0/com.connect.app/files/`, бинарники
   (`curl`, при желании `busybox`) — сразу в `bin/`;
2. `sh connect-bootstrap.sh` → 11 файлов, права 700, и в конце сам вызывается `bin/syncthing-status`;
3. рапорт проверяется непустотой файла (`-s`), а не кодом `chmod`: пустой файл — это
   `! bin/web пустой — не записался`, а не `+`.

Частая своя же ловушка: `curl` доезжает по SFTP до `files/`, а скрипты ждут его в
`files/bin/` - лечится одним `mv curl bin/curl`.

Тот же контроль вшит в `connect-env.sh`: любой нулевой `syncthing`, `web` или `curl` в `bin/`
вспоминается в stderr при каждом запуске скрипта. Ручной `chmod` вообще не нужен —
`HomeSetup.ensureBinExecutable()` раз в минуту довыставляет бит исполнения всему, что появилось в
`bin/` и `startup/` (загрузка по SFTP всегда приносит 0644). Исключение — `bin/busybox`: это
симлинк на `bb`, и `chmod 700 bin/*` на нём справедливо падает с `Permission denied`.

Для будущих загрузок из репозитория есть `bin/web` (он же `bin/wget` с флагами wget): способ
перебирается сам — SOCKS5 приложения с `--socks5-hostname` (резолвит само приложение), DoH на
`1.1.1.1`, жёсткая таблица `--resolve` (raw/objects.githubusercontent.com — anycast
`185.199.108.133`, стабильно [dns.google](https://dns.google/resolve?name=raw.githubusercontent.com&type=A)) —
и только потом прямая попытка. Перебивается `WEB_VIA=socks|doh|table|direct`, подглядывается
`WEB_VERBOSE=1`.

```sh
bin/syncthing-status      # pid, myID, ВСЕ найденные комплекты ключей, слушатели, ERR/WRN
bin/syncthing-start       # поднять (если не жив)
bin/syncthing serve --no-browser   # то же serve, но с правильными путями
cat files/startup.log     # что реально произошло при автозапуске
```

### Переустановка приложения без потерь

Правило проекта: **всё ценное — на общей памяти**, `files/` считается расходным. Приложение
можно удалить и поставить заново, и ничего не должно сломаться. Что для этого лежит в
`Documents/Connect/`: конфиги (`frpc.toml`, `sshd.conf`, `socks5.conf`), ключ Syncthing с
конфигом, хост-ключ sshd-lite (переехал в v40 — иначе после переустановки `REMOTE HOST
IDENTIFICATION HAS CHANGED`), и склад инструментов `store/{bin,startup}`.

Склад нужен потому, что исполнять файлы из `/storage` нельзя: рабочие `bin/` и `startup/`
обязаны лежать в `files/`, а они стираются вместе с приложением. Копия держится на sdcard,
и `HomeSetup.restoreFromSharedStore()` разворачивает её обратно при первом старте сервиса
(файлы, которые генерирует само приложение — `bb`, `busybox`, `myip`, `sysinfo`,
`profile.sh`, `libbusybox.so`, — не перекрываются, их пересоздаёт `BusyboxSetup`). Наполнение
склада — `bin/connect-backup`, он же `bin/connect-backup` идемпотентен и копирует только
изменившееся.

```sh
bin/connect-backup          # после того, как долил бинарники или поправил startup/
bin/syncthing-set-password     # пароль на веб-морду: конфиг с ключом лежит на общей памяти
```

Чем это оплачено, честно: `key.pem` и `config.xml` (вместе с apikey морды) на `/sdcard`
читаются любым приложением с доступом к файлам, а [документация Syncthing](https://docs.syncthing.net/users/config.html)
требует хранить ключ приватно. Практический минимум — пароль на GUI (`syncthing-set-password`
ставит его `generate`-ом, сертификат устройства не трогает, ID остаётся тот же); кто хочет
строже — переносит дом Syncthing во внутренние данные через `bin/syncthing-local.sh`.

Что всё-таки теряется при удалении: база индексов Syncthing (`files/syncthing-data`) и
скачанные вручную утилиты до первого `connect-backup`. Индексы восстанавливаются сканированием
расшаренных папок — при `documents=…/Documents` это минуты, а не часы; сознательно оставляем SQLite
на внутренней памяти, потому что на FUSE-хранилище она работает хуже.

Живучесть Syncthing — та же, что у frpc и sshd-lite, с одной поправкой: Android 12 считает
«phantom»-процессы по cgroup приложения ([PhantomProcessList](https://raw.githubusercontent.com/aosp-mirror/platform_frameworks_base/android12-release/services/core/java/com/android/server/am/PhantomProcessList.java)),
поэтому `nohup` и двойной fork от лимита не спасают — экономим количество процессов и обязательно
собираем умерших (`waitFor()`), иначе зомби остаётся в этом счёте.

## Текущее состояние и ToDo

Подробный и честный статус — что проверено на реальных устройствах, что
работает лишь частично, что выброшено и почему — см. **[STATUS.md](STATUS.md)**.
Это основной документ для тех, кто форкает проект: короткая версия ниже,
полная картина там.

## Известные ограничения / TODO

- **Нужен root или adb, чтобы снять ограничения системы полностью**: `deviceidle`-whitelist,
  `appops RUN_ANY_IN_BACKGROUND`, ручной standby-bucket — из прав приложения эти команды недоступны.
  Без них приложение живёт на том, что ему оставило ОС: foreground-сервис, две джобы JobScheduler,
  будильник, AccessibilityService и отдельный процесс `:guard`.
- **После `adb shell am force-stop` (и свайпа карточки на части прошивок) приложение не воскреснет
  само** — это не баг вотчдога, а stopped-состояние Android: система снимает pending-интенты и не
  доставляет приложению широковещательные рассылки до следующего ручного запуска. С v36 активность
  исключена из Recent, чтобы этот путь вообще не срабатывал случайно.

- ADB Wireless Pairing (SPAKE2+TLS, Android 11+ pairing code) не доведён до конца — протокол разобран (см. [STATUS.md](STATUS.md)), но TLS-handshake внутри pairing-пакетов не стабилен, а кода этой ветки в репозиториях нет. Текущий путь инициализации — через `pm grant`/`su` напрямую.
- SOCKS5 поддерживает только COMMAND=CONNECT: UDP ASSOCIATE (QUIC/HTTP3, голосовой трафик) и BIND отклоняются.
- `AdbManager.tryEnableViaIAdbManager()` использует скрытые hidden API через reflection — может не работать на части прошивок (особенно MIUI/HyperOS).
- Android 12+ Phantom Process Killer отключается через `WRITE_SECURE_SETTINGS`, но это настройка уровня `Settings.Global` — не проверено на всех версиях HyperOS.

## Лицензия

Личный проект для собственной инфраструктуры. Используй на свой страх и риск — особенно в части автоматической выдачи системных разрешений.

## Домашний каталог Syncthing по умолчанию

С 1.27.0 голый бинарник без `--config/--data` берёт `$XDG_STATE_HOME/syncthing` или
`$HOME/.local/state/syncthing`, а HOME в SSH-сессии этого приложения указывает на `files/`.
Значит один случайный `syncthing serve` создаёт во внутренних данных вторую личность со своим
`cert.pem`, и порты 8384/22000 начинают делиться между двумя инстансами. Раннер
(`bin/syncthing`) оба флага подставляет всегда; всё, что лежит в
`files/.local/state/syncthing`, — следы таких запусков, а не настоящие соседи.
