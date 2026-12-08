import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class LocalHelp {

    static class Req {
        long id; String name, area, message, type = "NEED", category = "other",
            summary, urgency = "MEDIUM", status = "OPEN";
    }

    static final List<Req> DB = new ArrayList<>();
    static long nextId = 1;
    static final String KEY = System.getenv("GEMINI_API_KEY");
    static final String MODEL = "gemini-2.5-flash";

    public static void main(String[] args) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(8080), 0);
        server.createContext("/", LocalHelp::handle);
        server.start();
        System.out.println("Chal raha hai: http://localhost:8080");
        System.out.println(KEY == null || KEY.isBlank()
            ? "Gemini key nahi mili - simple keyword logic use hoga."
            : "Gemini key mil gayi - AI use hoga.");
    }

    static void handle(HttpExchange ex) {
        try {
            String path = ex.getRequestURI().getPath();
            String method = ex.getRequestMethod();

            if (path.equals("/") || path.equals("/index.html")) {
                send(ex, 200, "text/html; charset=utf-8", Files.readString(Path.of("index.html")));
            } else if (path.equals("/api/requests") && method.equals("GET")) {
                String area = param(ex.getRequestURI(), "area").toLowerCase();
                StringBuilder sb = new StringBuilder("[");
                synchronized (DB) {
                    for (int i = DB.size() - 1; i >= 0; i--) {
                        Req r = DB.get(i);
                        if (!r.status.equals("OPEN") || !r.area.toLowerCase().contains(area)) continue;
                        if (sb.length() > 1) sb.append(",");
                        sb.append(toJson(r));
                    }
                }
                send(ex, 200, "application/json; charset=utf-8", sb.append("]").toString());
            } else if (path.equals("/api/requests") && method.equals("POST")) {
                String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                Req r = new Req();
                r.name = jsonGet(body, "name");
                r.area = jsonGet(body, "area");
                r.message = jsonGet(body, "message");
                structure(r);
                synchronized (DB) { r.id = nextId++; DB.add(r); }
                send(ex, 200, "application/json; charset=utf-8", toJson(r));
            } else if (path.matches("/api/requests/\\d+/matches") && method.equals("GET")) {
                long id = Long.parseLong(path.split("/")[3]);
                StringBuilder sb = new StringBuilder("[");
                synchronized (DB) {
                    Req me = find(id);
                    if (me != null) {
                        String opposite = me.type.equals("NEED") ? "OFFER" : "NEED";
                        for (Req r : DB) {
                            if (r.status.equals("OPEN") && r.type.equals(opposite)
                                && r.category.equalsIgnoreCase(me.category)) {
                                if (sb.length() > 1) sb.append(",");
                                sb.append(toJson(r));
                            }
                        }
                    }
                }
                send(ex, 200, "application/json; charset=utf-8", sb.append("]").toString());
            } else if (path.matches("/api/requests/\\d+/resolve") && method.equals("POST")) {
                long id = Long.parseLong(path.split("/")[3]);
                synchronized (DB) { Req r = find(id); if (r != null) r.status = "RESOLVED"; }
                send(ex, 200, "application/json", "{}");
            } else {
                send(ex, 404, "text/plain", "Not found");
            }
        } catch (Exception e) {
            e.printStackTrace();
            try { send(ex, 500, "text/plain", "Error: " + e.getMessage()); } catch (Exception ignored) {}
        }
    }

    static Req find(long id) {
        for (Req r : DB) if (r.id == id) return r;
        return null;
    }

    static void structure(Req r) {
        r.summary = r.message.length() > 120 ? r.message.substring(0, 120) + "..." : r.message;
        if (KEY == null || KEY.isBlank()) { fallback(r); return; }
        try {
            String prompt = "Ye ek local community help message hai. Sirf JSON do, is format me: "
                + "{\"type\":\"NEED ya OFFER\",\"category\":\"ek word jaise medical/food/transport/tutoring/repair/shopping/other\","
                + "\"summary\":\"ek chhoti saaf line\",\"urgency\":\"LOW/MEDIUM/HIGH\"}. Message: " + r.message;
            String body = "{\"contents\":[{\"parts\":[{\"text\":\"" + esc(prompt) + "\"}]}],"
                + "\"generationConfig\":{\"responseMimeType\":\"application/json\"}}";
            HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create("https://generativelanguage.googleapis.com/v1beta/models/" + MODEL
                    + ":generateContent?key=" + KEY))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
            String res = HttpClient.newHttpClient().send(req, HttpResponse.BodyHandlers.ofString()).body();
            String text = jsonGet(res, "text");
            String t = jsonGet(text, "type"), c = jsonGet(text, "category"),
                   s = jsonGet(text, "summary"), u = jsonGet(text, "urgency");
            if (!t.isEmpty()) r.type = t.toUpperCase();
            if (!c.isEmpty()) r.category = c.toLowerCase();
            if (!s.isEmpty()) r.summary = s;
            if (!u.isEmpty()) r.urgency = u.toUpperCase();
        } catch (Exception e) {
            System.out.println("Gemini fail, fallback: " + e.getMessage());
            fallback(r);
        }
    }

    static void fallback(Req r) {
        String m = r.message.toLowerCase();
        r.type = m.contains("can help") || m.contains("offer") || m.contains("free")
            || m.contains("kar sakta") || m.contains("kar sakti") ? "OFFER" : "NEED";
        r.category = m.contains("doctor") || m.contains("medicine") || m.contains("hospital") ? "medical"
            : m.contains("food") || m.contains("khana") ? "food"
            : m.contains("ride") || m.contains("lift") || m.contains("transport") ? "transport"
            : m.contains("tuition") || m.contains("padhai") || m.contains("teach") ? "tutoring"
            : m.contains("repair") || m.contains("fix") ? "repair" : "other";
        r.urgency = m.contains("urgent") || m.contains("emergency") || m.contains("jaldi") ? "HIGH" : "MEDIUM";
    }

    static String toJson(Req r) {
        return "{\"id\":" + r.id + ",\"name\":\"" + esc(r.name) + "\",\"area\":\"" + esc(r.area)
            + "\",\"message\":\"" + esc(r.message) + "\",\"type\":\"" + r.type + "\",\"category\":\""
            + esc(r.category) + "\",\"summary\":\"" + esc(r.summary) + "\",\"urgency\":\"" + r.urgency
            + "\",\"status\":\"" + r.status + "\"}";
    }

    static String esc(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n")
                .replace("\r", "").replace("\t", "\\t");
    }

    static String jsonGet(String json, String key) {
        Matcher m = Pattern.compile("\"" + key + "\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"", Pattern.DOTALL).matcher(json);
        if (!m.find()) return "";
        String s = m.group(1);
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c != '\\' || i + 1 >= s.length()) { out.append(c); continue; }
            char n = s.charAt(++i);
            switch (n) {
                case 'n': out.append('\n'); break;
                case 't': out.append('\t'); break;
                case 'u': out.append((char) Integer.parseInt(s.substring(i + 1, i + 5), 16)); i += 4; break;
                default: out.append(n);
            }
        }
        return out.toString();
    }

    static String param(URI uri, String name) throws Exception {
        String q = uri.getRawQuery();
        if (q == null) return "";
        for (String p : q.split("&")) {
            String[] kv = p.split("=", 2);
            if (kv[0].equals(name) && kv.length > 1) return URLDecoder.decode(kv[1], StandardCharsets.UTF_8);
        }
        return "";
    }

    static void send(HttpExchange ex, int code, String type, String body) throws Exception {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", type);
        ex.sendResponseHeaders(code, b.length);
        try (OutputStream os = ex.getResponseBody()) { os.write(b); }
    }
}