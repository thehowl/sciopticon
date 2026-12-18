import java.awt.EventQueue;
import java.awt.Frame;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import org.siloserver.silo.linux.playback.MpvVideoEngine;
import org.siloserver.silo.model.settings.SubtitleAppearance;
import uk.co.caprica.vlcj.player.base.State;
import static org.siloserver.silo.linux.playback.AudioPartKt.audioPositionMs;

class CheckAudioStart {
    public static void main(String[] args) throws Exception {
        // A whole-book chapter starts between two milliseconds at the file boundary.
        double boundary = 240.0005;
        long target = audioPositionMs(boundary);
        if (target != 240001) throw new AssertionError("Chapter landed in the preceding file");
        for (long ms : new long[]{1001, 2007}) {
            if (audioPositionMs(ms / 1000.0) != ms) throw new AssertionError("Bookmark drift at " + ms);
        }
        double local = target / 1000.0 - boundary;
        var frame = new Frame();
        EventQueue.invokeAndWait(frame::addNotify);
        try (var engine = new MpvVideoEngine(frame, new SubtitleAppearance())) {
            if (!engine.play(Path.of(args[0]).toUri().toString(), local, true, true, false))
                throw new AssertionError("mpv startup failed");
            var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
            while (engine.state() != State.PAUSED) {
                if (engine.state() == State.ERROR || System.nanoTime() > deadline)
                    throw new AssertionError("mpv did not open the next file paused");
                Thread.sleep(20);
            }
        } finally {
            EventQueue.invokeAndWait(frame::dispose);
        }
    }
}
