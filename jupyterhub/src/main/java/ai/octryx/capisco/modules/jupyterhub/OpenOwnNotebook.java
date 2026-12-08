package ai.octryx.capisco.modules.jupyterhub;

import ai.octryx.capisco.moduleapi.connector.*;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/**
 * Opens the caller's own JupyterLab inside Capisco: starts their server when it is not running, waits until it is
 * ready and answers the hub's sign-in address with a one-time ticket (an API token of the user, note
 * {@code capisco-login}, two minutes) that the hub's capisco-login handler exchanges for its own login. The user is
 * the one the host names ({@link ConnectorCall#caller()}), never a parameter - nobody can open someone else's notebook.
 */
final class OpenOwnNotebook implements ConnectorOperation {

    /** A sign-in ticket is used once, right away; two minutes cover a slow page. */
    static final int TICKET_SECONDS = 120;

    private final String publicPath;
    private final String profile;
    private final List<String> profiles;
    private final int waitSeconds;

    OpenOwnNotebook(String publicPath, String profile, List<String> profiles, int waitSeconds) {
        this.profiles = profiles;
        this.publicPath = publicPath.endsWith("/") ? publicPath.substring(0, publicPath.length() - 1) : publicPath;
        this.profile = profile;
        this.waitSeconds = waitSeconds;
    }

    @Override public String id() { return "open"; }
    @Override public OperationKind kind() { return OperationKind.WRITE; }
    @Override public String label() { return "Open my notebook"; }
    @Override public String description() { return "Starts the caller's server if needed and answers its JupyterLab address with a login of its own."; }
    @Override
    public List<ConnectorParam> params() {
        return List.of(new ConnectorParam("profile", false, "Profile (when the server is not running yet)",
                profiles.isEmpty() ? null : profiles, 40));
    }
    @Override public List<ConnectorColumn> columns() { return List.of(); }

    @Override
    public Map<String, Object> write(ConnectorCall call) {
        String user = call.caller();
        if (user == null || !JupyterHubConnector.USER.matcher(user).matches()) {
            throw new ConnectorException(ConnectorException.FORBIDDEN, "noUser", "Only a signed-in user can open their notebook");
        }
        ConnectorTarget t = call.target();
        String path = "/users/" + JupyterHubConnector.enc(user);
        Json u = JupyterHubConnector.call(t, "GET", path, null, true);
        if (u == null) u = JupyterHubConnector.call(t, "POST", path, "{}", false);
        String asked = call.params().getOrDefault("profile", "").strip();
        String chosen = asked.isEmpty() ? profile : asked;
        if (!JupyterHubConnector.PROFILE.matcher(chosen).matches()) throw ConnectorException.invalidParams("Not a profile: " + chosen);
        // a running server with another profile than the one asked for is restarted with it (the home folder stays)
        if (ready(u) && !asked.isEmpty() && !asked.equals(runningProfile(u))) {
            JupyterHubConnector.check(t.send("DELETE", "/hub/api" + path + "/server", null));
            long until = System.currentTimeMillis() + waitSeconds * 1000L;
            while (u.path("servers").keys().contains("")) {
                if (System.currentTimeMillis() > until) {
                    throw new ConnectorException(ConnectorException.SERVICE_UNAVAILABLE, "stopping",
                            "Your notebook is still stopping - open it again in a moment");
                }
                sleep();
                u = JupyterHubConnector.call(t, "GET", path, null, false);
            }
        }
        if (!ready(u)) {
            ConnectorResponse r = t.send("POST", "/hub/api" + path + "/server",
                    JsonOut.write(Map.of("profile", chosen)).getBytes(StandardCharsets.UTF_8));
            if (!(r.status() == 400 && r.text().contains("already"))) JupyterHubConnector.check(r);
            long until = System.currentTimeMillis() + waitSeconds * 1000L;
            while (!ready(u)) {
                if (System.currentTimeMillis() > until) {
                    throw new ConnectorException(ConnectorException.SERVICE_UNAVAILABLE, "starting",
                            "Your notebook is still starting - open it again in a moment");
                }
                sleep();
                u = JupyterHubConnector.call(t, "GET", path, null, false);
            }
        }
        String scope = "access:servers!server=" + user + "/";
        Json token = JupyterHubConnector.call(t, "POST", path + "/tokens", JsonOut.write(Map.of(
                "expires_in", TICKET_SECONDS, "note", "capisco-login", "scopes", List.of(scope))), false);
        String value = token.path("token").asText("");
        if (value.isEmpty()) throw new ConnectorException(ConnectorException.BAD_GATEWAY, "unexpectedAnswer", "JupyterHub issued no ticket");
        return Map.of("url", publicPath + "/hub/capisco-login?ticket=" + value, "user", user);
    }

    static String runningProfile(Json user) {
        return user.path("servers").path("").path("user_options").path("profile").asText("");
    }

    private static boolean ready(Json user) {
        return "true".equals(user.path("servers").path("").path("ready").asText(""));
    }

    private static void sleep() {
        try {
            Thread.sleep(2000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ConnectorException(ConnectorException.SERVICE_UNAVAILABLE, "interrupted", "Interrupted while the notebook started");
        }
    }
}
