import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import org.siloserver.silo.linux.playback.DesktopVideoEngine;
import org.siloserver.silo.model.settings.SubtitleAppearance;
import uk.co.caprica.vlcj.player.base.State;

// Run in a separate JVM: a lost video callback can crash the native decoder.
class CheckVlcExit {
    private static volatile boolean closing;

    public static void main(String[] args) throws Exception {
        var url = Path.of(args[0]).toUri().toString();
        Thread.ofPlatform().daemon().start(() -> {
            try {
                while (true) {
                    if (closing) System.gc();
                    Thread.sleep(2);
                }
            } catch (InterruptedException done) {
                Thread.currentThread().interrupt();
            }
        });
        for (int i = 0; i < 12; i++) {
            var engine = new DesktopVideoEngine(false, new SubtitleAppearance());
            try {
                if (!engine.play(url, 0, false, false, false)) throw new AssertionError("VLC startup failed");
                var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                // Leave both while opening the video surface and with a frame in flight.
                while (i % 2 == 0 ? engine.state() != State.PLAYING : !engine.getReady()) {
                    if (System.nanoTime() > deadline) throw new AssertionError("VLC startup timed out");
                    Thread.sleep(1);
                }
            } finally {
                closing = true;
                engine.close();
                closing = false;
            }
        }
    }
}
