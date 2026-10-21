package se.raspberryac.controller;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.util.Arrays;
import java.util.List;

/** Real compressed DNS fixtures, including malformed and unrelated answers. */
public final class LanDnsTest {
    private static final String HOST = "raspberry-ac.lan";
    private static final int ID = 0x7219;
    private static int checks;

    private static void expect(boolean value, String message) {
        if (!value) throw new AssertionError(message);
        checks++;
    }

    private static byte[] reply(int flags, byte[]... records) throws IOException {
        byte[] question = LanDns.query(HOST, ID);
        question[2] = (byte) (flags >> 8); question[3] = (byte) flags;
        question[7] = (byte) records.length;
        ByteArrayOutputStream result = new ByteArrayOutputStream();
        result.write(question);
        for (byte[] record : records) result.write(record);
        return result.toByteArray();
    }

    private static byte[] record(byte[] owner, int type, byte[] value) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(buffer);
        out.write(owner); out.writeShort(type); out.writeShort(1);
        out.writeInt(60); out.writeShort(value.length); out.write(value);
        return buffer.toByteArray();
    }

    private static byte[] name(String hostname) throws IOException {
        byte[] question = LanDns.query(hostname, ID);
        return Arrays.copyOfRange(question, 12, question.length - 4);
    }

    private static void rejects(byte[] packet, String message) throws IOException {
        try {
            LanDns.answers(packet, HOST, ID);
            throw new AssertionError("Accepted " + message);
        } catch (IOException expected) { checks++; }
    }

    public static void main(String[] arguments) throws Exception {
        byte[] pointer = {(byte) 0xc0, 12};
        byte[] ip = {(byte) 192, (byte) 168, 8, 17};
        byte[] valid = reply(0x8180, record(pointer, 1, ip));
        List<InetAddress> addresses = LanDns.answers(valid, HOST, ID);
        expect(addresses.size() == 1 && addresses.get(0).getHostAddress().equals("192.168.8.17"),
               "Compressed private A record did not resolve");

        byte[] alias = name("pi.lan");
        byte[] cname = reply(0x8180, record(pointer, 5, alias), record(alias, 1, ip));
        expect(LanDns.answers(cname, HOST, ID).size() == 1, "CNAME chain did not resolve");
        byte[] unrelated = reply(0x8180, record(name("other.lan"), 1, ip));
        expect(LanDns.answers(unrelated, HOST, ID).isEmpty(), "Unrelated answer accepted");
        byte[] publicAddress = reply(0x8180, record(pointer, 1, new byte[]{8, 8, 8, 8}));
        expect(LanDns.answers(publicAddress, HOST, ID).isEmpty(), "Public address accepted");
        byte[] duplicate = reply(0x8180, record(pointer, 1, ip), record(pointer, 1, ip));
        expect(LanDns.answers(duplicate, HOST, ID).size() == 1, "Duplicate addresses not collapsed");

        byte[] wrongId = valid.clone(); wrongId[0] ^= 1;
        rejects(wrongId, "different transaction ID");
        byte[] wrongQuestion = valid.clone(); wrongQuestion[13] = 'x';
        rejects(wrongQuestion, "different question");
        rejects(reply(0x8380, record(pointer, 1, ip)), "truncated-response flag");
        rejects(reply(0x8183), "NXDOMAIN");
        rejects(reply(0x0100), "query as response");
        rejects(Arrays.copyOf(valid, valid.length - 1), "truncated record");
        byte[] loop = valid.clone(); loop[12] = (byte) 0xc0; loop[13] = 12;
        rejects(loop, "compression-pointer loop");
        byte[] trailing = Arrays.copyOf(valid, valid.length + 1);
        rejects(trailing, "trailing bytes");
        byte[] invalidA = reply(0x8180, record(pointer, 1, new byte[]{1, 2, 3}));
        rejects(invalidA, "wrong IPv4 length");
        byte[] oversized = valid.clone(); oversized[6] = 1;
        rejects(oversized, "oversized record count");
        byte[] incompleteCname = reply(0x8180, record(pointer, 5, new byte[]{(byte) 0xc0}));
        rejects(incompleteCname, "incomplete alias");
        System.out.println(checks + " Android DNS regression checks passed");

        if (arguments.length > 0) {
            List<InetAddress> live = LanDns.lookup(InetAddress.getByName(arguments[0]), HOST, 1000, socket -> {});
            expect(!live.isEmpty(), "Live local DNS lookup failed");
            System.out.println("Live router lookup returned a private Pi address");
        }
    }
}
