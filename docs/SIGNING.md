# Подпись и «обновить, не удаляя»

## Почему это важно именно здесь

Android даёт обновить APK поверх существующей установки (`adb install -r`, MIUI-установщик,
`pm install -r`) только если **сертификат подписи совпадает**. Не совпадёт — установка возможна только после удаления, а вместе с ним уходят данные приложения: `files/ssh_host_key` (ключ
хоста SSH — клиенты покажут предупреждение о подмене ключа), `files/bin/`, `files/startup/`,
настройки `connect_prefs`, выданный `WRITE_SECURE_SETTINGS` и статус «спец. возможности».
Конфиги в `/sdcard/Documents/Connect/` переживут удаление, остальное — нет.

## Текущее состояние (проверено по релизам)

Ключ лежит в секретах Actions (`KEYSTORE_BASE64`, `KEY_ALIAS`, `KEYSTORE_PASSWORD`,
`KEY_PASSWORD`) и в репозиторий не попадает — поэтому все сборки CI подписаны одним сертификатом:

| APK | subject / issuer | SHA-256 отпечатка |
|---|---|---|
| v22 (backup-…-r2) | C=IN, O=Meran Kanika, CN=Connect | C5:4A:BC:D1:…:B9:66:B4:35 |
| v34 | C=IN, O=Meran Kanika, CN=Connect | C5:4A:BC:D1:…:B9:66:B4:35 |
| v36 (run #18) | C=IN, O=Meran Kanika, CN=Connect | C5:4A:BC:D1:…:B9:66:B4:35 |

Полный отпечаток: `c54abcd12b173618b6077bc2fd89cdeed52e35342f52bbf95f980b86b966b435`
(не секрет — это публичный сертификат), срок действия до 2054-04-20.

## Как CI это сторожит

Шаг `Verify signing certificate fingerprint` в `.github/workflows/build.yml` берёт
`apksigner verify --print-certs` и сравнивает с repository variable `CONNECT_CERT_SHA256`:

- variable задана и не совпала → сборка **падает**, релиз не публикуется;
- variable не задана → warning, сборка проходит (чтобы не блокировать первые прогоны).

Значение стоит задать один раз:

```bash
gh api -X PUT /repos/merankanika/connect-android-app/actions/variables/CONNECT_CERT_SHA256 \
  -f name=CONNECT_CERT_SHA256 -f value=c54abcd12b173618b6077bc2fd89cdeed52e35342f52bbf95f980b86b966b435
```

## Чем можно случайно сломать подпись

1. **Локальная сборка по `docs/BUILD.md`** — там `keytool -genkeypair` создаёт *новый*
   `debug.keystore`. Такой APK встанет только после удаления. Локально собирать можно,
   для жизни брать надо APK из Releases.
2. **Потеря или ротация секретов** — новый keystore = новый сертификат = удаление. Резервную
   копию `release.keystore` нужно хранить отдельно от репозитория (пароль — в том же хранилище,
   где сам ключ).
3. **Кто может поменять секреты/код сборки** — любой, с правом записи в `main` и в секреты.
   Отсюда цена длинных живучих токенов: PAT с `Contents: write` фактически даёт и контроль
   над подписью (можно поменять workflow). Держать такие токены короткими.

## versionCode / versionName

Раньше в манифесте не было ни `versionCode`, ни `versionName` (установщик показывал 0/пусто).
Теперь оба выводятся из того же места, что и тег релиза — из строки `Connect vN` в
`MainActivity.boot()`: `versionCode = N`, `versionName = vN`. Один источник правды, и
`Settings → Приложения → Connect` начинает показывать реальную версию.

Откат на сборку с меньшим `versionCode` штатно не ставится (`INSTALL_FAILED_VERSION_DOWNGRADE`),
это лечится `adb install -r -d` — но на практике нужен только если vN пойдёт вниз.
