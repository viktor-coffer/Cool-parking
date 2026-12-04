package coolparking.booking;

import java.math.BigInteger;

record Vehicle(BigInteger lengthMm, BigInteger widthMm) {

    Vehicle {
        if (lengthMm.signum() <= 0 || widthMm.signum() <= 0) {
            throw new IllegalArgumentException("Vehicle dimensions must be positive");
        }
    }

    Vehicle(int lengthMm, int widthMm) {
        this(BigInteger.valueOf(lengthMm), BigInteger.valueOf(widthMm));
    }
}
