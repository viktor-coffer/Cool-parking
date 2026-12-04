package coolparking.booking;

interface SpotSpecification {

    boolean isSatisfiedBy(ParkingSpot spot);

    default SpotSpecification and(SpotSpecification other) {
        return new AndSpotSpecification(this, other);
    }
}
