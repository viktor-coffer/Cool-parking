package coolparking.booking;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SpotSpecificationTest {

    private final ParkingSpot chargingSpot = new ParkingSpot("A", 5000, 2000, "Type2");
    private final ParkingSpot plainSpot = new ParkingSpot("B", 5000, 2000, null);

    @Test
    void acceptsVehicleAtBothLimits() {
        assertThat(new VehicleSizeSpecification(new Vehicle(5000, 2000)).isSatisfiedBy(chargingSpot)).isTrue();
    }

    @Test
    void rejectsVehicleExceedingEitherLimit() {
        assertThat(new VehicleSizeSpecification(new Vehicle(5001, 2000)).isSatisfiedBy(chargingSpot)).isFalse();
        assertThat(new VehicleSizeSpecification(new Vehicle(5000, 2001)).isSatisfiedBy(chargingSpot)).isFalse();
    }

    @Test
    void requiresAnExactConnectorMatchWhenChargingIsRequested() {
        SpotSpecification size = new VehicleSizeSpecification(new Vehicle(5000, 2000));
        SpotSpecification charging = size.and(new ChargingConnectorSpecification("Type2"));

        assertThat(charging.isSatisfiedBy(chargingSpot)).isTrue();
        assertThat(charging.isSatisfiedBy(plainSpot)).isFalse();
        assertThat(size.and(new ChargingConnectorSpecification("type2")).isSatisfiedBy(chargingSpot)).isFalse();
        assertThat(new VehicleSizeSpecification(new Vehicle(5001, 2000))
                .and(new ChargingConnectorSpecification("Type2")).isSatisfiedBy(chargingSpot)).isFalse();
    }

    @Test
    void acceptsPlainSpotWhenChargingIsNotRequested() {
        assertThat(new VehicleSizeSpecification(new Vehicle(5000, 2000)).isSatisfiedBy(plainSpot)).isTrue();
    }
}
