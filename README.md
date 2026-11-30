<div align="center">
  <h1>ByeByeDPI+</h1>
  <p>Неофициальный форк <a href="https://github.com/romanvht/ByeByeDPI">ByeByeDPI</a> с подбором стратегий по сервисам, самовосстановлением и блокировкой QUIC</p>
  <p><a href="../../releases/latest">Скачать APK</a> · <a href="../../actions">Сборки</a></p>
</div>

> Это независимый форк, он не связан с авторами ByeByeDPI и byedpi. Ставится рядом с оригиналом
> (пакет `io.github.romanvht.byedpi.plus`), поэтому одновременно включать их VPN нельзя — Android допускает только один VPN.

## Что добавлено

**Стратегии по сервисам.** Обычный подбор находит одну стратегию «в среднем по больнице». В ByeByeDPI+ после теста
в меню «Подбор стратегий» есть пункт **«По сервисам»**: для каждого включённого списка доменов (YouTube, Discord, …)
выбирается своя лучшая стратегия, а для остальных сайтов — общая. Из них автоматически собирается одна команда byedpi:
группы каждого сервиса ограничены его доменами (`-H`), блоки разделены `-An`, общая стратегия идёт последней.
Сервисы с одинаковой стратегией объединяются, глобальные опции выносятся в начало, лимит групп byedpi соблюдается.

**Самовосстановление.** Если план по сервисам применён, приложение раз в 15 минут (настраивается) открывает через прокси
2–3 «контрольных» сайта каждого сервиса. Если сервис не открывается две проверки подряд, а сама сеть работает
(Android считает её проверенной), сервис переключается на следующую по качеству стратегию из теста и прокси перезапускается.
Не больше 4 переключений за 6 часов. Когда запасные стратегии закончились — уведомление с кнопкой «Подобрать заново»
(или автоматический подбор, если включить в настройках).

**Блокировка QUIC.** Многие приложения (YouTube, Chrome) ходят по QUIC/UDP, а стратегии byedpi работают с TCP.
Новая опция движка `--quic-block` отбрасывает QUIC для выбранных списков доменов (или весь UDP 443), и приложения
переходят на TCP, где работает обход. Домен определяется по SNI из расшифрованного Initial-пакета QUIC (v1 и v2),
а также по ответам обычного DNS. Настройка: «Настройки → ByeByeDPI+ → Блокировка QUIC».

## Ограничения

* Проверено автотестами (сборка команды, выбор групп реальным byedpi, расшифровка QUIC по тест-векторам RFC 9001/9369),
  но не на всех устройствах и провайдерах. Если что-то не так — приложите логи из «Диагностики».
* На Android 12+ в режиме прокси перезапуск из фона разрешён, только если отключена оптимизация батареи;
  иначе придёт уведомление с кнопкой «Старт». В режиме VPN перезапуск работает без этого.
* Подбор по DNS не видит DoH/DoT («Частный DNS»); в этом случае QUIC блокируется только по SNI.
* Самовосстановление выключается, если вы вручную изменили команду после применения плана.

## Сборка

APK собирается GitHub Actions на каждый коммит (вкладка Actions → артефакт `ByeByeDPI-plus-apk`),
релизы публикуются по тегу `v*`. Локально: `git clone --recurse-submodules`, затем `./gradlew assembleRelease`.
Тесты движка: `sh tests/run_native_tests.sh`. Изменения в byedpi описаны в `app/src/main/cpp/byedpi/PATCHES.md`.

SHA-256 сертификата подписи релизов ByeByeDPI+ (отличается от оригинала, раздел «Хеш подписи» ниже относится к оригиналу):
`19:62:40:6A:1E:6F:C1:3C:CC:21:31:88:7B:85:D0:2A:88:C1:30:12:EB:72:19:FD:2F:E5:A6:3D:5F:64:0A:2E`

Лицензия — GPLv3, как у ByeByeDPI. Движок byedpi — MIT.

---

# Оригинальное описание ByeByeDPI

<div align="center">
  <p>
    <img src="https://github.com/romanvht/ByeDPIAndroid/raw/master/.github/images/app.svg" alt="Логотип ByeDPI" width="200" />
  </p>
  <h1>ByeByeDPI Android</h1>
  <p>
    Русский |
    <a href="README-en.md">English</a> |
    <a href="README-tr.md">Türkçe</a>
  </p>
  <p>
    <a href="https://github.com/romanvht/ByeByeDPI/releases/latest"><img src="https://img.shields.io/github/v/release/romanvht/ByeByeDPI" alt="Latest Release" /></a>
    <a href="https://github.com/romanvht/ByeByeDPI/releases"><img src="https://img.shields.io/github/downloads/romanvht/ByeByeDPI/total" alt="Downloads" /></a>
    <a href="https://github.com/romanvht/ByeByeDPI/blob/master/LICENSE"><img src="https://img.shields.io/github/license/romanvht/ByeByeDPI" alt="License" /></a>
    <a href="https://github.com/romanvht/ByeByeDPI"><img src="https://img.shields.io/github/languages/code-size/romanvht/ByeByeDPI" alt="GitHub code size in bytes"/></a>
  </p>
</div>

Приложение для Android, которое локально запускает ByeDPI и перенаправляет весь трафик через него.

Для стабильной работы может потребоваться изменить настройки. Подробнее о различных настройках можно прочитать в [документации ByeDPI](https://github.com/hufrea/byedpi/blob/main/README.md).

Приложение не является VPN. Оно использует VPN-режим на Android для перенаправления трафика, но не передает ничего на удаленный сервер. Оно не шифрует трафик и не скрывает ваш IP-адрес.

У приложения есть единственный официальный сайт -> https://byebyedpi.xyz

---

### Возможности
* Автозапуск сервиса при старте устройства
* Сохранение списков параметров командной строки
* Улучшена совместимость с Android TV/BOX
* Раздельное туннелирование приложений
* Импорт/экспорт настроек

### Использование
* Для работы автозапуска активируйте пункт в настройках.
* Рекомендуется подключится один раз к VPN, чтобы принять запрос.
* После этого, при загрузке устройства, приложение автоматически запустит сервис в зависимости от настроек (VPN/Proxy)
* Комплексная инструкция от комьюнити [ByeByeDPI-Manual](https://byebyedpi.xyz)

### Сборка
1. Клонируйте репозиторий с сабмодулями:
```bash
git clone --recurse-submodules
```
2. Запустите скрипт сборки из корня репозитория:
```bash
./gradlew assembleRelease
```
3. APK будет в `app/build/outputs/apk/release/`

> P.S.: hev_socks5_tunnel не соберется под Windows, вам нужно будет использовать WSL

### Хеш подписи
SHA-256:
`77:45:10:75:AC:EA:40:64:06:47:5D:74:D4:59:88:3A:49:A6:40:51:FA:F3:2E:42:F7:18:F3:F9:77:7A:8D:FB`

### Зависимости
- [ByeDPI](https://github.com/hufrea/byedpi)
- [hev-socks5-tunnel](https://github.com/heiher/hev-socks5-tunnel)

### Благодарность
- [hufrea](https://github.com/hufrea) - за [ByeDPI](https://github.com/hufrea/byedpi)
- [dovecoteescapee](https://github.com/dovecoteescapee) - за изначальную реализацию [ByeDPIAndroid](https://github.com/dovecoteescapee/ByeDPIAndroid)
