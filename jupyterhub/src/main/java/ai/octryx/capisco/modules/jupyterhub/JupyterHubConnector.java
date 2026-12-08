package ai.octryx.capisco.modules.jupyterhub;

import ai.octryx.capisco.moduleapi.connector.*;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Pattern;

/**
 * JupyterHub over its REST API ({@code /hub/api}) with a service token: lists notebook servers with their pod, and
 * starts and stops them with a profile. Who may start whose server is decided by the target's write roles.
 */
public class JupyterHubConnector implements Connector {

    public static final String ID = "jupyterhub";
    static final Pattern USER = Pattern.compile("[a-zA-Z0-9][a-zA-Z0-9._@+-]{0,63}");
    static final Pattern SERVER = Pattern.compile("[a-z0-9][a-z0-9-]{0,62}|");
    static final Pattern PROFILE = Pattern.compile("[a-z0-9][a-z0-9-]{0,39}");

    private final List<String> profiles;
    private final OpenOwnNotebook open;

    /**
     * Settings below {@code app.connectors.jupyterhub.}: {@code profiles} (the profile slugs a start may name),
     * {@code public-path} (where the browser reaches the hub, default {@code /notebooks}), {@code open-profile}
     * (default {@code standard}), {@code open-wait-seconds} (default 90).
     */
    public JupyterHubConnector(ConnectorHost host) {
        this(host.settingList(ID + ".profiles").orElse(List.of()), host.setting(ID + ".public-path").orElse("/notebooks"),
                host.setting(ID + ".open-profile").orElse("standard"), number(host.setting(ID + ".open-wait-seconds").orElse("90"), 90));
    }

    JupyterHubConnector(List<String> profiles) {
        this(profiles, "/notebooks", "standard", 90);
    }

    JupyterHubConnector(List<String> profiles, String publicPath, String openProfile, int waitSeconds) {
        this.profiles = profiles.stream().map(String::trim).filter(p -> PROFILE.matcher(p).matches()).toList();
        if (!publicPath.isEmpty() && !publicPath.matches("/[A-Za-z0-9/_-]*")) {
            throw new IllegalStateException("app.connectors.jupyterhub.public-path must be a path like /notebooks");
        }
        this.open = new OpenOwnNotebook(publicPath, PROFILE.matcher(openProfile).matches() ? openProfile : "standard", this.profiles,
                Math.max(10, Math.min(waitSeconds, 300)));
    }

    private static int number(String text, int fallback) {
        try {
            return Integer.parseInt(text.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    @Override public String id() { return ID; }
    @Override public String label() { return "JupyterHub (notebook servers)"; }

    @Override
    public Set<AuthMode> authModes() {
        return Set.of(AuthMode.BEARER_FILE, AuthMode.BEARER);
    }

    @Override
    public List<FixedOperation> fixedOperations() {
        return List.of(new FixedOperation("servers", OperationKind.READ, "Notebook servers"),
                new FixedOperation("start", OperationKind.WRITE, "Start a notebook server"),
                new FixedOperation("stop", OperationKind.WRITE, "Stop a notebook server"),
                new FixedOperation("open", OperationKind.WRITE, "Open my notebook (inside Capisco)"),
                new FixedOperation("mine", OperationKind.READ, "My notebook server"));
    }

    @Override
    public List<ConnectorOperation> operations(ConnectorTarget target) {
        return List.of(new Servers(), new Start(), new Stop(), open, new MyServer());
    }

    /** One call to the hub API; answers the parsed body, or null for 404 when {@code missingOk}. */
    static Json call(ConnectorTarget target, String method, String path, String body, boolean missingOk) {
        ConnectorResponse r = target.send(method, "/hub/api" + path, body == null ? null : body.getBytes(StandardCharsets.UTF_8));
        if (r.status() == 404 && missingOk) return null;
        check(r);
        String text = r.text().strip();
        if (text.isEmpty()) return Json.parse("{}");
        try {
            return Json.parse(text);
        } catch (RuntimeException e) {
            throw new ConnectorException(ConnectorException.BAD_GATEWAY, "unexpectedAnswer", "JupyterHub answered unreadable JSON");
        }
    }

    /** Throws the matching error for an answer outside 2xx. */
    static void check(ConnectorResponse r) {
        int s = r.status();
        if (s >= 200 && s <= 299) return;
        if (s == 401 || s == 403) throw new ConnectorException(ConnectorException.FORBIDDEN, "upstreamDenied", "JupyterHub refused the service token");
        if (s == 400 || s == 404 || s == 409) {
            throw new ConnectorException(ConnectorException.BAD_REQUEST, "rejected", "JupyterHub refused the request: " + message(r.text()));
        }
        if (s == 429 || s == 503) throw new ConnectorException(ConnectorException.SERVICE_UNAVAILABLE, "unavailable", "JupyterHub is busy (" + s + ")");
        throw new ConnectorException(ConnectorException.BAD_GATEWAY, "unavailable", "JupyterHub answered " + s);
    }

    private static String message(String text) {
        try {
            String m = Json.parse(text).path("message").asText("");
            return m.length() > 200 ? m.substring(0, 200) + "…" : m;
        } catch (RuntimeException e) {
            return "";
        }
    }

    static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20");
    }

    static String user(Map<String, String> params) {
        String u = params.getOrDefault("user", "").strip();
        if (!USER.matcher(u).matches()) throw ConnectorException.invalidParams("Not a user name: " + u);
        return u;
    }

    static String server(Map<String, String> params) {
        String s = params.getOrDefault("server", "").strip().toLowerCase(Locale.ROOT);
        if (!SERVER.matcher(s).matches()) throw ConnectorException.invalidParams("Server names are lowercase letters, digits and dashes");
        return s;
    }

    /** The API path of one server: the default server has its own path. */
    static String serverPath(String user, String server) {
        return "/users/" + enc(user) + (server.isEmpty() ? "/server" : "/servers/" + enc(server));
    }

    private static List<ConnectorParam> userAndServer() {
        return List.of(new ConnectorParam("user", true, "User", null, 64),
                new ConnectorParam("server", false, "Server name (empty = the default server)", null, 63));
    }

    /** Every server of every user (or of one user), with its state and the pod it runs in. */
    private static final class Servers implements ConnectorOperation {
        @Override public String id() { return "servers"; }
        @Override public OperationKind kind() { return OperationKind.READ; }
        @Override public String label() { return "Notebook servers"; }
        @Override public String description() { return "Servers with state, profile, pod and last activity; optionally of one user."; }

        @Override
        public List<ConnectorParam> params() {
            return List.of(new ConnectorParam("user", false, "User", null, 64));
        }

        @Override
        public List<ConnectorColumn> columns() {
            return List.of(new ConnectorColumn("user", ColumnType.string, "User"),
                    new ConnectorColumn("server", ColumnType.string, "Server"),
                    new ConnectorColumn("status", ColumnType.string, "Status"),
                    new ConnectorColumn("profile", ColumnType.string, "Profile"),
                    new ConnectorColumn("pod", ColumnType.string, "Pod"),
                    new ConnectorColumn("started", ColumnType.timestamp, "Started"),
                    new ConnectorColumn("lastActivity", ColumnType.timestamp, "Last activity"),
                    new ConnectorColumn("url", ColumnType.string, "Address"));
        }

        @Override
        public ConnectorRows read(ConnectorCall call) {
            String one = call.params().getOrDefault("user", "").strip();
            List<Json> users = new ArrayList<>();
            if (one.isEmpty()) {
                for (Json u : call(call.target(), "GET", "/users?state=active&limit=500", null, false)) users.add(u);
            } else {
                Json u = call(call.target(), "GET", "/users/" + enc(user(call.params())), null, true);
                if (u != null) users.add(u);
            }
            var rows = new ArrayList<Map<String, Object>>();
            for (Json u : users) {
                Json servers = u.path("servers");
                for (String name : servers.keys()) {
                    Json s = servers.path(name);
                    var row = new LinkedHashMap<String, Object>();
                    row.put("user", u.path("name").asText(""));
                    row.put("server", name);
                    String pending = s.path("pending").asText("");
                    row.put("status", !pending.isEmpty() && !"null".equals(pending) ? pending : "true".equals(s.path("ready").asText("")) ? "ready" : "stopped");
                    row.put("profile", s.path("user_options").path("profile").asText(""));
                    row.put("pod", s.path("state").path("pod_name").asText(""));
                    row.put("started", text(s.path("started")));
                    row.put("lastActivity", text(s.path("last_activity")));
                    row.put("url", s.path("url").asText(""));
                    rows.add(row);
                }
            }
            rows.sort(Comparator.comparing((Map<String, Object> r) -> String.valueOf(r.get("user"))).thenComparing(r -> String.valueOf(r.get("server"))));
            boolean more = rows.size() > call.limit();
            return new ConnectorRows(more ? rows.subList(0, call.limit()) : rows, more, "Notebook servers" + (one.isEmpty() ? "" : " of one user"));
        }

        private static String text(Json j) {
            String t = j.asText("");
            return t.isEmpty() || "null".equals(t) ? null : t;
        }
    }

    /** Starts a server with a profile; creates the hub user first when it does not exist yet. */
    private final class Start implements ConnectorOperation {
        @Override public String id() { return "start"; }
        @Override public OperationKind kind() { return OperationKind.WRITE; }
        @Override public String label() { return "Start a notebook server"; }

        @Override
        public List<ConnectorParam> params() {
            var p = new ArrayList<>(userAndServer());
            p.add(new ConnectorParam("profile", false, "Profile", profiles.isEmpty() ? null : profiles, 40));
            return p;
        }

        @Override public List<ConnectorColumn> columns() { return List.of(); }

        @Override
        public Map<String, Object> write(ConnectorCall call) {
            String user = user(call.params()), server = server(call.params());
            String profile = call.params().getOrDefault("profile", "").strip();
            if (!profile.isEmpty() && !PROFILE.matcher(profile).matches()) throw ConnectorException.invalidParams("Not a profile: " + profile);
            if (call(call.target(), "GET", "/users/" + enc(user), null, true) == null) {
                call(call.target(), "POST", "/users/" + enc(user), "{}", false);
            }
            ConnectorResponse r = call.target().send("POST", "/hub/api" + serverPath(user, server),
                    JsonOut.write(profile.isEmpty() ? Map.of() : Map.of("profile", profile)).getBytes(StandardCharsets.UTF_8));
            // a server that is already running or starting is not an error for the person who clicked start
            String status = r.status() == 400 && r.text().contains("already") ? "running" : r.status() == 201 ? "ready" : "starting";
            if (!"running".equals(status)) check(r);
            return Map.of("user", user, "server", server, "status", status, "url", "/user/" + enc(user) + "/" + (server.isEmpty() ? "" : enc(server) + "/"));
        }
    }

    /** Stops a server; its pod goes, its home volume stays. */
    private static final class Stop implements ConnectorOperation {
        @Override public String id() { return "stop"; }
        @Override public OperationKind kind() { return OperationKind.WRITE; }
        @Override public String label() { return "Stop a notebook server"; }
        @Override public List<ConnectorParam> params() { return userAndServer(); }
        @Override public List<ConnectorColumn> columns() { return List.of(); }

        @Override
        public Map<String, Object> write(ConnectorCall call) {
            String user = user(call.params()), server = server(call.params());
            ConnectorResponse r = call.target().send("DELETE", "/hub/api" + serverPath(user, server), null);
            if (r.status() == 400 && r.text().contains("not running")) return Map.of("user", user, "server", server, "status", "stopped");
            check(r);
            return Map.of("user", user, "server", server, "status", r.status() == 202 ? "stopping" : "stopped");
        }
    }
}
