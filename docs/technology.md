# Технологический стек

Сервер использует Java 25 и Spring Boot 4.2.0 с Spring MVC и JDBC. Gradle Wrapper 9.6.0 собирает исполняемый JAR. В профиле бронирования данные хранятся в PostgreSQL, схему создаёт Flyway. Тесты используют JUnit и Testcontainers, а проверка границ модулей выполняется через Spring Modulith.

[Локальный запуск](../README.md#локальный-запуск) · [Архитектура](architecture/overview.md) · [Тестирование](testing.md)
