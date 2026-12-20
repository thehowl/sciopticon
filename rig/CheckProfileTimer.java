import java.nio.file.Path;
import org.siloserver.silo.linux.app.ProfileLaunch;
import org.siloserver.silo.linux.app.ProfileStartup;
import org.siloserver.silo.network.DesktopPreferences;

class CheckProfileTimer {
    public static void main(String[] args) {
        var prefs = new DesktopPreferences(Path.of("unused"), null);
        var startup = new ProfileStartup(prefs);
        long start = 2_000_000_000_000L;
        for (var mode : ProfileLaunch.values()) {
            if (!startup.choose(mode)) throw new AssertionError(mode);
            long timeout = switch (mode) {
                case AfterOneHour -> 3_600_000L;
                case AfterTwelveHours -> 43_200_000L;
                default -> 0;
            };
            boolean every = mode == ProfileLaunch.EveryTime;
            boolean ask = mode != ProfileLaunch.Automatic;
            if (startup.returned(start)) throw new AssertionError("Spurious return " + mode);
            startup.hidden(start);
            if (startup.returned(start + Math.max(0, timeout - 1)) != every) throw new AssertionError("Early " + mode);
            startup.hidden(start);
            startup.hidden(start + 1);
            if (startup.returned(start + timeout) != ask) throw new AssertionError("Deadline " + mode);
            startup.hidden(start);
            if (startup.returned(start - 1) != ask) throw new AssertionError("Clock rollback " + mode);
            startup.playback(true, start);
            startup.hidden(start);
            if (startup.returned(start + timeout)) throw new AssertionError("While playing " + mode);
            startup.hidden(start);
            startup.playback(false, start + timeout);
            if (startup.returned(start + timeout) != every) throw new AssertionError("Just paused " + mode);
            startup.playback(true, start);
            startup.hidden(start);
            startup.playback(false, start + 300);
            if (startup.returned(start + 300 + timeout) != ask) throw new AssertionError("Pause deadline " + mode);
            startup.hidden(start);
            startup.playback(true, start + timeout);
            if (startup.returned(start + timeout * 2)) throw new AssertionError("Resumed " + mode);
            startup.playback(false, start + timeout * 2);
            startup.hidden(start);
            startup.recordExit(start + timeout / 2);
            if (new ProfileStartup(prefs).shouldAsk(start + timeout) != ask) throw new AssertionError("Exit " + mode);
            startup.returned(start + timeout);
            startup.recordExit(start);
            if (new ProfileStartup(prefs).shouldAsk(start) != every) throw new AssertionError("Quick restart " + mode);
            if (new ProfileStartup(prefs).shouldAsk(start) != ask) throw new AssertionError("Unclean exit " + mode);
        }
        System.out.println("PASS both profile timeouts, clock rollback, hidden exit and playback transitions");
    }
}
