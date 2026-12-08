package ai.octryx.capisco.modules.jupyterhub;

import ai.octryx.capisco.moduleapi.connector.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The caller's own notebook server (the user the host names): its state, profile and last activity, or stopped. */
final class MyServer implements ConnectorOperation {

    @Override public String id() { return "mine"; }
    @Override public OperationKind kind() { return OperationKind.READ; }
    @Override public String label() { return "My notebook server"; }
    @Override public List<ConnectorParam> params() { return List.of(); }

    @Override
    public List<ConnectorColumn> columns() {
        return List.of(new ConnectorColumn("user", ColumnType.string, "User"), new ConnectorColumn("status", ColumnType.string, "Status"),
                new ConnectorColumn("profile", ColumnType.string, "Profile"), new ConnectorColumn("pod", ColumnType.string, "Pod"),
                new ConnectorColumn("started", ColumnType.timestamp, "Started"),
                new ConnectorColumn("lastActivity", ColumnType.timestamp, "Last activity"));
    }

    @Override
    public ConnectorRows read(ConnectorCall call) {
        String user = call.caller();
        if (user == null || !JupyterHubConnector.USER.matcher(user).matches()) {
            throw new ConnectorException(ConnectorException.FORBIDDEN, "noUser", "Only a signed-in user has a notebook server");
        }
        Json u = JupyterHubConnector.call(call.target(), "GET", "/users/" + JupyterHubConnector.enc(user), null, true);
        Json s = u == null ? Json.parse("{}") : u.path("servers").path("");
        var row = new LinkedHashMap<String, Object>();
        row.put("user", user);
        String pending = s.path("pending").asText("");
        row.put("status", !pending.isEmpty() && !"null".equals(pending) ? pending
                : "true".equals(s.path("ready").asText("")) ? "ready" : "stopped");
        row.put("profile", s.path("user_options").path("profile").asText(""));
        row.put("pod", s.path("state").path("pod_name").asText(""));
        row.put("started", text(s.path("started")));
        row.put("lastActivity", text(s.path("last_activity")));
        return new ConnectorRows(List.of(row), false, "The caller's notebook server");
    }

    private static String text(Json j) {
        String t = j.asText("");
        return t.isEmpty() || "null".equals(t) ? null : t;
    }
}
