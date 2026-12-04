package coolparking.booking;

import java.math.BigInteger;

record ParkingSpot(String id, int maxLengthMm, int maxWidthMm, String chargingConnector) {

    boolean isSuitableFor(Vehicle vehicle) {
        return vehicle.lengthMm().compareTo(BigInteger.valueOf(maxLengthMm)) <= 0
                && vehicle.widthMm().compareTo(BigInteger.valueOf(maxWidthMm)) <= 0;
    }
}
