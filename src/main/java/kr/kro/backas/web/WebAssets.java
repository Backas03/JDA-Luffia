package kr.kro.backas.web;

import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

final class WebAssets {

    private static final String ROOT = "/web/";
    private static final Pattern NAME = Pattern.compile("[a-z0-9][a-z0-9-]*\\.(css|js|svg|png|woff2|txt)");
    private static final Map<String, String> TYPES = Map.of(
            "html", "text/html; charset=utf-8",
            "css", "text/css; charset=utf-8",
            "js", "text/javascript; charset=utf-8",
            "svg", "image/svg+xml",
            "png", "image/png",
            "woff2", "font/woff2",
            "txt", "text/plain; charset=utf-8");

    record Asset(byte[] body, String type, String etag) {
    }

    private final Map<String, String> variables;
    private final Map<String, Asset> loaded = new ConcurrentHashMap<>();

    WebAssets(Map<String, String> variables) {
        this.variables = Map.copyOf(variables);
    }

    @Nullable
    Asset asset(String name) {
        return NAME.matcher(name).matches() ? load("assets/" + name) : null;
    }

    Asset page(String name) {
        Asset page = load(name + ".html");
        if (page == null) throw new IllegalStateException("웹 페이지 리소스가 없습니다: " + name);
        return page;
    }

    @Nullable
    private Asset load(String path) {
        return loaded.computeIfAbsent(path, this::read);
    }

    @Nullable
    private Asset read(String path) {
        try (InputStream in = WebAssets.class.getResourceAsStream(ROOT + path)) {
            if (in == null) return null;
            byte[] body = in.readAllBytes();
            String extension = path.substring(path.lastIndexOf('.') + 1);
            if (extension.equals("html")) body = fill(body);
            return new Asset(body, TYPES.get(extension), '"' + digest(body) + '"');
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private byte[] fill(byte[] body) {
        String text = new String(body, StandardCharsets.UTF_8);
        for (Map.Entry<String, String> variable : variables.entrySet()) {
            text = text.replace("{{" + variable.getKey() + "}}", escape(variable.getValue()));
        }
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private static String escape(String value) {
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    private static String digest(byte[] body) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(body), 0, 8);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
