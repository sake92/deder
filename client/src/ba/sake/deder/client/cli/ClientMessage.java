package ba.sake.deder.client.cli;

import io.avaje.jsonb.Json;

@Json
@Json.SubType(type = ClientMessage.Help.class, name = "Help")
@Json.SubType(type = ClientMessage.Version.class, name = "Version")
@Json.SubType(type = ClientMessage.Modules.class, name = "Modules")
@Json.SubType(type = ClientMessage.Tasks.class, name = "Tasks")
@Json.SubType(type = ClientMessage.Plan.class, name = "Plan")
@Json.SubType(type = ClientMessage.Exec.class, name = "Exec")
@Json.SubType(type = ClientMessage.Cancel.class, name = "Cancel")
@Json.SubType(type = ClientMessage.Clean.class, name = "Clean")
@Json.SubType(type = ClientMessage.Import.class, name = "Import")
@Json.SubType(type = ClientMessage.Complete.class, name = "Complete")
@Json.SubType(type = ClientMessage.Plugins.class, name = "Plugins")
@Json.SubType(type = ClientMessage.Shutdown.class, name = "Shutdown")
@Json.SubType(type = ClientMessage.Tool.class, name = "Tool")
@Json.SubType(type = ClientMessage.Doctor.class, name = "Doctor")
// every message carries the client's env vars; older servers ignore the field
public sealed interface ClientMessage {

    record Help(String[] args, java.util.Map<String, String> envVars) implements ClientMessage {
    }

    record Version(java.util.Map<String, String> envVars) implements ClientMessage {
    }

    record Modules(String[] args, java.util.Map<String, String> envVars) implements ClientMessage {
    }

    record Tasks(String[] args, java.util.Map<String, String> envVars) implements ClientMessage {
    }

    record Plan(String[] args, java.util.Map<String, String> envVars) implements ClientMessage {
    }

    record Exec(String requestId, String[] args, java.util.Map<String, String> envVars) implements ClientMessage {
    }

    record Cancel(String requestId, java.util.Map<String, String> envVars) implements ClientMessage {
    }

    record Clean(String[] args, java.util.Map<String, String> envVars) implements ClientMessage {
    }

    record Import(String[] args, java.util.Map<String, String> envVars) implements ClientMessage {
    }

    record Complete(String[] args, java.util.Map<String, String> envVars) implements ClientMessage {
    }

    record Plugins(String[] args, java.util.Map<String, String> envVars) implements ClientMessage {
    }

    record Shutdown(java.util.Map<String, String> envVars) implements ClientMessage {
    }

    record Tool(String[] args, java.util.Map<String, String> envVars) implements ClientMessage {
    }

    // clientChecksFailed: client-side doctor checks already failed, so the command must exit non-zero
    record Doctor(String[] args, String clientVersion, boolean clientChecksFailed, java.util.Map<String, String> envVars) implements ClientMessage {
    }
}
