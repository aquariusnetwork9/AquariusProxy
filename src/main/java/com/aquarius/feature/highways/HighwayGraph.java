package com.aquarius.feature.highways;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.TreeSet;

public final class HighwayGraph {
    private static final double BLOCKED_PENALTY = 1_000_000.0;

    private static volatile HighwayGraph instance;

    private final Map<Long, int[]> nodes = new HashMap<>();
    private final Map<Long, Set<Long>> adj = new HashMap<>();

    private HighwayGraph() {}

    public static HighwayGraph get() {
        HighwayGraph local = instance;
        if (local == null) {
            synchronized (HighwayGraph.class) {
                local = instance;
                if (local == null) {
                    instance = local = build();
                }
            }
        }
        return local;
    }

    private static HighwayGraph build() {
        HighwayGraph g = new HighwayGraph();
        TreeSet<Integer> radii = new TreeSet<>();
        for (Highway h : HighwayNetwork.get().roads()) {
            if ("ring".equals(h.category()) && h.radius() != null) {
                radii.add(h.radius());
            }
        }
        g.addNode(0, 0);
        int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}, {1, 1}, {1, -1}, {-1, 1}, {-1, -1}};
        for (int[] d : dirs) {
            int px = 0, pz = 0;
            for (int r : radii) {
                int x = d[0] * r, z = d[1] * r;
                g.addNode(x, z);
                g.addEdge(px, pz, x, z);
                px = x;
                pz = z;
            }
        }
        for (int r : radii) {
            int[][] ring = {{r, 0}, {r, r}, {0, r}, {-r, r}, {-r, 0}, {-r, -r}, {0, -r}, {r, -r}};
            for (int i = 0; i < 8; i++) {
                int[] a = ring[i];
                int[] b = ring[(i + 1) % 8];
                g.addEdge(a[0], a[1], b[0], b[1]);
            }
        }
        return g;
    }

    private void addNode(int x, int z) {
        long k = key(x, z);
        nodes.putIfAbsent(k, new int[] {x, z});
        adj.computeIfAbsent(k, ignored -> new LinkedHashSet<>());
    }

    private void addEdge(int x1, int z1, int x2, int z2) {
        if (x1 == x2 && z1 == z2) {
            return;
        }
        addNode(x1, z1);
        addNode(x2, z2);
        long a = key(x1, z1), b = key(x2, z2);
        adj.get(a).add(b);
        adj.get(b).add(a);
    }

    public int nodeCount() {
        return nodes.size();
    }

    public Route route(double fromX, double fromZ, double toX, double toZ, ArcFilter filter) {
        long start = nearestNode(fromX, fromZ);
        long goal = nearestNode(toX, toZ);
        if (start == goal) {
            return new Route(List.of(nodes.get(start).clone()), 0.0, false);
        }
        Map<Long, Double> gScore = new HashMap<>();
        Map<Long, Long> came = new HashMap<>();
        gScore.put(start, 0.0);
        PriorityQueue<long[]> open = new PriorityQueue<>(Comparator.comparingDouble(n -> Double.longBitsToDouble(n[1])));
        open.add(new long[] {start, Double.doubleToLongBits(heuristic(start, goal))});
        Set<Long> closed = new java.util.HashSet<>();
        while (!open.isEmpty()) {
            long cur = open.poll()[0];
            if (cur == goal) {
                break;
            }
            if (!closed.add(cur)) {
                continue;
            }
            double gCur = gScore.get(cur);
            for (long nb : adj.getOrDefault(cur, Set.of())) {
                double cost = edgeCost(cur, nb, filter);
                double tentative = gCur + cost;
                if (tentative < gScore.getOrDefault(nb, Double.POSITIVE_INFINITY)) {
                    came.put(nb, cur);
                    gScore.put(nb, tentative);
                    double f = tentative + heuristic(nb, goal);
                    open.add(new long[] {nb, Double.doubleToLongBits(f)});
                }
            }
        }
        return reconstruct(start, goal, came, gScore, filter);
    }

    private Route reconstruct(long start, long goal, Map<Long, Long> came, Map<Long, Double> gScore, ArcFilter filter) {
        Deque<Long> chain = new ArrayDeque<>();
        long cur = goal;
        chain.addFirst(cur);
        while (cur != start) {
            Long prev = came.get(cur);
            if (prev == null) {
                return new Route(List.of(nodes.get(start).clone(), nodes.get(goal).clone()),
                    Double.POSITIVE_INFINITY, true);
            }
            cur = prev;
            chain.addFirst(cur);
        }
        List<int[]> waypoints = new ArrayList<>(chain.size());
        boolean usedBlocked = false;
        Long prev = null;
        for (long k : chain) {
            if (prev != null) {
                usedBlocked |= isBlocked(prev, k, filter);
            }
            waypoints.add(nodes.get(k).clone());
            prev = k;
        }
        return new Route(List.copyOf(waypoints), gScore.getOrDefault(goal, Double.POSITIVE_INFINITY), usedBlocked);
    }

    private double edgeCost(long a, long b, ArcFilter filter) {
        int[] pa = nodes.get(a), pb = nodes.get(b);
        double len = Math.hypot((double) pa[0] - pb[0], (double) pa[1] - pb[1]);
        return isBlocked(a, b, filter) ? len * BLOCKED_PENALTY : len;
    }

    private boolean isBlocked(long a, long b, ArcFilter filter) {
        if (filter == null) {
            return false;
        }
        int[] pa = nodes.get(a), pb = nodes.get(b);
        return filter.blocked(pa[0], pa[1], pb[0], pb[1]);
    }

    private double heuristic(long node, long goal) {
        int[] p = nodes.get(node), q = nodes.get(goal);
        return Math.hypot((double) p[0] - q[0], (double) p[1] - q[1]);
    }

    public double nearestNodeDistance(double x, double z) {
        int[] p = nodes.get(nearestNode(x, z));
        return p == null ? Double.POSITIVE_INFINITY : Math.hypot(x - p[0], z - p[1]);
    }

    private long nearestNode(double x, double z) {
        long best = 0L;
        double bestD = Double.POSITIVE_INFINITY;
        for (Map.Entry<Long, int[]> e : nodes.entrySet()) {
            int[] p = e.getValue();
            double d = Math.hypot(x - p[0], z - p[1]);
            if (d < bestD) {
                bestD = d;
                best = e.getKey();
            }
        }
        return best;
    }

    private static long key(int x, int z) {
        return (((long) x) << 32) | (z & 0xFFFF_FFFFL);
    }

    @FunctionalInterface
    public interface ArcFilter {
        boolean blocked(int x1, int z1, int x2, int z2);
    }

    public record Route(List<int[]> waypoints, double cost, boolean usedBlocked) {}
}
