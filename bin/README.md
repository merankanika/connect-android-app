# `bin/` — утилиты и «пакеты»

Каталог-зеркало того, что на устройстве лежит в `files/bin/` (домашняя папка приложения,
она же CWD SSH-сессии). Идея простая: `bin/` — это хранилище инструментов, а механизм
«установки» — обычная выгрузка файла по SFTP. Дальше из этого вырастает пакетный менеджер
(список пакетов + версии + sha256 + кнопки «обновить»), но и без него уже работает.

## Что откуда берётся

| Что | Кто пишет | Примечание |
|---|---|---|
| `bin/busybox`, `bin/curl`, `bin/sslocal`, `bin/syncthing` … | человек (SFTP из этого каталога) | бинарники под `arm64-v8a` / `armeabi-v7a` |
| `bin/myip`, `bin/profile.sh`, `bin/bb` | **приложение** (`BusyboxSetup`) | перезаписываются при смене `SETUP_VERSION`, руками их править бессмысленно |
| `bin/connect-env.sh`, `bin/syncthing-*` | человек, источник — эта папка | общие пути и управление Syncthing |
| `files/startup/NN-имя.sh` | человек, шаблон в `bin/startup/` | автозапуск, порядок задаёт `NN` |

Исполняемые биты приложение чинит само (`HomeSetup.ensureBinExecutable`) — после выгрузки
по SFTP файлы приходят без `+x`, и без этого шага скрипт бы просто не запускался.

## Как это запускается

1. FRP-сервис поднимается → `HomeSetup.runStartupScripts()` проходит по `files/startup/`
   в алфавитном порядке и стартует каждый файл **отдельным процессом**, не дожидаясь завершения.
2. Рабочий каталог — `files/` (как в SSH-сессии), окружение: `CONNECT_HOME`, `CONNECT_BIN`,
   `CONNECT_CONF`, `CONNECT_STARTUP`, `HOME`, `TMPDIR`, `PATH=$CONNECT_BIN:…`.
3. Прямой `execve` не удался (CRLF в shebang → `ENOEXEC`, кривой interpreter) — повторяется
   через `/system/bin/sh <файл>`.
4. Весь вывод каждого прогона — в `files/startup.log` с метками времени. Он же попадает
   в отчёт «💾 лог», так что «почему не стартует» видно без adb.
5. Раз в минуту `FrpService` зовёт `runStartupScriptsThrottled()` — это надзор: упал Syncthing,
   его догонит следующий прогон. Чтобы надзор не множил процессы, `syncthing-start` идемпотентен
   (смотрит в `st.pid`).

## Syncthing: три вещи, которые надо знать

- **Пути — часть идентичности.** `--config`/`--data` задают, где лежат `key.pem`/`cert.pem`.
  Запустить с другими путями — значит получить **новый ID устройства**, и все расшаренные
  папки на других машинах отвалятся. Поэтому пути живут только в `connect-env.sh`.
- Конфиг — в `/sdcard/Documents/Connect/syncthing-config` (править руками), база индексов —
  во внутренних данных (`files/syncthing-data`): там быстрее и медиа-сканер не цепляется.
- UI слушает `127.0.0.1:8384`. Извне — через уже поднятый FRP-туннель (проброс на
  `remotePort`) либо через SOCKS5: `chromium --proxy-server=socks5://127.0.0.1:<порт>`,
  если браузер на самом телефоне.

## Управление

```sh
sh $CONNECT_HOME/bin/syncthing-start      # поднять (если не жив)
sh $CONNECT_HOME/bin/syncthing-status      # пути, pid, ID, последние ERR/WRN
sh $CONNECT_HOME/bin/syncthing-stop         # TERM, потом KILL через 10 c
sh $CONNECT_HOME/bin/syncthing-restart
```

Автозапуск — файлом `files/startup/01-syncthing.sh` (шаблон в `bin/startup/`).

## Задел под пакетный менеджер

Чтобы это перестало быть ручной вознёй, следующий шаг — манифест в `Documents/Connect/packages.conf`:

```
syncthing   https://github.com/syncthing/syncthing/releases/download/v2.1.7/syncthing-v2.1.7-linux-arm64.tar.gz   sha256=…   start=syncthing-start
```

и один механизм: скачать по SOCKS5/туннелю → проверить sha256 → уложить в `files/bin/`
(c учётом ABIs: `arm64-v8a` / `armeabi-v7a`) → `chmod +x` → прогнать `startup/`. Плюс
версии в `files/bin/.versions`, чтобы «обновить всё» было чем считать. Пока же `bin/` —
просто каталог, и это честно: никакого «менеджера» в приложении ещё нет.
