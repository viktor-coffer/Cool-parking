package coolparking.booking;

record VehicleSizeSpecification(Vehicle vehicle) implements SpotSpecification {

    @Override
    public boolean isSatisfiedBy(ParkingSpot spot) {
        return spot.isSuitableFor(vehicle);
    }
}
