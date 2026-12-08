package coolparking.booking;

final class BookingRejected extends RuntimeException {

    enum Reason {
        INVALID_REQUEST,
        SPOT_NOT_FOUND,
        SPOT_INCOMPATIBLE,
        RESERVATION_CONFLICT,
        RESERVATION_NOT_FOUND,
        RESERVATION_EXPIRED,
        RESERVATION_CANCELLED,
        RESERVATION_ALREADY_USED
    }

    private final Reason reason;

    BookingRejected(Reason reason) {
        this(reason, null);
    }

    BookingRejected(Reason reason, Throwable cause) {
        super(reason.name(), cause);
        this.reason = reason;
    }

    Reason reason() {
        return reason;
    }
}
