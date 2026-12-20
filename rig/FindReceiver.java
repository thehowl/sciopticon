import java.net.InetAddress;
import java.util.Arrays;
import javax.jmdns.JmDNS;

// Resolve the same DNS-SD record that the Android Remote Control picker reads.
class FindReceiver {
    public static void main(String[] args) throws Exception {
        var local = InetAddress.getByName("127.0.0.1");
        try (var dns = JmDNS.create(local, "RigPhone")) {
            for (var tv : dns.list("_silocast._tcp.local.", 4000)) {
                if (!Arrays.asList(tv.getInet4Addresses()).contains(local)) continue;
                if (!args[0].equals(tv.getPropertyString("server"))) continue;
                String playing = args.length == 2 ? args[1] : "1";
                if (!"2".equals(tv.getPropertyString("v")) || !playing.equals(tv.getPropertyString("playing")) ||
                        !"Sciopticon".equals(tv.getPropertyString("name")) ||
                        tv.getPropertyString("id") == null || tv.getPropertyString("title") != null) {
                    throw new AssertionError("Invalid SiloCast playback advertisement");
                }
                System.out.println(tv.getPort());
                return;
            }
        }
        throw new AssertionError("No Sciopticon receiver advertising this server on loopback");
    }
}
