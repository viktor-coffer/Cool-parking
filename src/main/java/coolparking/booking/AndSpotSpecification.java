package coolparking.booking;

record AndSpotSpecification(SpotSpecification left, SpotSpecification right) implements SpotSpecification {

    @Override
    public boolean isSatisfiedBy(ParkingSpot spot) {
        return left.isSatisfiedBy(spot) && right.isSatisfiedBy(spot);
    }
}
