package com.aquarius.feature.pathfinder.calc.openset;

import com.aquarius.feature.pathfinder.calc.PathNode;

import java.util.Arrays;

/**
 * A binary heap implementation of an open set. This is the one used in the AStarPathFinder.
 *
 * @author leijurv
 */
public final class BinaryHeapOpenSet implements IOpenSet {

    /**
     * The initial capacity of the heap (2^10)
     */
    private static final int INITIAL_CAPACITY = 1024;

    /**
     * The array backing the heap
     */
    private PathNode[] array;

    /**
     * The size of the heap
     */
    private int size;

    private float greed = 1;

    public BinaryHeapOpenSet() {
        this(INITIAL_CAPACITY);
    }

    public BinaryHeapOpenSet(int size) {
        this.size = 0;
        this.array = new PathNode[size];
    }

    private float key(PathNode node) {
        return node.cost + node.estimatedCostToGoal * greed;
    }

    /** Above one the search heads for the goal sooner, for a route that is longer by at most this factor. */
    public void setGreed(float greed) {
        this.greed = greed;
        for (int i = size >> 1; i > 0; i--) sink(array[i], i);
    }

    private void sink(PathNode node, int index) {
        float cost = key(node);
        for (int child = index << 1; child <= size; child = index << 1) {
            if (child < size && key(array[child + 1]) < key(array[child])) child++;
            if (cost <= key(array[child])) break;
            array[index] = array[child];
            array[index].heapPosition = index;
            index = child;
        }
        array[index] = node;
        node.heapPosition = index;
    }

    public int size() {
        return size;
    }

    @Override
    public void insert(PathNode value) {
        if (size >= array.length - 1) {
            array = Arrays.copyOf(array, array.length << 1);
        }
        size++;
        value.heapPosition = size;
        array[size] = value;
        update(value);
    }

    @Override
    public void update(PathNode val) {
        int index = val.heapPosition;
        int parentInd = index >>> 1;
        float cost = key(val);
        PathNode parentNode = array[parentInd];
        while (index > 1 && key(parentNode) > cost) {
            array[index] = parentNode;
            array[parentInd] = val;
            val.heapPosition = parentInd;
            parentNode.heapPosition = index;
            index = parentInd;
            parentInd = index >>> 1;
            parentNode = array[parentInd];
        }
    }

    @Override
    public boolean isEmpty() {
        return size == 0;
    }

    @Override
    public PathNode removeLowest() {
        if (size == 0) {
            throw new IllegalStateException();
        }
        PathNode result = array[1];
        PathNode val = array[size];
        array[1] = val;
        val.heapPosition = 1;
        array[size] = null;
        size--;
        result.heapPosition = -1;
        if (size < 2) {
            return result;
        }
        int index = 1;
        int smallerChild = 2;
        float cost = key(val);
        do {
            PathNode smallerChildNode = array[smallerChild];
            float smallerChildCost = key(smallerChildNode);
            if (smallerChild < size) {
                PathNode rightChildNode = array[smallerChild + 1];
                float rightChildCost = key(rightChildNode);
                if (smallerChildCost > rightChildCost) {
                    smallerChild++;
                    smallerChildCost = rightChildCost;
                    smallerChildNode = rightChildNode;
                }
            }
            if (cost <= smallerChildCost) {
                break;
            }
            array[index] = smallerChildNode;
            array[smallerChild] = val;
            val.heapPosition = smallerChild;
            smallerChildNode.heapPosition = index;
            index = smallerChild;
        } while ((smallerChild <<= 1) <= size);
        return result;
    }
}
