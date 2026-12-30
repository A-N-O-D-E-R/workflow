package com.anode.workflow;

import java.util.concurrent.ArrayBlockingQueue;

/**
 * Bounded queue whose {@link #offer} waits for space, so a {@link
 * java.util.concurrent.ThreadPoolExecutor} using it makes submitters wait instead of rejecting work.
 */
final class BlockOnOfferQueue<T> extends ArrayBlockingQueue<T> {

    private static final long serialVersionUID = 1L;

    BlockOnOfferQueue(int capacity) {
        super(capacity);
    }

    @Override
    public boolean offer(T t) {
        try {
            put(t);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
