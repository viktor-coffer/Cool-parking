package coolparking.parking;

final class EntryRejected extends RuntimeException {

    enum Reason {
        INVALID_REQUEST(400),
        RESERVATION_NOT_FOUND(404),
        RESERVATION_NOT_STARTED(409),
        RESERVATION_EXPIRED(409),
        RESERVATION_CANCELLED(409),
        NO_REPLACEMENT_AVAILABLE(409);

        private final int status;

        Reason(int status) {
            this.status = status;
        }

        int status() {
            return status;
        }
    }

    private final Reason reason;
    private final String originalSpotId;

    EntryRejected(Reason reason) {
        this(reason, null);
    }

    EntryRejected(Reason reason, String originalSpotId) {
        super(reason.name());
        this.reason = reason;
        this.originalSpotId = originalSpotId;
    }

    Reason reason() {
        return reason;
    }

    String originalSpotId() {
        return originalSpotId;
    }
}
