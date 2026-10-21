package se.raspberryac.controller;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/** A bounded query to the Wi-Fi router, independent of Android's Private DNS. */
final class LanDns {
    interface SocketBinder { void bind(DatagramSocket socket) throws IOException; }
    private static final SecureRandom RANDOM = new SecureRandom();

    static boolean local(InetAddress address) {
        return address instanceof Inet4Address && (address.isSiteLocalAddress() || address.isLoopbackAddress());
    }

    static List<InetAddress> lookup(InetAddress server, String hostname, int timeout,
                                    SocketBinder binder) throws IOException {
        if (!local(server)) throw new IOException("Not a local DNS server");
        int id = RANDOM.nextInt(65536);
        byte[] query = query(hostname, id);
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeout);
        try (DatagramSocket socket = new DatagramSocket()) {
            binder.bind(socket);
            socket.connect(server, 53);
            socket.send(new DatagramPacket(query, query.length));
            while (true) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) throw new SocketTimeoutException("DNS lookup timed out");
                socket.setSoTimeout((int) Math.max(1, TimeUnit.NANOSECONDS.toMillis(remaining)));
                byte[] buffer = new byte[4096];
                DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                socket.receive(packet);
                byte[] reply = Arrays.copyOf(buffer, packet.getLength());
                if (reply.length >= 2 && word(reply, 0) != id) continue;
                return answers(reply, hostname, id);
            }
        }
    }

    static byte[] query(String hostname, int id) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeShort(id); out.writeShort(0x0100); out.writeShort(1);
        out.writeShort(0); out.writeShort(0); out.writeShort(0);
        String normalized = hostname.toLowerCase(Locale.ROOT);
        if (normalized.length() > 253 || normalized.isEmpty()) throw new IOException("Invalid name");
        for (String label : normalized.split("\\.", -1)) {
            if (label.isEmpty() || label.length() > 63 || !label.matches("[a-z0-9-]+"))
                throw new IOException("Invalid name");
            byte[] value = label.getBytes(StandardCharsets.US_ASCII);
            out.writeByte(value.length); out.write(value);
        }
        out.writeByte(0); out.writeShort(1); out.writeShort(1);
        return bytes.toByteArray();
    }

    private static int word(byte[] data, int offset) throws IOException {
        if (offset < 0 || offset + 2 > data.length) throw new IOException("Incomplete DNS packet");
        return (data[offset] & 255) << 8 | (data[offset + 1] & 255);
    }

    private static final class Name {
        final String value;
        final int end;
        Name(String value, int end) { this.value = value; this.end = end; }
    }

    private static Name name(byte[] data, int offset) throws IOException {
        StringBuilder value = new StringBuilder();
        int cursor = offset, end = -1, steps = 0;
        Set<Integer> visited = new LinkedHashSet<>();
        while (true) {
            if (cursor < 0 || cursor >= data.length || ++steps > 128 || !visited.add(cursor))
                throw new IOException("Invalid DNS name");
            int length = data[cursor++] & 255;
            if (length == 0) return new Name(value.toString().toLowerCase(Locale.ROOT), end < 0 ? cursor : end);
            if ((length & 0xc0) == 0xc0) {
                if (cursor >= data.length) throw new IOException("Incomplete DNS pointer");
                if (end < 0) end = cursor + 1;
                cursor = ((length & 63) << 8) | (data[cursor] & 255);
                continue;
            }
            if (length > 63 || cursor + length > data.length) throw new IOException("Invalid DNS label");
            if (value.length() > 0) value.append('.');
            for (int i = 0; i < length; i++) {
                int character = data[cursor++] & 255;
                if (character < 33 || character > 126) throw new IOException("Invalid DNS label");
                value.append((char) character);
            }
            if (value.length() > 253) throw new IOException("Oversized DNS name");
        }
    }

    static List<InetAddress> answers(byte[] data, String hostname, int id) throws IOException {
        if (data.length < 12 || data.length > 4096 || word(data, 0) != id)
            throw new IOException("Unexpected DNS response");
        int flags = word(data, 2);
        if ((flags & 0x8000) == 0 || (flags & 0x7a00) != 0 || (flags & 15) != 0 || word(data, 4) != 1)
            throw new IOException("Unusable DNS response");
        Name question = name(data, 12);
        String expected = hostname.toLowerCase(Locale.ROOT);
        if (!question.value.equals(expected) || word(data, question.end) != 1 || word(data, question.end + 2) != 1)
            throw new IOException("Unexpected DNS question");
        int cursor = question.end + 4;
        int answerCount = word(data, 6), authorityCount = word(data, 8), additionalCount = word(data, 10);
        int count = answerCount + authorityCount + additionalCount;
        if (count > 128) throw new IOException("Too many DNS records");
        Map<String, String> aliases = new HashMap<>();
        Map<String, List<InetAddress>> addresses = new HashMap<>();
        for (int i = 0; i < count; i++) {
            Name owner = name(data, cursor);
            cursor = owner.end;
            int type = word(data, cursor), dnsClass = word(data, cursor + 2);
            int length = word(data, cursor + 8);
            cursor += 10;
            int end = cursor + length;
            if (end > data.length) throw new IOException("Incomplete DNS record");
            boolean usableSection = i < answerCount || i >= answerCount + authorityCount;
            if (dnsClass == 1 && usableSection) {
                if (type == 1) {
                    if (length != 4) throw new IOException("Invalid IPv4 record");
                    InetAddress address = InetAddress.getByAddress(Arrays.copyOfRange(data, cursor, end));
                    if (local(address)) {
                        if (!addresses.containsKey(owner.value)) addresses.put(owner.value, new ArrayList<>());
                        addresses.get(owner.value).add(address);
                    }
                } else if (type == 5) {
                    Name alias = name(data, cursor);
                    if (alias.end != end) throw new IOException("Invalid DNS alias");
                    aliases.put(owner.value, alias.value);
                }
            }
            cursor = end;
        }
        if (cursor != data.length) throw new IOException("Trailing DNS data");
        Set<InetAddress> result = new LinkedHashSet<>();
        Set<String> seen = new LinkedHashSet<>();
        String owner = expected;
        while (owner != null && seen.add(owner)) {
            List<InetAddress> found = addresses.get(owner);
            if (found != null) result.addAll(found);
            owner = aliases.get(owner);
        }
        return new ArrayList<>(result);
    }
}
