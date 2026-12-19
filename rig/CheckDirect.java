import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.util.Arrays;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.siloserver.silo.linux.playback.MediaTransfers;
import org.siloserver.silo.linux.playback.StreamProxy;
import org.siloserver.silo.network.SiloOkHttp;
import org.siloserver.silo.network.SiloUserAgent;

// Run in its own JVM with a private hosts file pointing media.test at the loopback fixture.
class CheckDirect {
    static final int CHUNK = 4 * 1024 * 1024;
    static final byte[] VIDEO = new byte[6 * CHUNK + 773];
    static final String TAG = "\"video\"";
    final ConcurrentLinkedQueue<String> requests = new ConcurrentLinkedQueue<>();
    final CountDownLatch readers = new CountDownLatch(3);
    final CountDownLatch release = new CountDownLatch(1);
    final CountDownLatch disconnected = new CountDownLatch(3);
    final AtomicBoolean invalid = new AtomicBoolean();
    final String mode;

    CheckDirect(String mode) { this.mode = mode; }

    void serve(HttpExchange exchange) throws IOException {
        try (exchange) {
            var headers = exchange.getRequestHeaders();
            String range = headers.getFirst("Range");
            String validator = headers.getFirst("If-Range");
            requests.add(range == null ? "full" : range);
            if (!"test".equals(headers.getFirst("X-Silo-Test"))) invalid.set(true);
            if (!SiloUserAgent.INSTANCE.getValue().equals(headers.getFirst("User-Agent"))) invalid.set(true);
            String[] bounds = range == null ? new String[]{"0", ""} : range.substring(6).split("-", 2);
            int start = Integer.parseInt(bounds[0]);
            int end = bounds[1].isEmpty() ? VIDEO.length : Math.min(Integer.parseInt(bounds[1]) + 1, VIDEO.length);
            if (start >= CHUNK && !TAG.equals(validator)) invalid.set(true);
            if (mode.equals("parallel") && start >= CHUNK) {
                readers.countDown();
                try {
                    if (!readers.await(5, TimeUnit.SECONDS)) invalid.set(true);
                } catch (InterruptedException e) { throw new IOException(e); }
            }
            boolean second = start == CHUNK && !bounds[1].isEmpty();
            var response = exchange.getResponseHeaders();
            if (second && mode.equals("error")) {
                response.set("ETag", "\"service error\"");
                exchange.sendResponseHeaders(503, -1);
                return;
            }
            if (!mode.equals("untagged")) response.set("ETag", second && mode.equals("changed") ? "\"other\"" : TAG);
            int reported = second && mode.equals("wrong-offset") ? start + 1 : start;
            if (range != null) response.set("Content-Range", "bytes " + reported + "-" + (end - 1) + "/" + VIDEO.length);
            exchange.sendResponseHeaders(range == null ? 200 : 206, end - start);
            if (mode.equals("cancel") && start >= CHUNK) {
                readers.countDown();
                try {
                    if (!release.await(6, TimeUnit.SECONDS)) throw new IOException("proxy still open");
                    exchange.getResponseBody().write(VIDEO, start, end - start);
                    invalid.set(true);
                } catch (IOException closed) {
                    disconnected.countDown();
                } catch (InterruptedException interrupted) {
                    throw new IOException(interrupted);
                }
                return;
            }
            if (mode.equals("short") && start == 0) {
                exchange.getResponseBody().write(VIDEO, 0, 123456);
                return;
            }
            exchange.getResponseBody().write(VIDEO, start, end - start);
        }
    }

    void check() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 16);
        server.createContext("/movie", this::serve);
        String host = mode.equals("local") ? "127.0.0.1" : "media.test";
        String url = "http://" + host + ":" + server.getAddress().getPort() + "/movie";
        try (var pool = Executors.newFixedThreadPool(6);
             var proxy = new StreamProxy(url, Map.of("X-Silo-Test", "test"), !mode.equals("hls"))) {
            server.setExecutor(pool);
            server.start();
            var conn = (HttpURLConnection) URI.create(proxy.getStreamUrl()).toURL().openConnection();
            conn.setReadTimeout(10000);
            int start = mode.equals("parallel") ? 151 : 0;
            int end = VIDEO.length;
            if (start != 0) conn.setRequestProperty("Range", "bytes=" + start + "-");
            if (mode.equals("bounded")) {
                conn.setRequestProperty("Range", "bytes=0-63");
                end = 64;
            }
            boolean partial = start != 0 || end != VIDEO.length;
            assert conn.getResponseCode() == (partial ? 206 : 200) && conn.getContentLength() == end - start;
            if (mode.equals("cancel")) {
                assert readers.await(5, TimeUnit.SECONDS);
                proxy.close();
                release.countDown();
                assert disconnected.await(5, TimeUnit.SECONDS) && !invalid.get();
                conn.disconnect();
                System.out.println("PASS Direct Play cancel");
                return;
            }
            if (partial) assert ("bytes " + start + "-" + (end - 1) + "/" + VIDEO.length).equals(conn.getHeaderField("Content-Range"));
            if (mode.equals("changed")) end = CHUNK;
            try (var in = conn.getInputStream()) {
                var bytes = new byte[65536];
                int offset = start;
                for (int n; (n = in.read(bytes)) >= 0; offset += n) {
                    assert offset + n <= end && Arrays.equals(bytes, 0, n, VIDEO, offset, offset + n) : mode + ": " + offset;
                }
                assert offset == end : mode + ": stopped at " + offset + ", requests " + requests;
            }
            assert !invalid.get() : mode + ": invalid requests";
            switch (mode) {
                case "parallel" -> { assert readers.getCount() == 0 && requests.size() == 7; }
                case "error", "wrong-offset" -> { assert requests.contains("bytes=" + CHUNK + "-"); }
                case "untagged" -> { assert requests.size() == 2 && requests.contains("full"); }
                case "short" -> { assert requests.contains("bytes=123456-"); }
                case "changed" -> { assert !requests.contains("bytes=" + CHUNK + "-"); }
                default -> { assert requests.size() == 1; }
            }
        } finally {
            server.stop(0);
        }
        System.out.println("PASS Direct Play " + mode);
    }

    // Exercise the same relay as the player without making every run play two minutes of video.
    static void recovery() throws IOException {
        var time = new java.util.concurrent.atomic.AtomicLong();
        var transfers = new MediaTransfers(time::get);
        var sink = OutputStream.nullOutputStream();
        for (int i = 0; i < 8; i++) {
            long start = time.getAndAdd(30);
            transfers.relay(new ByteArrayInputStream(VIDEO, 0, 375_000), sink, start);
            assert i == 7 || transfers.headroomKbps(120_000) == null;
        }
        assert transfers.kbps() == null && transfers.headroomKbps(119_999) == null;
        assert transfers.headroomKbps(120_000) == 40_000;

        // A reset during a progressive transfer starts counting from its next read.
        transfers.relay(new ByteArrayInputStream(VIDEO, 0, 4 * 32768) {
            @Override public int read(byte[] b, int off, int len) {
                if (pos == 2 * 32768) transfers.resetRecovery();
                time.addAndGet(1000);
                return super.read(b, off, len);
            }
        }, sink, null);
        assert transfers.headroomKbps(120_000) == 262;
        assert transfers.kbps() > 262;
        transfers.resetRecovery();
        assert transfers.headroomKbps(120_000) == null && transfers.kbps() != null;
        transfers.connected(InetAddress.getByName("127.0.0.1"));
        transfers.connected(InetAddress.getByName("127.0.0.2"));
        assert transfers.kbps() == null;
        System.out.println("PASS clean playback, discounted HLS segments, mid-stream reset and network change");
    }

    static void clientNames() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 4);
        var received = new ConcurrentLinkedQueue<String>();
        int port = server.getAddress().getPort();
        String source = "http://127.0.0.1:" + port + "/art";
        server.createContext("/art", exchange -> {
            try (exchange) {
                received.add(exchange.getRequestHeaders().getFirst("User-Agent"));
                if (exchange.getRequestHeaders().getFirst("Host").startsWith("127.0.0.1")) {
                    exchange.getResponseHeaders().set("Location", "http://media.test:" + port + "/art");
                    exchange.sendResponseHeaders(302, -1);
                } else exchange.sendResponseHeaders(200, -1);
            }
        });
        server.start();
        try (var proxy = new StreamProxy(source, Map.of(), false)) {
            var request = new okhttp3.Request.Builder().url(source).build();
            try (var response = SiloOkHttp.INSTANCE.getImageClient().newCall(request).execute()) {
                assert response.isSuccessful();
            }
            try (var in = URI.create(proxy.getStreamUrl()).toURL().openStream()) {
                assert in.read() == -1;
            }
            var full = SiloUserAgent.INSTANCE.getValue();
            assert full.startsWith("Sciopticon/1.2.3 ");
            assert java.util.List.copyOf(received).equals(java.util.List.of(full, "Sciopticon", full, "Sciopticon")) : received;
            System.out.println("PASS artwork and playback send only the app name after an origin change");
        } finally {
            server.stop(0);
        }
    }

    public static void main(String[] args) throws Exception {
        if (!CheckDirect.class.desiredAssertionStatus()) throw new IllegalStateException("Use -ea");
        new Random(42).nextBytes(VIDEO);
        recovery();
        SiloUserAgent.INSTANCE.install("Sciopticon", "1.2.3", null, "release");
        clientNames();
        for (String mode : new String[]{"parallel", "short", "error", "wrong-offset", "untagged", "changed", "local", "bounded", "hls", "cancel"}) {
            new CheckDirect(mode).check();
        }
    }
}
