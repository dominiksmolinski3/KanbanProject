package pl.myproject.kanbanproject2.messaging;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

final class MerkleTree {

    interface Leaves {
        byte[] hash(long index);
    }

    private record Span(long start, long size) {
    }

    private static final byte INNER = 0x01;

    private final Leaves leaves;
    private final Map<Span, byte[]> complete = new ConcurrentHashMap<>();

    MerkleTree(Leaves leaves) {
        this.leaves = leaves;
    }

    static byte[] leafHash(byte[] leafData) {
        MessageDigest digest = sha256();
        digest.update((byte) 0x00);
        return digest.digest(leafData);
    }

    static byte[] inner(byte[] left, byte[] right) {
        MessageDigest digest = sha256();
        digest.update(INNER);
        digest.update(left);
        return digest.digest(right);
    }

    byte[] root(long size) {
        if (size < 1) {
            throw new IllegalArgumentException("An empty tree has no root");
        }
        return hash(0, size);
    }

    List<byte[]> inclusionProof(long index, long size) {
        if (index < 0 || index >= size) {
            throw new IllegalArgumentException("Leaf " + index + " is not in a tree of " + size);
        }
        List<byte[]> path = new ArrayList<>();
        path(index, 0, size, path);
        return path;
    }

    List<byte[]> consistencyProof(long from, long to) {
        if (from < 1 || from > to) {
            throw new IllegalArgumentException("No consistency proof from " + from + " to " + to);
        }
        List<byte[]> proof = new ArrayList<>();
        if (from < to) {
            subproof(from, 0, to, true, proof);
        }
        return proof;
    }

    static boolean verifyInclusion(byte[] leafHash, long index, long size, List<byte[]> proof, byte[] root) {
        if (index < 0 || index >= size) {
            return false;
        }
        long fn = index;
        long sn = size - 1;
        byte[] r = leafHash;
        for (byte[] p : proof) {
            if (sn == 0) {
                return false;
            }
            if ((fn & 1) == 1 || fn == sn) {
                r = inner(p, r);
                if ((fn & 1) == 0) {
                    while ((fn & 1) == 0 && fn != 0) {
                        fn >>= 1;
                        sn >>= 1;
                    }
                }
            } else {
                r = inner(r, p);
            }
            fn >>= 1;
            sn >>= 1;
        }
        return sn == 0 && Arrays.equals(r, root);
    }

    static boolean verifyConsistency(long from, long to, List<byte[]> proof, byte[] fromRoot, byte[] toRoot) {
        if (from < 1 || from > to) {
            return false;
        }
        if (from == to) {
            return proof.isEmpty() && Arrays.equals(fromRoot, toRoot);
        }
        List<byte[]> path = new ArrayList<>(proof);
        if (Long.bitCount(from) == 1) {
            path.addFirst(fromRoot);
        }
        if (path.isEmpty()) {
            return false;
        }
        long fn = from - 1;
        long sn = to - 1;
        while ((fn & 1) == 1) {
            fn >>= 1;
            sn >>= 1;
        }
        byte[] fr = path.getFirst();
        byte[] sr = path.getFirst();
        for (byte[] c : path.subList(1, path.size())) {
            if (sn == 0) {
                return false;
            }
            if ((fn & 1) == 1 || fn == sn) {
                fr = inner(c, fr);
                sr = inner(c, sr);
                if ((fn & 1) == 0) {
                    while ((fn & 1) == 0 && fn != 0) {
                        fn >>= 1;
                        sn >>= 1;
                    }
                }
            } else {
                sr = inner(sr, c);
            }
            fn >>= 1;
            sn >>= 1;
        }
        return sn == 0 && Arrays.equals(fr, fromRoot) && Arrays.equals(sr, toRoot);
    }

    private byte[] hash(long start, long size) {
        if (size == 1) {
            return leaves.hash(start);
        }
        boolean isComplete = Long.bitCount(size) == 1;
        Span span = new Span(start, size);
        if (isComplete) {
            byte[] known = complete.get(span);
            if (known != null) {
                return known;
            }
        }
        long split = largestPowerOfTwoBelow(size);
        byte[] combined = inner(hash(start, split), hash(start + split, size - split));
        if (isComplete) {
            complete.put(span, combined);
        }
        return combined;
    }

    private void path(long index, long start, long size, List<byte[]> out) {
        if (size == 1) {
            return;
        }
        long split = largestPowerOfTwoBelow(size);
        if (index < split) {
            path(index, start, split, out);
            out.add(hash(start + split, size - split));
        } else {
            path(index - split, start + split, size - split, out);
            out.add(hash(start, split));
        }
    }

    private void subproof(long m, long start, long size, boolean whole, List<byte[]> out) {
        if (m == size) {
            if (!whole) {
                out.add(hash(start, size));
            }
            return;
        }
        long split = largestPowerOfTwoBelow(size);
        if (m <= split) {
            subproof(m, start, split, whole, out);
            out.add(hash(start + split, size - split));
        } else {
            subproof(m - split, start + split, size - split, false, out);
            out.add(hash(start, split));
        }
    }

    private static long largestPowerOfTwoBelow(long size) {
        return Long.highestOneBit(size - 1);
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }
}
