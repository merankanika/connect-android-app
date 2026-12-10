# Connect — текущее состояние проекта

Этот файл — честная картина "что реально работает, что нет, и что дальше" на
момент последнего коммита. Если форкаешь проект — начни отсюда, а не с
README, README рассказывает что приложение умеет в целом, а этот файл —
что из этого проверено на реальных устройствах.

Текущая версия: **v39**. Предыдущие: v38 ([run #20](https://github.com/merankanika/connect-android-app/actions/runs/48398203336)), v37, собранная CI с первого прогона (run #19, зелёный), опубликована как релиз
`v37` на коммите `ef01952`; `versionCode 37`, подпись тем же ключом
(`c54abcd1…b966b435`) — проверено по скачанному APK, как и у v22/v34/v36. Предыдущая — v36, run #18.
на коммите `70e4a2f`. Отдельного релиза `v35` нет: сборка v35 упала на четырёх ошибках javac
(импорты `android.net`, скрытый API `JobParameters.getReason()`, несуществующий
`Settings.Global.delete()`, сигнатура `setBackoffCriteria`), исправлена тем же коммитом —
правки v35 живут внутри v36. `versionCode`/`versionName` теперь тоже берутся из строки
`Connect vN` в `MainActivity` (см. docs/SIGNING.md). Файл `releases/Connect-v22.apk` в дереве —
устаревший снапшот, свежие APK только в GitHub Releases.
CI подтверждён зелёным: сборка из исходников через GitHub Actions
воспроизводит собранный вручную APK байт-в-байт по функциональности
(см. `.github/workflows/build.yml`).

---

## ✅ Что работает и проверено на устройствах

- **frpc-туннель** (v0.54.0) — пробрасывает SSH/SOCKS5/ADB порт через внешний
  VDS с frps. Проверено на TV box (Android 11, root с завода) и Redmi 12C
  (Android 12, без root, MIUI).
- **SOCKS5-прокси** (чистый Java, RFC 1928) — проверено через Proxifier,
  работает как напрямую в локалке, так и через frp-туннель.
- **SSH-сервер (sshd-lite)** с SFTP — проверено подключением через KiTTY и
  WinSCP. Дефолтные креды `connect`/`Myconnect`, порт 8022.
- **Автосоздание конфигов** при первом запуске (`socks5.conf`, `sshd.conf`,
  `frpc.toml.example`) в `/sdcard/Documents/Connect/`.
- **⚡ INIT** — самовыдача `WRITE_SECURE_SETTINGS` без USB/ADB, через
  `pm grant` напрямую (работает если процесс уже имеет нужные права) или
  через `su` (TVBox с root, нестандартный синтаксис `su 0 sh -c`).
  Также применяет через `Settings.Global`:
  - `adb_wifi_enabled=1`, `adb_port=5555`
  - `settings_enable_monitor_phantom_procs=false` — отключение
    Android 12+ Phantom Process Killer (см. ниже, почему это критично)
  - `app_standby_enabled=0`
- **Живучесть в фоне**, многоуровневая:
  - `PhoneStateListener` — перезапускает процессы через 2 сек после
    завершения звонка (на MIUI звонки агрессивно убивают foreground-сервисы)
  - watchdog-поток внутри `FrpService`, проверка живости процессов раз в 10 сек
  - `AlarmManager` раз в минуту: `setExactAndAllowWhileIdle`, если разрешены точные
    будильники, иначе `setAndAllowWhileIdle` (не требует `SCHEDULE_EXACT_ALARM` и в Doze
    будит надёжнее, чем `setInexactRepeating`)
  - `AccessibilityService`-вотчдог как независимый резервный канал
    (Accessibility-сервисы система убивает крайне редко)
  - Проверено: сервис переживает входящий звонок и возврат из фона.

## ⚠️ Частично работает / с оговорками

- **`AdbManager` (кнопка 🔌 ADB)** — попытка поднять Wireless ADB daemon
  через `IAdbManager` Binder reflection (`transact(7, ...)` —
  `TRANSACTION_setWifiEnabled`). Код есть, компилируется, но **не
  подтверждено успешным запуском daemon на реальном Redmi 12C/HyperOS** —
  тестирование застряло на стадии диагностики прав. Если ADB daemon не
  поднимается — это ожидаемо на части прошивок, нужен fallback через
  `SystemProperties.set("service.adb.tcp.port", "5555")` (тоже в коде, тоже
  не подтверждён).
- **Phantom Process Killer disable** — применяется через
  `Settings.Global.putString`, но это недокументированный флаг
  (`settings_enable_monitor_phantom_procs`). Эффект *вероятно* устраняет
  убийство sshd-lite каждые ~7 минут (было видно в логах как
  `PhantomProcessRecord ... died`), но полный цикл "применили → неделя
  работы без перезапусков" не прогнан до конца.
- **SELinux AVC denials** в логах (не фатальные, не мешают работе, но
  шумят):
  - `denied {read} somaxconn` (proc_net)
  - `denied {setattr} libsshd.so` (apk_data_file) — значит
    `setExecutable()` на повторных запусках молча не срабатывает, но
    бинарник остаётся исполняемым с первого раза, так что падений это не
    вызывает.

## ❌ Не доделано / выброшено

- **ADB Wireless Pairing (SPAKE2 + TLS)** — самая крупная незавершённая
  ветка работы. Цель была: устройство без root и без предварительного USB
  подключения само проходит официальный протокол сопряжения Android 11+
  (6-значный код с экрана "Подключить устройство с кодом"), получает
  доверенный ключ и дальше работает полностью автономно.

  Что выяснили в процессе (пригодится, если кто-то продолжит):
  - Заголовок pairing-пакета — **2 байта** (`version`, `type`), **без поля
    длины** для SPAKE2-сообщений — они фиксированного размера (32 байта
    для x25519). Поле длины (4 байта, big-endian) есть только у
    `MSG_TLS_PAYLOAD` (type=3) и `MSG_EXCHANGE_CERTS`.
  - После успешного SPAKE2-обмена сервер сразу переходит к
    `MSG_TLS_PAYLOAD` (type=3) — TLS handshake идёт *внутри* pairing-пакетов,
    а не как отдельное TLS-соединение поверх сокета.
  - SPAKE2-имена сторон обязаны включать настоящий null-byte
    (`"adb pair client" + "\u0000"`), а не литерал `\0` в Java-строке (это
    баг, на который убили отдельную сессию отладки).
  - `io.github.muntashirakon:spake2-java` (чистая Java, совместима с
    BoringSSL) — подходящая библиотека под SPAKE2/x25519, но в проекте её
    **нет**: сборка идёт через `aapt2 + javac` без Gradle и без менеджера
    зависимостей, так что «подключена» было недостоверным утверждением.
    Потребовалось бы либо положить `.jar` в репозиторий и добавить его в
    classpath `javac`/`dalvik-exchange`, либо переписать SPAKE2 на своём коде.
  - Не доделано: `SSLEngine`-based TLS handshake через кастомный
    `PairingTlsStream`, который заворачивает/разворачивает TLS payload в
    pairing-пакеты. Финальный тест с реальным Xiaomi/MIUI pairing screen не
    пройден — стадия «TLS handshake запускается, но не завершается надёжно».
  - **Важно про поиск кода:** `AdbWirelessPairing.java` и
    `AdbPairingOverlay.java` **отсутствуют не только в этом репозитории, но и
    в апстриме `cladepa/connect-app-android`** — проверено перебором имён
    файлов во всех коммитах обоих репозиториев (18 + 3 коммита). Эта ветка
    жила только в рабочей директории прошлой сессии и никуда не закоммичена.
    Если исходники не сохранились локально — начинать придётся с нуля.
  - Решение отложено в пользу более простого пути: `⚡ INIT` через
    `pm grant`/`su` напрямую. Он покрывает 90% сценариев (рутованные
    устройства — полностью автоматически; нерутованные — одна команда
    через ADB/SSH разово).
  - **Если будешь продолжать эту ветку** — ищи в истории git файл
    `AdbWirelessPairing.java` и `AdbPairingOverlay.java` (floating-окно
    поверх настроек для ввода кода и порта вручную — на части прошивок
    порт pairing-сервиса не совпадает с портом из QR/текстового приглашения,
    реализован ручной ввод с кнопкой сканирования диапазона
    37000–44000).

- **Go-исходники frpc/frps/sshd-lite не входят в репозиторий** — только
  готовые `.so`. Сборка фронтелась через кросс-компиляцию с кастомными
  `replace`-директивами в `go.mod` (блокировка `proxy.golang.org` в
  окружении сборки потребовала точечных git-зеркал для `golang.org/x/*`).
  Если нужно пересобрать бинарники — это отдельная задача. Ориентиры: форк
  `jpillora/sshd-lite` (коммит `7f42235`, go 1.21) и frp v0.54.0, кросс-компиляция
  под `GOOS=android GOARCH=arm64/arm` + CGO для `.so`-обёртки.
  *Устаревшая ссылка:* текст выше отсылал к `CHANGELOG` — такого файла в
  репозитории нет ни в одном коммите, история подробностей живёт только в
  сообщениях коммитов (`git log`), их и читать.

## 🔧 v35 — аудит и что починено (2026-12-09)

Прогнан ручной аудит всего Java-кода (1587 строк в 15 классах) после того, как предыдущая
ветка разработки упёрлась в серию правок с регрессиями. Найдено и исправлено:

- **SOCKS5 рвал любое соединение, простаивавшее 15 секунд.** `setSoTimeout(15000)`
  ставился на клиентском сокете и оставался действовать на всё время relay — SSH-through-proxy,
  TLS-сессии, долго открытые вкладки и чаты рвались молча «когда захочется». Таймер снимается
  сразу после отправки CONNECTED-ответа. Самый серьёзный пункт: в тестах не проявлялся,
  потому что Proxifier гонял короткие HTTP-запросы.
- **`enabled=false` в `sshd.conf` запускал бесконечный цикл старт↔стоп.** Сервис
  останавливался, `onDestroy` видел `sshd_run=true` и слал `RESTART_SSHD`, дальше по кругу.
  Теперь при выключенном конфиге сбрасываются и pref, и флаг «остановлен пользователем».
- **Живой сервис + мёртвый процесс sshd-lite был невидим.** У `SshdService` своего вотчдога
  не было: перезапуск случался только вместе со смертью всего сервиса либо по внешнему
  будильнику. Добавлен watchdog-поток (10 сек) на том же `Backoff`, что и у frpc.
- **`startForeground()` вызывался после разбора action.** Кнопка STOP поднимает сервис через
  `startForegroundService()`; если сервис к этому моменту уже убит системой, `startForeground`
  не успевал выполниться за ~5 сек — `RemoteServiceException` и падение приложения. Теперь
  `startForeground` — первая строка в `onStartCommand` обоих сервисов.
- **Канал уведомлений создавал только `FrpService`.** SSH без FRP (вотчдог после загрузки,
  отдельная кнопка) публиковал notification в несуществующий канал, и он терялся. Канал
  вынесен в `FrpService.ensureChannel(ctx)`, вызывается из обоих сервисов.
- **UI врал.** `shouldRun()`/`sshd_run` означают «пользователь просил запуск», а не «процесс
  жив». Статусы читают `FrpService.frpcAlive`/`SshdService.processAlive`, текст уведомления
  больше не показывает «Running», когда frpc не поднят (видно `заполни frpc.toml` или
  `пауза перед перезапуском`), экран обновляется сам раз в 5 сек, а не только после
  «свернуть → вернуть».
- **`DnsResolver` верил любому пришедшему ответу.** Сокет не был `connect`'нут (ответ мог
  прислать кто угодно), id/QR/TC/rcode не проверялись, парсер шёл по смещениям без границы
  пакета — битый или враждебный ответ ронял обработчик в `ArrayIndexOutOfBoundsException`.
  Добавлены все проверки, буфер 512 → 4096, литералы IPv4/IPv6 больше не уходят в DNS.
- **SOCKS5: поток на подключение без потолка.** 128 одновременных клиентов — это ~384 потока
  на телефоне. Добавлен лимит `MAX_CLIENTS`, валидация версии протокола в greeting и в
  запросе, корректные REP-коды (`0x07` command not supported, `0x08` address type not
  supported) вместо «просто закрыть сокет».
- **Мелочи:** убран мёртвый `LOCKED_BOOT_COMPLETED` (receiver не `directBootEnabled` — до
  разблокировки нет ни `/sdcard`, ни SharedPreferences); на Android 13+ запрашивается
  `POST_NOTIFICATIONS`, иначе foreground-уведомление не видно; `kill()` в SshdService
  выполняется под тем же `lock`, что и запуск, чтобы вотчдог не поднял процесс после STOP.

**Что подтверждено сборкой (run #18):** APK v36 собран, подписан тем же ключом, что v22 и v34
(SHA-256 `c54abcd12b173618b6077bc2fd89cdeed52e35342f52bbf95f980b86b966b435` — сверено по
спущенному APK) → обновление идёт `install -r`, без удаления и потери `files/ssh_host_key`.
В `classes.dex` присутствуют `Guard`, `GuardJobService`, `Hardening`, `Wanted`; в бинарном
манифесте — `:guard`, `GuardJobService`, `excludeFromRecents`, `versionName=v36`.
**Чем НЕ проверено:** поведение на устройстве — компиляция и подпись не равны «живёт сутки».
Ниже чек-лист, что именно смотреть в логе после установки.

## 🔦 v36 — живучесть: почему «не просыпается, пока не запустишь руками»

Суточный тест текущей сборки (v34/v35) на реальном устройстве: процессы не восстанавливаются,
пока приложение не откроишь заново. Экономия батареи отключена, автозапуск в MIUI разрешён.
Это типичный сценарий не «убили процесс», а **выход из stopped-состояния**:

- На MIUI/HyperOS свайп карточки в «Недавних» = force-stop. Android 15 официально снимает все
  pending-интенты приложения при входе в stopped-состояние, а система до этого добавляет
  `FLAG_EXCLUDE_STOPPED_PACKAGES` к широковещательным рассылкам по умолчанию — то есть
  и `AlarmManager`, и `BOOT_COMPLETED`/`USER_PRESENT`/`MY_PACKAGE_REPLACED` молчат, пока
  приложение снова не запустят вручную. Никакой вотчдог внутри приложения тут не поможет:
  его просто некому запускать.
- Вторая половина причины — **App Standby Buckets**: приложение, которым не пользовались несколько
  дней, уезжает в `frequent`/`rare`, и именно там лимитируются джобы, будильники и FCM-доставка
  (то, почему Telegram/WhatsApp «просыпаются»: их активно используют, они в `active`/`working_set`,
  плюс их будит GCM-канал, а не собственный будильник). Проверить: `UsageStatsManager.getAppStandbyBucket()`
  для своего пакета разрешения не требует.
- Третья — `max_phantom_processes` лежит в **DeviceConfig** (`activity_manager`), а не в
  `Settings.Global`: прошлая версия ⚡ INIT писала его в Global, где эта запись ничего не меняет.
  Плюс DeviceConfig периодически синхронизируется и возвращает дефолт.

Сделано:

- **`excludeFromRecents`** у активности: задачу, которой нет в «Недавних», свайпом не убить —
  самый частый способ случайно попасть в stopped-состояние устранён на корню.
- **Процесс `:guard`**: `WatchdogReceiver`, `ConnectAccessibilityService` и новая периодическая
  джоба живут отдельным процессом. LMK/phantom-killer/краш-цикл основного процесса стража не
  касается, и он поднимает сервисы заново.
- **`GuardJobService` + JobScheduler**: джоба раз в 15 минут с `setPersisted(true)` — триггер,
  который не зависит от наших PendingIntent и переживает перезагрузку (в отличие от будильника).
- **Файловые флаги намерений (`Wanted`)** вместо SharedPreferences для межпроцессного состояния:
  кэш SharedPreferences между процессами не синхронизируется, страж мог вечно читать «не надо запускать».
  Запись — temp+rename с temp-файлом на каждый pid.
- **`Hardening` + `init_connect.sh`**: Doze-whitelist, `appops RUN_ANY_IN_BACKGROUND/RUN_IN_BACKGROUND allow`,
  `am set-standby-bucket active`, снятие phantom-лимитов через `device_config`. На root-устройстве
  применяется самими (⚡ INIT, с отдельным статусом по каждой команде), без root — одна команда
  с компьютера: `adb shell sh /sdcard/Documents/Connect/init_connect.sh`.
- **Диагностика живучести вместо догадок**: в лог и в файл `files/state.guard` пишется строка вида
  `хочу: frp=1 sshd=1 | страж: job=есть alarm=есть | doze=игнорим bucket=rare | frpc:жив (12с назад) | sshd-lite:мёртв`.
  `Guard.alarmScheduled()` проверяет существование PendingIntent через `FLAG_NO_CREATE` — если при
  `should_run=true` будильника нет, значит система его сняла (stopped-состояние), и это видно сразу.
- **⚡ INIT больше не пишет вслепую**: каждая запись в `Settings.Global` читается обратно и сверяется,
  мусор `_test_<ts>`/`_chk` из таблицы настроек удаляется, а `AdbInitManager.isInitialized()`
  использует тот же тест.
- **`NetworkCallback` в FrpService**: при возврате/смене сети frpc перезапускается сразу, не дожидаясь
  минутного healthCheck (закрывает прошлый ToDo №5 про «процесс жив, туннель мёртв»).
- **Отсутствие «самоотравления» вотчдога**: перестановка будильника (`Guard.schedule`) теперь только из
  тех мест, где она не может его отодвигать в бесконечность (приёмник alarm, джоба, открытие приложения).

### Чек-лист для устройства (это не код, но без него код бессилен)

1. `adb shell sh /sdcard/Documents/Connect/init_connect.sh` — один раз, Doze/appops/bucket.
2. MIUI: Автозапуск = Разрешить; «Батарея → Без ограничений» (уже есть); не вычищать приложение
   «Очисткой» в менеджере; в «Безопасность → Функции доступа» Connect не отключать.
3. Не свайпать карточку Connect из Recent (с v36 её там просто нет).
4. Проверить после суток: открыть приложение → в логе строка `страж:`; `bucket` должен быть
   `active`/`working_set`, `job=есть`, `alarm=есть`. Если `alarm=НЕТ` при `frp=1` — приложение
   было в stopped-состоянии, ищите, кто его стопит (MIUI-клинер, «экономия», adb-политики).

## 🛡 v37 — режим «без ADB и без root» (Redmi 12C, MIUI 12)

ADB отложен: на MIUI 12 для него нужен аккаунт Mi, а вместе с ним включается и весь MIUI-комбайн
(сервисы, уведомления, реклама), который на слабом железе стоит дороже, чем решаемая им задача.
Значит часть мер v36 на этом устройстве просто недоступна — и это надо признать прямо:

| Мера v36 | Требуется | На Redmi 12C без adb |
|---|---|---|
| `dumpsys deviceidle whitelist +pkg` | shell/root | ✗ недоступно |
| `cmd appops set … RUN_ANY_IN_BACKGROUND allow` | shell | ✗ недоступно |
| `am set-standby-bucket … active` | shell | ✗ недоступно |
| `device_config … max_phantom_processes` | shell | ✗ недоступно |
| «без ограничений» для батареи | пользовательский диалог | ✓ есть (и есть в v36) |
| `settings put global app_standby_enabled 0`, `settings_enable_monitor_phantom_procs=false` | WRITE_SECURE_SETTINGS | ✗ на MIUI 12/12C пункта «Изменение системных настроек» нет; остаётся shell (см. раздел v39) |
| JobScheduler / AlarmManager / FGS / AccessibilityService / `:guard` | нет | ✓ работают |

Что добавлено в v37 именно под это ограничение:

- **`CrashGuard`** — необработанные исключения пишутся в `files/crash.log` (поток, стек, версия,
  строка `страж:`), после чего страж переставляется, а прежнее поведение сохранено: процесс всё
  равно умирает и поднимается по `START_STICKY`, но теперь есть чем ответить на «почему вылетело».
  Хвост файла попадает в сохраняемый лог, так что crash-регрессии видно без logcat.
- **Вторая джоба, просыпающаяся по сети** (`JOB_ID_NET`, `setRequiredNetworkType(NETWORK_TYPE_ANY)`
  + `setPersisted`): с 7.0 статический приёмник на `CONNECTIVITY_CHANGE` не вызывается, и джоба с
  сетевым условием — штатная замена. Даёт пробуждение после обрыва и после перезагрузки, не
  завися от наших PendingIntent (в отличие от будильника).
- **Чек-лист живучести прямо в приложении** (`Hardening.noAdbChecklist`): печатается при открытии
  и когда ⚡ INIT не смог ничего сделать. Отмечает ✓/✗ по факту: «без ограничений», право писать в Global, bucket,
  джобы, будильник — и говорит, какой экран MIUI открыть для каждого ✗.
- **Тап по статусу ⚡ INIT** открывает экран разрешений приложения (MIUI `APP_PERM_EDITOR`,
  иначе обычные «Приложения → Connect») — там и «Автозапуск», и «Изменение системных настроек».
- **Сохраняемый лог теперь = диагностический отчёт**: сводка `Guard.diag()`, счётчик крашей,
  чек-лист, содержимое `state.guard`/`state.frp`/`state.sshd` и хвост `crash.log`. Файл лежит в
  `Documents/Connect/`, забирается по SFTP — то есть разбор возможен без adb вообще.

### Что это значит для «Telegram тоже живёт»

Разница не в одном трюке, а в сумме: мессенджер активно открывается человеком (держит
`active`/`working_set` bucket), имеет FCM-канал (пуш приносит система, а не наш будильник),
и его не вычищают из Recent. Из этого списка нам доступны: bucket (через регулярное открытие),
FCM-замена в виде двух джоб + будильника + a11y, и «не вычищают» — с v36 задача вообще
исключена из Recent. Остальное (appops, deviceidle-whitelist, ручной bucket) упирается в shell:
это придёт вместе с ADB или root, не раньше.

## 📦 v38 — `bin/` как каталог пакетов и починка автозапуска

`bin/` в репозитории = зеркало `files/bin/` на устройстве: бинарники (busybox, curl, sslocal,
syncthing) выгружаются туда по SFTP, исполняемые биты приложение чинит само. Управленческие
скрипты (`connect-env.sh`, `syncthing-start|stop|status|restart`) и шаблон автозапуска
(`bin/startup/01-syncthing.sh`) теперь имеют источник в репозитории — см. [bin/README.md](bin/README.md).

### Почему Syncthing не стартовал сам

Приложение запускало `files/startup/*` так:

```java
new ProcessBuilder(f.getAbsolutePath());   // без /system/bin/sh
pb.directory(dir);                          // cwd = files/startup/
Log.d(TAG, …);                              // вывод — в logcat
```

Отсюда три независимых дефекта, и все три бьют именно по автозапуску (вручную же всё работало):

1. **Рабочий каталог — `files/startup/`**, поэтому `bin/syncthing-start` из `01-syncthing.sh`
   разрешался в `files/startup/bin/syncthing-start` → «No such file or directory». Из SSH
   та же команда работает, потому что там cwd = `files/` — отсюда и ощущение «вручную заводится,
   автоматически нет». Теперь `pb.directory(filesDir)`: cwd совпадает с домашней папкой сессии,
   плюс скриптам больше не на что полагаться — есть `CONNECT_HOME`/`CONNECT_BIN`/`CONNECT_CONF`.
2. **Вывод уходил в `Log.d`**, то есть в logcat, который без adb недоступен. Ошибка была, но
   ни в каком месте, куда пользователь может посмотреть. Теперь весь прогон пишется в
   `files/startup.log` (метки времени, код возврата, хвосты логов упавшего демона) и попадает
   в отчёт «💾 лог»; одной строкой summarizer сообщает «неудачных запусков: N».
3. **Одиночный прогон при старте FRP** — сторонним демонам не было надзора: frpc и sshd
   перезапускаются вотчдогом, syncthing — никто. Теперь `FrpService` раз в минуту зовёт
   `runStartupScriptsThrottled()`, а `syncthing-start` сделан идемпотентным (pid-файл +
   проверка живости), так что надзор не множит процессы.

Заодно: если файл положен без `+x` (так и приходит из SFTP: `createNewFile` даёт 0644) — бит
ставится на месте, а не «молча пропускаем»; если прямой `execve` не удался (CRLF в shebang →
`ENOEXEC`) — повтор через `/system/bin/sh <файл>` и явная пометка в журнале, что файл с CR.

### Ловушка, которую стоило записать

`--config`/`--data` задают, где лежат `key.pem`/`cert.pem`, то есть **ID устройства**. Ручной
`syncthing` без флагов (как в логе выше) создал второй комплект в
`files/.local/state/syncthing/` и сгенерировал новый ID — расшаренные папки с таким ID не
узнают никого. Поэтому пути теперь только из `connect-env.sh`, и все скрипты ходят через него.

### Проверка после установки v38

v38 собрана CI ([run #20](https://github.com/merankanika/connect-android-app/actions/runs/48398203336),
релиз `v38`, коммит `504f85f`; `versionCode 38`, подпись тем же ключом
`c54abcd1…b966b435` — сверено по скачанному APK, так что ставится поверх v37 без удаления).
Про первый прогон сборки: 7,5 минуты вместо привычных ~1,5 — висело не на компиляции, а на
шаге установки aapt2/apt в раннере; на код не влияет.

```sh
bin/syncthing-status          # жив ли; пути; последние ERR/WRN
cat files/startup.log         # что реально произошло при автозапуске (видно и в «💾 лог»)
```
Если в `startup.log` видно `УМЕР сразу после запуска` — там же будут хвосты `stdout.log` и
`syncthing.log` Syncthing: с ними разбор занимает один проход, а не переписку.

## 🔧 v39 — раннер для Syncthing, честный разбор phantom-лимитов и профиль a11y-службы

### `syncthing-bin` + `syncthing`-раннер

`bin/` разведён так, как просил пользователь: настоящий бинарник называется **`syncthing-bin`**,
а **`syncthing`** — это `/system/bin/sh`-скрипт ([bin/syncthing](bin/syncthing)), который всегда
подставляет `--config=$ST_CONF --data=$ST_DATA`, если этих флагов нет в командной строке, и
подставляет `serve` при запуске без аргументов. Проверено локально четырьмя прогонами:

```
$ syncthing serve --no-browser --no-upgrade
  serve --no-browser --no-upgrade --config=…/syncthing-config --data=…/syncthing-data
$ syncthing                       # «голый» запуск, который раньше создал второй ID
  serve --config=…/syncthing-config --data=…/syncthing-data
$ syncthing generate --no-port-probing
  generate --no-port-probing --config=… --data=…
$ syncthing paths --config=/elsewhere
  paths --config=/elsewhere --data=…          # явный --config не дублируется
```

Добавлена защита от рекурсии: если `syncthing-bin` тоже оказался скриптом (начинается с `#!`),
раннер останавливается с объяснением, вместо того чтобы бесконечно запускать сам себя.
Пути — единственный источник, `connect-env.sh`; `syncthing-start` больше не дублирует флаги.
`syncthing-status` печатает `<myID>` текущего конфига и **все найденные комплекты ключей**
(`Documents/Connect/syncthing-config`, `Documents/Connect/syncthing`,
`files/.local/state/syncthing`) — расхождение ID сразу видно. На устройстве их накопилось три,
потому что голый запуск создал свой; это лечится именно раннером, а не памятью о флагах.

### Про лимит «phantom»-процессов — важное уточнение к v37

Смотрел исходник Android 12 ([PhantomProcessList.java](https://raw.githubusercontent.com/aosp-mirror/platform_frameworks_base/android12-release/services/core/java/com/android/server/am/PhantomProcessList.java)):
`lookForPhantomProcessesLocked()` открывает файл `cgroup.procs` контрольной группы приложения
(`getCgroupFilePath(uid, pid)`) и считает **все** pid оттуда, кроме самого приложения, через
`addChildPidLocked(app, pid, appPid)`. То есть учёт идёт по членству в cgroup, а **не** по родителю:
`nohup`, двойной fork и перепривязка к init из лимита не выводят — потомок остаётся в cgroup
предка, пока жив. Пришлось поправить собственное предположение из v37. Что это значит практично:

- лимит (~32 на приложение, в Android 12 — по умолчанию включённый) мы не снимаем ничем:
  `settings_enable_monitor_phantom_procs` требует WRITE_SECURE_SETTINGS, `device_config` — shell;
- но наш реальный расход мал: frpc (1), sshd (1) + по одному потомку на активную SSH-сессию,
  syncthing (1), короткие обёртки из `startup/` (умирают сами). Порядок — 3–6 процессов;
- риск появляется, если параллельно поставить Termux или иной «ферменный» пакет: там лимит общий
  по приложению, и добивает он как раз фоновые серверы;
- для наблюдения добавлен `Hardening.selfProcessCount()`: считает процессы с нашим uid по /proc
  (чужие uid SELinux не отдаёт) и выводит строку в чек-лист и в отчёт «💾 лог».

### WRITE_SECURE_SETTINGS: обхода «в рамках приложения» нет

В MIUI 12 на Redmi 12C пункта «Изменение системных настроек» нет (проверено на устройстве), а
уровень защиты разрешения — `signature|privileged|development`: выдаётся подписью платформы,
пре-инсталлом в priv-app, root или `pm grant` из shell ([AOSP Permissions.md](https://android.googlesource.com/platform/frameworks/base/+/master/core/java/android/permission/Permissions.md)).
Из прав приложения его получить нельзя ни одним известным способом. Что реально можно попробовать
без компьютера и без аккаунта Mi — **«Беспроводная отладка»** + LADB/Shizuku:
- «Беспроводная отладка» — отдельный переключатель в «Для разработчиков» (Android 11+); аккаунт Mi
  на Xiaomi требуют «Install via USB» и «Отладка с USB (настройки безопасности)», а не сама
  беспроводная отладка ([adbkit](https://adbkit.com/blog/wireless-debugging-xiaomi-huawei-oppo-vivo),
  [ADBKit про security settings](https://adbkit.com/blog/xiaomi-usb-debugging-security-settings));
- LADB поднимает adb-сервер внутри телефона и подключается к localhost по коду сопряжения
  ([XDA](https://xdaforums.com/t/say-hello-to-ladb-a-local-adb-shell-without-needing-root-or-a-computer.4204855/),
  [инструкция](https://paget96projects.com/guides/how-to-grant-permissions-without-pc-using-ladb)),
  то есть даёт именно shell-uid: `pm grant …WRITE_SECURE_SETTINGS`, `dumpsys deviceidle whitelist`,
  `appops`, `am set-standby-bucket` — весь блок, который мы списали как «нужен adb»;
- оговорка: MIUI иногда требует «Security settings» для *любого* транспорта adb, и на части
  прошивок «Беспроводная отладка» просто отсутствует ([r/miui](https://www.reddit.com/r/miui/comments/1doogeh/wireless_debugging/))
  — это проверяется за пять минут и без риска: если пункта нет или `pm grant` падает с
  `SecurityException`, ничего не происходит.

Выход из аккаунта Mi сам по себе `adb_enabled` не снимает — это флаг `Settings.Global`; но
требование аккаунта всплывёт при следующем переключении, а «Отладку с USB (настройки безопасности)»
MIUI имеет привычку сбрасывать после перезагрузки ([macrodroidforum](http://www.macrodroidforum.com/index.php?threads%2Ftutorial-how-to-apply-adb-hacks-to-xiaomi-devices.862%2Fpage-2=)),
так что план «включил → сделал → вышел» рабочий, но с оговоркой про ребут.

### Профиль a11y-службы снижен намеренно

Служба больше не подписывается на смену окон: `accessibilityEventTypes` — `typeAnnouncement`
(событие «ни о чём», которого легитимные автоматизаторы не просят), `flagIncludeNotImportantViews`
из конфига убран, `canRetrieveWindowContent=false` был и остался. События нам не нужны: вотчдог
службы крутится своим `Handler`-циклом ([ConnectAccessibilityService.java](app/src/main/java/com/connect/app/ConnectAccessibilityService.java)).
Плюс — приватность (мы не видим чужой интерфейс), минус — меньше похоже на скример/кликер.

Ответ на вопрос «приложения ругаются на любую службу или на конкретные разрешения»: и так, и так,
но чаще на первую. Механика проверки — `AccessibilityManager.getEnabledAccessibilityServiceList()`
и/или `Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES`, то есть приложение видит **список включённых
служб вместе с именами пакетов** ([Mobile Tracker](https://support.mobile-tracker-free.com/hc/en-us/articles/28700963753756-Banking-Apps-Detect-Android-Accessibility-Services),
[разбор на law.stackexchange](https://law.stackexchange.com/questions/105851/banking-app-locks-disabled-people-out-of-their-application-accessibility-enforc)).
Известны две логики: «любая активная служба доступа, кроме системных» (так делают банки и
платёжные приложения — от этого страдают и реально нужные людям службы вроде Read Aloud, и
Bitwarden/ESET в списках жалоб) и чёрный список по пакетам/классам. Разрешения на хранилище,
уведомления и прочее таких блокировок не вызывают. Для нас важно, что служба у нас **опциональна**:
без неё остаются будильник, две джобы, foreground-сервис и «Автозапуск» MIUI, а `Guard.check(...,
"a11y", rearm=false)` спроектирован так, что отсутствие службы ничего не ломает.

### Ключи Syncthing на /sdcard: что нашлось в `Documents-Connect`

Симлинк `files/Documents-Connect` → `/sdcard/Documents/Connect` (это `HomeSetup.ensureSymlink`) —
удобство, и оно же показывает две вещи:

- Комплектов ключей на устройстве **три**: `Documents/Connect/syncthing/` (02:52),
  `Documents/Connect/syncthing-config/` (07:41) и `files/.local/state/syncthing/` (тот, что
  породил голый запуск). Разные `key.pem` = разные ID = шары расходятся. Рабочим считается тот,
  на который смотрит `connect-env.sh` (`ST_CONF`); остальные — только после сверки ID с тем,
  что добавлен на второй машине. `bin/syncthing-status` печатает все найденные и `<myID>`,
  а если его в конфиге нет — тянет `myID` из GUI-API (`/rest/system/status`), а failing that —
  хэш `cert.pem`.
- `key.pem` на общем хранилище читается любым приложением с доступом к файлам, тогда как
  документация требует хранить ключ приватно ([syncthing-config](https://docs.syncthing.net/users/config.html)).
  Отдельных флагов «ключ в другом месте» у `serve` нет, поэтому выход — весь дом во внутренних
  данных; делается это drop-in-ом `bin/syncthing-local.sh` (переопределение `ST_CONF`/`ST_DATA`) и
  переносом файлов: `config.xml` при этом остаётся редактируемым через
  `Documents-Connect/syncthing-config/` (сначала — по симлинку, после переноса — копированием).

### Надзор за дочерними процессами: reap и счётчик (v39)

Раньше `drain()` дочитывал pipe до EOF, но `waitFor()` не звал — мёртвый ребёнок оставался в
таблице процессов, а Android считает их по cgroup приложения (см. выше). Теперь и в `FrpService`,
и в `SshdService` после EOF идёт явный `waitFor()`, `kill()` тоже собирает процесса, и заведён
счётчик `spawned/reaped` → `liveChildren()`. Число живых детей публикуется в `state.frp`/`state.sshd`
и попадает в `Guard.diag()` («детей: frp=2 sshd=1»), а `Hardening.selfProcessCount()` дополнительно
считает процессы своего uid по `/proc` — это и есть расход по лимиту ~32, который без
`WRITE_SECURE_SETTINGS`/shell не поднять.

## 🔧 v40 — переустановка приложения без потерь (склад инструментов и переезд ключей)

Пользователь сформулировал требование жёстко: «удалил — поставил заново» не должно ничего ломать,
всё ценное вынесено на общую память именно для этого. Что было не так:

- ключ Syncthing и конфиг — на sdcard ✓ а **host-ключ sshd-lite** лежал в `files/ssh_host_key`,
  то есть после переустановки клиент получал `REMOTE HOST IDENTIFICATION HAS CHANGED`. Теперь
  `SshdService.hostKeyFile()` берёт `Documents/Connect/ssh_host_key`, а уже выданный ключ из
  `files/` переезжает на новое место (отпечаток сохраняется), и только если писать некуда —
  остаётся в `files/`;
- `files/bin/` и `files/startup/` при удалении стираются целиком — улетают и `syncthing-bin`
  (~40 МБ), и `curl`, и собственные скрипты. Исполнять из `/storage` нельзя, поэтому держим
  **склад** `Documents/Connect/store/{bin,startup}`, а `HomeSetup.restoreFromSharedStore()`
  разворачивает его обратно при первом старте сервиса: по размеру/дате, без переливания
  сорока мег на каждом запуске, и с чёрным списком файлов, которые генерирует приложение
  (`bb`, `busybox`, `myip`, `sysinfo`, `profile.sh`, `libbusybox.so`) — их пересоздаёт
  `BusyboxSetup`, перекрывать их складской версией значит откатывать назад;
- наполнение склада — `bin/connect-backup` (тоже инкрементальный; на подставном дереве
  проверено: первый прогон кладёт 8 файлов, повтор — 0, изменённый `curl` — ровно 1,
  сервисные файлы и `00-workdirs.sh`/`01-links.sh` не трогаются);
- цена решения (ключ на общей памяти) закрыта минимумом: `bin/syncthing-set-password` ставит
  логин/пароль на веб-морду тем же `generate`-ом, который по документации не трогает
  сертификат устройства ([syncthing](https://docs.syncthing.net/users/syncthing.html)) — ID не
  меняется; `syncthing-status` теперь берёт `apikey` из конфига, иначе после пароля REST молчит.

Корень всех «молчаливых» неудач найден: mksh делает heredoc временным файлом в `/data/local`,
недоступном приложению, — `cat > f <<EOF` создаёт f нулевым; нулевой файл затем «успешно»
исполняется с кодом 0. Отсюда пустой `startup/01-syncthing.sh` («завершился с кодом 0» вместо
вердикта раннера), пустой `bin/curl` (curl молчит и ничего не качает) и «Syncthing не стартует
автоматически» при живом процессе. Доставка скриптов переведена на `printf` с octal-escape:
`tools/make-bootstrap.sh` (отказывается строить при heredoc/CRLF в исходниках) ->
`dist/connect-bootstrap.sh`, 11 файлов, рапорт по `-s`; круговой прогон под dash/bash/sh —
побайтовое совпадение всех 11 файлов с репозиторием. `connect-env.sh` теперь сам ругается в
stderr на нулевой `syncthing`/`web`/`curl`.

Автозапуск в итоге оказался рабочим: после установки нормальных скриптов `startup.log`
показал `[watchdog] 01-syncthing.sh` → `started, pid …` → строку GUI, то есть раннер
впервые высказался, и MIUI ни при чём — молчание было от пустого файла. Попутно
Файлов в бутстрапе теперь 13 (добавились `syncthing-id` и `syncthing-peer`).

Отдельно — про имя устройства. Та самая верхняя `<device>` с собственным ID несёт и имя, которое
пишешь в панели. `bin/syncthing-peer drop` без аргумента по старому невезучему умолчанию целился
именно в неё и сбросил имя на `localhost`: Syncthing пересоздал запись с заводским именем.
Исправлено в `3c9ead3`: `drop` без аргумента ничего не удаляет, собственный ID требует `--force`,
появилась команда `name`, а `folder` отказывается расшаривать `$CONNECT_CONF`/`$ST_CONF`/склад —
расшарённая папка: Syncthing зеркалит удаления и снёс бы `config.xml`, `key.pem` и `store/`.

`syncthing-status` и `connect-backup` исправлены по живым следам: `bin/tr` из PATH
(заглушка busybox) ломал разбор JSON и печатал `vi: inaccessible or not found`, PATH
теперь `/system/bin:/system/xbin:$PATH:$CONNECT_BIN`; собственный ID в v2 лежит в config.xml
(верхняя `<device>` с именем устройства), поэтому статус берёт ID из
`/rest/system/status` (с apikey из конфига), а не доверяет разбору XML, а по
каталогам сравнивается отпечаток `cert.pem`; `awk` в отчёте склада убран (его в Android
нет) и нулевые файлы в склад больше не копируются.

Статус разбирает `config.xml` с зачисткой XML-комментариев (Syncthing пишет в файл шаблон с
образцами тегов, и из них рождались фантомные «папки с пустым путём»), а `syncthing-peer`
показывает то, что отвечает сам Syncthing, — два источника теперь сверяемы по числу записей.
Собственный ID теперь вычисляется на месте: `bin/syncthing-id` делает base32 от SHA-256
DER-сертификата с контрольными символами Luhn mod 32
([device-ids](https://docs.syncthing.net/dev/device-ids.html),
[deviceid.go](https://github.com/syncthing/syncthing/blob/main/lib/protocol/deviceid.go)) - без
сети, без `curl` и без запущенного сервиса, на трёх fork и арифметике шелла; `--self-test`
сверяется с примером из документации, а `syncthing-status` сравнивает результат с `--device-id`
и GUI-API. Первую реакцию на «ID из cert.pem стоит в конфиге как `<device>`» — «телефон добавил
сам себя, конфиг приехал не оттуда» — пришлось снять: на v2.1.7 верхняя запись о локальном
устройстве появляется сама, потому что локальный ID входит в расшаренные папки
([config](https://docs.syncthing.net/users/config.html)); статус теперь говорит об этом нейтрально,
а `syncthing-peer` вместо удаления своего ID предлагает `name` (PATCH по одному полю), потому что
`drop` своего ID Syncthing компенсирует пересозданием записи с именем `localhost` — то есть имя,
заданное руками, теряется. Заодно статус читает `<device>` и `<folder>` по
атрибутам, а не строгим шаблоном, и предупреждает, если путь папки лежит внутри данных
приложения. Сборщик bootstrap проверяет heredoc регуляркой, чтобы `1 << NB` из `syncthing-id`
не считалось heredoc.

На телефоне вычисленный ID совпал с GUI-API (и провалился `--device-id`: «unknown flag»,
то есть бинарник старше этого флага) — так `bin/syncthing-id` оказался единственным способом
узнать собственный ID, и он же вскрыл настоящее: телефон держал сам себя в списке `<device>`,
а единственная папка была с пустым путём. Для этого завёл `bin/syncthing-peer`
(`show`/`drop`/`add`/`folder` через `/rest/config/...`
[config endpoints](https://docs.syncthing.net/rest/config.html)), с разбором JSON,
устойчивым к отступам Syncthing, и с проверкой, что `bin/curl` — это бинарник, а не
git-lfs-указатель (130 байт текста, `[ -s ]` его не отличает).

Там же появились `bin/web` и `bin/wget`: на Android сторонний бинарник не знает о резолвере netd
(нет `/etc/resolv.conf`, DNS только через binder) — отсюда `Could not resolve host` при полностью
живом интернете. `web` перебирает способы: SOCKS5 приложения с доменным запросом (резолвит сам
`DnsResolver`, сервер из `socks5.conf`), DoH на `1.1.1.1` (если curl с AsynchDNS+HTTP2), таблица
`--resolve` для github/raw/objects (anycast `185.199.108.133` [dns.google](https://dns.google/resolve?name=raw.githubusercontent.com&type=A)),
и только потом прямую попытку; перебивается `WEB_VIA=socks|doh|table|direct`, показывается
`WEB_VERBOSE=1`. Проверено сборкой аргументов на подставном curl.

Что по-прежнему теряется при удалении и почему это принято осознанно: база индексов Syncthing
(`files/syncthing-data`) — восстанавливается сканированием папки `Documents` за минуты, и SQLite
намеренно не переезжает на FUSE-хранилище.

## 📋 ToDo (по приоритету)

1. **Прогнать v37 на устройстве** (APK в релизе после CI). CI подтвердит компиляцию и подпись; дальше
   `adb logcat -s Connect.Guard Connect.Watchdog Connect.Service Connect.Sshd Connect.A11y`
   и сутки реальной работы без открытого приложения. Два конкретных критерия:
   (а) долго простоевшее через SOCKS5 соединение (SSH-сессия, видео) больше не рвётся;
   (б) после `adb shell am force-stop com.connect.app` приложение **не** должно восстановиться —
   это ожидаемо и проверяет гипотезу; а после `am kill` (обычная смерть процесса) — должно
   восстановиться за минуту без участия человека.
2. **UDP ASSOCIATE в SOCKS5 (команда 0x03).** Сейчас отклоняется как `command not supported`,
   поэтому через прокси не работает ничего на QUIC/HTTP3, UDP-гейминг, DNS-по-UDP, голосовое.
   Нужен разбор заголовка UDP-сообщения (RFC 1928, 7-байтный заголовок + дейтаграмма) и
   переюзливание на отдельном `DatagramSocket` с таймаутом на «потока» клиента.
3. **Applet-симлинки busybox обратно в `bin/`.** С `targetSdkVersion=28` запрет исполнять
   файлы из собственных данных снят, поэтому `busybox --install -s bin/` снова законен:
   `ls`, `grep`, `awk`, `nc` появятся в PATH сами, без `bb <applet>`.
4. **Phantom Process Killer на длинной дистанции** — оставить sshd-lite на несколько дней
   после `⚡ INIT` и убедиться, что `PhantomProcessRecord ... died` в логах не появляется.
5. **frpc при долгой потере связи.** Процесс жив, туннель мёртв — сейчас ловится только
   `exitValue()` + опрос API раз в минуту. Нужна проверка списка подключённых прокси в
   `/api/proxies`, а не только `status: running`.
6. **Решить про ADB Wireless Pairing** — либо довести TLS-handshake (матчасть разобрана
   выше), либо закрыть ветку. `AdbWirelessPairing.java`/`AdbPairingOverlay.java` в этот
   репозиторий не коммитились: мёртвого кода в дереве нет, чистить историю не нужно.
7. **Подтвердить или выбросить `AdbManager`** — `IAdbManager.transact(7)` и
   `service.adb.tcp.port` не подтверждены на HyperOS; при этом `waitForAdbPort()` сканирует
   37000–44000 на каждой попытке (7000 сокетов за проход) — стоит сузить и кэшировать порт.
8. **Форма `frpc.toml` прямо в приложении** вместо ручного редактирования `.example`, плюс
   режим `dns=strict` (не откатываться на системный DNS при отказе своего резолвера).
9. **SELinux `setExecutable` denial** — шум в логах; повторный chmod на файл в
   `apk_data_file` не работает, полагаться на него нельзя.

## Для форков: с чего начинать

Если берёшь проект дальше — два самых полезных первых шага:
1. Прочитать `docs/BUILD.md` и убедиться, что собираешь локально тем же
   способом, что и CI (`.github/workflows/build.yml`) — тогда баги легче
   сравнивать.
2. Включить `logcat | grep -E "Connect\.|libsshd|libfrpc"` на тестовом
   устройстве и погонять приложение полдня в реальных условиях (включая
   минимум один звонок и один цикл потери Wi-Fi) — именно так были найдены
   все проблемы живучести, описанные выше.
