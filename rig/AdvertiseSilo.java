import java.net.InetAddress;
import java.util.Map;
import javax.jmdns.JmDNS;
import javax.jmdns.ServiceInfo;

// Advertisements never leave the loopback interface.
class AdvertiseSilo {
    public static void main(String[] args) throws Exception {
        try (var dns = JmDNS.create(InetAddress.getByName("127.0.0.1"), "SiloRig")) {
            for (int i = 0; i < args.length; i++) {
                String id = i == 2 ? "another-deployment" : "rig-deployment";
                dns.registerService(ServiceInfo.create("_silo._tcp.local.", "Rig " + i,
                        Integer.parseInt(args[i]), 0, 0, Map.of("id", id, "v", "1")));
            }
            System.out.println("ready");
            System.in.read();
        }
    }
}
