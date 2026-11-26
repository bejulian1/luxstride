package no.julian.luxstride.engine;

public final class NibbleAccess {
    private NibbleAccess() {
    }

    public static int index(long packedBlockPos) {
        // BlockPos packs Y at bit 0, Z at bit 12 and X at bit 38.
        return ((int) packedBlockPos & 15) << 8
            | ((int) (packedBlockPos >>> 8) & 0xF0)
            | ((int) (packedBlockPos >>> 38) & 15);
    }

    public static int get(byte[] data, int index) {
        int shift = (index & 1) << 2;
        return (data[index >>> 1] >>> shift) & 15;
    }

    public static void set(byte[] data, int index, int level) {
        int shift = (index & 1) << 2;
        int offset = index >>> 1;
        data[offset] = (byte) ((data[offset] & ~(15 << shift)) | ((level & 15) << shift));
    }
}
