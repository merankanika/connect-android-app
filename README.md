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
```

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
