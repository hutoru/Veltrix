# Veltrix

**Beyond the balance.** Нативный симулятор криптовалютного портфеля, торговли и виртуальных карт для iPhone и Android. Балансы, переводы, платежи и ордера существуют внутри симуляции. Приложение не запрашивает регистрацию, доступ к кошельку или банковские реквизиты.

## Системные требования

- iPhone XS или другой iPhone с ARM64 и iOS 16.0 либо новее.
- Android 10 или новее. Android-проект расположен в `android/`.
- Windows 11 и Git for Windows для работы с кодом.
- Сборка выполняется на стандартном runner GitHub Actions `macos-15`. Для приватного репозитория сборка расходует включённую квоту аккаунта. В настройках биллинга можно задать остановку при исчерпании бюджета. [GitHub Actions и квоты](https://docs.github.com/en/actions/concepts/billing-and-usage)

## Скачать IPA на Windows

1. Откройте [Build iOS IPA](https://github.com/hutoru/Veltrix/actions/workflows/build-ios.yml). Чтобы запустить новую сборку, выберите нужную ветку в меню **Run workflow**. Вариант **release_with_tests** сначала запускает регрессии в симуляторе, затем собирает IPA.
2. В успешном запуске скачайте **Veltrix-unsigned-ipa** и распакуйте `VELTRIX-10.1-iOS.ipa` и контрольную сумму SHA-256.
3. Через PowerShell можно скачать и одновременно проверить последний успешный артефакт. Скрипт использует вход через Git Credential Manager или GitHub CLI.

```powershell
.\scripts\download-ipa.ps1 -Repository hutoru/Veltrix
```

По умолчанию скрипт сохраняет в `dist` артефакт последнего успешного запуска ветки `main`. Параметр `-RunId` позволяет скачать артефакт конкретного запуска.

## Установить на iPhone

Артефакт GitHub нужно подписать перед установкой. Для бесплатного Apple ID подпись обычно действует 7 дней, после чего приложение нужно обновить через инструмент подписи. AltStore Classic допускает до трёх активных приложений, установленных таким способом. На iOS 16 может потребоваться «Режим разработчика» в разделе «Конфиденциальность и безопасность». [AltStore Classic](https://faq.altstore.io/altstore-classic/your-altstore) · [Режим разработчика Apple](https://developer.apple.com/documentation/xcode/enabling-developer-mode-on-a-device)

- **Sideloadly.** Подключите разблокированный iPhone по USB, подтвердите доверие этому компьютеру, выберите устройство и `VELTRIX-10.1-iOS.ipa`. Для обновления используйте тот же Apple ID и идентификатор `app.veltrix.simulation`. Сохраните `VeltrixWidgets.appex` в настройках расширений при подписании. [Sideloadly](https://sideloadly.io/)
- **AltStore Classic.** Установите AltServer на Windows, через него установите AltStore на iPhone, перенесите `VELTRIX-10.1-iOS.ipa` на телефон и откройте через **My Apps → +**. Для обновления подписи AltServer должен быть доступен. [Установка AltStore на Windows](https://faq.altstore.io/altstore-classic/how-to-install-altstore-windows)

Виджеты доступны на iOS 16.0+, Live Activities на iOS 16.1+. Профили приложения и расширения должны разрешать один контейнер `group.app.veltrix.simulation`. В настройках VELTRIX показана диагностика отсутствующего расширения или контейнера. [Настройка App Groups](https://developer.apple.com/documentation/xcode/configuring-app-groups)

## Данные и операции

- **Криптовалюты.** CoinGecko предоставляет сводные котировки, капитализацию, объём и историю. Kraken поставляет поток сделок по выбранным USD-парам и свечи для поддерживаемых пар. Для `ALL` без подходящей пары Kraken используется доступная годовая история CoinGecko с явной пометкой. [CoinGecko](https://docs.coingecko.com/reference/coins-id-market-chart) · [Условия](https://www.coingecko.com/en/api_terms) · [Kraken OHLC](https://docs.kraken.com/api/docs/rest-api/get-ohlc-data/)
- **Доступность.** Публичный CoinGecko может ограничить анонимные запросы. Необязательный бесплатный ключ Demo хранится в Keychain. Если сеть недоступна, приложение показывает последние сохранённые данные с датой. Рыночные операции и исполнение лимитных ордеров используют свежие котировки при активном приложении. Исполнение по пропущенным движениям рынка в фоне не моделируется.
- **Валюты.** Расчёты симуляции ведутся в USD. Отображение использует справочные курсы Frankfurter, их дату публикации и выбранную точность. Для отсутствующего курса UI показывает прочерк. [Frankfurter](https://frankfurter.dev/) · [Лицензия данных](https://frankfurter.dev/license/)
- **Портфель.** История начинается с создания портфеля и включает фактические точки наблюдения и операций. Дневные П/У исключают оценённые внешние пополнения, переводы и перемещения между портфелем и картой. Карты имеют собственный баланс. При импорте резервной копии приложение запрашивает подтверждение замены текущих данных.
- **Съёмка.** В настройках можно включить съёмочный портфель с отдельными остатками, картами, ордерами и журналом. Операции этого портфеля не отправляют системные уведомления. После возврата к основному портфелю приложение снова открывает его существующую базу.
- **Приватность.** Блокировка использует Face ID, Touch ID или код-пароль iPhone через системную авторизацию iOS. Выбранное время автоблокировки сохраняется. Портфель хранится в Core Data. Резервный JSON содержит балансы и операции, помеченные как данные симуляции.
- **Уведомления.** При включённой настройке Veltrix может запросить разрешение iOS после первой покупки, продажи или обмена. В разделе уведомлений приложения видны состояние системных оповещений и результат последней доставки. Суммы скрываются по настройке приватности.

## Разработка

```bash
brew install xcodegen
xcodegen generate --spec project.yml
UDID="$(bash scripts/select-simulator.sh)"
xcodebuild test -project Veltrix.xcodeproj -scheme Veltrix -destination "platform=iOS Simulator,id=$UDID"
bash scripts/build-ipa.sh
```

Workflow запускает XCTest и XCUITest перед сборкой. Скрипт сверяет архитектуру ARM64, минимальную версию iOS, платформу Mach-O, подпись и содержимое `Payload/Veltrix.app`. Физический iPhone и подпись Apple ID проверяются отдельно. [Матрица функций](FEATURE_MATRIX.md) · [Решения](DECISIONS.md) · [Задачи и проверки](TASKS.md)

Android собирается на Windows с JDK 17, Android SDK Platform 35 и Build Tools 35.0.0.

```powershell
Set-Location android
.\gradlew.bat testReleaseUnitTest assembleRelease
```

Gradle помещает неподписанный APK в `android/app/build/outputs/apk/release/`. Для установки подпишите его ключом VELTRIX и используйте тот же ключ для последующих обновлений. Резервные копии Android содержат локальные портфели и операции в отдельном формате Android.
