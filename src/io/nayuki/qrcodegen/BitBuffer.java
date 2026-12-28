package io.nayuki.qrcodegen;

import java.util.ArrayList;
import java.util.List;

/** Growable bit sequence used by QrCode/QrSegment (package-private helper). */
final class BitBuffer {
    private final List<Boolean> bits = new ArrayList<Boolean>();

    int bitLength() { return bits.size(); }

    int getBit(int i) { return bits.get(i) ? 1 : 0; }

    void appendBits(int val, int len) {
        if (len < 0 || len > 31 || (val >>> len) != 0)
            throw new IllegalArgumentException("Value out of range");
        for (int i = len - 1; i >= 0; i--)
            bits.add(((val >>> i) & 1) != 0);
    }

    void appendData(BitBuffer other) {
        bits.addAll(other.bits);
    }

    public BitBuffer clone() {
        BitBuffer copy = new BitBuffer();
        copy.bits.addAll(bits);
        return copy;
    }
}
