# Status History Service

`StatusHistoryService` читает настроенные `dataId` из одного Global Storage и отправляет
каждое новое наблюдение в коннектор истории через `POST /status-observations`.

## Подключение к DFE

1. Соберите артефакт под Java 17 из корня репозитория командой
   `mvn -pl service-status-history -am verify`.
2. Поместите `service-status-history-1.0.0-shaded.jar` из `service-status-history/target`
   в каталог `modules/services` экспортированного проекта DFE. В `modules/shared`
   должен быть `sharedresources-project-common`, используемый рутинами, которые пишут метрики.
3. Добавьте сервис с идентификатором `StatusHistoryService` в Configurator или в
   массив `services` файла `data/Global.json` экспортированного проекта.

Пример элемента массива `services` для DFE.

```json
{
  "id_name": "StatusHistoryService",
  "description": "История статусов оборудования",
  "options": [
    {"name": "projectId", "data": "pump-demo"},
    {"name": "storageId", "data": "equipment-statuses"},
    {"name": "equipmentByDataId", "data": "{\"pump_station_status\":\"pump-01\"}"},
    {"name": "pollIntervalMillis", "data": "1000"},
    {"name": "connectorBaseUrl", "data": "http://127.0.0.1:8080"},
    {"name": "requestTimeoutMillis", "data": "3000"},
    {"name": "observedAtOffset", "data": "+03:00"}
  ]
}
```

Укажите фактический ID Global Storage проекта. `equipmentByDataId` задаётся
непустым JSON-объектом со строковыми ключами и значениями. Все параметры обязательны.
Первый опрос выполняется при запуске. `pollIntervalMillis` задаёт паузу после
завершения каждого цикла. Если базовый URL включает путь, например `https://example.com/history`,
сервис отправляет запросы на `/history/status-observations`.

## Доставка наблюдений

Сервис сохраняет исходный момент расчёта, отображая его со смещением `observedAtOffset`.
Метка `reason` в Global Storage содержит JSON-массив объектов причин. Сервис читает
этот массив и передаёт его в поле `reason` HTTP-запроса. Для `OK`, отсутствующей
или некорректной метки отправляется `[]`. При `WARNING` или `ALARM` с пустым массивом
сервис журналирует отсутствие причин или ошибку разбора и отправляет наблюдение.

Ответ HTTP `2xx` подтверждает приём. После таймаута, сетевой ошибки или ответов
`408`, `425`, `429`, `5xx` сервис повторяет тот же запрос в следующем цикле
и сохраняет порядок для каждого `dataId`. Остальные ответы журналируются как
окончательные отклонения, после которых очередь этого `dataId` продвигается.

Очереди и ключи обработанных наблюдений хранятся в памяти до остановки сервиса.
Число сохранённых ключей растёт по мере обработки наблюдений. После перезапуска
сервис снова читает текущие записи из Global Storage. Коннектор должен
считать повтор с теми же `projectId`, `storageId`, `dataId` и моментом
`observedAt` тем же наблюдением, включая случаи с разными смещениями.
Опрос видит только текущую запись Global Storage. Переходы между чтениями
могут отсутствовать в истории.
