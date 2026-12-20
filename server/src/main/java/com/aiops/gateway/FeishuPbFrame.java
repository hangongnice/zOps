package com.aiops.gateway;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 零依赖的飞书长连接 Protobuf 二进制帧（{@code pbbp2.Frame} / {@code pbbp2.Header}）编解码器。
 *
 * <p>字段编号与飞书开放平台官方 {@code /callback/ws/endpoint} 协议一致：
 * {@code seq_id=1, log_id=2, service=3, method=4, headers=5, payload_encoding=6, payload_type=7, payload=8, log_id_new=9}。
 */
final class FeishuPbFrame {
    static final int METHOD_CONTROL = 0;
    static final int METHOD_DATA = 1;

    final long seqId;
    final long logId;
    final int service;
    final int method;
    final List<Header> headers;
    final byte[] payload;
    final String logIdNew;

    record Header(String key, String value) {}

    FeishuPbFrame(long seqId, long logId, int service, int method, List<Header> headers, byte[] payload, String logIdNew) {
        this.seqId = seqId;
        this.logId = logId;
        this.service = service;
        this.method = method;
        this.headers = headers == null ? List.of() : List.copyOf(headers);
        this.payload = payload == null ? new byte[0] : payload;
        this.logIdNew = logIdNew == null ? "" : logIdNew;
    }

    static FeishuPbFrame ping(long seqId, int service) {
        return new FeishuPbFrame(seqId, 0, service, METHOD_CONTROL,
            List.of(new Header("type", "ping")), new byte[0], "");
    }

    FeishuPbFrame withAck(byte[] ackPayload, long bizRtMs) {
        List<Header> next = new ArrayList<>(headers);
        next.add(new Header("biz_rt", Long.toString(Math.max(0, bizRtMs))));
        return new FeishuPbFrame(seqId, logId, service, method, next, ackPayload, logIdNew);
    }

    String header(String key) {
        for (Header h : headers) {
            if (key.equals(h.key())) return h.value();
        }
        return "";
    }

    Map<String, String> headerMap() {
        Map<String, String> out = new LinkedHashMap<>();
        for (Header h : headers) out.put(h.key(), h.value());
        return out;
    }

    byte[] encode() {
        ByteArrayOutputStream out = new ByteArrayOutputStream(128 + payload.length);
        writeVarintField(out, 1, seqId);
        writeVarintField(out, 2, logId);
        writeVarintField(out, 3, service);
        writeVarintField(out, 4, method);
        for (Header h : headers) {
            byte[] hb = encodeHeader(h);
            writeBytesField(out, 5, hb);
        }
        if (payload.length > 0) writeBytesField(out, 8, payload);
        if (!logIdNew.isEmpty()) writeBytesField(out, 9, logIdNew.getBytes(StandardCharsets.UTF_8));
        return out.toByteArray();
    }

    static FeishuPbFrame decode(byte[] data) throws IOException {
        if (data == null) throw new IOException("empty protobuf frame");
        long seqId = 0, logId = 0;
        int service = 0, method = 0;
        List<Header> headers = new ArrayList<>();
        byte[] payload = new byte[0];
        String logIdNew = "";

        Reader r = new Reader(data);
        while (r.hasRemaining()) {
            long tag = r.readVarint();
            int field = (int) (tag >>> 3);
            int wire = (int) (tag & 0x7);
            switch (field) {
                case 1 -> { requireWire(wire, 0); seqId = r.readVarint(); }
                case 2 -> { requireWire(wire, 0); logId = r.readVarint(); }
                case 3 -> { requireWire(wire, 0); service = (int) r.readVarint(); }
                case 4 -> { requireWire(wire, 0); method = (int) r.readVarint(); }
                case 5 -> { requireWire(wire, 2); headers.add(decodeHeader(r.readBytes())); }
                case 8 -> { requireWire(wire, 2); payload = r.readBytes(); }
                case 9 -> {
                    if (wire == 2) logIdNew = new String(r.readBytes(), StandardCharsets.UTF_8);
                    else r.skip(wire);
                }
                default -> r.skip(wire);
            }
        }
        return new FeishuPbFrame(seqId, logId, service, method, headers, payload, logIdNew);
    }

    private static byte[] encodeHeader(Header h) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(32);
        if (h.key() != null && !h.key().isEmpty()) writeBytesField(out, 1, h.key().getBytes(StandardCharsets.UTF_8));
        if (h.value() != null && !h.value().isEmpty()) writeBytesField(out, 2, h.value().getBytes(StandardCharsets.UTF_8));
        return out.toByteArray();
    }

    private static Header decodeHeader(byte[] bytes) throws IOException {
        String key = "", value = "";
        Reader r = new Reader(bytes);
        while (r.hasRemaining()) {
            long tag = r.readVarint();
            int field = (int) (tag >>> 3);
            int wire = (int) (tag & 0x7);
            if (field == 1 && wire == 2) key = new String(r.readBytes(), StandardCharsets.UTF_8);
            else if (field == 2 && wire == 2) value = new String(r.readBytes(), StandardCharsets.UTF_8);
            else r.skip(wire);
        }
        return new Header(key, value);
    }

    private static void requireWire(int actual, int expected) throws IOException {
        if (actual != expected) throw new IOException("unexpected protobuf wire type: " + actual);
    }

    private static void writeVarintField(ByteArrayOutputStream out, int field, long value) {
        if (value == 0) return;
        writeVarint(out, ((long) field << 3));
        writeVarint(out, value);
    }

    private static void writeBytesField(ByteArrayOutputStream out, int field, byte[] bytes) {
        writeVarint(out, ((long) field << 3) | 2);
        writeVarint(out, bytes.length);
        out.writeBytes(bytes);
    }

    private static void writeVarint(ByteArrayOutputStream out, long value) {
        long v = value;
        while ((v & ~0x7FL) != 0) {
            out.write((int) ((v & 0x7F) | 0x80));
            v >>>= 7;
        }
        out.write((int) v);
    }

    private static final class Reader {
        private final byte[] buf;
        private int pos;

        Reader(byte[] buf) { this.buf = buf; }
        boolean hasRemaining() { return pos < buf.length; }

        long readVarint() throws IOException {
            long result = 0;
            int shift = 0;
            while (shift < 64) {
                if (pos >= buf.length) throw new IOException("truncated varint");
                int b = buf[pos++] & 0xFF;
                result |= (long) (b & 0x7F) << shift;
                if ((b & 0x80) == 0) return result;
                shift += 7;
            }
            throw new IOException("malformed varint");
        }

        byte[] readBytes() throws IOException {
            long len = readVarint();
            if (len < 0 || len > buf.length - pos) throw new IOException("invalid length-delimited field");
            byte[] out = new byte[(int) len];
            System.arraycopy(buf, pos, out, 0, (int) len);
            pos += (int) len;
            return out;
        }

        void skip(int wire) throws IOException {
            switch (wire) {
                case 0 -> readVarint();
                case 1 -> advance(8);
                case 2 -> advance((int) readVarint());
                case 5 -> advance(4);
                default -> throw new IOException("unsupported protobuf wire type: " + wire);
            }
        }

        private void advance(int n) throws IOException {
            if (n < 0 || n > buf.length - pos) throw new IOException("truncated field");
            pos += n;
        }
    }
}
