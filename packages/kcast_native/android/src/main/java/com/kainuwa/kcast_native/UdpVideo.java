package com.kainuwa.kcast_native;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Video over UDP for weak Wi-Fi.
 *
 * TCP waits for every lost packet to be resent, so on a weak link the picture
 * freezes and then plays old video for a long time. Here every frame is cut into
 * small datagrams. The viewer asks again only for pieces that are missing, and only
 * for a fraction of a second. If a frame cannot be completed in time it is dropped
 * and the viewer asks for a new key frame, so the picture never falls far behind.
 *
 * Datagram from broadcaster to viewer (20 byte header):
 *   magic(1) kind(1) reserved(2) frameId(4) fragIndex(2) fragCount(2) ptsUs(8) data
 *   kind: 1 = key frame, 2 = delta frame.
 *   The data of all fragments of one frame together is one AES-GCM sealed unit.
 *
 * Datagrams from viewer to broadcaster:
 *   'F' token(8) flags(1) lostFrames(2)       flags bit 0 = send me a key frame
 *   'N' token(8) count(1) { frameId(4) fragIndex(2) } ...   fragIndex 0xFFFF = whole frame
 */
public final class UdpVideo {
    private UdpVideo() {}

    public static final int MAGIC = 0x4B;
    public static final int HEADER = 20;
    public static final int MAX_DATAGRAM = 1200;
    public static final int MAX_FRAGMENT = MAX_DATAGRAM - HEADER;
    public static final int MAX_FRAGMENTS = 2048;
    public static final int ALL_FRAGMENTS = 0xFFFF;

    public static final int KIND_KEY = 1;
    public static final int KIND_DELTA = 2;

    public static final int FEEDBACK = 'F';
    public static final int NACK = 'N';
    public static final int TOKEN_BYTES = 8;

    private static long key(int frameId, int frag) {
        return ((long) frameId << 16) | (frag & 0xFFFFL);
    }

    // ---------------------------------------------------------------- sender

    /** Cuts sealed frames into datagrams and remembers the latest ones for resending. */
    public static final class Sender {
        private final SessionCipher cipher;
        private final int ringLimit;
        private int nextFrameId = 1;
        private final LinkedHashMap<Long, byte[]> ring = new LinkedHashMap<>();

        public Sender(SessionCipher cipher, int ringLimit) {
            this.cipher = cipher;
            this.ringLimit = ringLimit;
        }

        /** Seals one frame and returns its datagrams, in order. */
        public synchronized List<byte[]> pack(int kind, long pts, byte[] plain) {
            int frameId = nextFrameId++;
            List<byte[]> out = new ArrayList<>();
            int count = (plain.length + SessionCipher.TAG_BYTES + MAX_FRAGMENT - 1) / MAX_FRAGMENT;
            if (count < 1 || count > MAX_FRAGMENTS) {
                // The viewer will notice the missing number and ask for a new key frame.
                return out;
            }
            byte[] sealed = cipher.sealAt(kind, pts, plain, frameId & 0xFFFFFFFFL);
            for (int i = 0; i < count; i++) {
                int off = i * MAX_FRAGMENT;
                int len = Math.min(MAX_FRAGMENT, sealed.length - off);
                ByteBuffer bb = ByteBuffer.allocate(HEADER + len);
                bb.put((byte) MAGIC);
                bb.put((byte) kind);
                bb.putShort((short) 0);
                bb.putInt(frameId);
                bb.putShort((short) i);
                bb.putShort((short) count);
                bb.putLong(pts);
                bb.put(sealed, off, len);
                byte[] datagram = bb.array();
                out.add(datagram);
                ring.put(key(frameId, i), datagram);
            }
            Iterator<Map.Entry<Long, byte[]>> it = ring.entrySet().iterator();
            while (ring.size() > ringLimit && it.hasNext()) {
                it.next();
                it.remove();
            }
            return out;
        }

        /** Datagrams to send again for a request from the viewer (may be empty if too old). */
        public synchronized List<byte[]> lookup(int frameId, int fragIndex) {
            List<byte[]> out = new ArrayList<>();
            if (fragIndex == ALL_FRAGMENTS) {
                byte[] first = ring.get(key(frameId, 0));
                if (first == null) return out;
                int count = ((first[10] & 0xFF) << 8) | (first[11] & 0xFF);
                for (int i = 0; i < count && out.size() < 256; i++) {
                    byte[] d = ring.get(key(frameId, i));
                    if (d != null) out.add(d);
                }
            } else {
                byte[] d = ring.get(key(frameId, fragIndex));
                if (d != null) out.add(d);
            }
            return out;
        }
    }

    // -------------------------------------------------------------- receiver

    /** Receives one finished frame, in order. */
    public interface Sink {
        void frame(int frameId, int kind, long pts, byte[] sealed);
    }

    private static final class Partial {
        final int frameId;
        final int kind;
        final int count;
        final long pts;
        final byte[][] parts;
        int have = 0;
        int bytes = 0;
        final long firstSeen;
        long lastNack = 0;
        int nacks = 0;

        Partial(int frameId, int kind, int count, long pts, long now) {
            this.frameId = frameId;
            this.kind = kind;
            this.count = count;
            this.pts = pts;
            this.parts = new byte[count][];
            this.firstSeen = now;
        }
    }

    /**
     * Puts datagrams back together, hands frames out in order and decides what to
     * ask for. Not thread safe: use it from one thread.
     */
    public static final class Receiver {
        private static final long NACK_DELAY_MS = 20;
        private static final long NACK_REPEAT_MS = 40;
        private static final int NACK_TRIES = 3;
        private static final int MAX_PARTIAL = 96;

        private final long waitMs;
        private final TreeMap<Integer, Partial> partial = new TreeMap<>();
        private final TreeMap<Integer, Partial> done = new TreeMap<>();
        private int lastDelivered = 0;
        private boolean chainOk = false;
        private boolean needKey = true;
        private int lost = 0;
        private long gapSince = -1;
        private long gapLastNack = 0;
        private int gapNacks = 0;

        /** @param waitMs how long to wait for a missing piece before giving the frame up */
        public Receiver(long waitMs) {
            this.waitMs = waitMs;
        }

        /** True while the picture cannot continue without a new key frame. */
        public boolean needsKeyFrame() {
            return needKey;
        }

        /** Frames given up since the last call. */
        public int takeLost() {
            int n = lost;
            lost = 0;
            return n;
        }

        /** Call when a delivered frame could not be shown (decoder busy, bad data). */
        public void forceNeedKey() {
            chainOk = false;
            needKey = true;
            done.clear();
            dropPartialDeltas();
        }

        private void dropPartialDeltas() {
            Iterator<Partial> it = partial.values().iterator();
            while (it.hasNext()) {
                if (it.next().kind != KIND_KEY) it.remove();
            }
        }

        /** Stores one received datagram. */
        public void accept(byte[] buf, int len, long now) {
            if (len < HEADER || (buf[0] & 0xFF) != MAGIC) return;
            ByteBuffer bb = ByteBuffer.wrap(buf, 0, len);
            bb.get();
            int kind = bb.get() & 0xFF;
            bb.getShort();
            int frameId = bb.getInt();
            int idx = bb.getShort() & 0xFFFF;
            int count = bb.getShort() & 0xFFFF;
            long pts = bb.getLong();
            if (kind != KIND_KEY && kind != KIND_DELTA) return;
            if (count < 1 || count > MAX_FRAGMENTS || idx >= count) return;
            if (frameId - lastDelivered <= 0) return; // old or repeated
            if (done.containsKey(frameId)) return;
            Partial p = partial.get(frameId);
            if (p == null) {
                if (!chainOk && kind != KIND_KEY) return; // useless until a key frame arrives
                p = new Partial(frameId, kind, count, pts, now);
                partial.put(frameId, p);
                while (partial.size() > MAX_PARTIAL) partial.pollFirstEntry();
            } else if (p.count != count || p.kind != kind) {
                return;
            }
            if (p.parts[idx] != null) return;
            p.parts[idx] = Arrays.copyOfRange(buf, HEADER, len);
            p.have++;
            p.bytes += len - HEADER;
            if (p.have == p.count) {
                partial.remove(frameId);
                done.put(frameId, p);
            }
        }

        private static byte[] join(Partial p) {
            byte[] out = new byte[p.bytes];
            int off = 0;
            for (byte[] part : p.parts) {
                System.arraycopy(part, 0, out, off, part.length);
                off += part.length;
            }
            return out;
        }

        private void deliver(Partial d, Sink sink) {
            done.remove(d.frameId);
            lastDelivered = d.frameId;
            if (d.kind == KIND_KEY) {
                chainOk = true;
                needKey = false;
            }
            sink.frame(d.frameId, d.kind, d.pts, join(d));
        }

        /** Drops everything older than a key frame and shows the key frame. */
        private void restartAt(Partial key, Sink sink) {
            done.headMap(key.frameId).clear();
            partial.headMap(key.frameId).clear();
            gapSince = -1;
            gapNacks = 0;
            deliver(key, sink);
        }

        private Partial newestKeyInDone() {
            Partial key = null;
            for (Partial d : done.values()) {
                if (d.kind == KIND_KEY) key = d;
            }
            return key;
        }

        /** Hands out every frame that is ready, in order. */
        public void process(long now, Sink sink) {
            for (int guard = 0; guard < 2000; guard++) {
                if (!chainOk) {
                    Partial key = newestKeyInDone();
                    if (key == null) {
                        done.clear();
                        return;
                    }
                    restartAt(key, sink);
                    continue;
                }
                int next = lastDelivered + 1;
                Partial d = done.get(next);
                if (d != null) {
                    gapSince = -1;
                    gapNacks = 0;
                    deliver(d, sink);
                    continue;
                }
                if (done.isEmpty() && partial.isEmpty()) {
                    gapSince = -1;
                    return;
                }
                Partial p = partial.get(next);
                long since;
                if (p != null) {
                    since = p.firstSeen;
                } else {
                    if (gapSince < 0) {
                        gapSince = now;
                        gapNacks = 0;
                        gapLastNack = 0;
                    }
                    since = gapSince;
                }
                if (now - since < waitMs) return;

                // The next frame did not arrive in time: give it up.
                lost++;
                partial.remove(next);
                gapSince = -1;
                gapNacks = 0;
                Partial key = newestKeyInDone();
                if (key != null) {
                    restartAt(key, sink);
                } else {
                    chainOk = false;
                    needKey = true;
                    done.clear();
                    dropPartialDeltas();
                }
            }
        }

        /**
         * Pieces to ask the broadcaster to send again. Each entry is
         * {frameId, fragIndex} with fragIndex 0xFFFF meaning the whole frame.
         */
        public List<int[]> nacks(long now) {
            List<int[]> out = new ArrayList<>();
            for (Partial p : partial.values()) {
                if (!chainOk && p.kind != KIND_KEY) continue;
                if (now - p.firstSeen < NACK_DELAY_MS) continue;
                if (p.nacks >= NACK_TRIES || now - p.lastNack < NACK_REPEAT_MS) continue;
                for (int i = 0; i < p.count && out.size() < 150; i++) {
                    if (p.parts[i] == null) out.add(new int[] {p.frameId, i});
                }
                p.nacks++;
                p.lastNack = now;
            }
            if (chainOk && gapSince >= 0) {
                int next = lastDelivered + 1;
                if (!done.containsKey(next) && !partial.containsKey(next)
                        && now - gapSince >= NACK_DELAY_MS
                        && gapNacks < NACK_TRIES
                        && now - gapLastNack >= NACK_REPEAT_MS
                        && out.size() < 150) {
                    out.add(new int[] {next, ALL_FRAGMENTS});
                    gapNacks++;
                    gapLastNack = now;
                }
            }
            return out;
        }
    }

    // ---------------------------------------------------- viewer -> broadcaster

    public static byte[] feedback(byte[] token, boolean needKeyFrame, int lostFrames) {
        ByteBuffer bb = ByteBuffer.allocate(1 + TOKEN_BYTES + 1 + 2);
        bb.put((byte) FEEDBACK);
        bb.put(token, 0, TOKEN_BYTES);
        bb.put((byte) (needKeyFrame ? 1 : 0));
        bb.putShort((short) Math.min(lostFrames, 0xFFFF));
        return bb.array();
    }

    public static byte[] nack(byte[] token, List<int[]> entries, int from, int to) {
        int n = to - from;
        ByteBuffer bb = ByteBuffer.allocate(1 + TOKEN_BYTES + 1 + n * 6);
        bb.put((byte) NACK);
        bb.put(token, 0, TOKEN_BYTES);
        bb.put((byte) n);
        for (int i = from; i < to; i++) {
            bb.putInt(entries.get(i)[0]);
            bb.putShort((short) entries.get(i)[1]);
        }
        return bb.array();
    }
}
