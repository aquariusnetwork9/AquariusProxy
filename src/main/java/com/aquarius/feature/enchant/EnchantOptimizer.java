package com.aquarius.feature.enchant;

import com.aquarius.feature.enchant.EnchantCost.EnchItem;

import java.util.ArrayList;
import java.util.List;

public final class EnchantOptimizer {
    private EnchantOptimizer() {}

    public static final class Step {
        public final EnchItem target;
        public final EnchItem sacrifice;
        public final EnchItem result;
        public final int cost;

        public Step(EnchItem target, EnchItem sacrifice, EnchItem result, int cost) {
            this.target = target;
            this.sacrifice = sacrifice;
            this.result = result;
            this.cost = cost;
        }
    }

    public static final class Plan {
        public final List<Step> steps;
        public final int totalCost;
        public final boolean feasible;
        public final EnchItem result;

        Plan(List<Step> steps, int totalCost, boolean feasible, EnchItem result) {
            this.steps = steps;
            this.totalCost = totalCost;
            this.feasible = feasible;
            this.result = result;
        }
    }

    private static final class Node {
        EnchItem item;
        int cost;
        int leftMask;
        int rightMask;
        boolean feasible;
    }

    public static Plan optimize(EnchItem base, List<EnchItem> books) {
        int n = books.size();
        if (n == 0) return new Plan(new ArrayList<>(), 0, true, base);

        int leaves = n + 1;
        EnchItem[] leaf = new EnchItem[leaves];
        leaf[0] = base;
        for (int i = 0; i < n; i++) leaf[i + 1] = books.get(i);

        int full = (1 << leaves) - 1;
        Node[] memo = new Node[1 << leaves];
        Node root = solve(full, leaf, memo);
        if (root == null || !root.feasible) return new Plan(new ArrayList<>(), -1, false, null);

        List<Step> steps = new ArrayList<>();
        reconstruct(full, memo, steps);
        return new Plan(steps, root.cost, true, root.item);
    }

    private static Node solve(int mask, EnchItem[] leaf, Node[] memo) {
        Node cached = memo[mask];
        if (cached != null) return cached;

        Node node = new Node();
        if (Integer.bitCount(mask) == 1) {
            node.item = leaf[Integer.numberOfTrailingZeros(mask)];
            node.cost = 0;
            node.feasible = true;
            memo[mask] = node;
            return node;
        }

        node.feasible = false;
        node.cost = Integer.MAX_VALUE;
        boolean hasBase = (mask & 1) != 0;
        int lowestBit = mask & -mask;

        for (int right = (mask - 1) & mask; right > 0; right = (right - 1) & mask) {
            int left = mask ^ right;
            if (left == 0) continue;
            if (hasBase) {
                if ((right & 1) != 0) continue;
            } else {
                if ((left & -left) != lowestBit) continue;
            }
            Node ln = solve(left, leaf, memo);
            Node rn = solve(right, leaf, memo);
            if (!ln.feasible || !rn.feasible) continue;

            tryCombine(node, ln, rn, left, right);
            if (!hasBase) tryCombine(node, rn, ln, right, left);
        }

        memo[mask] = node;
        return node;
    }

    private static void tryCombine(Node out, Node target, Node sacrifice, int targetMask, int sacMask) {
        int opCost = EnchantCost.combineCost(target.item, sacrifice.item);
        if (EnchantCost.tooExpensive(opCost)) return;
        long total = (long) target.cost + sacrifice.cost + opCost;
        if (total < out.cost) {
            out.cost = (int) total;
            out.feasible = true;
            out.item = EnchantCost.combine(target.item, sacrifice.item);
            out.leftMask = targetMask;
            out.rightMask = sacMask;
        }
    }

    private static void reconstruct(int mask, Node[] memo, List<Step> steps) {
        Node n = memo[mask];
        if (n == null || n.leftMask == 0) return;
        reconstruct(n.leftMask, memo, steps);
        reconstruct(n.rightMask, memo, steps);
        EnchItem target = memo[n.leftMask].item;
        EnchItem sacrifice = memo[n.rightMask].item;
        int cost = EnchantCost.combineCost(target, sacrifice);
        steps.add(new Step(target, sacrifice, EnchantCost.combine(target, sacrifice), cost));
    }
}
