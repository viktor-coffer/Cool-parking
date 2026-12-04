# Проектные сигнатуры

Исходный контекст планирования модулей. Для реализованных методов фактические сигнатуры приведены в коде.

Список фиксирует согласованные имена классов и интерфейсов, имена методов и порядок параметров. Записи даны в сокращённой форме. Типы параметров и возвращаемых значений уточняются при реализации. В ходе разработки можно добавлять классы и методы.

На границах модулей параметры, обозначающие бронь или место, передаются в виде идентификаторов и необходимых данных согласно [ADR-001](../../docs/adr/001-modules.md). Например, `reservation` в `ParkingSession.open` обозначает данные о брони и назначенном месте. Изменяемая сущность `Reservation` остаётся в `booking`.

## `booking`

| Класс или интерфейс | Метод | Назначение |
|---|---|---|
| `BookingService` | `reserve(spot, period)` | Создаёт бронь места `spot`, если оно подходит и доступно на весь интервал `period`. |
| `BookingService` | `assignForEntry(reservation, occupiedSpots)` | Назначает место для въезда по брони `reservation` с учётом физически занятых мест `occupiedSpots`. При необходимости запрашивает замену. |
| `Reservation` | `extendUntil(endTime)` | Сдвигает конец брони до `endTime` после проверки доступности добавляемого времени. |
| `Reservation` | `reassignTo(spot)` | Закрепляет за существующей бронью новое место `spot`. |
| `Reservation` | `cancel()` | Отменяет бронь, если её состояние допускает отмену. |
| `ParkingSpot` | `isSuitableFor(vehicle)` | Проверяет базовую совместимость места с автомобилем `vehicle`, например по габаритам. |
| `TimeWindow` | `overlaps(other)` | Проверяет пересечение с интервалом `other`. Соседние интервалы `[start, end)` без общей длительности совместимы. |
| `SpotFinder` | `findReplacement(reservation, period, occupiedSpots, specification)` | Ищет замену для `reservation` на оставшийся интервал `period`. Исключает `occupiedSpots`, учитывает другие брони и применяет правило `specification`. |
| `SpotSpecification` | `isSatisfiedBy(spot)` | Проверяет, удовлетворяет ли `spot` правилу подбора. |
| `SpotSpecification` | `and(other)` | Возвращает составное правило, требующее выполнения текущего правила и `other`. |
| `VehicleSizeSpecification` | `isSatisfiedBy(spot)` | Проверяет габариты места `spot` относительно автомобиля, заданного при создании правила. |
| `ChargingConnectorSpecification` | `isSatisfiedBy(spot)` | Проверяет наличие на месте `spot` разъёма заданного типа. |
| `AndSpotSpecification` | `isSatisfiedBy(spot)` | Проверяет, выполняются ли оба правила для одного места `spot`. |

## `parking`

| Класс | Метод | Назначение |
|---|---|---|
| `EntryService` | `admitVehicle(reservationId)` | Оформляет въезд по брони `reservationId`. При замене места фиксирует перенос и открытие сессии в одной транзакции. |
| `ParkingSession` | `open(reservation, tariffVersion)` | Открывает сессию по данным брони `reservation` и фиксирует назначенное место, время въезда и версию тарифа `tariffVersion`. |
| `ParkingSession` | `close(exitTime)` | Завершает сессию и фиксирует фактическое время выезда `exitTime`. |
| `ExitService` | `recordExit(sessionId)` | Оформляет выезд по `sessionId`. Закрывает сессию, освобождает место и передаёт данные для выставления счёта. |

## `billing`

| Класс или интерфейс | Метод | Назначение |
|---|---|---|
| `BillingService` | `issueInvoice(sessionSummary)` | По времени въезда и выезда и версии тарифа из `sessionSummary` рассчитывает стоимость. Сохраняет связанный с сессией счёт и поручение в транзакции выезда. |
| `Invoice` | `issue(amount)` | Создаёт счёт на рассчитанную сумму `amount`. |
| `Invoice` | `markAsPaid()` | Отмечает счёт оплаченным после подтверждения провайдера. |
| `Tariff` | `calculateFee(start, end)` | Задаёт контракт расчёта стоимости от фактического въезда `start` до выезда `end`. |
| `HourlyTariff` | `calculateFee(start, end)` | Считает стоимость по почасовой ставке и правилам округления тарифа. |
| `EveningTariff` | `calculateFee(start, end)` | Считает стоимость по условиям вечернего тарифа. |
| `Payment` | `initiate()` | Фиксирует начало операции оплаты по счёту. |
| `Payment` | `confirm()` | Фиксирует успех операции после подтверждения провайдера. |
| `PaymentOutboxEntry` | `scheduleRetry()` | Назначает следующую попытку обработки поручения. |
| `PaymentOutboxEntry` | `markProcessed()` | Помечает поручение обработанным после учёта результата списания. |
| `PaymentDispatcher` | `dispatchPending()` | Выбирает готовые поручения и после их фиксации отправляет запросы через `PaymentGateway`. |
| `PaymentGateway` | `charge(amount, paymentKey)` | Запрашивает списание `amount` со стабильным ключом операции `paymentKey`. |
| `ProviderPaymentAdapter` | `charge(amount, paymentKey)` | Передаёт сумму и ключ провайдеру и преобразует его ответ в результат для `billing`. |
| `SimulatedPaymentProvider` | `submitCharge(amount, key)` | Имитирует списание `amount` и при повторе с тем же `key` и суммой возвращает прежний результат. |

[Темы бэклога](README.md) · [Интервалы и конкуренция](../../docs/adr/002-reservations.md) · [Тарификация и оплата](../../docs/adr/003-billing.md)
