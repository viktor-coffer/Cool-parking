package coolparking.booking;

record ChargingConnectorSpecification(String connector) implements SpotSpecification {

    @Override
    public boolean isSatisfiedBy(ParkingSpot spot) {
        return connector.equals(spot.chargingConnector());
    }
}
