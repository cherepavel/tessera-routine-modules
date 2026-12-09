# Сбор измерений из MQTT

`MqttMeasurementIngestService` подписывается на MQTT 3.1.1 и пишет последние
валидные числовые измерения в Global Storage независимо от запусков графа.
Сервис повторяет подключение и подписку при недоступности брокера, в том числе
при запуске проекта. Подписка запрашивает QoS 1.

## Параметры сервиса

| Параметр | Пример | Назначение |
| --- | --- | --- |
| `brokerUri` | `tcp://localhost:1883` | Адрес брокера. Для TLS используется `ssl://` и доверенные сертификаты JVM. |
| `topic` | `DATA_PREPARED_TOPIC` | Точное имя топика. |
| `username` | `tessera` | Имя пользователя, если брокер требует аутентификацию. |
| `passwordEnv` | `TESSERA_MQTT_PASSWORD` | Имя переменной окружения процесса DFE с паролем, если он нужен. |
| `decoder` | `tomilino-mqtt-format@1` | Идентификатор и версия входного формата. |
| `storageId` | `MEASUREMENTS` | ID выходного Global Storage. |
| `dataIdsByParameter` | `{"smh4.level1":"smh4_level1"}` | JSON-объект, связывающий параметры декодера с уникальными `dataId`. |

`tomilino-mqtt-format@1` принимает вложенный JSON вида `{"smh4":{"level1":4.78125}}`.
В этом формате метки времени нет, поэтому используется время получения публикации.
Каждое валидное настроенное поле обновляется независимо. Пропущенные или
нечисловые поля сохраняют предыдущие значения и метки времени. Некорректный
JSON целиком отклоняется. Числа сохраняются в масштабе источника.

Чтобы добавить несовместимую версию формата, реализуйте `MeasurementDecoder`
и добавьте новый ключ в реестр фабрики, например `tomilino-mqtt-format@2`.
Проект продолжает использовать версию, выбранную в `decoder`.

## Чтение измерения в графе

Укажите фактический ID выходного Global Storage и `dataId` из сопоставления.

```text
GET FROM SELF STORAGE MEASUREMENTS MODIFIER global BY DATA ID smh4_level1 AS RAW;
PROCESS FUNCTION EvaluateStatus("DataId=RAW", "WarningThreshold=4.8", "AlarmThreshold=5") RETURN STATUS;
```

В качестве `MEASUREMENTS` используйте ID хранилища проекта. После появления
первого валидного измерения `GET` загружает его в локальную область рутины.

## Сборка и проверка

```sh
mvn -pl service-mqtt-measurement-ingest -am verify
mvn -pl service-mqtt-measurement-ingest -am verify -Dmqtt.test.broker=/path/to/mosquitto
```

Вторая команда также проверяет получение показаний через локальный Mosquitto,
чтение через `GET` и восстановление подписки после перезапуска брокера.
Артефакт модуля — `target/service-mqtt-measurement-ingest-1.0.0-shaded.jar`.
При запуске DFE необходим общий модуль `sharedresources-project-common`.
