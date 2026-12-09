# Сборка без Gradle/Android Studio

Проект собирается вручную через `aapt2` + `javac` + `dalvik-exchange` — пригодится, если под рукой нет Android Studio (например, в headless-окружении или контейнере без GUI).

## Зависимости

```bash
apt-get install -y openjdk-21-jdk-headless android-sdk-build-tools dalvik-exchange
```

`android.jar` (API 34) — Google не распространяет его отдельно от Android SDK, поэтому берём готовый из зеркала:

```bash
mkdir -p /usr/lib/android-sdk/platforms/android-34
curl -sL "https://raw.githubusercontent.com/Reginer/aosp-android-jar/main/android-34/android.jar" \
  -o /usr/lib/android-sdk/platforms/android-34/android.jar
```

Debug keystore:

```bash
keytool -genkeypair -v -keystore debug.keystore \
  -storepass android -alias androiddebugkey -keypass android \
  -keyalg RSA -keysize 2048 -validity 10000 \
  -dname "CN=Android Debug,O=Android,C=US"
```

## Сборка

```bash
ANDROID_JAR=/usr/lib/android-sdk/platforms/android-34/android.jar
SRC=app/src/main
OUT=build

rm -rf $OUT && mkdir -p $OUT/obj $OUT/compiled_res $OUT/linked

# 1. Ресурсы
aapt2 compile --dir $SRC/res -o $OUT/compiled_res/
aapt2 link -I $ANDROID_JAR --manifest $SRC/AndroidManifest.xml \
    -o $OUT/linked/base.apk --java $OUT/ --auto-add-overlay \
    $OUT/compiled_res/*.flat

# 2. Java → class
javac -source 8 -target 8 -cp "$ANDROID_JAR" -d $OUT/obj \
    $OUT/com/connect/app/R.java \
    $(find $SRC/java -name "*.java")

# 3. class → dex (min SDK 26, без invokedynamic — лямбды не используются
#    специально, чтобы не падать на старом ART из-за LambdaMetafactory)
dalvik-exchange --dex --min-sdk-version=26 --output=$OUT/classes.dex $OUT/obj/

# 4. Сборка APK
cp $OUT/linked/base.apk $OUT/unsigned.apk && cd $OUT
zip -j unsigned.apk classes.dex
mkdir -p lib/arm64-v8a lib/armeabi-v7a
cp ../$SRC/jniLibs/arm64-v8a/*.so lib/arm64-v8a/
cp ../$SRC/jniLibs/armeabi-v7a/*.so lib/armeabi-v7a/
zip unsigned.apk lib/arm64-v8a/*.so lib/armeabi-v7a/*.so

# 5. Выравнивание и подпись
zipalign -f -p 4 unsigned.apk aligned.apk
apksigner sign --ks ../debug.keystore \
    --ks-key-alias androiddebugkey \
    --ks-pass pass:android --key-pass pass:android \
    --out Connect.apk aligned.apk
```

## Важные ограничения toolchain'а

- **targetSdkVersion = 28** (как у Termux), и это не «забыли поднять», а осознанный выбор:
  с API 29 Android запрещает исполнять файлы, которые приложение само записало в свои данные
  (W^X) — а мы кладём бинарники в `files/bin/` по SFTP. Плюс `targetSdk<31` снимает ограничения
  на запуск foreground-сервисов из фона и требование `foregroundServiceType`.
  Обратная сторона: в Google Play такое не выложить (личный проект), а новые API
  частично режутся по version-code, а не по версии ОС.
- **Никаких Java-лямбд в коде** — анонимные классы вместо них. `LambdaMetafactory` на старом ART (Android 11 TV box) приводит к падению при invokedynamic.
- **minSdkVersion 26** — `dalvik-exchange` требует этот флаг явно, иначе ломается dex для некоторых конструкций.
- Бинарники frpc/frps/sshd-lite уже лежат в `jniLibs/` как готовые `.so` — исходники Go не входят в репозиторий (кросс-компиляция Go под Android — отдельная история, подробности только в сообщениях коммитов).
- Внешних `.jar` в проекте нет: `javac` собирается с classpath из одного `android.jar`. Если понадобится библиотека (например `spake2-java` для ADB pairing), её надо положить в репозиторий и добавить в `-cp` и в `dalvik-exchange` — просто «подключить зависимость» некуда.
