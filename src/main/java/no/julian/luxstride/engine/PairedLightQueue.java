package no.julian.luxstride.engine;

import java.util.NoSuchElementException;

/** FIFO of position/entry pairs. Capacity is retained across drains. */
public final class PairedLightQueue {
    private long[] positions = new long[16];
    private long[] entries = new long[16];
    private int head;
    private int size;

    public boolean isEmpty() {
        return size == 0;
    }

    public void add(long position, long entry) {
        if (size == positions.length) {
            grow();
        }
        int tail = (head + size) & (positions.length - 1);
        positions[tail] = position;
        entries[tail] = entry;
        size++;
    }

    public long firstPosition() {
        if (isEmpty()) {
            throw new NoSuchElementException();
        }
        return positions[head];
    }

    public long removeFirstEntry() {
        if (isEmpty()) {
            throw new NoSuchElementException();
        }
        long entry = entries[head];
        head = (head + 1) & (entries.length - 1);
        size--;
        return entry;
    }

    private void grow() {
        int capacity = positions.length;
        int newCapacity = Math.multiplyExact(capacity, 2);
        long[] newPositions = new long[newCapacity];
        long[] newEntries = new long[newCapacity];
        int tailLength = capacity - head;
        System.arraycopy(positions, head, newPositions, 0, tailLength);
        System.arraycopy(entries, head, newEntries, 0, tailLength);
        System.arraycopy(positions, 0, newPositions, tailLength, head);
        System.arraycopy(entries, 0, newEntries, tailLength, head);
        positions = newPositions;
        entries = newEntries;
        head = 0;
    }
}
