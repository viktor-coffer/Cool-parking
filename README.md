# Cool parking

Курсовой проект сервиса управления парковкой на Java и Spring Boot. Водитель бронирует место, оператор регистрирует въезд, а сервис подбирает замену, если назначенное место физически занято. Выезд и расчёт за стоянку запланированы. [Дорожная карта](plans/roadmap.md)

## Локальный запуск

Установите JDK 25 и укажите его в `JAVA_HOME` и `PATH`. Для первого запуска сборки Gradle Wrapper загружает зависимости, которых ещё нет в кеше. Для полной сборки запустите Docker, чтобы Testcontainers мог создать PostgreSQL для интеграционных тестов. Собранный сервер в базовом режиме запускается без PostgreSQL и Docker.

Выполните из корня проекта в PowerShell:

```powershell
.\gradlew.bat build
java -jar build/libs/cool-parking.jar --server.address=127.0.0.1 --server.port=0
```

`build` выполняет тесты и создаёт исполняемый JAR. Для отдельного запуска тестов используйте `.\gradlew.bat test`. Сервер выбирает свободный локальный порт и выводит его номер в журнал. В базовом режиме `GET /` возвращает HTTP 404. Чтобы остановить сервер, нажмите `Ctrl+C`.

### Подключение PostgreSQL

Для профиля `booking` подготовьте пустую базу PostgreSQL и передайте настройки через `SPRING_DATASOURCE_URL` (JDBC URL), `SPRING_DATASOURCE_USERNAME` и `SPRING_DATASOURCE_PASSWORD`. Flyway применяет миграции при запуске. Роли миграции нужны права на создание таблиц в целевой схеме и установку `btree_gist`. Если роли приложения такие права на расширение не выданы, администратор базы заранее выполняет `CREATE EXTENSION IF NOT EXISTS btree_gist;` в этой базе.

### Пример бронирования и въезда

После сборки JAR запустите отдельную локальную PostgreSQL и дождитесь сообщения о готовности принимать подключения в журнале контейнера.

```powershell
docker run --rm --name cool-parking-postgres -d -p 127.0.0.1:55432:5432 -e POSTGRES_DB=cool_parking -e POSTGRES_USER=parking -e POSTGRES_PASSWORD=parking-local postgres:17-alpine
docker logs cool-parking-postgres
```

Запустите приложение из корня проекта.

```powershell
$env:SPRING_DATASOURCE_URL = 'jdbc:postgresql://127.0.0.1:55432/cool_parking'
$env:SPRING_DATASOURCE_USERNAME = 'parking'
$env:SPRING_DATASOURCE_PASSWORD = 'parking-local'
java -jar build/libs/cool-parking.jar --spring.profiles.active=booking --server.address=127.0.0.1 --server.port=8080
```

После запуска приложения откройте второе окно PowerShell, добавьте место и запросите бронь на час.

```powershell
docker exec cool-parking-postgres psql -U parking -d cool_parking -v ON_ERROR_STOP=1 -c "INSERT INTO parking_spots (id, max_length_mm, max_width_mm, charging_connector) VALUES ('A-01', 5000, 2000, 'Type2') ON CONFLICT (id) DO NOTHING;"
$start = [DateTimeOffset]::UtcNow.AddSeconds(15)
$body = @{
    spotId = 'A-01'
    start = $start.ToString("yyyy-MM-dd'T'HH:mm:ss'Z'")
    end = $start.AddHours(1).ToString("yyyy-MM-dd'T'HH:mm:ss'Z'")
    vehicleLengthMm = 4700
    vehicleWidthMm = 1850
    chargingConnector = 'Type2'
} | ConvertTo-Json
$reservation = Invoke-RestMethod -Method Post -Uri 'http://127.0.0.1:8080/reservations' -ContentType 'application/json' -Body $body
$reservation
```

При успехе сервер вернёт HTTP 201 с идентификатором брони, идентификатором места и границами интервала в UTC. Дождитесь начала брони и зарегистрируйте въезд.

```powershell
while ([DateTimeOffset]::UtcNow -lt $start) {
    Start-Sleep -Milliseconds 250
}
$entryUri = "http://127.0.0.1:8080/reservations/$($reservation.reservationId)/entry"
Invoke-RestMethod -Method Post -Uri $entryUri
Invoke-RestMethod -Method Post -Uri $entryUri
```

Первый въезд возвращает HTTP 201 с идентификатором сессии, временем въезда в UTC, исходным и фактическим местами, причиной назначения и версией тарифа. Повтор возвращает HTTP 200 с тем же подтверждением. Въезд при занятом месте переносит остаток брони на подходящую замену. Если такой замены нет, сервис возвращает HTTP 409 с кодом `no_replacement_available`.

Для завершения примера остановите приложение через `Ctrl+C` и выполните `docker stop cool-parking-postgres`. Временный контейнер с данными примера удалится при остановке.

## Документация

- [Действующие спецификации](openspec/specs/) · [Предметная модель](docs/domain.md)
- [Архитектура и проектные решения](docs/architecture/overview.md)
- [Технологический стек](docs/technology.md)
- [Тестирование](docs/testing.md)

[Дорожная карта](plans/roadmap.md) · [Бэклог](plans/backlog/README.md)

Инструкции для агентов — в [AGENTS.md](AGENTS.md).
