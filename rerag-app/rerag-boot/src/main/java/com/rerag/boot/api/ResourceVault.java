package com.rerag.boot.api;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** A mounted secret binds a key to its approved destination. No user-supplied URL or file path. */
final class ResourceVault {
    private final Path directory;

    ResourceVault(Path directory) {
        this.directory = directory.toAbsolutePath().normalize();
    }

    record Target(String id, String group, String model, URI endpoint, String key, boolean thinking) {
        @Override public String toString() { return "Target[" + id + "]"; }
    }

    static boolean valid(String id) {
        return id != null && id.matches("[a-z][a-z0-9_-]{0,31}");
    }

    Target read(String id) {
        if (!valid(id)) throw invalid();
        var file = directory.resolve(id + ".properties");
        try {
            var path = file.toRealPath();
            if (!path.startsWith(directory.toRealPath()) || Files.size(path) > 16384) throw invalid();
            Properties props = new Properties();
            try (var reader = Files.newBufferedReader(path)) {
                props.load(reader);
            }
            URI uri = URI.create(props.getProperty("endpoint", ""));
            var key = props.getProperty("key", "");
            var group = props.getProperty("group");
            var model = props.getProperty("model", "");
            if (!valid(group) || !key.matches("[!-~]{8,4096}") || !model.matches("[A-Za-z0-9_.:/-]{1,128}")
                    || !"https".equals(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null
                    || uri.getFragment() != null || uri.getQuery() != null || !uri.getPath().endsWith("/chat/completions"))
                throw invalid();
            return new Target(id, group, model, uri, key, Boolean.parseBoolean(props.getProperty("thinking")));
        } catch (IOException | IllegalArgumentException failed) {
            throw invalid();
        }
    }

    private static ResponseStatusException invalid() {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid resource binding");
    }
}
